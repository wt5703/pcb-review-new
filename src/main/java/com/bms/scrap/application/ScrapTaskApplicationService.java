package com.bms.scrap.application;

import com.bms.common.BusinessException;
import com.bms.common.ErrorCode;
import com.bms.file.domain.FileCategory;
import com.bms.file.infrastructure.ReviewFileMapper;
import com.bms.file.infrastructure.ReviewFileRecord;
import com.bms.identity.infrastructure.UserCenterDictionaryClient;
import com.bms.notification.infrastructure.OutboxEventMapper;
import com.bms.scrap.domain.ScrapModels.Action;
import com.bms.scrap.domain.ScrapModels.Advance;
import com.bms.scrap.domain.ScrapModels.AttachmentView;
import com.bms.scrap.domain.ScrapModels.DictionaryValue;
import com.bms.scrap.domain.ScrapModels.FlowView;
import com.bms.scrap.domain.ScrapModels.Form;
import com.bms.scrap.domain.ScrapModels.Page;
import com.bms.scrap.domain.ScrapModels.Result;
import com.bms.scrap.domain.ScrapModels.ReturnRequest;
import com.bms.scrap.domain.ScrapModels.TaskDetail;
import com.bms.scrap.domain.ScrapModels.TaskSummary;
import com.bms.scrap.domain.ScrapStatus;
import com.bms.scrap.infrastructure.ScrapTaskMapper;
import com.bms.scrap.infrastructure.ScrapTaskMapper.Task;
import com.bms.scrap.infrastructure.ScrapTaskRecord;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.util.EnumMap;
import java.util.List;

/** 编排报废任务、附件和审批操作，将状态变更、流程日志及通知纳入同一事务。 */
@Service
public class ScrapTaskApplicationService {
    private final ScrapTaskMapper mapper;
    private final ReviewFileMapper files;
    private final ScrapTaskDirectory directory;
    private final UserCenterDictionaryClient dictionary;
    private final OutboxEventMapper outbox;
    private final String statusDictionary;
    private final String processingMethodDictionary;

    public ScrapTaskApplicationService(ScrapTaskMapper mapper, ReviewFileMapper files,
                                       ScrapTaskDirectory directory, UserCenterDictionaryClient dictionary, OutboxEventMapper outbox,
                                       @Value("${scrap.dictionary.status:PCB-SCRAP-STATUS}") String statusDictionary,
                                       @Value("${scrap.dictionary.processing-method:PCB-SCRAP-PROCESSING-METHOD}")
                                       String processingMethodDictionary) {
        this.mapper = mapper;
        this.files = files;
        this.directory = directory;
        this.dictionary = dictionary;
        this.outbox = outbox;
        this.statusDictionary = statusDictionary;
        this.processingMethodDictionary = processingMethodDictionary;
    }

    @Transactional
    public long create(Form form, String employeeNo) {
        var creator = directory.requireCreatorRole(employeeNo);
        validateReasonSize(form);
        ScrapStatus status = ScrapStatus.RND_REVIEWING;
        List<String> recipients = directory.operators(status, employeeNo);
        ScrapTaskRecord task = new ScrapTaskRecord(form, status, employeeNo, creator.getDisplayName(), String.join(",", recipients));
        if (mapper.insert(task) != 1 || task.getId() == null) {
            throw new BusinessException(ErrorCode.EXTERNAL_SERVICE_UNAVAILABLE, "保存报废单失败");
        }
        long id = task.getId();
        log(id, Action.CREATE, employeeNo, null, null, status, recipients, null);
        directory.notifyTransition(id, form.pcbName(), employeeNo, status, recipients);
        return id;
    }

    @Transactional
    public void update(long id, long version, Form form, String employeeNo) {
        Task task = requireTask(mapper.lock(id));
        if (task.status() != ScrapStatus.PENDING_INITIATION) {
            throw conflict("仅待发起任务可以修改报废信息");
        }
        directory.requireOperator(task.status(), task.creatorEmployeeNo(), employeeNo);
        if (task.version() != version) {
            throw new BusinessException(ErrorCode.VERSION_CONFLICT, "任务已更新，请刷新后重试");
        }
        validateReasonSize(form);
        mapper.updateForm(id, form);
    }

