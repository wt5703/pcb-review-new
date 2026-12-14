package com.bms.scrap.application;

import com.bms.common.BusinessException;
import com.bms.common.ErrorCode;
import com.bms.file.application.FileApplicationService.DownloadContent;
import com.bms.file.infrastructure.ResourceServiceClient;
import com.bms.identity.domain.SystemRole;
import com.bms.notification.application.ReviewMailNotificationApplicationService;
import com.bms.review.application.ReviewerWhitelistApplicationService;
import com.bms.review.application.ReviewerWhitelistApplicationService.AssignableReviewerView;
import com.bms.review.domain.ReviewRole;
import com.bms.scrap.domain.PcbScrapMaterial;
import com.bms.scrap.domain.PcbScrapStatus;
import com.bms.scrap.infrastructure.PcbScrapMapper;
import com.bms.scrap.infrastructure.PcbScrapMapper.FlowRecord;
import com.bms.scrap.infrastructure.PcbScrapMapper.TaskRecord;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

import static com.bms.scrap.domain.PcbScrapStatus.*;

/** 执行 PCB 报废任务的授权和节点推进，在同一事务内保存流转记录与邮件投递意图。 */
@Service
public class PcbScrapApplicationService {
    private final PcbScrapMapper tasks;
    private final ReviewerWhitelistApplicationService whitelist;
    private final ReviewMailNotificationApplicationService mail;
    private final ResourceServiceClient resources;

    public PcbScrapApplicationService(PcbScrapMapper tasks, ReviewerWhitelistApplicationService whitelist,
                                      ReviewMailNotificationApplicationService mail, ResourceServiceClient resources) {
        this.tasks = tasks;
        this.whitelist = whitelist;
        this.mail = mail;
        this.resources = resources;
    }

    @Transactional
    public TaskView create(PcbScrapMaterial material, String operator) {
        var access = access(operator);
        if (!access.roles().contains(ReviewRole.PLANNING) && !access.roles().contains(ReviewRole.RND)) {
            throw new BusinessException(ErrorCode.FORBIDDEN, "仅计划或研发人员可以创建 PCB 报废任务");
        }
        var key = new PcbScrapMapper.TaskKey();
        tasks.insert(material, operator, key);
        tasks.appendFlow(key.getId(), "CREATE", null, PENDING_RND_REVIEW, operator, null);
        notifyNext(key.getId(), material.materialNo(), PENDING_RND_REVIEW, operator);
        return view(tasks.find(key.getId()), access, false);
    }

    @Transactional(readOnly = true)
    public TaskPage list(String employeeNo, boolean pendingOnly, int pageNum, int pageSize) {
        var access = access(employeeNo);
        var pendingStatuses = Arrays.stream(PcbScrapStatus.values()).filter(access::handles).toList();
        long total = tasks.count(employeeNo, access.readAll(), pendingOnly, pendingStatuses);
        var items = tasks.list(employeeNo, access.readAll(), pendingOnly, pendingStatuses, pageSize,
                        (long) (pageNum - 1) * pageSize).stream().map(task -> view(task, access, false)).toList();
        return new TaskPage(total, pageNum, pageSize, items);
    }

    @Transactional(readOnly = true)
    public TaskView detail(long id, String operator) {
        var access = access(operator);
        return view(readableTask(id, access), access, true);
    }

