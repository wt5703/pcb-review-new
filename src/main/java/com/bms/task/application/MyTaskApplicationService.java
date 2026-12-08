package com.bms.task.application;

import com.bms.task.infrastructure.TaskAssignmentAccessMapper;
import com.bms.identity.domain.SystemRole;
import com.bms.review.infrastructure.ReviewOpinionMapper;
import com.bms.review.infrastructure.ReviewSubmissionRecord;
import com.bms.review.infrastructure.TaskSubmissionRecord;
import com.bms.review.application.ReviewerWhitelistApplicationService;
import com.bms.task.domain.MyTaskAction;
import com.bms.task.domain.ReviewType;
import com.bms.task.domain.TaskReviewerAssignmentCodec;
import com.bms.task.domain.TaskStatus;
import com.bms.task.infrastructure.ReviewTaskMapper;
import com.bms.task.infrastructure.ReviewTaskRecord;
import com.bms.review.domain.ReviewRole;
import com.bms.review.domain.ExpertReviewAssignments;
import com.fasterxml.jackson.annotation.JsonFormat;
import io.swagger.v3.oas.annotations.media.Schema;
import org.springframework.stereotype.Service;

import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * @author 王涛
 * @date 2026-09-14
 * @description 计算“我的任务”待办清单，只返回当前节点需要用户评审、提交流程、答复、确认、分配或结束的任务；互检单和硬件专家分配待办按用户中心系统角色归属。
 */
@Service
public class MyTaskApplicationService {
    private final TaskStatusViewService statusViews;
    private final com.bms.workflow.application.StructureWorkflowApplicationService branches;

    private final ReviewTaskMapper taskMapper;
    private final TaskAssignmentAccessMapper assignmentAccessMapper;
    private final ReviewOpinionMapper opinionMapper;
    private final ReviewerWhitelistApplicationService reviewerWhitelistApplicationService;

    public MyTaskApplicationService(ReviewTaskMapper taskMapper, TaskAssignmentAccessMapper assignmentAccessMapper,
                                    ReviewOpinionMapper opinionMapper,
                                    ReviewerWhitelistApplicationService reviewerWhitelistApplicationService) {
        this(taskMapper, assignmentAccessMapper, opinionMapper, reviewerWhitelistApplicationService, null, null);
    }

    @org.springframework.beans.factory.annotation.Autowired
    public MyTaskApplicationService(ReviewTaskMapper taskMapper, TaskAssignmentAccessMapper assignmentAccessMapper,
                                    ReviewOpinionMapper opinionMapper,
                                    ReviewerWhitelistApplicationService reviewerWhitelistApplicationService,
                                    TaskStatusViewService statusViews,
                                    com.bms.workflow.application.StructureWorkflowApplicationService branches) {
        this.taskMapper = taskMapper;
        this.assignmentAccessMapper = assignmentAccessMapper;
        this.opinionMapper = opinionMapper;
        this.reviewerWhitelistApplicationService = reviewerWhitelistApplicationService;
        this.statusViews = statusViews;
        this.branches = branches;
    }