    @Transactional
    public void advance(long id, Advance request, String employeeNo) {
        Task task = requireTask(mapper.lock(id));
        // 锁定后使用数据库中的当前节点推进，不依赖前端回传状态和版本。
        ScrapStatus next = task.status().next();
        if (next == null) {
            throw conflict("报废任务已结束");
        }
        directory.requireOperator(task.status(), task.creatorEmployeeNo(), employeeNo);

        Result result = task.warehouseResult();
        if (task.status() == ScrapStatus.WAREHOUSE_PROCESSING) {
            if (request.result() == null) {
                throw validation("请选择仓库处理结果");
            }
            var types = files.findScrapFilesByTaskId(id).stream().map(file -> FileCategory.valueOf(file.getFileCategory()))
                    .collect(java.util.stream.Collectors.toSet());
            if (!types.containsAll(List.of(FileCategory.OA_SCRAP_PROCESS, FileCategory.MATERIAL_RETURN_SLIP))) {
                throw validation("请上传 OA 报废流程和退料单");
            }
            result = request.result();
        } else if (request.result() != null) {
            throw validation("仅仓库处理节点可以提交处理结果");
        }

        Action action = switch (task.status()) {
            case PENDING_INITIATION -> Action.RESUBMIT;
            case WAREHOUSE_PROCESSING -> Action.WAREHOUSE_SUBMIT;
            case CREATOR_CONFIRMING -> Action.FINISH;
            default -> Action.APPROVE;
        };
        transition(task, next, action, employeeNo, request.comment(), result);
    }

    @Transactional
    public void returnTo(long id, ReturnRequest request, String employeeNo) {
        Task task = requireTask(mapper.lock(id));
        if (!task.status().returnTargets().contains(request.targetStatus())) {
            throw conflict("当前节点不能退回到所选节点");
        }
        directory.requireOperator(task.status(), task.creatorEmployeeNo(), employeeNo);
        transition(task, request.targetStatus(), Action.RETURN, employeeNo, request.comment(), task.warehouseResult());
    }

    /** 仅发起人可将进行中的报废单撤回待发起；保留表单、附件和历史日志。 */
    @Transactional
    public void withdraw(long id, String comment, String employeeNo) {
        Task task = requireTask(mapper.lock(id));
        if (!task.creatorEmployeeNo().equals(employeeNo)) {
            throw new BusinessException(ErrorCode.FORBIDDEN, "仅报废单发起人可以撤回任务");
        }
        if (task.status() == ScrapStatus.FINISHED || task.status() == ScrapStatus.PENDING_INITIATION) {
            throw conflict("已结束或已处于待发起状态的报废单不允许撤回");
        }
        transition(task, ScrapStatus.PENDING_INITIATION, Action.WITHDRAW, employeeNo, comment, null);
        outbox.cancelPendingMail("PCB_SCRAP", id);
    }

    public List<DictionaryValue> returnTargets(long id, String employeeNo) {
        Task task = requireTask(mapper.find(id));
        if (task.status().returnTargets().isEmpty()) {
            return List.of();
        }
        directory.requireOperator(task.status(), task.creatorEmployeeNo(), employeeNo);
        return task.status().returnTargets().stream().map(this::status).toList();
    }

    @Transactional(readOnly = true)
    public Page page(List<ScrapStatus> statuses, String projectNo, String projectName, int pageNum, int pageSize) {
        return toPage(mapper.page(statuses, projectNo, projectName, pageSize, (pageNum - 1L) * pageSize),
                mapper.count(statuses, projectNo, projectName), pageNum, pageSize);
    }

    /** 仅查询当前用户在当前节点可处理的报废单，筛选、排序和分页均由数据库执行。 */
    @Transactional(readOnly = true)
    public Page myTasks(String employeeNo, List<ScrapStatus> statuses, String projectNo, String projectName,
                        int pageNum, int pageSize) {
        List<ScrapStatus> roleStatuses = directory.roleOperableStatuses(employeeNo);
        long total = mapper.countMyTasks(employeeNo, roleStatuses, statuses, projectNo, projectName);
        var rows = total == 0 ? List.<ScrapTaskMapper.Summary>of()
                : mapper.pageMyTasks(employeeNo, roleStatuses, statuses, projectNo, projectName, pageSize, (pageNum - 1L) * pageSize);
        return toPage(rows, total, pageNum, pageSize);
    }