    @Transactional
    public TaskView review(long id, long version, Decision decision, String comment, String operator) {
        var access = access(operator);
        var task = lock(id, version);
        PcbScrapStatus approvedStatus = switch (task.status()) {
            case PENDING_RND_REVIEW -> PENDING_HARDWARE_MANAGER_REVIEW;
            case PENDING_HARDWARE_MANAGER_REVIEW -> PENDING_PROCESS_REVIEW;
            case PENDING_PROCESS_REVIEW -> PENDING_WAREHOUSE;
            default -> throw new BusinessException(ErrorCode.TASK_STATUS_CONFLICT, "当前节点不允许审核");
        };
        if (!access.handles(task.status())) {
            throw new BusinessException(ErrorCode.FORBIDDEN, "当前用户没有此节点的审核权限");
        }
        String reviewComment = comment == null ? null : comment.trim();
        if (decision == Decision.RETURN && (reviewComment == null || reviewComment.isBlank())) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "退回时必须填写原因");
        }
        var target = decision == Decision.APPROVE ? approvedStatus : RETURNED;
        tasks.updateStatus(id, target);
        tasks.appendFlow(id, decision.name(), task.status(), target, operator, reviewComment);
        notifyNext(id, task.materialNo(), target, task.creatorEmployeeNo());
        return view(tasks.find(id), access, true);
    }

    @Transactional
    public TaskView resubmit(long id, long version, PcbScrapMaterial material, String operator) {
        var access = access(operator);
        var task = lock(id, version);
        requireCreator(task, operator);
        requireStage(task, RETURNED);
        tasks.resubmit(id, material);
        tasks.appendFlow(id, "RESUBMIT", RETURNED, PENDING_RND_REVIEW, operator, null);
        notifyNext(id, material.materialNo(), PENDING_RND_REVIEW, operator);
        return view(tasks.find(id), access, true);
    }

    @Transactional
    public TaskView uploadReturnSlip(long id, long version, MultipartFile file, String operator) {
        var access = access(operator);
        var task = lock(id, version);
        requireStage(task, PENDING_WAREHOUSE);
        if (!access.handles(PENDING_WAREHOUSE)) {
            throw new BusinessException(ErrorCode.FORBIDDEN, "仅仓库人员可以上传退料单");
        }
        String name = file.getOriginalFilename();
        if (file.isEmpty() || name == null || name.isBlank() || name.length() > 255 || name.equals(".") || name.equals("..")
                || name.indexOf('/') >= 0 || name.indexOf('\\') >= 0 || name.chars().anyMatch(Character::isISOControl)) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "请上传文件名有效的非空退料单");
        }
        var stored = resources.upload(file, UUID.randomUUID().toString());
        tasks.submitReturnSlip(id, stored.resourceId(), name, stored.resourcePath());
        tasks.appendFlow(id, "UPLOAD_RETURN_SLIP", PENDING_WAREHOUSE, PENDING_FINISH, operator, null);
        notifyNext(id, task.materialNo(), PENDING_FINISH, task.creatorEmployeeNo());
        return view(tasks.find(id), access, true);
    }

    public DownloadContent downloadReturnSlip(long id, String operator) {
        var task = readableTask(id, access(operator));
        if (task.returnSlipId() == null) {
            throw new BusinessException(ErrorCode.RESOURCE_NOT_FOUND, "退料单不存在");
        }
        return new DownloadContent(task.returnSlipName(), resources.download(task.returnSlipName(), task.returnSlipPath()));
    }

    @Transactional
    public TaskView finish(long id, long version, String operator) {
        var access = access(operator);
        var task = lock(id, version);
        requireCreator(task, operator);
        requireStage(task, PENDING_FINISH);
        tasks.updateStatus(id, FINISHED);
        tasks.appendFlow(id, "FINISH", PENDING_FINISH, FINISHED, operator, null);
        return view(tasks.find(id), access, true);
    }

    private void notifyNext(long id, String materialNo, PcbScrapStatus status, String creator) {
        List<String> recipients = switch (status) {
            case PENDING_RND_REVIEW -> employees(ReviewRole.RND);
            case PENDING_HARDWARE_MANAGER_REVIEW -> whitelist.findSystemRoleEmployeeNos(SystemRole.HARDWARE_MANAGER);
            case PENDING_PROCESS_REVIEW -> employees(ReviewRole.SCRAP_PROCESS);
            case PENDING_WAREHOUSE -> employees(ReviewRole.WAREHOUSE, ReviewRole.QUALITY);
            case RETURNED, PENDING_FINISH -> List.of(creator);
            case FINISHED -> List.of();
        };
        mail.enqueuePcbScrap(id, materialNo, status.displayName(), recipients);
    }

    private List<String> employees(ReviewRole... roles) {
        return whitelist.listAssignableUsers(List.of(roles)).stream().map(AssignableReviewerView::employeeNo).toList();
    }

    private TaskRecord readableTask(long id, Access access) {
        var task = requireTask(tasks.find(id));
        if (!access.readAll() && !task.creatorEmployeeNo().equals(access.employeeNo())) {
            throw new BusinessException(ErrorCode.FORBIDDEN, "当前用户没有 PCB 报废任务的查看权限");
        }
        return task;
    }

    private TaskRecord lock(long id, long version) {
        var task = requireTask(tasks.lock(id));
        if (task.version() != version) {
            throw new BusinessException(ErrorCode.VERSION_CONFLICT, "任务已更新，请刷新后重试");
        }
        return task;
    }

    private TaskRecord requireTask(TaskRecord task) {
        if (task == null) throw new BusinessException(ErrorCode.RESOURCE_NOT_FOUND, "PCB 报废任务不存在");
        return task;
    }

    private void requireCreator(TaskRecord task, String operator) {
        if (!task.creatorEmployeeNo().equals(operator)) {
            throw new BusinessException(ErrorCode.FORBIDDEN, "仅任务发起人可以操作此节点");
        }
    }

    private void requireStage(TaskRecord task, PcbScrapStatus expected) {
        if (task.status() != expected) {
            throw new BusinessException(ErrorCode.TASK_STATUS_CONFLICT, "当前节点为" + task.status().displayName());
        }
    }

    private Access access(String operator) {
        return new Access(operator, whitelist.rolesForEmployee(operator),
                whitelist.hasSystemRole(operator, SystemRole.HARDWARE_MANAGER),
                whitelist.hasSystemRole(operator, SystemRole.PCB_SCRAP_LEADER));
    }

    private TaskView view(TaskRecord task, Access access, boolean withFlow) {
        var actions = switch (task.status()) {
            case PENDING_RND_REVIEW, PENDING_HARDWARE_MANAGER_REVIEW, PENDING_PROCESS_REVIEW ->
                    access.handles(task.status()) ? List.of("APPROVE", "RETURN") : List.<String>of();
            case PENDING_WAREHOUSE -> access.handles(PENDING_WAREHOUSE) ? List.of("UPLOAD_RETURN_SLIP") : List.<String>of();
            case RETURNED -> task.creatorEmployeeNo().equals(access.employeeNo()) ? List.of("RESUBMIT") : List.<String>of();
            case PENDING_FINISH -> task.creatorEmployeeNo().equals(access.employeeNo()) ? List.of("FINISH") : List.<String>of();
            case FINISHED -> List.<String>of();
        };
        var slip = task.returnSlipId() == null ? null : new ReturnSlipView(task.returnSlipId(), task.returnSlipName());
        return new TaskView(task.id(), task.material(), task.status(), task.status().displayName(), task.creatorEmployeeNo(),
                task.version(), slip, actions, withFlow ? tasks.flow(task.id()) : List.of(), task.createdAt(), task.updatedAt());
    }

    private record Access(String employeeNo, List<ReviewRole> roles, boolean hardwareManager, boolean groupLeader) {
        boolean readAll() {
            return hardwareManager || groupLeader || roles.stream().anyMatch(
                    role -> role == ReviewRole.RND || role == ReviewRole.SCRAP_PROCESS
                            || role == ReviewRole.WAREHOUSE || role == ReviewRole.QUALITY);
        }

        boolean handles(PcbScrapStatus status) {
            return switch (status) {
                case PENDING_RND_REVIEW -> roles.contains(ReviewRole.RND);
                case PENDING_HARDWARE_MANAGER_REVIEW -> hardwareManager;
                case PENDING_PROCESS_REVIEW -> roles.contains(ReviewRole.SCRAP_PROCESS);
                case PENDING_WAREHOUSE -> roles.contains(ReviewRole.WAREHOUSE);
                default -> false;
            };
        }
    }

    public enum Decision { APPROVE, RETURN }

    public record ReturnSlipView(String fileId, String fileName) { }

    public record TaskView(long id, PcbScrapMaterial material, PcbScrapStatus status, String statusName,
                           String creatorEmployeeNo, long version, ReturnSlipView returnSlip, List<String> actions,
                           List<FlowRecord> flowRecords, LocalDateTime createdAt, LocalDateTime updatedAt) { }

    public record TaskPage(long total, int pageNum, int pageSize, List<TaskView> items) { }
}