    public List<MyTaskView> list(String operatorEmployeeNo) {
        Set<Long> pendingReplyTaskIds = Set.copyOf(opinionMapper.findPendingReplyTaskIdsForDesignerEmployeeNo(operatorEmployeeNo));
        Set<Long> pendingConfirmationTaskIds = Set.copyOf(opinionMapper.findPendingConfirmationTaskIdsForRaiserEmployeeNo(operatorEmployeeNo));
        Map<Long, EnumSet<MyTaskAction>> actions = new HashMap<>();
        List<ReviewTaskRecord> unfinishedTasks = taskMapper.findAllUnfinished();
        Map<Long, List<ReviewSubmissionRecord>> submissionsByTask = loadSubmissions(unfinishedTasks);
        Map<String, ReviewerWhitelistApplicationService.ReviewerProfile> reviewerProfiles = reviewerWhitelistApplicationService.findReviewerProfilesByEmployeeNos(
                unfinishedTasks.stream()
                        .flatMap(task -> java.util.stream.Stream.of(
                                TaskReviewerAssignmentCodec.decode(task.getReviewerAssignments()).stream()
                                        .flatMap(assignment -> assignment.reviewerEmployeeNos().stream()),
                                TaskReviewerAssignmentCodec.decodeReviewerEmployeeNos(task.getMutualCheckReviewerEmployeeNos()).stream(),
                                java.util.stream.Stream.ofNullable(task.getStructureMutualCheckReviewerEmployeeNo())).flatMap(stream -> stream))
                        .distinct()
                        .toList());
        for (ReviewTaskRecord task : unfinishedTasks) {
            EnumSet<MyTaskAction> taskActions = EnumSet.noneOf(MyTaskAction.class);
            if (branches != null && branches.restartingRole(task) != null) {
                if (operatorEmployeeNo.equals(task.getDesignerEmployeeNo())) {
                    actions.put(task.getId(), EnumSet.of(MyTaskAction.UPLOAD_FILE, MyTaskAction.SUBMIT_WORKFLOW));
                }
                continue;
            }
            if (isReviewingStatus(task) && assignmentAccessMapper.isCurrentTaskProcessor(task.getId(), operatorEmployeeNo)
                    && hasPendingReview(task, operatorEmployeeNo, submissionsByTask.getOrDefault(task.getId(), List.of()))) {
                taskActions.add(MyTaskAction.REVIEW);
            }
            if (TaskStatus.PENDING_INITIATION.name().equals(task.getStatus())) {
                if (operatorEmployeeNo.equals(task.getDesignerEmployeeNo())) {
                    actions.put(task.getId(), EnumSet.of(MyTaskAction.INITIATE_TASK));
                }
                continue;
            }
            if (pendingReplyTaskIds.contains(task.getId())) {
                taskActions.add(MyTaskAction.REPLY_OPINION);
            }
            if (pendingConfirmationTaskIds.contains(task.getId())) {
                taskActions.add(MyTaskAction.CONFIRM_OPINION);
            }
            addDesignerWorkflowSubmissionAction(task, operatorEmployeeNo, taskActions, submissionsByTask.getOrDefault(task.getId(), List.of()));
            addManagementAction(task, operatorEmployeeNo, taskActions);
            if (task.usesPcbBranches() && TaskStatus.PCB_PROCESS_STRUCTURE_REVIEWING.name().equals(task.getStatus())) {
                taskActions.remove(MyTaskAction.REVIEW);
                taskActions.addAll(branches.actions(task, operatorEmployeeNo));
            }
            if (!taskActions.isEmpty()) {
                actions.put(task.getId(), taskActions);
            }
        }
        return unfinishedTasks.stream().filter(task -> actions.containsKey(task.getId()))
                .map(task -> toView(task, actions.get(task.getId()), reviewerProfiles)).toList();
    }

    private boolean hasPendingReview(ReviewTaskRecord task, String employeeNo, List<ReviewSubmissionRecord> submissions) {
        TaskStatus stage = TaskStatus.valueOf(task.getStatus());
        if (stage == TaskStatus.PCB_EXPERT_REVIEWING || stage == TaskStatus.SCHEMATIC_REVIEWING) {
            return ExpertReviewAssignments.roles(task, employeeNo).stream()
                    .anyMatch(role -> submissions.stream().noneMatch(s -> s.matches(stage, role, employeeNo)));
        }
        return submissions.stream().noneMatch(s -> s.reviewStage() == stage && employeeNo.equals(s.reviewerEmployeeNo()));
    }

    /** 一次性加载当前未完成任务的评审完成记录，避免工作台逐任务查询。 */
    private Map<Long, List<ReviewSubmissionRecord>> loadSubmissions(List<ReviewTaskRecord> tasks) {
        if (tasks == null || tasks.isEmpty()) return Map.of();
        List<Long> taskIds = tasks.stream().map(ReviewTaskRecord::getId).toList();
        List<TaskSubmissionRecord> records = opinionMapper.findSubmissionsByTaskIds(taskIds);
        if (records == null) {
            // 兼容旧 Mapper 实现及单元测试替身，批量接口不可用时回退原查询方式。
            return tasks.stream().collect(Collectors.toMap(ReviewTaskRecord::getId,
                    task -> opinionMapper.findSubmissionsByTaskId(task.getId()), (left, right) -> left));
        }
        return records.stream().collect(Collectors.groupingBy(TaskSubmissionRecord::taskId,
                Collectors.mapping(TaskSubmissionRecord::submission, Collectors.toList())));
    }