    private Page toPage(List<ScrapTaskMapper.Summary> rows, long total, int pageNum, int pageSize) {
        var names = new EnumMap<ScrapStatus, DictionaryValue>(ScrapStatus.class);
        List<TaskSummary> items = rows.stream().map(row -> new TaskSummary(row.id(), row.pcbName(), row.boardPosition(), row.projectNo(),
                        row.projectName(), names.computeIfAbsent(row.status(), this::status), row.creatorEmployeeNo(),
                        row.creatorName(), row.createdAt(), row.version())).toList();
        return new Page(items, total, pageNum, pageSize);
    }

    @Transactional(readOnly = true)
    public TaskDetail detail(long id) {
        Task task = requireTask(mapper.find(id));
        var names = new EnumMap<ScrapStatus, DictionaryValue>(ScrapStatus.class);
        List<FlowView> logs = mapper.flows(id).stream().map(flow -> new FlowView(flow.action(),
                flow.action().displayName(), flow.operator(), flow.comment(),
                flow.fromStatus() == null ? null : names.computeIfAbsent(flow.fromStatus(), this::status),
                names.computeIfAbsent(flow.toStatus(), this::status),
                flow.nextOperators().isBlank() ? List.of() : List.of(flow.nextOperators().split(",")),
                flow.warehouseResult(), flow.operatedAt())).toList();
        return new TaskDetail(id, task.pcbName(), task.boardPosition(), task.scrapReason(), task.inventoryQuantity(),
                task.storageLocation(), task.projectNo(), task.projectName(), task.substrateVersion(),
                task.statusCode(), dictionary.findName(statusDictionary, task.statusCode()),
                names.computeIfAbsent(task.status(), this::status), task.substrateSupplier(),
                new DictionaryValue(task.processingMethodCode(),
                        dictionary.findName(processingMethodDictionary, task.processingMethodCode())),
                task.pcbType(), task.warehouseResult(), task.creatorEmployeeNo(), task.creatorName(),
                task.createdAt(), task.updatedAt(), task.version(), files.findScrapFilesByTaskId(id).stream().map(this::attachmentView).toList(),
                logs);
    }

    private void transition(Task task, ScrapStatus next, Action action, String employeeNo, String comment, Result result) {
        List<String> operators = directory.operators(next, task.creatorEmployeeNo());
        mapper.transition(task.id(), next, result, String.join(",", operators));
        log(task.id(), action, employeeNo, comment, task.status(), next, operators,
                action == Action.WAREHOUSE_SUBMIT ? result : null);
        if (action != Action.RETURN && action != Action.WITHDRAW) {
            directory.notifyTransition(task.id(), task.pcbName(), task.creatorEmployeeNo(), next, operators);
        }
    }

    private void log(long id, Action action, String operator, String comment, ScrapStatus from, ScrapStatus to,
                     List<String> operators, Result result) {
        mapper.insertFlow(id, action, operator, comment, from, to, String.join(",", operators), result);
    }

    private DictionaryValue status(ScrapStatus status) {
        return new DictionaryValue(status.name(), status.displayName());
    }

    private AttachmentView attachmentView(ReviewFileRecord file) {
        return new AttachmentView(file.getId(), FileCategory.valueOf(file.getFileCategory()), file.getFileName(), file.getFileSize(),
                file.getUploadedByEmployeeNo(), file.getUploadedAt(), file.getFileId());
    }

    private static Task requireTask(Task task) {
        if (task == null) {
            throw new BusinessException(ErrorCode.RESOURCE_NOT_FOUND, "报废任务不存在");
        }
        return task;
    }

    private static void validateReasonSize(Form form) {
        if (form.scrapReason().getBytes(StandardCharsets.UTF_8).length > 65_535) {
            throw validation("报废原因超出 TEXT 字段容量");
        }
    }

    private static BusinessException validation(String message) {
        return new BusinessException(ErrorCode.VALIDATION_ERROR, message);
    }

    private static BusinessException conflict(String message) {
        return new BusinessException(ErrorCode.TASK_STATUS_CONFLICT, message);
    }
}
