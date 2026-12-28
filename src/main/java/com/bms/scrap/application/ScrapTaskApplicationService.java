package com.bms.scrap.application;

import com.bms.common.BusinessException;
import com.bms.common.ErrorCode;
import com.bms.file.infrastructure.ResourceServiceClient;
import com.bms.identity.infrastructure.UserCenterDictionaryClient;
import com.bms.scrap.domain.ScrapModels.Action;
import com.bms.scrap.domain.ScrapModels.Advance;
import com.bms.scrap.domain.ScrapModels.AttachmentType;
import com.bms.scrap.domain.ScrapModels.AttachmentView;
import com.bms.scrap.domain.ScrapModels.DictionaryValue;
import com.bms.scrap.domain.ScrapModels.Download;
import com.bms.scrap.domain.ScrapModels.FlowView;
import com.bms.scrap.domain.ScrapModels.Form;
import com.bms.scrap.domain.ScrapModels.Page;
import com.bms.scrap.domain.ScrapModels.Result;
import com.bms.scrap.domain.ScrapModels.ReturnRequest;
import com.bms.scrap.domain.ScrapModels.TaskDetail;
import com.bms.scrap.domain.ScrapModels.TaskSummary;
import com.bms.scrap.domain.ScrapStatus;
import com.bms.scrap.infrastructure.ScrapTaskMapper;
import com.bms.scrap.infrastructure.ScrapTaskMapper.Attachment;
import com.bms.scrap.infrastructure.ScrapTaskMapper.Task;
import com.bms.task.infrastructure.ReviewTaskMapper;
import com.bms.task.infrastructure.ReviewTaskRecord;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.List;
import java.util.UUID;

/** 编排报废任务、附件和审批操作，将状态变更、流程日志及通知纳入同一事务。 */
@Service
public class ScrapTaskApplicationService {
    private final ScrapTaskMapper mapper;
    private final ReviewTaskMapper reviewTaskMapper;
    private final ScrapTaskDirectory directory;
    private final UserCenterDictionaryClient dictionary;
    private final ResourceServiceClient resources;
    private final String statusDictionary;
    private final String processingMethodDictionary;

    public ScrapTaskApplicationService(ScrapTaskMapper mapper, ReviewTaskMapper reviewTaskMapper,
                                       ScrapTaskDirectory directory, UserCenterDictionaryClient dictionary,
                                       ResourceServiceClient resources,
                                       @Value("${scrap.dictionary.status:PCB-SCRAP-STATUS}") String statusDictionary,
                                       @Value("${scrap.dictionary.processing-method:PCB-SCRAP-PROCESSING-METHOD}")
                                       String processingMethodDictionary) {
        this.mapper = mapper;
        this.reviewTaskMapper = reviewTaskMapper;
        this.directory = directory;
        this.dictionary = dictionary;
        this.resources = resources;
        this.statusDictionary = statusDictionary;
        this.processingMethodDictionary = processingMethodDictionary;
    }

    @Transactional
    public long create(Form form, String employeeNo) {
        var creator = directory.requireCreatorRole(employeeNo);
        validateReasonSize(form);
        if (form.statusCode() != null && form.statusCode() != ScrapStatus.PENDING_INITIATION
                && form.statusCode() != ScrapStatus.RND_REVIEWING) {
            throw validation("新增任务的状态须为待发起或研发审核");
        }

        ScrapStatus status = ScrapStatus.RND_REVIEWING;
        List<String> recipients = directory.operators(status, employeeNo);
        ReviewTaskRecord parent = new ReviewTaskRecord();
        parent.setReviewType(ScrapTaskMapper.TYPE);
        parent.setTaskName(form.pcbName());
        parent.setDesignName(form.pcbName());
        parent.setProjectNo(form.projectNo());
        parent.setProjectName(form.projectName());
        parent.setPcbType(form.pcbType());
        parent.setDesignerEmployeeNo(employeeNo);
        parent.setDesignerName(creator.getDisplayName());
        parent.setStatus(status.name());
        parent.setAssignedReviewerEmployeeNos(String.join(",", recipients));
        parent.setInitialFileIds("");
        parent.setVersion(0L);
        reviewTaskMapper.insert(parent);
        long id = parent.getId();
        mapper.updateForm(id, form);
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
        requireCurrent(task, ScrapStatus.PENDING_INITIATION, version);
        if (form.statusCode() != null && form.statusCode() != task.status()) {
            throw validation("请通过流程接口修改任务状态");
        }
        validateReasonSize(form);
        mapper.updateForm(id, form);
    }