    /** 先确定当前用户待办，再按与任务列表相同的条件过滤并分页，total 为过滤后的待办总数。 */
    public MyTaskPage list(String operatorEmployeeNo, TaskApplicationService.TaskQuery query) {
        var filter = (query == null ? TaskApplicationService.TaskQuery.defaultQuery() : query).normalized();
        List<MyTaskView> matching = list(operatorEmployeeNo).stream()
                .filter(task -> contains(task.taskName(), filter.taskName())
                        && contains(task.projectNo(), filter.projectNo()) && contains(task.projectName(), filter.projectName())
                        && (filter.designerEmployeeNo() == null || filter.designerEmployeeNo().equals(task.designerEmployeeNo()))
                        && (filter.reviewType() == null || filter.reviewType() == task.reviewType())
                        && (filter.statuses().isEmpty() || filter.statuses().contains(task.status())))
                .toList();
        long offset = (long) (filter.pageNum() - 1) * filter.pageSize();
        return new MyTaskPage(matching.size(), filter.pageNum(), filter.pageSize(),
                matching.stream().skip(offset).limit(filter.pageSize()).toList());
    }

    private boolean contains(String text, String filter) {
        return filter == null || text != null && text.toLowerCase(java.util.Locale.ROOT).contains(filter.toLowerCase(java.util.Locale.ROOT));
    }

    public record MyTaskPage(long total, int pageNum, int pageSize, List<MyTaskView> items) { }

    /** 人员被指派为流程处理人不等于需要填写评审意见；分配节点只显示“分配评审人”操作。 */
    private boolean isReviewingStatus(ReviewTaskRecord task) {
        return switch (TaskStatus.valueOf(task.getStatus())) {
            case PCB_EXPERT_REVIEWING, PCB_PROCESS_STRUCTURE_REVIEWING,
                    MUTUAL_CHECK_REVIEWING, SCHEMATIC_REVIEWING -> true;
            default -> false;
        };
    }

    /**
     * 工作台卡片统计复用“我的待办”的任务范围，保证统计数字与待办列表一致。
     * 本月已结束以任务最终状态写入时间为准，并只统计当前设计者创建的任务。
     */
    public WorkbenchTaskStatistics statistics(String operatorEmployeeNo) {
        List<MyTaskView> myTasks = list(operatorEmployeeNo);
        int reviewingTaskCount = (int) myTasks.stream()
                .filter(task -> task.actions().contains(MyTaskAction.REVIEW))
                .count();
        int pendingReplyTaskCount = (int) myTasks.stream()
                .filter(task -> task.actions().contains(MyTaskAction.REPLY_OPINION))
                .count();
        int pendingConfirmationTaskCount = (int) myTasks.stream()
                .filter(task -> task.actions().contains(MyTaskAction.CONFIRM_OPINION))
                .count();
        LocalDate firstDayOfMonth = LocalDate.now().withDayOfMonth(1);
        long finishedThisMonthCount = taskMapper.countFinishedByDesignerEmployeeNoInPeriod(operatorEmployeeNo,
                firstDayOfMonth.atStartOfDay(), firstDayOfMonth.plusMonths(1).atStartOfDay());
        return new WorkbenchTaskStatistics(myTasks.size(), reviewingTaskCount, pendingReplyTaskCount,
                pendingConfirmationTaskCount, finishedThisMonthCount);
    }

    private MyTaskView toView(ReviewTaskRecord task, EnumSet<MyTaskAction> actions,
                              Map<String, ReviewerWhitelistApplicationService.ReviewerProfile> reviewerProfiles) {
        return MyTaskView.from(task,
                reviewerWhitelistApplicationService.findDisplayNameOrDefault(task.getDesignerEmployeeNo(), task.getDesignerName()),
                reviewerWhitelistApplicationService.findDisplayNameOrDefault(task.getExpertLeaderEmployeeNo(), task.getExpertLeaderName()),
                TaskReviewerAssignmentCodec.decode(task.getReviewerAssignments()).stream()
                        .map(assignment -> TaskApplicationService.ReviewerAssignmentView.from(assignment, reviewerProfiles))
                        .toList(), toMutualCheckReviewers(task, reviewerProfiles), actions, statusViews == null ? List.of() : statusViews.forTask(task));
    }

