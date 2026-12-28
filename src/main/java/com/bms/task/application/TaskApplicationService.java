package com.bms.task.application;

import com.bms.common.BusinessException;
import com.bms.common.ErrorCode;
import com.bms.file.application.FileApplicationService;
import com.bms.file.infrastructure.ReviewFileMapper;
import com.bms.file.infrastructure.ReviewFileRecord;
import com.bms.identity.domain.SystemRole;
import com.bms.notification.application.ReviewMailNotificationApplicationService;
import com.bms.task.domain.ReviewTask;
import com.bms.task.domain.ReviewType;
import com.bms.task.domain.TaskReviewOptions;
import com.bms.task.domain.TaskStatus;
import com.bms.task.infrastructure.ReviewTaskMapper;
import com.bms.task.infrastructure.ReviewTaskRecord;
import com.bms.workflow.application.TaskStatusView;
import com.bms.workflow.application.WorkflowStateViewService;
import com.bms.workflow.application.WorkflowRecordTargets;
import com.bms.workflow.domain.WorkflowAction;
import com.bms.workflow.infrastructure.TaskFlowMapper;
import com.bms.workflow.infrastructure.TaskFlowRecord;
import com.bms.identity.infrastructure.UserCenterDictionaryClient;
import com.bms.review.domain.ReviewRole;
import com.bms.review.application.ReviewerWhitelistApplicationService;
import com.bms.task.domain.TaskReviewerAssignment;
import com.bms.task.infrastructure.TaskReviewerAssignmentCodec;
import com.fasterxml.jackson.annotation.JsonFormat;
import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * @author 王涛
 * @date 2026-09-14
 * @description 编排评审任务创建、提交和查询，协调设计者操作校验、任务领域模型与持久化接口。
 */


@Service
public class TaskApplicationService {
    private final WorkflowStateViewService statusViews;
    private final UserCenterDictionaryClient dictionaryClient;
    private final ReviewTaskMapper taskMapper;
    private final TaskFlowMapper flowMapper;
    private final ReviewerWhitelistApplicationService reviewerWhitelistApplicationService;
    private final ReviewMailNotificationApplicationService reviewMailNotificationApplicationService;
    private final FileApplicationService fileApplicationService;
    private final ReviewFileMapper reviewFileMapper;

    /** 测试和旧调用方兼容的构造器；生产环境由 Spring 使用包含状态投影的构造器。 */
    public TaskApplicationService(ReviewTaskMapper taskMapper, TaskFlowMapper flowMapper,
                                  ReviewerWhitelistApplicationService reviewerWhitelistApplicationService,
                                  ReviewMailNotificationApplicationService reviewMailNotificationApplicationService,
                                  FileApplicationService fileApplicationService, ReviewFileMapper reviewFileMapper) {
        this(taskMapper, flowMapper, reviewerWhitelistApplicationService, reviewMailNotificationApplicationService,
                fileApplicationService, reviewFileMapper, null, null);
    }

    @Autowired
    public TaskApplicationService(ReviewTaskMapper taskMapper, TaskFlowMapper flowMapper,
                                  ReviewerWhitelistApplicationService reviewerWhitelistApplicationService,
                                  ReviewMailNotificationApplicationService reviewMailNotificationApplicationService,
                                  FileApplicationService fileApplicationService, ReviewFileMapper reviewFileMapper,
                                  WorkflowStateViewService statusViews, UserCenterDictionaryClient dictionaryClient) {
        this.taskMapper = taskMapper;
        this.flowMapper = flowMapper;
        this.reviewerWhitelistApplicationService = reviewerWhitelistApplicationService;
        this.reviewMailNotificationApplicationService = reviewMailNotificationApplicationService;
        this.fileApplicationService = fileApplicationService;
        this.reviewFileMapper = reviewFileMapper;
        this.statusViews = statusViews;
        this.dictionaryClient = dictionaryClient;
    }

    /**
     * 保存任务表单并关联前端预上传的初始文件。文件按 UUID 传入，实际绑定与任务保存保持同一事务。
     */
    @Transactional
    public TaskView saveNewTask(CreateTaskCommand command, List<String> fileIds,
                                boolean submit, String operatorEmployeeNo) {
        TaskView draft = createDraft(command, operatorEmployeeNo);
        List<Long> boundFileIds = bindPendingInitialFiles(draft.id(), fileIds, operatorEmployeeNo);
        return finishSavingTask(draft, boundFileIds, submit, operatorEmployeeNo);
    }

    /**
     * 编辑草稿并关联本次传入的初始文件。已绑定到当前任务的文件 由文件服务幂等处理，不会重复关联。
     */
    @Transactional
    public TaskView saveExistingTask(long taskId, CreateTaskCommand command, List<String> fileIds,
                                     boolean submit, String operatorEmployeeNo) {
        taskMapper.lockById(taskId);
        ReviewTask before = loadTask(taskId);
        TaskView draft = updateDraftTask(taskId, retainCopyRecipients(command, before.reviewOptions()), operatorEmployeeNo);
        List<Long> boundFileIds = bindPendingInitialFiles(taskId, fileIds, operatorEmployeeNo);
        if (submit) {
            Boolean reassigned = before.status() == TaskStatus.PENDING_INITIATION ? expertsChanged(before, loadTask(taskId)) : null;
            return submitTask(taskId, boundFileIds, operatorEmployeeNo, reassigned, false);
        }
        return finishSavingTask(draft, boundFileIds, false, operatorEmployeeNo);
    }

    /**
     * 提交已经保存的草稿任务，并仅将当前阶段应处理的专家写入待办人员字段。
     */
    @Transactional
    public TaskView submitTask(long taskId, List<Long> initialFileIds, String operatorEmployeeNo) {
        return submitTask(taskId, initialFileIds, operatorEmployeeNo, null, true);
    }