    @Transactional
    public void advance(long id, Advance request, String employeeNo) {
        Task task = requireTask(mapper.lock(id));
        requireCurrent(task, request.expectedStatus(), request.version());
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
            var types = mapper.files(id).stream().map(Attachment::type).collect(java.util.stream.Collectors.toSet());
            if (!types.containsAll(Arrays.asList(AttachmentType.values()))) {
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
        requireCurrent(task, request.expectedStatus(), request.version());
        if (!task.status().returnTargets().contains(request.targetStatus())) {
            throw conflict("当前节点不能退回到所选节点");
        }
        directory.requireOperator(task.status(), task.creatorEmployeeNo(), employeeNo);
        transition(task, request.targetStatus(), Action.RETURN, employeeNo, request.comment(), task.warehouseResult());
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
        var names = new EnumMap<ScrapStatus, DictionaryValue>(ScrapStatus.class);
        List<TaskSummary> items = mapper.page(statuses, projectNo, projectName, pageSize, (pageNum - 1L) * pageSize)
                .stream().map(row -> new TaskSummary(row.id(), row.pcbName(), row.boardPosition(), row.projectNo(),
                        row.projectName(), names.computeIfAbsent(row.status(), this::status), row.creatorEmployeeNo(),
                        row.creatorName(), row.createdAt(), row.version())).toList();
        return new Page(items, mapper.count(statuses, projectNo, projectName), pageNum, pageSize);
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
                names.computeIfAbsent(task.status(), this::status), task.substrateSupplier(),
                new DictionaryValue(task.processingMethodCode(),
                        dictionary.findName(processingMethodDictionary, task.processingMethodCode())),
                task.pcbType(), task.warehouseResult(), task.creatorEmployeeNo(), task.creatorName(),
                task.createdAt(), task.updatedAt(), task.version(), mapper.files(id).stream().map(this::attachmentView).toList(),
                logs);
    }

    @Transactional
    public AttachmentView upload(long id, AttachmentType type, MultipartFile file, String employeeNo) {
        Task task = requireTask(mapper.lock(id));
        if (task.status() != ScrapStatus.WAREHOUSE_PROCESSING) {
            throw conflict("仅仓库处理节点可以上传报废附件");
        }
        directory.requireOperator(task.status(), task.creatorEmployeeNo(), employeeNo);
        String originalName = file.getOriginalFilename();
        if (file.isEmpty() || originalName == null || originalName.isBlank() || originalName.length() > 512
                || originalName.chars().anyMatch(Character::isISOControl)) {
            throw validation("请上传有效文件，文件名最多 512 字符");
        }
        var resource = resources.upload(file, UUID.randomUUID().toString());
        mapper.insertFile(id, type, resource.resourceId(), originalName, file.getSize(), resource.resourcePath(), employeeNo);
        return attachmentView(mapper.fileByUuid(resource.resourceId()));
    }

    public Download download(long id, long attachmentId) {
        requireTask(mapper.find(id));
        Attachment file = mapper.file(id, attachmentId);
        if (file == null) {
            throw new BusinessException(ErrorCode.RESOURCE_NOT_FOUND, "报废附件不存在");
        }
        return new Download(file.fileName(), resources.download(file.fileName(), file.resourcePath()));
    }

    private void transition(Task task, ScrapStatus next, Action action, String employeeNo, String comment, Result result) {
        List<String> operators = directory.operators(next, task.creatorEmployeeNo());
        mapper.transition(task.id(), next, result, String.join(",", operators));
        log(task.id(), action, employeeNo, comment, task.status(), next, operators,
                action == Action.WAREHOUSE_SUBMIT ? result : null);
        if (action != Action.RETURN) {
            directory.notifyTransition(task.id(), task.pcbName(), task.creatorEmployeeNo(), next, operators);
        }
    }

    private void log(long id, Action action, String operator, String comment, ScrapStatus from, ScrapStatus to,
                     List<String> operators, Result result) {
        mapper.insertFlow(id, action, operator, comment, from, to, String.join(",", operators), result);
    }

    private void requireCurrent(Task task, ScrapStatus expectedStatus, long version) {
        if (task.status() != expectedStatus || task.version() != version) {
            throw new BusinessException(ErrorCode.VERSION_CONFLICT, "任务已更新，请刷新后重试");
        }
    }

    private DictionaryValue status(ScrapStatus status) {
        String name = dictionary.findName(statusDictionary, status.name());
        return new DictionaryValue(status.name(), name == null ? status.displayName() : name);
    }

    private AttachmentView attachmentView(Attachment file) {
        return new AttachmentView(file.id(), file.type(), file.fileName(), file.fileSize(),
                file.uploadedByEmployeeNo(), file.uploadedAt());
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