    /** 与任务列表保持一致：互检单人员返回工号、姓名和部门。 */
    private List<TaskApplicationService.MutualCheckReviewerView> toMutualCheckReviewers(ReviewTaskRecord task,
                                                                                          Map<String, ReviewerWhitelistApplicationService.ReviewerProfile> reviewerProfiles) {
        Map<String, ReviewerWhitelistApplicationService.ReviewerProfile> profiles = reviewerProfiles == null ? Map.of() : reviewerProfiles;
        List<TaskApplicationService.MutualCheckReviewerView> result = new java.util.ArrayList<>();
        TaskReviewerAssignmentCodec.decodeReviewerEmployeeNos(task.getMutualCheckReviewerEmployeeNos()).forEach(employeeNo -> {
            ReviewerWhitelistApplicationService.ReviewerProfile profile = profiles.get(employeeNo);
            result.add(new TaskApplicationService.MutualCheckReviewerView("MUTUAL_CHECK", employeeNo,
                    profile == null ? employeeNo : profile.reviewerName(), profile == null ? null : profile.deptName()));
        });
        String structureEmployeeNo = task.getStructureMutualCheckReviewerEmployeeNo();
        if (structureEmployeeNo != null && !structureEmployeeNo.isBlank()) {
            ReviewerWhitelistApplicationService.ReviewerProfile profile = profiles.get(structureEmployeeNo);
            result.add(new TaskApplicationService.MutualCheckReviewerView("STRUCTURE", structureEmployeeNo,
                    profile == null ? structureEmployeeNo : profile.reviewerName(), profile == null ? null : profile.deptName()));
        }
        return List.copyOf(result);
    }

    /** PCB、原理图的指定评审阶段均由设计者继续提交对应的流程动作。 */
    private void addDesignerWorkflowSubmissionAction(ReviewTaskRecord task, String operatorEmployeeNo,
                                                     EnumSet<MyTaskAction> actions, List<ReviewSubmissionRecord> submissions) {
        if (!operatorEmployeeNo.equals(task.getDesignerEmployeeNo())) {
            return;
        }
        TaskStatus status = TaskStatus.valueOf(task.getStatus());
        if (task.isReturnedToMutualCheck()) {
            ReviewRole role = task.workflowReviewType() == ReviewType.PCB ? ReviewRole.PCB : ReviewRole.HARDWARE;
            if (TaskReviewerAssignmentCodec.decodeReviewerEmployeeNos(task.getMutualCheckReviewerEmployeeNos()).stream()
                    .anyMatch(reviewer -> submissions.stream().noneMatch(s -> s.matches(status, role, reviewer)))) return;
        }
        if ((task.workflowReviewType() == ReviewType.SCHEMATIC
                && (status == TaskStatus.MUTUAL_CHECK_REVIEWING || status == TaskStatus.SCHEMATIC_REVIEWING))
                || (task.workflowReviewType() == ReviewType.PCB
                && (status == TaskStatus.PCB_EXPERT_REVIEWING || status == TaskStatus.PCB_PROCESS_STRUCTURE_REVIEWING && !task.usesPcbBranches()
                || status==TaskStatus.MUTUAL_CHECK_REVIEWING))) {
            actions.add(MyTaskAction.SUBMIT_WORKFLOW);
        }
    }

    private void addManagementAction(ReviewTaskRecord task, String operatorEmployeeNo, EnumSet<MyTaskAction> actions) {
        TaskStatus status = TaskStatus.valueOf(task.getStatus());
        if (isMutualCheckAssignmentOwner(task, operatorEmployeeNo)
                || isHardwareExpertAssignmentOwner(task, operatorEmployeeNo)) {
            actions.add(MyTaskAction.ASSIGN_REVIEWERS);
        }
        if (status == TaskStatus.PENDING_FINISH && isPendingFinishApprover(task, operatorEmployeeNo)) {
            actions.add(MyTaskAction.FINISH_TASK);
        }
    }

    private boolean isPendingFinishApprover(ReviewTaskRecord task, String employeeNo) {
        List<String> active = TaskReviewerAssignmentCodec.decodeReviewerEmployeeNos(task.getAssignedReviewerEmployeeNos());
        if (task.isFinishApprovalInitialized() || !active.isEmpty()) {
            return active.contains(employeeNo);
        }
        // 兼容尚未写入确认人快照的历史待结束任务。
        if (reviewerWhitelistApplicationService.hasSystemRole(employeeNo, SystemRole.HARDWARE_MANAGER)) {
            return true;
        }
        if (task.workflowReviewType() == ReviewType.PCB) {
            return reviewerWhitelistApplicationService.hasSystemRole(employeeNo, SystemRole.PCB_LEADER);
        }
        return employeeNo.equals(task.getExpertLeaderEmployeeNo())
                && reviewerWhitelistApplicationService.hasSystemRole(employeeNo, SystemRole.SCHEMATIC_LEADER);
    }