    private TaskView submitTask(long taskId, List<Long> initialFileIds, String operatorEmployeeNo, Boolean reassigned, boolean requireCopyRecipients) {
        taskMapper.lockById(taskId);
        ReviewTask task = loadTask(taskId);
        requireDesignerPermission(task.designerEmployeeNo(), operatorEmployeeNo, "提交");
        TaskStatus fromStatus = task.status();
        addInitialFiles(task, initialFileIds);
        if (requireCopyRecipients) validateCopyRecipients(task.reviewOptions());
        try {
            task.submit(requireCopyRecipients);
        } catch (IllegalArgumentException exception) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, exception.getMessage());
        }
        ReviewTaskRecord persistedTask = persistSubmittedTask(task);
        activateReviewersAtTaskSubmission(task);
        recordTaskSubmission(task, fromStatus, operatorEmployeeNo);
        // 邮件收件人必须以已落库的 reviewer_assignments 为准，不能读取提交过程中的临时对象。
        if (reassigned == null) {
            reviewMailNotificationApplicationService.enqueueTaskCreated(persistedTask);
        } else if (reassigned) {
            reviewMailNotificationApplicationService.enqueueTaskResubmitted(persistedTask);
        }
        return toTaskSummary(task);
    }

    /** 读取任务基础信息、流程操作记录与任务文件。 */
    public TaskView getTaskDetail(long taskId) {
        ReviewTaskRecord taskRecord = loadTaskRecord(taskId);
        ReviewTask task = restoreTask(taskRecord);
        List<TaskFlowRecordView> flowRecords = taskFlowRecords(taskRecord);
        return toTaskDetailView(task, taskRecord, flowRecords, taskFiles(taskId, task.workflowReviewType()));
    }

    public List<TaskFlowRecordView> listTaskFlowRecords(long taskId) {
        List<TaskFlowRecordView> records = new java.util.ArrayList<>(taskFlowRecords(loadTaskRecord(taskId)));
        java.util.Collections.reverse(records);
        return List.copyOf(records);
    }

    /** 根据筛选条件分页返回任务列表；该列表是公共查询，不依赖当前登录用户。 */
    public TaskPage listTasks(TaskQuery query) {
        TaskQuery validQuery = (query == null ? TaskQuery.defaultQuery() : query).normalized();
        List<String> statusNames = validQuery.statusNames();
        String reviewTypeName = validQuery.reviewType() == null ? null : validQuery.reviewType().name();
        long total = taskMapper.countPage(validQuery.normalizedTaskName(), validQuery.normalizedProjectNo(), validQuery.normalizedProjectName(),
                validQuery.normalizedDesignerEmployeeNo(), reviewTypeName, statusNames, validQuery.taskId());
        long offset = (long) (validQuery.pageNum() - 1) * validQuery.pageSize();
        List<ReviewTaskRecord> records = total == 0 ? List.of()
                : taskMapper.findPage(validQuery.normalizedTaskName(), validQuery.normalizedProjectNo(), validQuery.normalizedProjectName(),
                validQuery.normalizedDesignerEmployeeNo(), reviewTypeName, statusNames, validQuery.taskId(),
                offset, validQuery.pageSize());
        Map<String, ReviewerWhitelistApplicationService.ReviewerProfile> reviewerProfiles = findReviewerProfiles(records);
        List<TaskView> items = records.stream()
                .map(record -> toTaskListItem(record, reviewerProfiles))
                .toList();
        return new TaskPage(total, validQuery.pageNum(), validQuery.pageSize(), items);
    }

    /** 草稿或待发起任务修改后立即提交；进行中的任务必须先撤回。 */
    @Transactional
    public TaskView updateTaskBasicInfo(long taskId, UpdateTaskCommand command, String operatorEmployeeNo) {
        taskMapper.lockById(taskId);
        ReviewTaskRecord taskRecord = loadTaskRecord(taskId);
        requireDesignerPermission(taskRecord.getDesignerEmployeeNo(), operatorEmployeeNo, "修改");
        ReviewTask before = restoreTask(taskRecord);
        if (!before.status().isPendingSubmission()) {
            throw new BusinessException(ErrorCode.TASK_STATUS_CONFLICT, "仅草稿或待发起任务允许修改并发起流程，进行中的任务请先撤回");
        }
        String leaderNo = command.expertLeaderEmployeeNo() == null ? before.expertLeaderEmployeeNo() : command.expertLeaderEmployeeNo();
        CreateTaskCommand update = new CreateTaskCommand(before.reviewType(), before.taskName(), command.projectNo(), command.projectName(),
                before.designerEmployeeNo(), before.designerName(), before.designName(), before.pcbType(), before.expectedCompletedDate(),
                leaderNo, reviewerWhitelistApplicationService.findDisplayNameOrDefault(leaderNo, before.expertLeaderName()),
                command.reviewRoles() == null ? before.reviewRoles() : command.reviewRoles(),
                command.reviewerAssignments() == null ? before.reviewerAssignments() : command.reviewerAssignments(), before.reviewDescription(),
                new TaskReviewOptions(command.ecnReviewType() == null ? before.reviewOptions().ecnReviewType() : command.ecnReviewType(),
                        command.changeReason() == null ? before.reviewOptions().changeReason() : command.changeReason(),
                        command.processCcEmployeeNos() == null ? before.reviewOptions().processCcEmployeeNos() : command.processCcEmployeeNos(),
                        command.structureCcEmployeeNos() == null ? before.reviewOptions().structureCcEmployeeNos() : command.structureCcEmployeeNos()));
        updateDraftTask(taskId, update, operatorEmployeeNo);
        fileApplicationService.replaceInitialFiles(taskId, command.files(), operatorEmployeeNo);
        return submitTask(taskId, List.of(), operatorEmployeeNo,
                before.status() == TaskStatus.DRAFT ? null : expertsChanged(before, loadTask(taskId)), false);
    }

    /** 管理员修改已完成任务的完整基础信息，流程状态、历史意见和待办快照保持不变。 */
    @Transactional
    public TaskView adminUpdateTask(long taskId, CreateTaskCommand command, List<String> fileIds, String operatorEmployeeNo) {
        if (!reviewerWhitelistApplicationService.hasSystemRole(operatorEmployeeNo, SystemRole.ADMIN)) {
            throw new BusinessException(ErrorCode.FORBIDDEN, "仅 ADMIN 角色可以编辑已完成流程");
        }
        taskMapper.lockById(taskId);
        ReviewTaskRecord existing = loadTaskRecord(taskId);
        if (TaskStatus.valueOf(existing.getStatus()) != TaskStatus.FINISHED) {
            throw new BusinessException(ErrorCode.TASK_STATUS_CONFLICT, "仅已完成任务支持管理员编辑");
        }
        command = retainCopyRecipients(command, existing.reviewOptions());
        validateReviewerAssignments(command);
        validateSchematicLeader(command);
        if (!command.reviewOptions().ccRecipients().equals(existing.reviewOptions().ccRecipients())) validateCopyRecipients(command.reviewOptions());
        ReviewTask updated = ReviewTask.draft(taskId, command.reviewType(), command.taskName(), command.projectNo(), command.projectName(),
                command.designerEmployeeNo(), command.designerName(), command.designName(), command.pcbType(), command.expectedCompletedDate(),
                command.expertLeaderEmployeeNo(), command.expertLeaderName(), command.reviewRoles(), command.reviewerAssignments(), command.reviewDescription(), command.reviewOptions());
        String assigned = existing.getAssignedReviewerEmployeeNos();
        String mutual = existing.getMutualCheckReviewerEmployeeNos();
        copyDraftTaskDetails(updated, existing);
        existing.setAssignedReviewerEmployeeNos(assigned);
        existing.setMutualCheckReviewerEmployeeNos(mutual);
        existing.setStatus(TaskStatus.FINISHED.name());
        if (taskMapper.updateAdmin(existing) != 1) throw new BusinessException(ErrorCode.RESOURCE_NOT_FOUND, "任务不存在");
        if (fileIds != null && !fileIds.isEmpty()) {
            fileApplicationService.bindPendingInitialFilesForAdmin(taskId, fileIds, operatorEmployeeNo);
        }
        return getTaskDetail(taskId);
    }

    private CreateTaskCommand retainCopyRecipients(CreateTaskCommand command, TaskReviewOptions previous) {
        if (!command.reviewOptions().ccRecipients().isEmpty() || previous.ccRecipients().isEmpty()) return command;
        var options = new TaskReviewOptions(command.reviewOptions().ecnReviewType(), command.reviewOptions().changeReason(), previous.ccRecipients());
        return new CreateTaskCommand(command.reviewType(), command.taskName(), command.projectNo(), command.projectName(),
                command.designerEmployeeNo(), command.designerName(), command.designName(), command.pcbType(), command.expectedCompletedDate(),
                command.expertLeaderEmployeeNo(), command.expertLeaderName(), command.reviewRoles(), command.reviewerAssignments(), command.reviewDescription(), options);
    }

    private boolean expertsChanged(ReviewTask before, ReviewTask after) {
        return !java.util.Objects.equals(before.expertLeaderEmployeeNo(), after.expertLeaderEmployeeNo())
                || !assignmentSet(before).equals(assignmentSet(after));
    }

    /** 角色与工号组成集合，忽略数组顺序及重复元素。 */
    private Set<String> assignmentSet(ReviewTask task) {
        return task.reviewerAssignments().stream().flatMap(assignment -> assignment.reviewerEmployeeNos().stream()
                .map(employeeNo -> assignment.reviewRole().name() + ":" + employeeNo)).collect(Collectors.toSet());
    }

    /** 锁定任务与通知事件后，在同一事务内逻辑删除任务及关联数据，保留原始记录。 */
    @Transactional
    public void deleteTask(long taskId, String operatorEmployeeNo) {
        taskMapper.lockById(taskId);
        ReviewTaskRecord task = loadTaskRecord(taskId);
        requireDesignerPermission(task.getDesignerEmployeeNo(), operatorEmployeeNo, "删除");
        taskMapper.lockTaskOutbox(taskId);
        taskMapper.deleteTaskNotifications(taskId);
        taskMapper.deleteTaskOutbox(taskId);
        taskMapper.deleteTaskOpinionReplies(taskId);
        taskMapper.deleteTaskOpinionConfirmations(taskId);
        taskMapper.deleteTaskOpinions(taskId);
        taskMapper.deleteTaskReviewSubmissions(taskId);
        taskMapper.deleteTaskCheckItems(taskId);
        taskMapper.deleteTaskBranches(taskId);
        taskMapper.deleteTaskFileRecords(taskId);
        taskMapper.deleteTaskFlowRecords(taskId);
        taskMapper.deleteTaskArchive(taskId);
        if (taskMapper.deleteById(taskId) != 1) {
            throw new BusinessException(ErrorCode.RESOURCE_NOT_FOUND, "任务不存在");
        }
    }

    private TaskView createDraft(CreateTaskCommand command, String operatorEmployeeNo) {
        requireDesignerPermission(command.designerEmployeeNo(), operatorEmployeeNo, "创建");
        validateReviewerAssignments(command);
        validateSchematicLeader(command);
        validateCopyRecipients(command.reviewOptions());
        ReviewTask task = ReviewTask.draft(null, command.reviewType(), command.taskName(), command.projectNo(), command.projectName(),
                command.designerEmployeeNo(), command.designerName(), command.designName(), command.pcbType(), command.expectedCompletedDate(),
                command.expertLeaderEmployeeNo(), command.expertLeaderName(), command.reviewRoles(), command.reviewerAssignments(), command.reviewDescription(), command.reviewOptions());
        ReviewTaskRecord record = toTaskRecord(task);
        if (taskMapper.insert(record) != 1 || record.getId() == null) {
            throw new BusinessException(ErrorCode.EXTERNAL_SERVICE_UNAVAILABLE, "保存评审任务失败");
        }
        return toTaskSummary(restoreTask(record));
    }

    /** 更新已有草稿的表单内容；已提交任务不能再通过此入口修改。 */
    private TaskView updateDraftTask(long taskId, CreateTaskCommand command, String operatorEmployeeNo) {
        ReviewTaskRecord existing = loadTaskRecord(taskId);
        TaskStatus current = TaskStatus.valueOf(existing.getStatus());
        if (!current.isPendingSubmission()) {
            throw new BusinessException(ErrorCode.TASK_STATUS_CONFLICT, "已提交或已产生评审意见的任务不允许编辑");
        }
        requireDesignerPermission(existing.getDesignerEmployeeNo(), operatorEmployeeNo, "编辑");
        if (!existing.getDesignerEmployeeNo().equals(command.designerEmployeeNo())) {
            throw new BusinessException(ErrorCode.FORBIDDEN, "编辑任务时不允许变更设计者");
        }
        validateReviewerAssignments(command);
        validateSchematicLeader(command);
        if (!command.reviewOptions().ccRecipients().equals(existing.reviewOptions().ccRecipients())) validateCopyRecipients(command.reviewOptions());
        ReviewTask updated = ReviewTask.draft(taskId, command.reviewType(), command.taskName(), command.projectNo(), command.projectName(),
                command.designerEmployeeNo(), command.designerName(), command.designName(), command.pcbType(), command.expectedCompletedDate(),
                command.expertLeaderEmployeeNo(), command.expertLeaderName(), command.reviewRoles(), command.reviewerAssignments(), command.reviewDescription(), command.reviewOptions());
        if (current == TaskStatus.PENDING_INITIATION && (updated.reviewType() != ReviewType.valueOf(existing.getReviewType())
                || updated.workflowReviewType() != existing.workflowReviewType())) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "待发起任务不能变更评审类型");
        }
        updated.moveTo(current);
        copyDraftTaskDetails(updated, existing);
        if (taskMapper.updateDraft(existing) != 1) {
            throw new BusinessException(ErrorCode.TASK_STATUS_CONFLICT, "任务已提交，不允许编辑");
        }
        return toTaskSummary(updated);
    }

    /** 将本次成功绑定的文件编号写入草稿，已存在的文件由领域对象自动去重。 */
    private TaskView addFilesToDraft(long taskId, List<Long> initialFileIds, String operatorEmployeeNo) {
        ReviewTask task = loadTask(taskId);
        requireDesignerPermission(task.designerEmployeeNo(), operatorEmployeeNo, "保存草稿文件");
        addInitialFiles(task, initialFileIds);
        if (taskMapper.update(toTaskRecord(task)) != 1) {
            throw new BusinessException(ErrorCode.RESOURCE_NOT_FOUND, "任务不存在");
        }
        return toTaskSummary(task);
    }

    /** 统一处理“仅保存草稿”与“保存后立即提交”两个页面动作。 */
    private TaskView finishSavingTask(TaskView draft, List<Long> boundFileIds, boolean submit, String operatorEmployeeNo) {
        if (submit) {
            return submitTask(draft.id(), boundFileIds, operatorEmployeeNo);
        }
        return boundFileIds.isEmpty() ? draft : addFilesToDraft(draft.id(), boundFileIds, operatorEmployeeNo);
    }

    private List<Long> bindPendingInitialFiles(long taskId, List<String> fileIds, String operatorEmployeeNo) {
        return fileApplicationService.bindPendingInitialFiles(taskId, fileIds, operatorEmployeeNo).stream()
                .map(FileApplicationService.FileView::id)
                .toList();
    }

    private void addInitialFiles(ReviewTask task, List<Long> initialFileIds) {
        (initialFileIds == null ? List.<Long>of() : initialFileIds).forEach(task::addInitialFile);
    }

    private ReviewTaskRecord persistSubmittedTask(ReviewTask task) {
        ReviewTaskRecord record = toTaskRecord(task);
        if (taskMapper.update(record) != 1) {
            throw new BusinessException(ErrorCode.RESOURCE_NOT_FOUND, "任务不存在");
        }
        return record;
    }

    private TaskView toTaskSummary(ReviewTask task) {
        return TaskView.from(task, task.designerName(),
                leaderViews(toTaskRecord(task), Map.of()), List.of(), null, null, Map.of(), Map.of(), List.of(), null,
                statusViews == null ? List.of() : statusViews.forTask(task.id()), CcRecipientView.from(task.reviewOptions()), null, null);
    }

    /** 任务列表批量读取评审人与互检人的白名单姓名、部门，避免逐条查询。 */
    private TaskView toTaskListItem(ReviewTaskRecord record,
                                    Map<String, ReviewerWhitelistApplicationService.ReviewerProfile> reviewerProfiles) {
        ReviewTask task = restoreTask(record);
        LocalDate createdDate = record.getCreatedAt() == null ? null : record.getCreatedAt().toLocalDate();
        return TaskView.from(task, task.designerName(), leaderViews(record, reviewerProfiles), List.of(), createdDate, record.getCreatedAt(), reviewerProfiles,
                mutualCheckReviewerViews(record, reviewerProfiles), List.of(),
                DesignerAction.forTask(task, record.isHasReviewOpinions()), statusViews == null ? List.of() : statusViews.forTask(record),
                CcRecipientView.from(task.reviewOptions()), null, null);
    }

    private TaskView toTaskDetailView(ReviewTask task, ReviewTaskRecord record, List<TaskFlowRecordView> flowRecords, List<TaskFileView> files) {
        var createdAt = record.getCreatedAt();
        List<String> reviewerEmployeeNos = task.reviewerAssignments().stream()
                .flatMap(assignment -> assignment.reviewerEmployeeNos().stream())
                .collect(Collectors.collectingAndThen(Collectors.toCollection(java.util.LinkedHashSet::new), List::copyOf));
        reviewerEmployeeNos = java.util.stream.Stream.of(reviewerEmployeeNos.stream(),
                        TaskReviewerAssignmentCodec.decodeReviewerEmployeeNos(record.getMutualCheckReviewerEmployeeNos()).stream(),
                        java.util.stream.Stream.ofNullable(record.getStructureMutualCheckReviewerEmployeeNo()), leaderEmployeeNos(record),
                        task.reviewOptions().ccRecipients().stream().map(TaskReviewOptions.CcRecipient::employeeNo)).flatMap(stream -> stream)
                .distinct().toList();
        Map<String, ReviewerWhitelistApplicationService.ReviewerProfile> reviewerProfiles = reviewerWhitelistApplicationService
                .findReviewerProfilesByEmployeeNos(reviewerEmployeeNos);
        return TaskView.from(task, task.designerName(),
                leaderViews(record, reviewerProfiles), flowRecords,
                createdAt == null ? null : createdAt.toLocalDate(), createdAt, reviewerProfiles == null ? Map.of() : reviewerProfiles,
                mutualCheckReviewerViews(record, reviewerProfiles), files, null,
                statusViews == null ? List.of() : statusViews.forTask(task.id()),
                CcRecipientView.from(task.reviewOptions(), reviewerProfiles == null ? Map.of() : reviewerProfiles),
                dictionaryClient == null ? null : dictionaryClient.findName(UserCenterDictionaryClient.DESIGN_TYPE, task.pcbType()),
                dictionaryClient == null ? null : dictionaryClient.findName(UserCenterDictionaryClient.CHANGE_REASON, task.reviewOptions().changeReason()));
    }

    private List<TaskFileView> taskFiles(long taskId, ReviewType workflowType) {
        List<ReviewFileRecord> files = reviewFileMapper.findByTaskId(taskId);
        return files == null ? List.of() : files.stream()
                .filter(file -> "HARDWARE".equals(file.getFileCategory()) || workflowType == ReviewType.PCB && "PCB".equals(file.getFileCategory()))
                .map(TaskFileView::from).toList();
    }

    private Map<String, ReviewerWhitelistApplicationService.ReviewerProfile> findReviewerProfiles(List<ReviewTaskRecord> records) {
        List<String> employeeNos = records.stream()
                .flatMap(record -> java.util.stream.Stream.of(
                        TaskReviewerAssignmentCodec.decode(record.getReviewerAssignments()).stream()
                                .flatMap(assignment -> assignment.reviewerEmployeeNos().stream()),
                        TaskReviewerAssignmentCodec.decodeReviewerEmployeeNos(record.getMutualCheckReviewerEmployeeNos()).stream(),
                        java.util.stream.Stream.ofNullable(record.getStructureMutualCheckReviewerEmployeeNo()), leaderEmployeeNos(record)).flatMap(stream -> stream))
                .distinct()
                .toList();
        if (employeeNos.isEmpty()) {
            return Map.of();
        }
        Map<String, ReviewerWhitelistApplicationService.ReviewerProfile> profiles = reviewerWhitelistApplicationService
                .findReviewerProfilesByEmployeeNos(employeeNos);
        return profiles == null ? Map.of() : profiles;
    }

    private List<ReviewerView> toReviewerViews(String reviewerEmployeeNos,
                                                Map<String, ReviewerWhitelistApplicationService.ReviewerProfile> reviewerProfiles) {
        Map<String, ReviewerWhitelistApplicationService.ReviewerProfile> safeProfiles = reviewerProfiles == null ? Map.of() : reviewerProfiles;
        return TaskReviewerAssignmentCodec.decodeReviewerEmployeeNos(reviewerEmployeeNos).stream()
                .map(employeeNo -> {
                    ReviewerWhitelistApplicationService.ReviewerProfile profile = safeProfiles.get(employeeNo);
                    return new ReviewerView(employeeNo, profile == null ? employeeNo : profile.reviewerName(),
                            profile == null ? null : profile.deptName());
                })
                .toList();
    }

    static Map<String, List<MutualCheckReviewerView>> mutualCheckReviewerViews(ReviewTaskRecord task, Map<String, ReviewerWhitelistApplicationService.ReviewerProfile> profiles) {
        Map<String, List<MutualCheckReviewerView>> result = new java.util.LinkedHashMap<>();
        var ordinary = TaskReviewerAssignmentCodec.decodeReviewerEmployeeNos(task.getMutualCheckReviewerEmployeeNos());
        if (!ordinary.isEmpty() && task.workflowReviewType() != null) {
            result.put(task.workflowReviewType().name(), ordinary.stream().map(no -> mutualReviewer(no, profiles)).toList());
        }
        String structure = task.getStructureMutualCheckReviewerEmployeeNo();
        if (structure != null && !structure.isBlank()) result.put("STRUCTURE", List.of(mutualReviewer(structure, profiles)));
        return result;
    }

    private static MutualCheckReviewerView mutualReviewer(String employeeNo, Map<String, ReviewerWhitelistApplicationService.ReviewerProfile> profiles) {
        var profile = profiles == null ? null : profiles.get(employeeNo);
        return new MutualCheckReviewerView(employeeNo, profile == null ? employeeNo : profile.reviewerName(),
                profile == null ? null : profile.deptName());
    }

    static java.util.stream.Stream<String> leaderEmployeeNos(ReviewTaskRecord task) {
        if (task.workflowReviewType() == ReviewType.PCB) {
            return java.util.stream.Stream.of(task.getPcbLeaderEmployeeNo(), task.getStructureLeaderEmployeeNo()).filter(java.util.Objects::nonNull);
        }
        return task.workflowReviewType() == ReviewType.SCHEMATIC ? java.util.stream.Stream.ofNullable(task.getExpertLeaderEmployeeNo())
                : java.util.stream.Stream.empty();
    }

    static Map<String, LeaderView> leaderViews(ReviewTaskRecord task, Map<String, ReviewerWhitelistApplicationService.ReviewerProfile> profiles) {
        Map<String, LeaderView> result = new java.util.LinkedHashMap<>();
        if (task.workflowReviewType() == ReviewType.PCB) {
            addLeader(result, "PCB", task.getPcbLeaderEmployeeNo(), null, profiles);
            addLeader(result, "STRUCTURE", task.getStructureLeaderEmployeeNo(), null, profiles);
        } else if (task.workflowReviewType() == ReviewType.SCHEMATIC) {
            addLeader(result, "SCHEMATIC", task.getExpertLeaderEmployeeNo(), task.getExpertLeaderName(), profiles);
        }
        return result;
    }

    private static void addLeader(Map<String, LeaderView> result, String category, String employeeNo, String recordedName,
                                  Map<String, ReviewerWhitelistApplicationService.ReviewerProfile> profiles) {
        if (employeeNo == null || employeeNo.isBlank()) return;
        var profile = profiles == null ? null : profiles.get(employeeNo);
        String name = profile != null ? profile.reviewerName() : recordedName == null || recordedName.isBlank() ? employeeNo : recordedName;
        result.put(category, new LeaderView(employeeNo, name, profile == null ? null : profile.deptName()));
    }

    private String lookupEmployeeName(String employeeNo, String defaultName) {
        return reviewerWhitelistApplicationService.findDisplayNameOrDefault(employeeNo, defaultName);
    }

    private ReviewTaskRecord loadTaskRecord(long taskId) {
        ReviewTaskRecord record = taskMapper.findById(taskId);
        if (record == null) {
            throw new BusinessException(ErrorCode.RESOURCE_NOT_FOUND, "任务不存在");
        }
        return record;
    }

    private ReviewTask loadTask(long taskId) {
        return restoreTask(loadTaskRecord(taskId));
    }

    private void recordTaskSubmission(ReviewTask task, TaskStatus fromStatus, String employeeNo) {
        TaskFlowRecord record = new TaskFlowRecord();
        record.setId(flowMapper.nextId());
        record.setTaskId(task.id());
        record.setAction(WorkflowAction.CREATE.name());
        record.setOperateEmployeeNo(employeeNo);
        record.setFromStatus(fromStatus.name());
        record.setToStatus(task.status().name());
        var nodes = new java.util.ArrayList<WorkflowRecordTargets.Node>();
        if (task.workflowReviewType() == ReviewType.PCB) {
            for (ReviewRole role : List.of(ReviewRole.HARDWARE, ReviewRole.PCB, ReviewRole.EMC)) {
                if (!task.reviewRoles().contains(role)) continue;
                var people = task.reviewerAssignments().stream().filter(a -> a.reviewRole() == role)
                        .flatMap(a -> a.reviewerEmployeeNos().stream()).distinct().toList();
                nodes.add(new WorkflowRecordTargets.Node(role.name(), role.displayName(),
                        people.isEmpty() && task.reviewerAssignments().isEmpty() ? reviewerEmployeeNosToActivateAtSubmission(task) : people));
            }
            if (nodes.isEmpty()) {
                String files = task.reviewRoles().contains(ReviewRole.PROCESS)
                        ? task.reviewRoles().contains(ReviewRole.STRUCTURE) ? "工艺、结构" : "工艺" : "结构";
                nodes.add(new WorkflowRecordTargets.Node("DESIGNER_SUBMIT", "上传" + files + "文件", List.of(task.designerEmployeeNo())));
            }
        } else {
            nodes.add(new WorkflowRecordTargets.Node("MUTUAL_CHECK_PENDING_ASSIGNMENT",
                    "互检单分配", List.of(task.expertLeaderEmployeeNo())));
        }
        WorkflowRecordTargets.snapshot(record, "创建任务", "创建成功", nodes);
        flowMapper.insert(record);
    }

    private List<TaskFlowRecordView> taskFlowRecords(ReviewTaskRecord task) {
        List<TaskFlowRecord> records = flowMapper.findByTaskId(task.getId());
        List<String> nextEmployeeNos = records.stream()
                .flatMap(record -> TaskReviewerAssignmentCodec.decodeReviewerEmployeeNos(record.getNextOperatorEmployeeNos()).stream())
                .distinct().toList();
        Map<String, ReviewerWhitelistApplicationService.ReviewerProfile> profiles = nextEmployeeNos.isEmpty() ? Map.of()
                : reviewerWhitelistApplicationService.findReviewerProfilesByEmployeeNos(nextEmployeeNos);
        List<TaskFlowRecordView> views = new java.util.ArrayList<>();
        TaskStatus current = null;
        java.time.LocalDateTime enteredAt = null;
        for (TaskFlowRecord record : records) {
            TaskStatus from = record.getFromStatus() == null ? current : TaskStatus.valueOf(record.getFromStatus());
            TaskStatus to = record.getToStatus() == null ? legacyTargetStatus(task, record) : TaskStatus.valueOf(record.getToStatus());
            if (from == null && WorkflowAction.CREATE.name().equals(record.getAction())) {
                from = TaskStatus.DRAFT;
            }
            if (enteredAt == null && from == TaskStatus.DRAFT) {
                enteredAt = task.getCreatedAt();
            }
            Long durationSeconds = from == null || enteredAt == null || record.getCreatedAt() == null ? null
                    : Math.max(0L, java.time.Duration.between(enteredAt, record.getCreatedAt()).getSeconds());
            var targets = com.bms.workflow.application.WorkflowRecordTargets.forRecord(task, record, to);
            views.add(new TaskFlowRecordView(record.getId(), record.getAction(), record.getActionName(), record.getOperateEmployeeNo(),
                    lookupEmployeeName(record.getOperateEmployeeNo(), record.getOperateEmployeeNo()), record.getComment(),
                    record.getCreatedAt(), from, "PENDING_FINISH".equals(record.getAction()) ? "经理与组长审核"
                            : record.getFromStatusName() != null ? record.getFromStatusName()
                            : "CREATE".equals(record.getAction()) ? "创建任务" : from == null ? null : from.displayName(), to,
                    targets.isEmpty() ? null : targets.stream().map(com.bms.workflow.application.WorkflowRecordTargets.Node::name).collect(Collectors.joining("、")), targets,
                    toReviewerViews(record.getNextOperatorEmployeeNos(), profiles), formatStageDuration(durationSeconds), record.getApprovalRole()));
            if (from != to) {
                enteredAt = record.getCreatedAt();
            }
            current = to;
        }
        return List.copyOf(views);
    }

    private TaskStatus legacyTargetStatus(ReviewTaskRecord task, TaskFlowRecord record) {
        return switch (record.getAction()) {
            case "CREATE" -> task.workflowReviewType() == ReviewType.PCB
                    ? TaskStatus.PCB_EXPERT_REVIEWING : TaskStatus.MUTUAL_CHECK_PENDING_ASSIGNMENT;
            case "START_PCB_PROCESS_STRUCTURE_REVIEW" -> TaskStatus.PCB_PROCESS_STRUCTURE_REVIEWING;
            case "START_PCB_MATUAL_ASSIGNMENT" -> TaskStatus.MUTUAL_CHECK_PENDING_ASSIGNMENT;
            case "START_PCB_MATUAL_REVIEW", "START_SCHEMATIC_MATUAL_REVIEW" -> TaskStatus.MUTUAL_CHECK_REVIEWING;
            case "START_SCHEMATIC_EXPERT_ASSIGNMENT" -> TaskStatus.SCHEMATIC_EXPERT_PENDING_ASSIGNMENT;
            case "START_SCHEMATIC_EXPERT_REVIEW" -> TaskStatus.SCHEMATIC_REVIEWING;
            case "PENDING_FINISH" -> TaskStatus.PENDING_FINISH;
            case "FINISH" -> "FINISHED".equals(record.getToStatus()) ? TaskStatus.FINISHED : TaskStatus.PENDING_FINISH;
            case "WITHDRAW" -> TaskStatus.PENDING_INITIATION;
            case "TERMINATE" -> TaskStatus.TERMINATED;
            case "RETURN" -> java.util.Arrays.stream(TaskStatus.values())
                    .filter(status -> ("退回任务至" + status.displayName()).equals(record.getActionName())).findFirst().orElse(null);
            default -> null;
        };
    }

    private void requireDesignerPermission(String designerEmployeeNo, String operatorEmployeeNo, String action) {
        if (designerEmployeeNo == null || designerEmployeeNo.isBlank()) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "任务设计者工号不能为空");
        }
        if (!designerEmployeeNo.equals(operatorEmployeeNo)) {
            throw new BusinessException(ErrorCode.FORBIDDEN, "仅任务设计者可以" + action + "该任务");
        }
    }

    /**
     * PCB 任务在创建时完成全部角色—人员分配；原理图创建时分配 EMC 专家，
     * 硬件专家由硬件部开发经理在互检结束后分配。
     */
    private void validateReviewerAssignments(CreateTaskCommand command) {
        if (command.workflowReviewType() == null) return; // ECN 草稿可暂未选择具体流程，提交时必填。
        Set<ReviewRole> allowedRoles = command.workflowReviewType() == ReviewType.PCB
                ? EnumSet.of(ReviewRole.HARDWARE, ReviewRole.EMC, ReviewRole.PCB,
                ReviewRole.PROCESS, ReviewRole.STRUCTURE)
                : EnumSet.of(ReviewRole.HARDWARE, ReviewRole.EMC);
        List<ReviewRole> roles = command.reviewRoles() == null ? List.of() : command.reviewRoles();
        if (roles.isEmpty() || roles.stream().anyMatch(role -> !allowedRoles.contains(role))) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, command.workflowReviewType() == ReviewType.PCB
                    ? "PCB 任务仅可选择硬件、EMC、PCB、工艺、结构评审角色"
                    : "原理图任务仅可选择硬件、EMC 评审角色");
        }
        if (roles.stream().distinct().count() != roles.size()) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "评审角色不能重复选择");
        }
        List<TaskReviewerAssignment> assignments = command.reviewerAssignments() == null ? List.of() : command.reviewerAssignments();
        Map<ReviewRole, List<String>> reviewersByRole = assignments.stream().collect(Collectors.toMap(
                TaskReviewerAssignment::reviewRole, TaskReviewerAssignment::reviewerEmployeeNos,
                (left, right) -> { throw new BusinessException(ErrorCode.VALIDATION_ERROR, "同一评审角色只能选择一组专家"); }));
        Set<ReviewRole> rolesAssignedByHardwareManager = command.workflowReviewType() == ReviewType.SCHEMATIC
                ? EnumSet.of(ReviewRole.HARDWARE) : Set.of();
        if (reviewersByRole.keySet().stream().anyMatch(rolesAssignedByHardwareManager::contains)) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "原理图任务的硬件评审人员由硬件部开发经理在互检结束后分配");
        }
        Set<ReviewRole> rolesRequiringCreationAssignment = roles.stream()
                .filter(role -> !rolesAssignedByHardwareManager.contains(role))
                .collect(Collectors.toSet());
        if (!reviewersByRole.keySet().equals(rolesRequiringCreationAssignment)
                || reviewersByRole.values().stream().anyMatch(List::isEmpty)) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "请为每个选中的评审专业分配至少一名对应人员");
        }
        if (reviewersByRole.getOrDefault(ReviewRole.STRUCTURE, List.of()).size() > 1) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "结构评审必须且只能分配一名工程师");
        }
        for (ReviewRole role : rolesRequiringCreationAssignment) {
            Set<String> whitelistEmployeeNos = reviewerWhitelistApplicationService.listAssignableUsers(
                            List.of(role)).stream()
                    .map(ReviewerWhitelistApplicationService.AssignableReviewerView::employeeNo)
                    .collect(Collectors.toSet());
            if (!whitelistEmployeeNos.containsAll(reviewersByRole.get(role))) {
                throw new BusinessException(ErrorCode.VALIDATION_ERROR, "所选专家不属于“" + role.name() + "”角色白名单");
            }
        }
    }

    /** 原理图互检单待分配任务只归属于任务指定的原理图组长。 */
    private void validateSchematicLeader(CreateTaskCommand command) {
        if (command.workflowReviewType() != ReviewType.SCHEMATIC) {
            return;
        }
        if (!reviewerWhitelistApplicationService.hasSystemRole(command.expertLeaderEmployeeNo(), SystemRole.SCHEMATIC_LEADER)) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, command.expertLeaderName + "不具备原理图组长的权限");
        }
    }

    private void validateCopyRecipients(TaskReviewOptions options) {
        java.util.stream.Stream.concat(options.processCcEmployeeNos().stream(), options.structureCcEmployeeNos().stream()).distinct()
                .forEach(employeeNo -> {
                    var person = reviewerWhitelistApplicationService.findByEmployeeNo(employeeNo);
                    if (person.email() == null || person.email().isBlank()) {
                        throw new BusinessException(ErrorCode.VALIDATION_ERROR, "所选抄送人未配置邮箱：" + person.displayName());
                    }
                });
    }

    public record CreateTaskCommand(ReviewType reviewType, String taskName, String projectNo, String projectName, String designerEmployeeNo, String designerName,
                                    String designName, String pcbType, LocalDate expectedCompletedDate, String expertLeaderEmployeeNo,
                                    String expertLeaderName, List<ReviewRole> reviewRoles,
                                    List<TaskReviewerAssignment> reviewerAssignments, String reviewDescription, TaskReviewOptions reviewOptions) {
        public CreateTaskCommand {
            reviewOptions = reviewOptions == null ? TaskReviewOptions.EMPTY : reviewOptions;
            if (reviewType != ReviewType.ECN) {
                reviewOptions = new TaskReviewOptions(null, null, reviewOptions.processCcEmployeeNos(), reviewOptions.structureCcEmployeeNos());
            }
            reviewRoles = reviewRoles == null ? List.of() : List.copyOf(reviewRoles);
            reviewerAssignments = reviewerAssignments == null ? List.of() : List.copyOf(reviewerAssignments);
        }
        public ReviewType workflowReviewType() { return reviewType.workflowType(reviewOptions.ecnReviewType()); }
    }

    public record UpdateTaskCommand(String projectNo, String projectName, List<String> files,
                                    List<ReviewRole> reviewRoles, List<TaskReviewerAssignment> reviewerAssignments, String expertLeaderEmployeeNo,
                                    ReviewType ecnReviewType, String changeReason, List<String> processCcEmployeeNos, List<String> structureCcEmployeeNos) {
        public UpdateTaskCommand {
            files = files == null ? List.of() : List.copyOf(files);
        }
    }

    public record TaskView(Long id, ReviewType reviewType, String taskName, String projectNo, String projectName, String designerEmployeeNo, String designerName,
                           String designName, String pcbType, LocalDate expectedCompletedDate, Map<String, LeaderView> leaders,
                           List<ReviewRole> reviewRoles, List<ReviewerAssignmentView> reviewerAssignments,
                           @Schema(description = "评审描述，HTML 富文本字符串，原样返回保存的内容；未填写时可为空") String reviewDescription, String status,
                           @Schema(description = "按 PCB、SCHEMATIC、STRUCTURE 分组的互检人员") Map<String, List<MutualCheckReviewerView>> mutualCheckReviewers,
                           List<TaskFlowRecordView> flowRecords,
                           @Schema(description = "任务创建日期，格式 yyyy-MM-dd", example = "2026-10-19")
                           @JsonInclude(JsonInclude.Include.NON_NULL) @JsonFormat(pattern = "yyyy-MM-dd") LocalDate createdDate,
                           @Schema(description = "任务创建时间，任务详情和任务列表返回，格式 yyyy-MM-dd HH:mm:ss", example = "2026-10-19 15:30:00")
                           @JsonInclude(JsonInclude.Include.NON_NULL) @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss") java.time.LocalDateTime createdTime,
                           @Schema(description = "任务关联文件，仅任务详情返回；包含文件名称、文件类型、文件 UUID 和上传时间") List<TaskFileView> files,
                           @Schema(description = "列表中的设计者操作：WITHDRAW 可撤回，TERMINATE 可终止，NONE 无操作")
                           @JsonInclude(JsonInclude.Include.NON_NULL) DesignerAction designerAction,
                           @Schema(description = "ECN 复用的具体流程：PCB 或 SCHEMATIC；普通任务为空") ReviewType ecnReviewType,
                           @Schema(description = "ECN 单选变更原因") String changeReason,
                           @Schema(description = "按评审角色分组的任务邮件抄送人员") List<CcRecipientView> ccRecipients,
                           @Schema(description="当前状态数组：并行阶段每个已选角色一项；非并行阶段一项。status 主状态字段保持兼容") List<TaskStatusView> statuses,
                           @Schema(description = "任务详情中的 PCB 板类型名称") String pcbTypeName,
                           @Schema(description = "任务详情中的变更原因名称") String changeReasonName) {
        private static TaskView from(ReviewTask task, String designerName, Map<String, LeaderView> leaders, List<TaskFlowRecordView> flowRecords,
                                     LocalDate createdDate, java.time.LocalDateTime createdTime,
                                     Map<String, ReviewerWhitelistApplicationService.ReviewerProfile> reviewerProfiles,
                                     Map<String, List<MutualCheckReviewerView>> mutualCheckReviewers, List<TaskFileView> files, DesignerAction designerAction,
                                     List<TaskStatusView> statuses, List<CcRecipientView> ccRecipients, String pcbTypeName, String changeReasonName) {
            return new TaskView(task.id(), task.reviewType(), task.taskName(), task.projectNo(), task.projectName(), task.designerEmployeeNo(), designerName,
                    task.designName(), task.pcbType(), task.expectedCompletedDate(), leaders,
                    task.reviewRoles(), task.reviewerAssignments().stream()
                    .map(assignment -> ReviewerAssignmentView.from(assignment, reviewerProfiles)).toList(),
                    task.reviewDescription(), task.status().name(), mutualCheckReviewers, List.copyOf(flowRecords), createdDate, createdTime,
                    List.copyOf(files), designerAction, task.reviewOptions().ecnReviewType(), task.reviewOptions().changeReason(),
                    ccRecipients, statuses, pcbTypeName, changeReasonName);
        }
    }

    public record LeaderView(String employeeNo, String leaderName, String deptName) { }

    public record MutualCheckReviewerView(
            @Schema(description = "互检人员工号") String employeeNo,
            @Schema(description = "互检人员姓名") String reviewerName,
            @Schema(description = "互检人员部门") String deptName) { }

    public record CcRecipientView(
            @Schema(description = "抄送对应的评审角色，仅支持 PROCESS 和 STRUCTURE") ReviewRole reviewRole,
            @Schema(description = "该角色下的抄送人员工号列表") List<String> employeeNos,
            @Schema(description = "任务详情中的抄送人员资料") List<CcPersonView> recipients) {
        static List<CcRecipientView> from(TaskReviewOptions options) {
            if (options == null) return List.of();
            return java.util.stream.Stream.of(
                            new CcRecipientView(ReviewRole.PROCESS, options.processCcEmployeeNos(), null),
                            new CcRecipientView(ReviewRole.STRUCTURE, options.structureCcEmployeeNos(), null))
                    .filter(recipient -> !recipient.employeeNos().isEmpty())
                    .toList();
        }

        static List<CcRecipientView> from(TaskReviewOptions options, Map<String, ReviewerWhitelistApplicationService.ReviewerProfile> profiles) {
            return from(options).stream().map(group -> new CcRecipientView(group.reviewRole(), group.employeeNos(),
                    group.employeeNos().stream().map(employeeNo -> {
                        var profile = profiles.get(employeeNo);
                        return profile == null ? new CcPersonView(employeeNo, employeeNo, null, null)
                                : new CcPersonView(employeeNo, profile.reviewerName(), profile.email(), profile.deptName());
                    }).toList())).toList();
        }
    }

    public record CcPersonView(String employeeNo, String displayName, String email, String deptName) { }

    public enum DesignerAction {
        WITHDRAW, TERMINATE, NONE;

        static DesignerAction forTask(ReviewTask task, boolean hasReviewOpinions) {
            return forStatus(task.workflowReviewType(), task.status(), hasReviewOpinions);
        }

        static DesignerAction forStatus(ReviewType reviewType, TaskStatus status, boolean hasReviewOpinions) {
            if (TaskStatus.isClosed(status.name())) {
                return NONE;
            }
            return status.canWithdraw(reviewType, hasReviewOpinions) ? WITHDRAW : TERMINATE;
        }
    }

    /** 前端同时使用评审角色编码和中文名称，人员工号保持原有结构。 */
    public record ReviewerAssignmentView(ReviewRole reviewRole,
                                         @Schema(description = "评审角色中文名称", example = "硬件评审") String reviewRoleName,
                                         List<String> reviewerEmployeeNos,
                                         @Schema(description = "评审人明细，任务详情中包含员工工号及白名单姓名") List<ReviewerView> reviewers) {

        static ReviewerAssignmentView from(TaskReviewerAssignment assignment) {
            return new ReviewerAssignmentView(assignment.reviewRole(), assignment.reviewRole().displayName(),
                    assignment.reviewerEmployeeNos(), List.of());
        }

        static ReviewerAssignmentView from(TaskReviewerAssignment assignment,
                                           Map<String, ReviewerWhitelistApplicationService.ReviewerProfile> reviewerProfiles) {
            List<String> employeeNos = assignment.reviewerEmployeeNos();
            if (reviewerProfiles == null || reviewerProfiles.isEmpty()) {
                return from(assignment);
            }
            return new ReviewerAssignmentView(assignment.reviewRole(), assignment.reviewRole().displayName(), employeeNos,
                    employeeNos.stream().map(employeeNo -> {
                        ReviewerWhitelistApplicationService.ReviewerProfile profile = reviewerProfiles.get(employeeNo);
                        return new ReviewerView(employeeNo, profile == null ? employeeNo : profile.reviewerName(),
                                profile == null ? null : profile.deptName());
                    }).toList());
        }
    }

    public record ReviewerView(@Schema(description = "评审人工号") String employeeNo,
                               @Schema(description = "评审人姓名") String reviewerName,
                               @Schema(description = "评审人部门，取白名单资料中的 deptName") String deptName) {
        static ReviewerView from(String employeeNo, Map<String, ReviewerWhitelistApplicationService.ReviewerProfile> profiles) {
            if (employeeNo == null || employeeNo.isBlank()) return null;
            var profile = profiles == null ? null : profiles.get(employeeNo);
            return new ReviewerView(employeeNo, profile == null ? employeeNo : profile.reviewerName(),
                    profile == null ? null : profile.deptName());
        }
    }

    public record TaskFileView(@Schema(description = "文件主键，保存任务时传入 files") Long taskFileId,
                               @Schema(description = "文件 UUID") String fileId,
                               @Schema(description = "文件名称") String fileName,
                               @Schema(description = "文件类型") String fileCategory,
                               @Schema(description = "上传时间", example = "2026-10-19 15:30:00")
                               @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss") java.time.LocalDateTime uploadedAt) {
        static TaskFileView from(ReviewFileRecord record) {
            return new TaskFileView(record.getId(), record.getFileId(), record.getFileName(), record.getFileCategory(), record.getUploadedAt());
        }
    }

    /** 任务详情中的流程审计记录；邮件投递记录不属于任务详情返回范围。 */
    public record TaskFlowRecordView(Long id, String action, String actionName, String operatorEmployeeNo, String operatorName,
                                     String comment, java.time.LocalDateTime operatedAt,
                                     TaskStatus fromStatus, String fromStatusName, TaskStatus toStatus, String toStatusName,
                                     @Schema(description = "流程记录展示的下一业务节点。并行评审时返回多个节点。") List<com.bms.workflow.application.WorkflowRecordTargets.Node> toStatuses,
                                     List<ReviewerView> nextOperators,
                                     @Schema(description = "阶段用时：不超过60秒显示秒；不超过1小时显示分秒；不超过24小时显示小时分秒；超过一天显示天小时分钟，舍去秒；无法计算时为空", example = "23小时59分4秒") String stageDuration,
                                     String approvalRole) { }

    static String formatStageDuration(Long seconds) {
        if (seconds == null) return null;
        long value = Math.max(0L, seconds);
        if (value <= 60) return value + "秒";
        if (value <= 3600) return value / 60 + "分" + (value % 60 == 0 ? "" : value % 60 + "秒");
        if (value <= 86400) return value / 3600 + "小时"
                + (value % 3600 / 60 == 0 ? "" : value % 3600 / 60 + "分")
                + (value % 60 == 0 ? "" : value % 60 + "秒");
        return value / 86400 + "天" + (value % 86400 / 3600 == 0 ? "" : value % 86400 / 3600 + "小时")
                + (value % 3600 / 60 == 0 ? "" : value % 3600 / 60 + "分钟");
    }

    /** 分页响应字段与前端约定为 pageNum、pageSize、total。 */
    public record TaskPage(long total, int pageNum, int pageSize, List<TaskView> items) {
        public TaskPage {
            items = List.copyOf(items);
        }
    }

    public record TaskQuery(String taskName, String projectNo, String projectName, String designerEmployeeNo, ReviewType reviewType,
                            List<TaskStatus> statuses, Integer pageNum, Integer pageSize, Long taskId) {

        static TaskQuery defaultQuery() {
            return new TaskQuery(null, null, null, null, null, null, 1, 20, null);
        }

        TaskQuery normalized() {
            int normalizedPageNum = pageNum == null ? 1 : pageNum;
            int normalizedPageSize = pageSize == null ? 20 : pageSize;
            if (normalizedPageNum < 1 || normalizedPageSize < 1 || normalizedPageSize > 100) {
                throw new BusinessException(ErrorCode.VALIDATION_ERROR, "分页参数不合法");
            }
            List<TaskStatus> normalizedStatuses = statuses == null ? List.of() : statuses.stream()
                    .filter(java.util.Objects::nonNull)
                    .distinct()
                    .toList();
            return new TaskQuery(normalizedTaskName(), normalizedProjectNo(), normalizedProjectName(), normalizedDesignerEmployeeNo(), reviewType,
                    normalizedStatuses, normalizedPageNum, normalizedPageSize, taskId);
        }

        List<String> statusNames() {
            return statuses.stream().map(Enum::name).toList();
        }

        String normalizedTaskName() {
            return normalizeText(taskName);
        }

        String normalizedProjectName() {
            return normalizeText(projectName);
        }

        String normalizedProjectNo() {
            return normalizeText(projectNo);
        }

        String normalizedDesignerEmployeeNo() {
            return normalizeText(designerEmployeeNo);
        }

        boolean matches(ReviewTask task) {
            return contains(task.taskName(), taskName)
                    && contains(task.projectNo(), projectNo)
                    && contains(task.projectName(), projectName)
                    && (designerEmployeeNo == null || designerEmployeeNo.isBlank()
                    || designerEmployeeNo.trim().equals(task.designerEmployeeNo()))
                    && (reviewType == null || reviewType == task.reviewType())
                    && (statuses == null || statuses.isEmpty() || statuses.contains(task.status()))
                    && (taskId == null || taskId == task.id());
        }

        private static String normalizeText(String value) {
            return value == null || value.isBlank() ? null : value.trim();
        }

        private static boolean contains(String value, String condition) {
            return condition == null || condition.isBlank() || value.toLowerCase().contains(condition.trim().toLowerCase());
        }
    }

    /** 将领域任务转换为完整的任务持久化记录。 */
    private ReviewTaskRecord toTaskRecord(ReviewTask task) {
        ReviewTaskRecord record = new ReviewTaskRecord();
        record.setId(task.id());
        record.setReviewType(task.reviewType().name());
        record.setEcnReviewType(task.reviewOptions().ecnReviewType() == null ? null : task.reviewOptions().ecnReviewType().name());
        record.setChangeReason(task.reviewOptions().changeReason());
        record.setCcEmployeeNos(TaskReviewerAssignmentCodec.encodeCcRecipients(task.reviewOptions().ccRecipients()));
        record.setTaskName(task.taskName());
        record.setProjectNo(task.projectNo());
        record.setProjectName(task.projectName());
        record.setDesignerEmployeeNo(task.designerEmployeeNo());
        record.setDesignerName(task.designerName());
        record.setDesignName(task.designName());
        record.setPcbType(task.pcbType());
        record.setExpectedCompletedDate(task.expectedCompletedDate());
        record.setExpertLeaderEmployeeNo(task.expertLeaderEmployeeNo());
        record.setExpertLeaderName(task.expertLeaderName());
        record.setReviewRoles(task.reviewRoles().stream().map(Enum::name).collect(Collectors.joining(",")));
        record.setReviewerAssignments(TaskReviewerAssignmentCodec.encode(task.reviewerAssignments()));
        // 创建、保存草稿时不预先激活未来节点的专家。
        record.setAssignedReviewerEmployeeNos("");
        record.setMutualCheckReviewerEmployeeNos("");
        record.setReviewDescription(task.reviewDescription());
        record.setStatus(task.status().name());
        record.setInitialFileIds(task.initialFileIds().stream().map(String::valueOf).collect(Collectors.joining(",")));
        record.setVersion(0L);
        return record;
    }

    /** 将数据库记录恢复为领域任务；空字段按存量数据兼容规则补足。 */
    private ReviewTask restoreTask(ReviewTaskRecord record) {
        List<Long> fileIds = parseInitialFileIds(record.getInitialFileIds());
        List<ReviewRole> roles = record.getReviewRoles() == null || record.getReviewRoles().isBlank() ? List.of(ReviewRole.PCB)
                : java.util.Arrays.stream(record.getReviewRoles().split(",")).map(ReviewRole::valueOf).toList();
        List<TaskReviewerAssignment> reviewerAssignments = TaskReviewerAssignmentCodec.decode(record.getReviewerAssignments());
        return ReviewTask.restore(record.getId(), ReviewType.valueOf(record.getReviewType()), record.getTaskName(), record.getProjectNo(), record.getProjectName(), record.getDesignerEmployeeNo(),
                record.getDesignerName() == null || record.getDesignerName().isBlank() ? record.getDesignerEmployeeNo() : record.getDesignerName(),
                record.getDesignName(), record.getPcbType(), record.getExpectedCompletedDate() == null ? LocalDate.now() : record.getExpectedCompletedDate(),
                record.getExpertLeaderEmployeeNo() == null ? record.getDesignerEmployeeNo() : record.getExpertLeaderEmployeeNo(),
                record.getExpertLeaderName() == null || record.getExpertLeaderName().isBlank() ? record.getExpertLeaderEmployeeNo() : record.getExpertLeaderName(),
                roles, reviewerAssignments, record.getReviewDescription(), TaskStatus.valueOf(record.getStatus()), fileIds, record.reviewOptions());
    }

    private List<Long> parseInitialFileIds(String persistedFileIds) {
        if (persistedFileIds == null || persistedFileIds.isBlank()) {
            return List.of();
        }
        return java.util.Arrays.stream(persistedFileIds.split(",")).map(Long::valueOf).toList();
    }

    /**
     * 提交 PCB 任务时只启动 PCB、EMC 两类专家；工艺和结构专家必须等待相应节点开启。
     * 原理图任务先进入互检单分配，因此提交时不激活专家。
     */
    private void activateReviewersAtTaskSubmission(ReviewTask task) {
        replaceActiveReviewerEmployeeNos(task.id(), reviewerEmployeeNosToActivateAtSubmission(task));
    }

    private List<String> reviewerEmployeeNosToActivateAtSubmission(ReviewTask task) {
        if (task.workflowReviewType() != ReviewType.PCB) {
            return List.of();
        }
        List<String> employeeNos = task.reviewerAssignments().stream()
                .filter(assignment -> assignment.reviewRole() == ReviewRole.PCB
                        || assignment.reviewRole() == ReviewRole.EMC || assignment.reviewRole()==ReviewRole.HARDWARE)
                .flatMap(assignment -> assignment.reviewerEmployeeNos().stream())
                .distinct()
                .toList();
        // 兼容没有角色—人员映射的旧任务。
        return employeeNos.isEmpty() && task.expertLeaderEmployeeNo() != null ? List.of(task.expertLeaderEmployeeNo()) : employeeNos;
    }

    private void replaceActiveReviewerEmployeeNos(long taskId, List<String> reviewerEmployeeNos) {
        ReviewTaskRecord update = new ReviewTaskRecord();
        update.setId(taskId);
        update.setAssignedReviewerEmployeeNos(TaskReviewerAssignmentCodec.encodeReviewerEmployeeNos(reviewerEmployeeNos));
        if (taskMapper.updateAssignedReviewerEmployeeNos(update) != 1) {
            throw new BusinessException(ErrorCode.RESOURCE_NOT_FOUND, "任务不存在");
        }
    }

    /** 将允许编辑的表单字段复制到已有草稿记录，当前待办人员始终清空。 */
    private void copyDraftTaskDetails(ReviewTask task, ReviewTaskRecord target) {
        target.setReviewType(task.reviewType().name());
        target.setEcnReviewType(task.reviewOptions().ecnReviewType() == null ? null : task.reviewOptions().ecnReviewType().name());
        target.setChangeReason(task.reviewOptions().changeReason());
        target.setCcEmployeeNos(TaskReviewerAssignmentCodec.encodeCcRecipients(task.reviewOptions().ccRecipients()));
        target.setTaskName(task.taskName());
        target.setProjectNo(task.projectNo());
        target.setProjectName(task.projectName());
        target.setDesignerName(task.designerName());
        target.setDesignName(task.designName());
        target.setPcbType(task.pcbType());
        target.setExpectedCompletedDate(task.expectedCompletedDate());
        target.setExpertLeaderEmployeeNo(task.expertLeaderEmployeeNo());
        target.setExpertLeaderName(task.expertLeaderName());
        target.setReviewRoles(task.reviewRoles().stream().map(Enum::name).collect(Collectors.joining(",")));
        target.setReviewerAssignments(TaskReviewerAssignmentCodec.encode(task.reviewerAssignments()));
        target.setAssignedReviewerEmployeeNos("");
        target.setReviewDescription(task.reviewDescription());
    }
}