    private boolean isMutualCheckAssignmentOwner(ReviewTaskRecord task, String operatorEmployeeNo) {
        if (TaskStatus.valueOf(task.getStatus()) != TaskStatus.MUTUAL_CHECK_PENDING_ASSIGNMENT) {
            return false;
        }
        if (task.workflowReviewType() == ReviewType.PCB) {
            return reviewerWhitelistApplicationService.hasSystemRole(operatorEmployeeNo, SystemRole.PCB_LEADER);
        }
        return operatorEmployeeNo.equals(task.getExpertLeaderEmployeeNo())
                && reviewerWhitelistApplicationService.hasSystemRole(operatorEmployeeNo, SystemRole.SCHEMATIC_LEADER);
    }

    private boolean isHardwareExpertAssignmentOwner(ReviewTaskRecord task, String operatorEmployeeNo) {
        return task.workflowReviewType() == ReviewType.SCHEMATIC
                && TaskStatus.valueOf(task.getStatus()) == TaskStatus.SCHEMATIC_EXPERT_PENDING_ASSIGNMENT
                && reviewerWhitelistApplicationService.hasSystemRole(operatorEmployeeNo, SystemRole.HARDWARE_MANAGER);
    }

    public record MyTaskView(Long id, ReviewType reviewType, String taskName, String projectNo, String projectName, String designerEmployeeNo, String designerName,
                             String designName, String pcbType, LocalDate expectedCompletedDate, String expertLeaderEmployeeNo, String expertLeaderName,
                             List<ReviewRole> reviewRoles, List<TaskApplicationService.ReviewerAssignmentView> reviewerAssignments,
                             @Schema(description = "互检单实际分配人员，包含类别、工号、姓名和部门；MUTUAL_CHECK 表示普通互检单，STRUCTURE 表示结构互检单")
                             List<TaskApplicationService.MutualCheckReviewerView> mutualCheckReviewers,
                             @Schema(description = "评审描述，HTML 富文本字符串，原样返回保存的内容；未填写时可为空") String reviewDescription,
                             TaskStatus status, List<MyTaskAction> actions,
                             @Schema(description = "任务创建时间，格式 yyyy-MM-dd HH:mm:ss", example = "2026-10-19 15:30:00")
                             @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss") LocalDateTime createdTime,
                             @Schema(description = "设计者操作，与任务列表一致：WITHDRAW 撤回、TERMINATE 终止、NONE 无操作")
                             TaskApplicationService.DesignerAction designerAction,
                             @Schema(description = "ECN 复用的具体流程：PCB 或 SCHEMATIC") ReviewType ecnReviewType,
                             @Schema(description = "ECN 单选变更原因") String changeReason,
                             @Schema(description = "按评审角色分组的任务邮件抄送人员") List<TaskApplicationService.CcRecipientView> ccRecipients,
                             @Schema(description="与任务列表、详情一致的当前状态数组") List<TaskStatusView> statuses) {
        static MyTaskView from(ReviewTaskRecord record, String designerName, String expertLeaderName,
                               List<TaskApplicationService.ReviewerAssignmentView> reviewerAssignments,
                             List<TaskApplicationService.MutualCheckReviewerView> mutualCheckReviewers,
                             EnumSet<MyTaskAction> actions, List<TaskStatusView> statuses) {
            List<ReviewRole> reviewRoles = record.getReviewRoles() == null || record.getReviewRoles().isBlank() ? List.of()
                    : java.util.Arrays.stream(record.getReviewRoles().split(",")).map(ReviewRole::valueOf).toList();
            return new MyTaskView(record.getId(), ReviewType.valueOf(record.getReviewType()), record.getTaskName(), record.getProjectNo(), record.getProjectName(),
                    record.getDesignerEmployeeNo(), designerName, record.getDesignName(), record.getPcbType(), record.getExpectedCompletedDate(),
                    record.getExpertLeaderEmployeeNo(), expertLeaderName, reviewRoles, List.copyOf(reviewerAssignments),
                    List.copyOf(mutualCheckReviewers), record.getReviewDescription(), TaskStatus.valueOf(record.getStatus()),
                    List.copyOf(actions), record.getCreatedAt(), TaskApplicationService.DesignerAction.forStatus(
                    record.workflowReviewType(), TaskStatus.valueOf(record.getStatus()), record.isHasReviewOpinions()),
                    record.reviewOptions().ecnReviewType(), record.getChangeReason(), TaskApplicationService.CcRecipientView.from(record.reviewOptions()), statuses);
        }
    }

    public record WorkbenchTaskStatistics(int myTaskCount, int reviewingTaskCount, int pendingReplyTaskCount,
                                          int pendingConfirmationTaskCount, long finishedThisMonthCount) { }
}

