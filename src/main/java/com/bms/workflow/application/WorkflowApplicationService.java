package com.bms.workflow.application;

import com.bms.archive.application.TaskArchiveApplicationService;
import com.bms.common.BusinessException;
import com.bms.common.ErrorCode;
import com.bms.file.infrastructure.ReviewFileMapper;
import com.bms.file.domain.FileCategory;
import com.bms.identity.domain.SystemRole;
import com.bms.notification.infrastructure.OutboxEventMapper;
import com.bms.notification.infrastructure.OutboxEventRecord;
import com.bms.notification.application.ReviewMailNotificationApplicationService;
import com.bms.review.application.TaskCheckItemApplicationService;
import com.bms.review.application.ReviewerWhitelistApplicationService;
import com.bms.review.domain.OpinionStatus;
import com.bms.review.domain.ReviewCompletedEvent;
import com.bms.review.domain.ReviewRole;
import com.bms.review.infrastructure.ReviewOpinionMapper;
import com.bms.task.domain.ReviewType;
import com.bms.task.domain.TaskReviewerAssignment;
import com.bms.task.domain.TaskStatus;
import com.bms.task.infrastructure.TaskReviewerAssignmentCodec;
import com.bms.task.infrastructure.ReviewTaskMapper;
import com.bms.task.infrastructure.ReviewTaskRecord;
import com.bms.workflow.domain.WorkflowAction;
import com.bms.workflow.domain.WorkflowTransitionPlanner;
import com.bms.workflow.infrastructure.TaskFlowMapper;
import com.bms.workflow.infrastructure.TaskFlowRecord;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.LinkedHashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * @author 王涛
 * @date 2026-09-18
 * @description 编排 PCB 和原理图评审任务的阶段推进与最终结束，在同一事务内按流程动作校验对应意见来源、校验最新文件、冻结检查项快照并记录流程审计事件。
 */
@Service
public class WorkflowApplicationService {
    private final com.bms.workflow.application.StructureWorkflowApplicationService branches;

    private static final List<TaskStatus> PCB_FLOW = List.of(TaskStatus.PENDING_INITIATION,
            TaskStatus.PCB_EXPERT_REVIEWING, TaskStatus.PCB_PROCESS_STRUCTURE_REVIEWING,
            TaskStatus.MUTUAL_CHECK_PENDING_ASSIGNMENT, TaskStatus.MUTUAL_CHECK_REVIEWING, TaskStatus.PENDING_FINISH);
    private static final List<TaskStatus> SCHEMATIC_FLOW = List.of(TaskStatus.PENDING_INITIATION,
            TaskStatus.MUTUAL_CHECK_PENDING_ASSIGNMENT, TaskStatus.MUTUAL_CHECK_REVIEWING,
            TaskStatus.SCHEMATIC_EXPERT_PENDING_ASSIGNMENT, TaskStatus.SCHEMATIC_REVIEWING, TaskStatus.PENDING_FINISH);
    private static final Set<ReviewRole> SCHEMATIC_MANAGER_ASSIGNED_ROLES =
            Set.of(ReviewRole.HARDWARE);
    private final ReviewTaskMapper taskMapper;
    private final ReviewOpinionMapper opinionMapper;
    private final ReviewFileMapper fileMapper;
    private final TaskCheckItemApplicationService checkItemApplicationService;
    private final TaskFlowMapper flowMapper;
    private final OutboxEventMapper outboxEventMapper;
    private final TaskArchiveApplicationService taskArchiveApplicationService;
    private final ReviewerWhitelistApplicationService reviewerWhitelistApplicationService;
    private final ReviewMailNotificationApplicationService reviewMailNotificationApplicationService;
    private final WorkflowTransitionPlanner transitionPlanner = new WorkflowTransitionPlanner();

    /**
     * 注入任务、意见、文件和日志持久化组件，以及互检、归档、白名单与邮件服务。
     * 流程服务协调各模块完成一次状态变更。
     */
    public WorkflowApplicationService(ReviewTaskMapper taskMapper, ReviewOpinionMapper opinionMapper,
                                      ReviewFileMapper fileMapper, TaskCheckItemApplicationService checkItemApplicationService, TaskFlowMapper flowMapper,
                                      OutboxEventMapper outboxEventMapper,
                                      TaskArchiveApplicationService taskArchiveApplicationService,
                                      ReviewerWhitelistApplicationService reviewerWhitelistApplicationService,
                                      ReviewMailNotificationApplicationService reviewMailNotificationApplicationService) {
        this(taskMapper, opinionMapper, fileMapper, checkItemApplicationService, flowMapper, outboxEventMapper,
                taskArchiveApplicationService, reviewerWhitelistApplicationService, reviewMailNotificationApplicationService, null);
    }

    @org.springframework.beans.factory.annotation.Autowired
    public WorkflowApplicationService(ReviewTaskMapper taskMapper, ReviewOpinionMapper opinionMapper,
                                      ReviewFileMapper fileMapper, TaskCheckItemApplicationService checkItemApplicationService, TaskFlowMapper flowMapper,
                                      OutboxEventMapper outboxEventMapper,
                                      TaskArchiveApplicationService taskArchiveApplicationService,
                                      ReviewerWhitelistApplicationService reviewerWhitelistApplicationService,
                                      ReviewMailNotificationApplicationService reviewMailNotificationApplicationService,
                                      com.bms.workflow.application.StructureWorkflowApplicationService branches) {
        this.branches = branches;
        this.taskMapper = taskMapper;
        this.opinionMapper = opinionMapper;
        this.fileMapper = fileMapper;
        this.checkItemApplicationService = checkItemApplicationService;
        this.flowMapper = flowMapper;
        this.outboxEventMapper = outboxEventMapper;
        this.taskArchiveApplicationService = taskArchiveApplicationService;
        this.reviewerWhitelistApplicationService = reviewerWhitelistApplicationService;
        this.reviewMailNotificationApplicationService = reviewMailNotificationApplicationService;
    }

    /**
     * 推进任务主流程。
     * <p>前端不传流程动作；本方法先锁定任务并读取当前状态，随后由后端根据任务类型、评审角色和当前节点推导动作，
     * 再执行流程校验、状态变更、待办更新、流转日志和后置通知。</p>
     * <p>评审文件由文件接口提前上传，本方法只在流程校验阶段检查当前节点所需文件是否已存在。</p>
     */
    @Transactional
    public WorkflowView transition(long taskId, TransitionBatchCommand command, String operatorEmployeeNo) {
        taskMapper.lockById(taskId);
        if (command == null) throw new BusinessException(ErrorCode.VALIDATION_ERROR, "流程动作不能为空");
        ReviewTaskRecord task = requireTask(taskId);
        WorkflowAction flowAction = resolveAction(task, command, operatorEmployeeNo);
        TransitionCommand resolvedCommand = new TransitionCommand(flowAction, command.comment(),
                resolveReviewerEmployeeNos(flowAction, command.reviewerEmployeeNos()), command.reviewerAssignments());
        // 将后端推导出的动作和前端传入的业务参数合并成内部流转命令。
        // prepareTransition 只负责校验并生成不可变的流转上下文，不直接修改任务状态。
        TransitionContext context = prepareTransition(taskId, resolvedCommand, operatorEmployeeNo);
        // 持久化任务状态、当前待办人员、分支状态和流转日志；这些操作与主流程推进处于同一事务。
        persistTransition(context);
        // 根据推进结果登记邮件、归档和状态变更事件，不再重复执行状态校验。
        executePostTransition(context);
        return context.toView();
    }

    /** 返回流程分配使用的专家白名单；原理图任务由硬件部开发经理在互检结束后分配硬件专家。 */
    public List<ReviewerWhitelistApplicationService.AssignableReviewerView> listAssignableReviewers(ReviewType reviewType) {
        if (reviewType == null || reviewType == ReviewType.ECN) throw new IllegalArgumentException("请选择 PCB 或原理图具体流程");
        List<ReviewRole> roles = reviewType == ReviewType.PCB
                ? List.of(ReviewRole.HARDWARE, ReviewRole.EMC, ReviewRole.PCB)
                : List.of(ReviewRole.HARDWARE);
        return reviewerWhitelistApplicationService.listAssignableUsers(roles);
    }

    /** 五类互检共用对应专业的专家白名单，与任务类型、ECN 流程无关。 */
    public List<ReviewerWhitelistApplicationService.AssignableReviewerView> listMutualCheckReviewers(ReviewRole reviewRole) {
        if (reviewRole == null || !ReviewRole.DESIGN_REVIEW_ROLES.contains(reviewRole)) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "请选择设计评审专业");
        }
        return reviewerWhitelistApplicationService.listAssignableUsers(List.of(reviewRole));
    }

    /** 根据任务完整上下文推导主流程动作。 */
    private WorkflowAction resolveAction(ReviewTaskRecord task, TransitionBatchCommand command, String operatorEmployeeNo) {
        TaskStatus status = TaskStatus.valueOf(task.getStatus());
        if (status == TaskStatus.PCB_PROCESS_STRUCTURE_REVIEWING) {
            requireDesignerTransition(task, true, TaskStatus.MUTUAL_CHECK_PENDING_ASSIGNMENT, operatorEmployeeNo);
        }
        if (status == TaskStatus.MUTUAL_CHECK_REVIEWING && task.workflowReviewType() == ReviewType.SCHEMATIC
                && hasReviewRole(task, ReviewRole.EMC) && !hasReviewRole(task, ReviewRole.HARDWARE))
            return WorkflowAction.START_SCHEMATIC_EMC_REVIEW;
        return transitionPlanner.plan(status, task.workflowReviewType(),
                hasReviewRole(task, ReviewRole.PROCESS) || hasReviewRole(task, ReviewRole.STRUCTURE));
    }

    /** 判断任务是否配置了指定评审角色，供流程前置文件校验复用。 */
    private boolean hasReviewRole(ReviewTaskRecord task, ReviewRole role) {
        return task.getReviewRoles() != null && java.util.Arrays.stream(task.getReviewRoles().split(","))
                .map(String::trim).anyMatch(role.name()::equals);
    }

    /** 互检分配时解析前端传入的工号并去重。 */
    private List<String> resolveReviewerEmployeeNos(WorkflowAction action, List<String> employeeNos) {
        if (employeeNos == null || employeeNos.isEmpty()) return List.of();
        if (action != WorkflowAction.START_PCB_MATUAL_REVIEW && action != WorkflowAction.START_SCHEMATIC_MATUAL_REVIEW) return employeeNos;
        return reviewerWhitelistApplicationService.findPeopleByEmployeeNos(employeeNos).stream()
                .map(ReviewerWhitelistApplicationService.WhitelistPersonView::employeeNo).toList();
    }


    /**
     * 设计者撤回本人尚未产生实际评审意见的任务。
     * PCB 须处于专家评审，原理图须处于互检单待分配。
     * 撤回后进入待发起、清空待办并记录原因，无意见确认记录不计为实际意见。
     */
    @Transactional
    public WorkflowView withdraw(long taskId, String reason, String operatorEmployeeNo) {
        ReviewTaskRecord task = requireTaskForControl(taskId, reason);
        TaskStatus status = TaskStatus.valueOf(task.getStatus());
        requireDesignerTransition(task, status.canWithdraw(task.workflowReviewType(), false),
                TaskStatus.PENDING_INITIATION, operatorEmployeeNo);
        if (opinionMapper.findByTaskId(taskId).stream().anyMatch(opinion -> !opinion.isNoOpinion())) {
            throw new BusinessException(ErrorCode.TASK_STATUS_CONFLICT, "任务已产生评审意见，不能撤回");
        }
        return persistTaskControl(task, WorkflowAction.WITHDRAW, TaskStatus.PENDING_INITIATION, reason, operatorEmployeeNo, List.of());
    }

    /**
     * 校验本人身份、任务状态和原因后终止任务。
     * 终止会清空当前待办，并在流转日志中记录操作人及原因。
     */
    @Transactional
    public WorkflowView terminate(long taskId, String reason, String operatorEmployeeNo) {
        ReviewTaskRecord task = requireTaskForControl(taskId, reason);
        requireDesignerTransition(task, true, TaskStatus.TERMINATED, operatorEmployeeNo);
        return persistTaskControl(task, WorkflowAction.TERMINATE, TaskStatus.TERMINATED, reason, operatorEmployeeNo, List.of());
    }

    /**
     * 按任务类型和当前节点退回，重建待办并保留原有文件、意见和历史日志。
     */
    private ReviewRole resolveReturnBranch(ReviewTaskRecord task, String operator, ReviewRole explicitRole, Boolean legacyStructureReturn) {
        if (explicitRole != null) {
            if (explicitRole != ReviewRole.PROCESS && explicitRole != ReviewRole.STRUCTURE) {
                throw new BusinessException(ErrorCode.VALIDATION_ERROR, "退回分支只能是工艺或结构");
            }
            return explicitRole;
        }
        if (legacyStructureReturn != null) {
            return legacyStructureReturn ? ReviewRole.STRUCTURE : ReviewRole.PROCESS;
        }
        var structure = branches.find(task.getId(), "STRUCTURE");
        boolean structuralParticipant = structure != null && (operator.equals(structure.getEngineerEmployeeNo())
                || operator.equals(structure.getLeaderEmployeeNo()) || operator.equals(structure.getReviewerEmployeeNo()));
        List<ReviewRole> candidates = List.of(ReviewRole.PROCESS, ReviewRole.STRUCTURE).stream()
                .filter(role -> branches.selected(task, role))
                .filter(role -> branches.assigned(task, role).contains(operator)
                        || role == ReviewRole.STRUCTURE && structuralParticipant)
                .toList();
        if (candidates.size() != 1) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "无法唯一确定退回分支，请指定 reviewRole 为 PROCESS 或 STRUCTURE");
        }
        return candidates.get(0);
    }

    @Transactional
    public WorkflowView returnTo(long taskId, TaskStatus target, String reason, String operatorEmployeeNo) {
        return returnTo(taskId, target, reason, null, operatorEmployeeNo);
    }

    @Transactional
    public WorkflowView returnTo(long taskId, TaskStatus target, String reason, Boolean structureReturn, String operatorEmployeeNo) {
        return returnTo(taskId, target, reason, structureReturn, operatorEmployeeNo, null);
    }

    @Transactional
    public WorkflowView returnTo(long taskId, TaskStatus target, String reason, Boolean structureReturn,
                                 String operatorEmployeeNo, ReviewRole reviewRole) {
        ReviewTaskRecord task = requireTaskForControl(taskId, reason);
        requireReturnPermission(task, operatorEmployeeNo);
        if (target == null) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "请选择退回节点");
        }
        if (!returnTargets(task).contains(target)) {
            throw new BusinessException(ErrorCode.TASK_STATUS_CONFLICT, "当前阶段不支持退回至所选节点");
        }
        if (target == TaskStatus.PCB_EXPERT_REVIEWING) {
            ReviewRole role = resolveReturnBranch(task, operatorEmployeeNo, reviewRole, structureReturn);
            String current = branches.prepareSelectiveReturn(task, role);
            return persistTaskControl(task, WorkflowAction.RETURN, target, reason, operatorEmployeeNo,
                    List.of(task.getDesignerEmployeeNo()), role, current);
        }
        if (Boolean.TRUE.equals(structureReturn)) throw new BusinessException(ErrorCode.VALIDATION_ERROR, "仅工艺结构评审阶段支持结构分支退回");
        if (target == TaskStatus.MUTUAL_CHECK_REVIEWING || target == TaskStatus.PENDING_INITIATION && task.workflowReviewType() == ReviewType.SCHEMATIC) {
            checkItemApplicationService.resetMutualReview(taskId);
        }
        if (target == TaskStatus.PENDING_INITIATION) task.setMutualCheckReviewerEmployeeNos("");
        List<String> next = reviewersForReturn(task, target);
        if (target == TaskStatus.SCHEMATIC_REVIEWING) {
            var people = new LinkedHashSet<>(next);
            people.add(task.getDesignerEmployeeNo());
            next = List.copyOf(people);
        }
        String current = null;
        if (TaskStatus.PCB_EXPERT_REVIEWING.name().equals(task.getStatus())
                || TaskStatus.SCHEMATIC_REVIEWING.name().equals(task.getStatus())) {
            var roles = TaskReviewerAssignmentCodec.decode(task.getReviewerAssignments()).stream()
                    .filter(a -> List.of(ReviewRole.HARDWARE, ReviewRole.PCB, ReviewRole.EMC).contains(a.reviewRole()))
                    .filter(a -> a.reviewerEmployeeNos().contains(operatorEmployeeNo)).map(TaskReviewerAssignment::reviewRole)
                    .distinct().toList();
            if (reviewRole != null && !roles.contains(reviewRole) || roles.size() > 1 && reviewRole == null)
                throw new BusinessException(ErrorCode.VALIDATION_ERROR, "请选择本人本次退回的评审专业");
            current = reviewRole != null ? reviewRole.displayName() : roles.isEmpty() ? "任务退回" : roles.get(0).displayName();
        }
        return persistTaskControl(task, WorkflowAction.RETURN, target, reason, operatorEmployeeNo, next, null, current);
    }

    /** 管理员专用：允许将已完成任务退回到当前评审流程的前序节点。 */
    @Transactional
    public WorkflowView adminReturnTo(long taskId, TaskStatus target, String reason, String operatorEmployeeNo) {
        if (!reviewerWhitelistApplicationService.hasSystemRole(operatorEmployeeNo, SystemRole.ADMIN)) {
            throw new BusinessException(ErrorCode.FORBIDDEN, "仅 ADMIN 角色可以编辑或退回已完成流程");
        }
        if (reason == null || reason.isBlank() || reason.length() > 2000) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "操作原因必填且不能超过 2000 字符");
        }
        taskMapper.lockById(taskId);
        ReviewTaskRecord task = requireTask(taskId);
        if (TaskStatus.valueOf(task.getStatus()) != TaskStatus.FINISHED) {
            throw new BusinessException(ErrorCode.TASK_STATUS_CONFLICT, "仅已完成任务支持管理员退回");
        }
        if (target == null || !adminReturnTargets(task).contains(target)) {
            throw new BusinessException(ErrorCode.TASK_STATUS_CONFLICT, "仅可退回当前评审流程中的前序节点");
        }
        return persistTaskControl(task, WorkflowAction.RETURN, target, reason, operatorEmployeeNo, reviewersForReturn(task, target));
    }

    /**
     * 按流程先后返回当前操作者可以选择的退回目标。
     * 查询和执行退回复用同一套权限及节点规则。
     */
    public List<TaskStatus> listReturnTargets(long taskId, String operatorEmployeeNo) {
        ReviewTaskRecord task = requireTask(taskId);
        List<TaskStatus> targets = returnTargets(task);
        if (!targets.isEmpty()) requireReturnPermission(task, operatorEmployeeNo);
        return targets;
    }

    private List<TaskStatus> returnTargets(ReviewTaskRecord task) {
        return transitionPlanner.returnTargets(TaskStatus.valueOf(task.getStatus()), task.workflowReviewType());
    }

    private ReviewRole restartingRole(ReviewTaskRecord task) {
        return branches == null ? null : branches.restartingRole(task);
    }

    /** 记录当前轮次最后一位专家或互检人确认后的业务节点。 */
    @org.springframework.context.event.EventListener
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY)
    public void onReviewCompleted(ReviewCompletedEvent event) {
        ReviewTaskRecord task = requireTask(event.taskId());
        TaskStatus stage = TaskStatus.valueOf(task.getStatus());
        boolean mutual = stage == TaskStatus.MUTUAL_CHECK_REVIEWING;
        if (!mutual && stage != TaskStatus.PCB_EXPERT_REVIEWING && stage != TaskStatus.SCHEMATIC_REVIEWING) return;

        var record = new TaskFlowRecord();
        record.setId(flowMapper.nextId());
        record.setTaskId(task.getId());
        record.setAction(mutual ? "MUTUAL_REVIEW_COMPLETED" : "EXPERT_REVIEW_COMPLETED");
        record.setOperateEmployeeNo(event.reviewerEmployeeNo());
        record.setFromStatus(stage.name());
        record.setToStatus(stage.name());
        record.setComment(event.comment());
        var pending = reviewNodes(task, stage);
        WorkflowRecordTargets.snapshot(record, mutual ? mutualName(task) : event.reviewRole().displayName(),
                "评审通过", pending);
        flowMapper.insert(record);
    }

    /**
     * 管理员退回仅适用于已结束任务，候选为该流程的全部前序节点。
     */
    private List<TaskStatus> adminReturnTargets(ReviewTaskRecord task) {
        List<TaskStatus> flow = task.workflowReviewType() == ReviewType.PCB ? PCB_FLOW : SCHEMATIC_FLOW;
        return flow.stream()
                .filter(s->s!=TaskStatus.PCB_PROCESS_STRUCTURE_REVIEWING
                        || branches.selected(task,ReviewRole.PROCESS) || branches.selected(task,ReviewRole.STRUCTURE)).toList();
    }

    /**
     * 撤回、终止和退回的公共前置校验。
     * 原因必填且最多 2000 字符，校验后锁定并读取任务，拒绝继续操作已结束或已终止的任务。
     */
    private ReviewTaskRecord requireTaskForControl(long taskId, String reason) {
        if (reason == null || reason.isBlank() || reason.length() > 2000) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "操作原因必填且不能超过 2000 字符");
        }
        taskMapper.lockById(taskId);
        ReviewTaskRecord task = requireTask(taskId);
        if (TaskStatus.isClosed(task.getStatus())) {
            throw new BusinessException(ErrorCode.TASK_STATUS_CONFLICT, "已结束或已终止的任务不允许流转");
        }
        return task;
    }

    /**
     * 校验操作人能否退回。
     * 任务已分配的专家、互检人员、当前处理人，以及硬件部开发经理、原理图组长和 PCB 组长可以操作。
     */
    private void requireReturnPermission(ReviewTaskRecord task, String operatorEmployeeNo) {
        boolean assignedReviewer = TaskReviewerAssignmentCodec.decode(task.getReviewerAssignments()).stream()
                .anyMatch(assignment -> assignment.reviewerEmployeeNos().contains(operatorEmployeeNo))
                || TaskReviewerAssignmentCodec.decodeReviewerEmployeeNos(task.getMutualCheckReviewerEmployeeNos()).contains(operatorEmployeeNo)
                || TaskReviewerAssignmentCodec.decodeReviewerEmployeeNos(task.getAssignedReviewerEmployeeNos()).contains(operatorEmployeeNo);
        if (!assignedReviewer && !(task.usesPcbBranches() && branches.isParticipant(task.getId(), operatorEmployeeNo))
                && !reviewerWhitelistApplicationService.hasSystemRole(operatorEmployeeNo, SystemRole.HARDWARE_MANAGER)
                && !reviewerWhitelistApplicationService.hasSystemRole(operatorEmployeeNo, SystemRole.SCHEMATIC_LEADER)
                && !reviewerWhitelistApplicationService.hasSystemRole(operatorEmployeeNo, SystemRole.PCB_LEADER)) {
            throw new BusinessException(ErrorCode.FORBIDDEN, "仅任务评审专家、硬件部开发经理、原理图组长或 PCB 组长可以退回任务");
        }
    }

    /**
     * 为已校验的撤回、终止或退回构建流转上下文，复用任务状态、待办、日志和事件的写入过程。
     */
    private WorkflowView persistTaskControl(ReviewTaskRecord task, WorkflowAction action, TaskStatus target,
                                            String reason, String operatorEmployeeNo, List<String> reviewerEmployeeNos) {
        return persistTaskControl(task, action, target, reason, operatorEmployeeNo, reviewerEmployeeNos, null, null);
    }

    private WorkflowView persistTaskControl(ReviewTaskRecord task, WorkflowAction action, TaskStatus target,
                                            String reason, String operatorEmployeeNo, List<String> reviewerEmployeeNos, ReviewRole restarting, String currentNode) {
        var plan = action == WorkflowAction.RETURN && TaskStatus.PENDING_FINISH.name().equals(task.getStatus())
                && finishApprovers(task).values().stream().anyMatch(people -> people.contains(operatorEmployeeNo))
                ? new TransitionPlan(target, false, resolveFinishPlan(task, operatorEmployeeNo, false).approvalRole(), List.of())
                : new TransitionPlan(target, false);
        TransitionContext context = new TransitionContext(task, action, reason, operatorEmployeeNo,
                TaskStatus.valueOf(task.getStatus()), plan, reviewerEmployeeNos, List.of(), restarting, currentNode);
        persistTransition(context);
        return context.toView();
    }

    /**
     * 按目标节点恢复待办。
     * 专家沿用角色分配，互检沿用分配快照，工艺或结构以已开启分支为准。
     * 分配节点本身不在这里写入评审人。
     */
    private List<String> reviewersForReturn(ReviewTaskRecord task, TaskStatus target) {
        return switch (target) {
            case PCB_EXPERT_REVIEWING ->
                    reviewerEmployeeNosForRoles(task, ReviewRole.PCB, ReviewRole.EMC, ReviewRole.HARDWARE);
            case SCHEMATIC_REVIEWING -> reviewerEmployeeNosForRoles(task, ReviewRole.HARDWARE, ReviewRole.EMC);
            case MUTUAL_CHECK_REVIEWING -> mutualReviewersForReturn(task);
            default -> List.of();
        };
    }

    private List<String> mutualReviewersForReturn(ReviewTaskRecord task) {
        String snapshot = task.getMutualCheckReviewerEmployeeNos();
        List<String> reviewers = TaskReviewerAssignmentCodec.decodeReviewerEmployeeNos(snapshot);
        if (!reviewers.isEmpty()) return reviewers;

        String assignmentAction = task.workflowReviewType() == ReviewType.PCB
                ? WorkflowAction.START_PCB_MATUAL_REVIEW.name() : WorkflowAction.START_SCHEMATIC_MATUAL_REVIEW.name();
        return flowMapper.findByTaskId(task.getId()).stream().filter(record -> assignmentAction.equals(record.getAction()))
                .reduce((previous, latest) -> latest).map(record -> {
                    String lastAssigned = record.getNextOperatorEmployeeNos();
                    task.setMutualCheckReviewerEmployeeNos(lastAssigned);
                    return TaskReviewerAssignmentCodec.decodeReviewerEmployeeNos(lastAssigned);
                }).orElse(List.of());
    }

    /**
     * 读取任务，校验参数、权限、前序意见及附件，并计算目标状态。
     * 正式结束前生成或保留检查项快照，审核人多次确认均记录为 FINISH。
     */
    private TransitionContext prepareTransition(long taskId, TransitionCommand command, String operatorEmployeeNo) {
        requireTransitionCommand(command);
        ReviewTaskRecord task = requireTask(taskId);
        WorkflowAction action = command.action();
        requireTaskCanTransition(task, action);
        validatePayload(task, action, command);
        ReviewRole restarting = restartingRole(task);
        if (task.usesPcbBranches() && action == WorkflowAction.START_PCB_PROCESS_STRUCTURE_REVIEW)
            branches.requireStart(task, restarting);

        // 先确认当前用户、当前状态和前序意见允许执行该动作，再确定最终状态。
        TransitionPlan plan = resolveTransitionPlan(task, action, operatorEmployeeNo, restarting);
        // 文件在文件域上传完成；流程域只校验本次节点所需的最新文件是否已存在。
        validateStageFilePresence(task, action, restarting);
        // 结束前需要冻结检查项快照，且必须发生在任务状态变为 FINISHED 之前。
        freezeCheckItemsBeforeFinish(task, plan);
        return new TransitionContext(task, action, command.comment(), operatorEmployeeNo,
                TaskStatus.valueOf(task.getStatus()), plan, command.reviewerEmployeeNos(), command.reviewerAssignments(), restarting, null);
    }

    /** 在当前事务中持久化一次主流程推进，并同步分支、待办、日志和状态事件。 */
    private void persistTransition(TransitionContext context) {
        TaskStatus target = context.plan().targetStatus();
        if (context.action() == WorkflowAction.RETURN && context.restartingRole() == null
                && (target == TaskStatus.PENDING_INITIATION || target == TaskStatus.PCB_EXPERT_REVIEWING
                || target == TaskStatus.SCHEMATIC_EXPERT_PENDING_ASSIGNMENT || target == TaskStatus.SCHEMATIC_REVIEWING)
                || context.action() == WorkflowAction.START_SCHEMATIC_EXPERT_REVIEW
                || context.action() == WorkflowAction.START_SCHEMATIC_EMC_REVIEW || context.action() == WorkflowAction.WITHDRAW) {
            checkItemApplicationService.resetExpertReview(context.task().getId());
        }
        resetReviewSubmissions(context);
        replaceSchematicManagerAssignments(context);
        refreshActiveReviewers(context);
        persistStatus(context.task(), context.plan().targetStatus());
        persistActiveReviewers(context.task());
        if (context.task().usesPcbBranches()) branches.afterTransition(context.task(), context.action(), context.plan().targetStatus());
        appendHistory(context);
        publishStatusChangedEvent(context.task().getId(), context.action(), context.plan().targetStatus());
    }

    /** 根据重新开启或退回的节点清理本轮评审完成记录，意见正文和答复历史不删除。 */
    private void resetReviewSubmissions(TransitionContext context) {
        if (context.restartingRole() != null) return;
        if (context.action() == WorkflowAction.WITHDRAW || context.action() == WorkflowAction.RETURN
                && (context.plan().targetStatus() == TaskStatus.PENDING_INITIATION
                || context.plan().targetStatus() == TaskStatus.PCB_EXPERT_REVIEWING)) {
            opinionMapper.deleteSubmissions(context.task().getId());
            return;
        }
        long taskId = context.task().getId();
        List<TaskStatus> stages = context.action() == WorkflowAction.RETURN
                ? switch (context.plan().targetStatus()) {
                    case PCB_PROCESS_STRUCTURE_REVIEWING -> List.of(TaskStatus.PCB_PROCESS_STRUCTURE_REVIEWING, TaskStatus.MUTUAL_CHECK_REVIEWING);
                    case MUTUAL_CHECK_PENDING_ASSIGNMENT, MUTUAL_CHECK_REVIEWING -> List.of(TaskStatus.MUTUAL_CHECK_REVIEWING, TaskStatus.SCHEMATIC_REVIEWING);
                    case SCHEMATIC_EXPERT_PENDING_ASSIGNMENT, SCHEMATIC_REVIEWING -> List.of(TaskStatus.SCHEMATIC_REVIEWING);
                    default -> List.of();
                }
                : switch (context.action()) {
                    case START_PCB_PROCESS_STRUCTURE_REVIEW -> List.of(TaskStatus.PCB_PROCESS_STRUCTURE_REVIEWING);
                    case START_PCB_MATUAL_REVIEW, START_SCHEMATIC_MATUAL_REVIEW -> List.of(TaskStatus.MUTUAL_CHECK_REVIEWING, TaskStatus.SCHEMATIC_REVIEWING);
                    case START_SCHEMATIC_EXPERT_REVIEW, START_SCHEMATIC_EMC_REVIEW -> List.of(TaskStatus.SCHEMATIC_REVIEWING);
                    default -> List.of();
                };
        stages.forEach(stage -> opinionMapper.deleteSubmissionsByStage(taskId, stage, null));
    }

    /**
     * 原理图任务创建时已指定 EMC 专家；经理分配时仅替换硬件专家，保留 EMC 及其他角色的既有分配。
     */
    private void replaceSchematicManagerAssignments(TransitionContext context) {
        if (context.action() != WorkflowAction.START_SCHEMATIC_EXPERT_REVIEW) {
            return;
        }
        Map<ReviewRole, TaskReviewerAssignment> assignmentsByRole = new LinkedHashMap<>();
        TaskReviewerAssignmentCodec.decode(context.task().getReviewerAssignments()).stream()
                .filter(assignment -> !SCHEMATIC_MANAGER_ASSIGNED_ROLES.contains(assignment.reviewRole()))
                .forEach(assignment -> assignmentsByRole.put(assignment.reviewRole(), assignment));
        context.reviewerAssignments().forEach(assignment -> assignmentsByRole.put(assignment.reviewRole(), assignment));
        context.task().setReviewerAssignments(TaskReviewerAssignmentCodec.encode(List.copyOf(assignmentsByRole.values())));
    }

    /**
     * assigned_reviewer_employee_nos 只保存当前已开启节点的待处理人员：
     * - PCB 首轮仅 PCB、EMC 专家，工艺/结构在各自节点开启时追加；
     * - 互检使用本次分配的人员；原理图 EMC 专家在创建时分配，硬件专家由硬件部开发经理在互检结束后分配；
     * - 已通过前一节点校验的历史人员在进入下一节点时清理，兼容旧数据中曾预写全部人员的情况。
     */
    private void refreshActiveReviewers(TransitionContext context) {
        ReviewTaskRecord task = context.task();
        Set<String> activeReviewerEmployeeNos = new LinkedHashSet<>(TaskReviewerAssignmentCodec.decodeReviewerEmployeeNos(task.getAssignedReviewerEmployeeNos()));
        switch (context.action()) {
            case START_PCB_PROCESS_STRUCTURE_REVIEW -> {
                // 首次进入工艺/结构阶段时，前序 PCB、EMC 待办已全部闭环，直接重建当前阶段人员。
                // 后续再开启另一类评审时必须保留已开启分支的人员：同一人可能同时是 PCB/EMC 与
                // 工艺/结构专家，按工号删除前序角色人员会误删仍在进行中的结构或工艺待办。
                if (context.fromStatus() == TaskStatus.PCB_EXPERT_REVIEWING) {
                    activeReviewerEmployeeNos.clear();
                }
                activeReviewerEmployeeNos.addAll(reviewerEmployeeNosForRoles(task, ReviewRole.PROCESS, ReviewRole.STRUCTURE));
            }
            case START_PCB_MATUAL_REVIEW, START_SCHEMATIC_MATUAL_REVIEW -> {
                // 互检人员以本次分配为准，且前序阶段意见已在流转校验中闭环。
                activeReviewerEmployeeNos.clear();
                activeReviewerEmployeeNos.addAll(context.reviewerEmployeeNos());
                // 单独保留互检单分配快照，避免人员完成待办后从 active 字段移除，任务列表无法追溯实际分配人。
                task.setMutualCheckReviewerEmployeeNos(TaskReviewerAssignmentCodec
                        .encodeReviewerEmployeeNos(context.reviewerEmployeeNos()));
            }
            case START_PCB_MATUAL_ASSIGNMENT -> activeReviewerEmployeeNos.clear();
            case START_SCHEMATIC_EXPERT_REVIEW -> {
                // 原理图互检意见已闭环，切换到硬件部开发经理刚刚指定的原理图评审专家。
                activeReviewerEmployeeNos.clear();
                activeReviewerEmployeeNos.addAll(reviewerEmployeeNosForRoles(task, ReviewRole.HARDWARE,
                        ReviewRole.EMC, ReviewRole.PCB));
            }
            case START_SCHEMATIC_EXPERT_ASSIGNMENT, START_SCHEMATIC_EMC_REVIEW -> {
                activeReviewerEmployeeNos.clear();
                if (context.plan().targetStatus() == TaskStatus.SCHEMATIC_REVIEWING)
                    activeReviewerEmployeeNos.addAll(reviewerEmployeeNosForRoles(task, ReviewRole.EMC));
            }
            case PENDING_FINISH -> {
                activeReviewerEmployeeNos.clear();
                activeReviewerEmployeeNos.addAll(finishApprovers(task).values().stream().flatMap(List::stream).toList());
            }
            case FINISH -> {
                activeReviewerEmployeeNos.clear();
                if (!context.plan().finishing()) activeReviewerEmployeeNos.addAll(context.plan().pendingApprovers());
            }
            case WITHDRAW, TERMINATE -> activeReviewerEmployeeNos.clear();
            case RETURN -> {
                activeReviewerEmployeeNos.clear();
                activeReviewerEmployeeNos.addAll(context.reviewerEmployeeNos());
            }
            default -> { }
        }
        task.setAssignedReviewerEmployeeNos(TaskReviewerAssignmentCodec.encodeReviewerEmployeeNos(activeReviewerEmployeeNos));
    }

    /**
     * 从角色分配快照提取指定评审角色的工号并去重。
     * 没有匹配工号且任务有组长时，回退到组长工号以兼容存量数据。
     */
    private List<String> reviewerEmployeeNosForRoles(ReviewTaskRecord task, ReviewRole... roles) {
        Set<ReviewRole> requiredRoles = Set.of(roles);
        List<String> employeeNos = TaskReviewerAssignmentCodec.decode(task.getReviewerAssignments()).stream()
                .filter(assignment -> requiredRoles.contains(assignment.reviewRole()))
                .flatMap(assignment -> assignment.reviewerEmployeeNos().stream())
                .distinct()
                .toList();
        // 兼容旧任务：没有角色—人员映射时沿用历史组长。
        return employeeNos.isEmpty() && task.getExpertLeaderEmployeeNo() != null ? List.of(task.getExpertLeaderEmployeeNo()) : employeeNos;
    }

    /**
     * 向 Outbox 登记任务 ID、动作和目标状态。
     * 事件和任务状态、流转日志一起落库，供异步消费。
     */
    private void publishStatusChangedEvent(long taskId, WorkflowAction action, TaskStatus targetStatus) {
        outboxEventMapper.insert(new OutboxEventRecord("TASK_STATUS_CHANGED", "REVIEW_TASK", taskId,
                "{\"taskId\":" + taskId + ",\"action\":\"" + action.name() + "\",\"toStatus\":\"" + targetStatus.name() + "\"}", "PENDING"));
    }

    /** 根据流程推进结果登记阶段邮件、任务归档和结束通知。 */
    private void executePostTransition(TransitionContext context) {
        if (context.action() == WorkflowAction.START_PCB_PROCESS_STRUCTURE_REVIEW) {
            reviewMailNotificationApplicationService.enqueuePcbStageReview(context.task(), context.restartingRole() == null
                    ? List.of(FileCategory.PROCESS, FileCategory.STRUCTURE) : List.of(FileCategory.valueOf(context.restartingRole().name())));
        } else if (context.plan().finishing()) {
            taskArchiveApplicationService.archive(context.task());
            reviewMailNotificationApplicationService.enqueueTaskFinished(context.task());
        } else if ((context.action() == WorkflowAction.START_SCHEMATIC_EXPERT_REVIEW
                || context.action() == WorkflowAction.START_SCHEMATIC_EMC_REVIEW)
                && context.plan().targetStatus() == TaskStatus.SCHEMATIC_REVIEWING) {
            reviewMailNotificationApplicationService.enqueueSchematicReviewStarted(context.task());
        }
    }

    /**
     * 校验单动作命令及动作字段是否存在，缺少任一项时抛出参数校验异常。
     */
    private void requireTransitionCommand(TransitionCommand command) {
        if (command == null || command.action() == null) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "流程动作不能为空");
        }
    }

    /**
     * 检查常规流转入口是否允许当前任务和动作。
     * 已关闭任务禁止推进，创建、撤回、终止和退回须走对应入口，确认结束由调用方传 FINISH。
     */
    private void requireTaskCanTransition(ReviewTaskRecord task, WorkflowAction action) {
        if (TaskStatus.FINISHED.name().equals(task.getStatus())) {
            throw new BusinessException(ErrorCode.TASK_STATUS_CONFLICT, "已结束任务不允许重新打开或流转");
        }
        if (TaskStatus.TERMINATED.name().equals(task.getStatus())) {
            throw new BusinessException(ErrorCode.TASK_STATUS_CONFLICT, "已终止任务不允许流转");
        }
        if (action == WorkflowAction.WITHDRAW || action == WorkflowAction.TERMINATE || action == WorkflowAction.RETURN) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "撤回、终止和退回请使用对应的流程接口");
        }
        if (action == WorkflowAction.CREATE) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "CREATE 只能通过任务提交接口执行，不能调用流程推进接口");
        }
    }

    /**
     * 为当前动作计算流转计划。
     * 结束动作进入双角色确认逻辑，普通动作先校验前序条件，再根据任务类型、当前状态和权限确定目标。
     */
    private TransitionPlan resolveTransitionPlan(ReviewTaskRecord task, WorkflowAction action, String operatorEmployeeNo, ReviewRole restarting) {
        if (action == WorkflowAction.FINISH) {
            return resolveFinishPlan(task, operatorEmployeeNo, true);
        }
        if (restarting == null) validateActionPrerequisites(task, action);
        return new TransitionPlan(resolveNonFinishTargetStatus(task, action, operatorEmployeeNo), false);
    }

    /**
     * 只统计最近一次进入待结束后的确认记录。
     * 校验本次确认资格及意见闭环，计算剩余待办。
     * 组长和硬件部经理须由不同人员分别确认，全部确认后才进入已结束。
     */
    private TransitionPlan resolveFinishPlan(ReviewTaskRecord task, String operatorEmployeeNo, boolean approving) {
        requireTransition(TaskStatus.PENDING_FINISH.name().equals(task.getStatus()), TaskStatus.FINISHED);
        Map<SystemRole, List<String>> candidates = finishApprovers(task);
        Set<String> confirmedRoles = new LinkedHashSet<>();
        Set<String> confirmedOperators = new LinkedHashSet<>();
        for (TaskFlowRecord record : flowMapper.findByTaskId(task.getId())) {
            // 每次重新进入待审核节点都重新计算确认进度，避免沿用上一轮审核结果。
            if (WorkflowAction.PENDING_FINISH.name().equals(record.getAction())) {
                confirmedRoles.clear();
                confirmedOperators.clear();
            } else if (WorkflowAction.FINISH.name().equals(record.getAction())
                    && TaskStatus.PENDING_FINISH.name().equals(record.getToStatus())) {
                confirmedRoles.add(record.getApprovalRole());
                confirmedOperators.add(record.getOperateEmployeeNo());
            }
        }
        if (confirmedOperators.contains(operatorEmployeeNo)) {
            throw new BusinessException(ErrorCode.TASK_STATUS_CONFLICT, "当前用户已确认结束");
        }
        List<SystemRole> eligible = candidates.entrySet().stream()
                .filter(entry -> !confirmedRoles.contains(entry.getKey().code()) && entry.getValue().contains(operatorEmployeeNo))
                .map(Map.Entry::getKey).toList();
        if (eligible.isEmpty()) {
            throw new BusinessException(ErrorCode.FORBIDDEN, "仅当前待确认的组长或硬件部经理可以确认结束");
        }
        if (approving) requireOpinionsPassed(task.getId(), List.of(), "存在未确认通过的意见，不能结束任务");
        // 同一人兼任两种角色时，优先选择能让另一人完成剩余确认的角色。
        SystemRole role = eligible.stream().filter(option -> candidates.entrySet().stream()
                        .anyMatch(entry -> entry.getKey() != option && !confirmedRoles.contains(entry.getKey().code())
                                && entry.getValue().stream().anyMatch(employeeNo -> !employeeNo.equals(operatorEmployeeNo))))
                .findFirst().orElse(eligible.get(0));
        confirmedRoles.add(role.code());
        confirmedOperators.add(operatorEmployeeNo);
        List<String> pendingApprovers = candidates.entrySet().stream()
                .filter(entry -> !confirmedRoles.contains(entry.getKey().code()))
                .flatMap(entry -> entry.getValue().stream())
                .filter(employeeNo -> !confirmedOperators.contains(employeeNo)).distinct().toList();
        boolean finished = confirmedRoles.size() == candidates.size();
        // 未完成全部角色确认时仍停留在待审核，仅更新下一批待办人员。
        return new TransitionPlan(finished ? TaskStatus.FINISHED : TaskStatus.PENDING_FINISH,
                finished, role, pendingApprovers);
    }

    /**
     * 按组长和硬件部经理两个角色查询候选人。
     * PCB 组长按白名单角色取得，原理图组长还必须是该任务指定的组长。
     */
    private Map<SystemRole, List<String>> finishApprovers(ReviewTaskRecord task) {
        boolean pcb = task.workflowReviewType() == ReviewType.PCB;
        SystemRole leaderRole = pcb ? SystemRole.PCB_LEADER : SystemRole.SCHEMATIC_LEADER;
        List<String> leaders = reviewerWhitelistApplicationService.findSystemRoleEmployeeNos(leaderRole);
        if (!pcb) {
            leaders = leaders.stream().filter(employeeNo -> employeeNo.equals(task.getExpertLeaderEmployeeNo())).toList();
        }
        Map<SystemRole, List<String>> candidates = new LinkedHashMap<>();
        candidates.put(leaderRole, leaders);
        candidates.put(SystemRole.HARDWARE_MANAGER,
                reviewerWhitelistApplicationService.findSystemRoleEmployeeNos(SystemRole.HARDWARE_MANAGER));
        return candidates;
    }

    /** 结束前先冻结任务检查项快照，随后才更新状态并归档。 */
    private void freezeCheckItemsBeforeFinish(ReviewTaskRecord task, TransitionPlan plan) {
        if (plan.finishing()) {
            checkItemApplicationService.materializeActiveTaskItems(task.getId());
        }
    }

    /**
     * 把目标状态写入任务记录并更新数据库。
     * 更新结果不是一行时抛出任务不存在异常，交由外层事务回滚。
     */
    private void persistStatus(ReviewTaskRecord task, TaskStatus targetStatus) {
        task.setStatus(targetStatus.name());
        if (taskMapper.update(task) != 1) {
            throw new BusinessException(ErrorCode.RESOURCE_NOT_FOUND, "任务不存在");
        }
    }

    /** 持久化当前待办工号和互检分配快照，供待办查询和后续流转使用。 */
    private void persistActiveReviewers(ReviewTaskRecord task) {
        if (taskMapper.updateAssignedReviewerEmployeeNos(task) != 1) {
            throw new BusinessException(ErrorCode.RESOURCE_NOT_FOUND, "任务不存在");
        }
    }

    /**
     * 检查动作能否携带人员分配。
     * 互检评审需要至少一名按工号分配的人员，原理图专家评审使用按角色分配，其余动作按各自允许的字段校验。
     */
    private void validatePayload(ReviewTaskRecord task, WorkflowAction action, TransitionCommand command) {
        boolean requiresAssignment = action == WorkflowAction.START_PCB_MATUAL_REVIEW
                || action == WorkflowAction.START_SCHEMATIC_MATUAL_REVIEW;
        if (requiresAssignment && command.reviewerEmployeeNos().isEmpty()) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "进入该评审节点时必须指定至少一名评审人员");
        }
        if (!requiresAssignment && !command.reviewerEmployeeNos().isEmpty()) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "当前流程动作不支持分配评审人员");
        }
        if (action == WorkflowAction.START_SCHEMATIC_EXPERT_REVIEW) {
            validateSchematicManagerAssignments(task, command.reviewerAssignments());
            return;
        }
        if (!command.reviewerAssignments().isEmpty()) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "当前流程动作不支持按评审角色分配人员");
        }
    }

    /** 校验硬件部经理为原理图任务分配的硬件专家角色及人员。 */
    private void validateSchematicManagerAssignments(ReviewTaskRecord task,
                                                      List<TaskReviewerAssignment> assignments) {
        Set<ReviewRole> expectedRoles = parseReviewRoles(task.getReviewRoles()).stream()
                .filter(SCHEMATIC_MANAGER_ASSIGNED_ROLES::contains)
                .collect(java.util.stream.Collectors.toSet());

        Map<ReviewRole, List<String>> reviewersByRole = new LinkedHashMap<>();
        for (TaskReviewerAssignment assignment : assignments == null ? List.<TaskReviewerAssignment>of() : assignments) {
            if (!SCHEMATIC_MANAGER_ASSIGNED_ROLES.contains(assignment.reviewRole())) {
                throw new BusinessException(ErrorCode.VALIDATION_ERROR, "硬件部开发经理仅可分配硬件评审人员");
            }
            if (reviewersByRole.putIfAbsent(assignment.reviewRole(), assignment.reviewerEmployeeNos()) != null) {
                throw new BusinessException(ErrorCode.VALIDATION_ERROR, "同一评审角色只能分配一组专家");
            }
        }
        if (!reviewersByRole.keySet().equals(expectedRoles) || reviewersByRole.values().stream().anyMatch(List::isEmpty)) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "请按任务所选专业分配硬件专家，每组至少一人");
        }
    }

    /** 计算非 FINISH 动作的目标状态，并校验任务类型、当前节点和操作者权限。 */
    private TaskStatus resolveNonFinishTargetStatus(ReviewTaskRecord task, WorkflowAction action, String operatorEmployeeNo) {
        TaskStatus current = TaskStatus.valueOf(task.getStatus());
        ReviewType reviewType = task.workflowReviewType();
        return switch (action) {
            case CREATE, FINISH, WITHDRAW, TERMINATE, RETURN -> throw new BusinessException(ErrorCode.VALIDATION_ERROR, "当前流程动作不能按普通节点推进");
            case START_PCB_PROCESS_STRUCTURE_REVIEW -> requireDesignerTransition(task, reviewType == ReviewType.PCB
                            && (current == TaskStatus.PCB_EXPERT_REVIEWING || current == TaskStatus.PCB_PROCESS_STRUCTURE_REVIEWING),
                    TaskStatus.PCB_PROCESS_STRUCTURE_REVIEWING, operatorEmployeeNo);
            case START_PCB_MATUAL_ASSIGNMENT -> requireDesignerTransition(task, reviewType == ReviewType.PCB
                            && (current == TaskStatus.PCB_EXPERT_REVIEWING || current == TaskStatus.PCB_PROCESS_STRUCTURE_REVIEWING),
                    TaskStatus.MUTUAL_CHECK_PENDING_ASSIGNMENT, operatorEmployeeNo);
            case START_PCB_MATUAL_REVIEW -> requireSystemRoleTransition(task,
                    reviewType == ReviewType.PCB && current == TaskStatus.MUTUAL_CHECK_PENDING_ASSIGNMENT,
                    TaskStatus.MUTUAL_CHECK_REVIEWING, operatorEmployeeNo, SystemRole.PCB_LEADER,
                    "仅具备 PCB-LEADER 角色的用户可以分配 PCB 互检单评审人员");
            case START_SCHEMATIC_MATUAL_REVIEW -> requireSchematicLeaderTransition(task,
                    reviewType == ReviewType.SCHEMATIC && current == TaskStatus.MUTUAL_CHECK_PENDING_ASSIGNMENT,
                    TaskStatus.MUTUAL_CHECK_REVIEWING, operatorEmployeeNo);
            case START_SCHEMATIC_EXPERT_ASSIGNMENT, START_SCHEMATIC_EMC_REVIEW -> requireDesignerTransition(task,
                    reviewType == ReviewType.SCHEMATIC && current == TaskStatus.MUTUAL_CHECK_REVIEWING,
                    action == WorkflowAction.START_SCHEMATIC_EMC_REVIEW
                            ? TaskStatus.SCHEMATIC_REVIEWING : TaskStatus.SCHEMATIC_EXPERT_PENDING_ASSIGNMENT, operatorEmployeeNo);
            case START_SCHEMATIC_EXPERT_REVIEW -> requireHardwareManagerTransition(task,
                    reviewType == ReviewType.SCHEMATIC && current == TaskStatus.SCHEMATIC_EXPERT_PENDING_ASSIGNMENT,
                    TaskStatus.SCHEMATIC_REVIEWING, operatorEmployeeNo);
            case PENDING_FINISH -> requireDesignerTransition(task,
                    (reviewType == ReviewType.PCB && current == TaskStatus.MUTUAL_CHECK_REVIEWING)
                            || (reviewType == ReviewType.SCHEMATIC && current == TaskStatus.SCHEMATIC_REVIEWING),
                    TaskStatus.PENDING_FINISH, operatorEmployeeNo);
        };
    }

    /** 在状态不符合时抛出流程冲突，否则返回目标状态。 */
    private TaskStatus requireTransition(boolean allowedStatus, TaskStatus target) {
        if (!allowedStatus) {
            throw new BusinessException(ErrorCode.TASK_STATUS_CONFLICT, "当前任务状态不允许执行该流程动作");
        }
        return target;
    }

    /** 校验设计者身份及当前状态后返回目标状态。 */
    private TaskStatus requireDesignerTransition(ReviewTaskRecord task, boolean allowedStatus, TaskStatus target,
                                                 String operatorEmployeeNo) {
        if (!allowedStatus) {
            throw new BusinessException(ErrorCode.TASK_STATUS_CONFLICT, "当前任务状态不允许执行该流程动作");
        }
        if (!task.getDesignerEmployeeNo().equals(operatorEmployeeNo)) {
            throw new BusinessException(ErrorCode.FORBIDDEN, "仅任务设计者可以执行当前流程动作");
        }
        return target;
    }

    /** 校验系统角色权限及当前状态后返回目标状态。 */
    private TaskStatus requireSystemRoleTransition(ReviewTaskRecord task, boolean allowedStatus, TaskStatus target,
                                                   String operatorEmployeeNo, SystemRole role, String forbiddenMessage) {
        if (!allowedStatus) {
            throw new BusinessException(ErrorCode.TASK_STATUS_CONFLICT, "当前任务状态不允许执行该流程动作");
        }
        if (!reviewerWhitelistApplicationService.hasSystemRole(operatorEmployeeNo, role)) {
            throw new BusinessException(ErrorCode.FORBIDDEN, forbiddenMessage);
        }
        return target;
    }

    /** 校验原理图组长身份、组长绑定关系和当前状态。 */
    private TaskStatus requireSchematicLeaderTransition(ReviewTaskRecord task, boolean allowedStatus, TaskStatus target,
                                                        String operatorEmployeeNo) {
        if (!allowedStatus) {
            throw new BusinessException(ErrorCode.TASK_STATUS_CONFLICT, "当前任务状态不允许执行该流程动作");
        }
        if (!operatorEmployeeNo.equals(task.getExpertLeaderEmployeeNo())
                || !reviewerWhitelistApplicationService.hasSystemRole(operatorEmployeeNo, SystemRole.SCHEMATIC_LEADER)) {
            throw new BusinessException(ErrorCode.FORBIDDEN, "仅任务指定且具备 SCHEMATIC-LEADER 角色的原理图组长可以分配互检单评审人员");
        }
        return target;
    }

    /** 校验硬件部开发经理权限及当前状态。 */
    private TaskStatus requireHardwareManagerTransition(ReviewTaskRecord task, boolean allowedStatus, TaskStatus target,
                                                        String operatorEmployeeNo) {
        if (!allowedStatus) {
            throw new BusinessException(ErrorCode.TASK_STATUS_CONFLICT, "当前任务状态不允许执行该流程动作");
        }
        if (!reviewerWhitelistApplicationService.hasSystemRole(operatorEmployeeNo, SystemRole.HARDWARE_MANAGER)) {
            throw new BusinessException(ErrorCode.FORBIDDEN, "仅硬件部开发经理可以分配原理图评审人员");
        }
        return target;
    }

    /**
     * 按动作确定需要检查的前序意见来源，并校验意见闭环及对应评审人是否已确认提交。
     */
    private void validateActionPrerequisites(ReviewTaskRecord task, WorkflowAction action) {
        switch (action) {
            case START_PCB_PROCESS_STRUCTURE_REVIEW -> {
                requireStageCompleted(task, List.of(ReviewRole.PCB, ReviewRole.HARDWARE, ReviewRole.EMC), pcbReviewSubmissionRequirements(task),
                        "专家评审", "开启工艺或结构评审");
            }
            case START_PCB_MATUAL_ASSIGNMENT -> {
                if (TaskStatus.PCB_PROCESS_STRUCTURE_REVIEWING.name().equals(task.getStatus())) {
                    branches.requireBranchesFinished(task);
                }
                requireStageCompleted(task, List.of(ReviewRole.PCB, ReviewRole.HARDWARE, ReviewRole.EMC),
                        pcbReviewSubmissionRequirements(task), "专家评审", "进入 PCB 互检分配");
            }
            case START_SCHEMATIC_EXPERT_ASSIGNMENT, START_SCHEMATIC_EMC_REVIEW ->
                    requireStageCompleted(task, List.of(ReviewRole.HARDWARE),
                            mutualCheckSubmissionRequirements(task), "互检单", "开启硬件专家分配");
            case PENDING_FINISH -> {
                if (task.workflowReviewType() == ReviewType.PCB) {
                    requireStageCompleted(task, List.of(ReviewRole.PCB),
                            mutualCheckSubmissionRequirements(task), "互检单", "提交审核");
                } else {
                    requireStageCompleted(task, List.of(ReviewRole.HARDWARE, ReviewRole.EMC), schematicReviewSubmissionRequirements(task),
                            "原理图专家评审", "提交审核");
                }
            }
            default -> { }
        }
    }

    /** 流程推进前确认文件接口已完成当前阶段文件的上传和落库。 */
    private void validateStageFilePresence(ReviewTaskRecord task, WorkflowAction action, ReviewRole restarting) {
        if (action == WorkflowAction.START_PCB_MATUAL_ASSIGNMENT) {
            if (TaskStatus.PCB_PROCESS_STRUCTURE_REVIEWING.name().equals(task.getStatus())) {
                requireFinalFile(task);
            }
            return;
        }
        if (action == WorkflowAction.START_PCB_PROCESS_STRUCTURE_REVIEW) {
            if (restarting != null) {
                if (!branches.hasRestartFile(task, restarting)) {
                    throw new BusinessException(ErrorCode.TASK_STATUS_CONFLICT, missingFileMessage(FileCategory.valueOf(restarting.name())));
                }
                return;
            }
            if (hasReviewRole(task, ReviewRole.PROCESS)) requireLatestStageFile(task, FileCategory.PROCESS);
            if (hasReviewRole(task, ReviewRole.STRUCTURE)) requireLatestStageFile(task, FileCategory.STRUCTURE);
            return;
        }
        if (action == WorkflowAction.PENDING_FINISH || action == WorkflowAction.START_SCHEMATIC_EXPERT_ASSIGNMENT
                || action == WorkflowAction.START_SCHEMATIC_EMC_REVIEW) {
            requireFinalFile(task);
            return;
        }
        if (action == WorkflowAction.START_SCHEMATIC_EXPERT_REVIEW) {
            requireLatestStageFile(task, FileCategory.HARDWARE);
        }
    }

    /**
     * 按任务类型返回终版类别，PCB 对应 PCB，原理图对应 HARDWARE。
     */
    private FileCategory finalFileCategory(ReviewTaskRecord task) {
        return task.workflowReviewType() == ReviewType.PCB ? FileCategory.PCB : FileCategory.HARDWARE;
    }

    /**
     * 要求最新文件中有设计者在当前评审节点上传的终版。
     */
    private void requireFinalFile(ReviewTaskRecord task) {
        FileCategory category = finalFileCategory(task);
        var files = fileMapper.findLatestByTaskIdAndCategory(task.getId(), category.name());
        var enteredAt=flowMapper.findByTaskId(task.getId()).stream()
                .filter(f->task.getStatus().equals(f.getToStatus()) && (!task.getStatus().equals(f.getFromStatus()) || "RETURN".equals(f.getAction())))
                .map(TaskFlowRecord::getCreatedAt).filter(java.util.Objects::nonNull).max(java.time.LocalDateTime::compareTo).orElse(null);
        files.stream().filter(file -> task.getStatus().equals(file.getUploadedStage())
                        && task.getDesignerEmployeeNo().equals(file.getUploadedByEmployeeNo())
                        && (enteredAt==null || file.getUploadedAt()!=null && file.getUploadedAt().isAfter(enteredAt)))
                .findFirst().orElseThrow(() -> new BusinessException(ErrorCode.TASK_STATUS_CONFLICT,
                        category == FileCategory.HARDWARE ? "请设计者上传最终版-F原理图" : "请由设计者在当前评审阶段上传最新的 PCB 文件"));
    }

    /**
     * 检查指定类别是否至少有一个最新文件。
     * 缺少文件时抛出状态冲突并提示上传所需类别。
     */
    private void requireLatestStageFile(ReviewTaskRecord task, FileCategory category) {
        if (fileMapper.findLatestByTaskIdAndCategory(task.getId(), category.name()).isEmpty()) {
            throw new BusinessException(ErrorCode.TASK_STATUS_CONFLICT,
                    missingFileMessage(category));
        }
    }

    /** 根据文件类别生成前端可直接展示的缺件提示。 */
    private String missingFileMessage(FileCategory category) {
        return switch (category) {
            case PROCESS -> "请先上传工艺图文件";
            case STRUCTURE_EXPERT, STRUCTURE -> "请先上传结构图文件";
            case PCB -> "请先上传最新 PCB 评审文件";
            case HARDWARE -> "请先上传最新原理图评审文件";
            default -> "请先上传当前流程所需文件";
        };
    }

    /** 指定阶段必须同时满足：对应专业的全部意见（含未提交草稿）均已闭环，且已分配的每位评审人均已确认提交。 */
    private void requireStageCompleted(ReviewTaskRecord task, List<ReviewRole> roles,
                                       List<ReviewerSubmissionRequirement> requirements, String stageName, String nextAction) {
        requireOpinionsPassed(task.getId(), roles, stageName + "意见尚未全部确认通过，不能" + nextAction);
        requireReviewersSubmitted(task.getId(), requirements, nextAction);
    }

    /**
     * 检查每位评审人是否通过“评审完成”接口明确完成对应阶段和专业；意见全部通过不能代替完成操作。
     * 失败时列出未完成人员，缺少姓名时显示工号。
     */
    private void requireReviewersSubmitted(long taskId, List<ReviewerSubmissionRequirement> requirements, String nextAction) {
        if (requirements.isEmpty()) {
            return;
        }
        var submissions = opinionMapper.findSubmissionsByTaskId(taskId);
        List<String> unsubmittedEmployeeNos = requirements.stream()
                .filter(requirement -> submissions.stream().noneMatch(submission -> submission.matches(
                        requirement.stage(), requirement.role(), requirement.employeeNo())))
                .map(ReviewerSubmissionRequirement::employeeNo)
                .distinct()
                .toList();
        if (!unsubmittedEmployeeNos.isEmpty()) {
            Map<String, ReviewerWhitelistApplicationService.ReviewerProfile> profiles = reviewerWhitelistApplicationService
                    .findReviewerProfilesByEmployeeNos(unsubmittedEmployeeNos);
            List<String> names = unsubmittedEmployeeNos.stream().map(employeeNo -> {
                var profile = profiles.get(employeeNo);
                return profile == null || profile.reviewerName() == null || profile.reviewerName().isBlank()
                        ? employeeNo : profile.reviewerName();
            }).toList();
            throw new BusinessException(ErrorCode.TASK_STATUS_CONFLICT,
                    "以下评审人员尚未点击「评审完成」：" + String.join("、", names) + "。完成后才能" + nextAction);
        }
    }

    /** 构造 PCB、EMC、硬件首轮专家的完成提交要求。 */
    private List<ReviewerSubmissionRequirement> pcbReviewSubmissionRequirements(ReviewTaskRecord task) {
        return reviewerSubmissionRequirements(task, List.of(ReviewRole.PCB, ReviewRole.EMC, ReviewRole.HARDWARE), TaskStatus.PCB_EXPERT_REVIEWING);
    }

    /** 构造原理图硬件和 EMC 专家的完成提交要求。 */
    private List<ReviewerSubmissionRequirement> schematicReviewSubmissionRequirements(ReviewTaskRecord task) {
        return reviewerSubmissionRequirements(task, List.of(ReviewRole.HARDWARE, ReviewRole.EMC, ReviewRole.PCB), TaskStatus.SCHEMATIC_REVIEWING);
    }

    /** 构造当前任务互检人员的完成提交要求。 */
    private List<ReviewerSubmissionRequirement> mutualCheckSubmissionRequirements(ReviewTaskRecord task) {
        ReviewRole role = task.workflowReviewType() == ReviewType.PCB ? ReviewRole.PCB : ReviewRole.HARDWARE;
        return TaskReviewerAssignmentCodec.decodeReviewerEmployeeNos(task.getMutualCheckReviewerEmployeeNos()).stream()
                .map(employeeNo -> new ReviewerSubmissionRequirement(employeeNo, TaskStatus.MUTUAL_CHECK_REVIEWING, role)).toList();
    }

    /** 按评审角色和流程阶段展开专家分配，生成逐人逐角色的完成要求。 */
    private List<ReviewerSubmissionRequirement> reviewerSubmissionRequirements(ReviewTaskRecord task, List<ReviewRole> roles, TaskStatus stage) {
        List<TaskReviewerAssignment> assignments = TaskReviewerAssignmentCodec.decode(task.getReviewerAssignments());
        if (!assignments.isEmpty()) return assignments.stream().filter(a -> roles.contains(a.reviewRole()))
                .flatMap(a -> a.reviewerEmployeeNos().stream().map(p -> new ReviewerSubmissionRequirement(p, stage, a.reviewRole())))
                .distinct().toList();
        if (task.getExpertLeaderEmployeeNo() == null || task.getExpertLeaderEmployeeNo().isBlank()) return List.of();
        Set<ReviewRole> configuredRoles = parseReviewRoles(task.getReviewRoles());
        return roles.stream().filter(configuredRoles::contains)
                .map(role -> new ReviewerSubmissionRequirement(task.getExpertLeaderEmployeeNo(), stage, role)).toList();
    }

    /**
     * 解析数据库中逗号分隔的角色编码，去除空白和重复值。
     * 无效历史编码跳过，空配置返回空集合。
     */
    private Set<ReviewRole> parseReviewRoles(String reviewRoles) {
        if (reviewRoles == null || reviewRoles.isBlank()) {
            return Set.of();
        }
        Set<ReviewRole> result = new LinkedHashSet<>();
        for (String value : reviewRoles.split(",")) {
            try {
                if (value != null && !value.isBlank()) {
                    result.add(ReviewRole.valueOf(value.trim()));
                }
            } catch (IllegalArgumentException ignored) {
                // 兼容历史任务中的无效角色值。
            }
        }
        return Set.copyOf(result);
    }

    /** 校验指定角色的意见均已确认通过或撤回，撤回意见不阻塞流程。 */
    private void requireOpinionsPassed(long taskId, List<ReviewRole> roles, String message) {
        List<com.bms.review.infrastructure.ReviewOpinionRecord> opinions = opinionMapper.findByTaskId(taskId);
        boolean passed = (opinions == null ? List.<com.bms.review.infrastructure.ReviewOpinionRecord>of() : opinions).stream()
                .filter(opinion -> roles.isEmpty() || roles.contains(opinion.getReviewRole()))
                .allMatch(opinion -> !opinion.isDraft() && (OpinionStatus.CONFIRMED_PASS.name().equals(opinion.getStatus())
                        || OpinionStatus.WITHDRAWN.name().equals(opinion.getStatus())));
        if (!passed) {
            throw new BusinessException(ErrorCode.TASK_STATUS_CONFLICT, message);
        }
    }

    /**
     * 按任务 ID 读取任务，查不到时抛出任务不存在异常。
     * 需要防止并发写入的调用方先取得行锁。
     */
    private ReviewTaskRecord requireTask(long taskId) {
        ReviewTaskRecord task = taskMapper.findById(taskId);
        if (task == null) {
            throw new BusinessException(ErrorCode.RESOURCE_NOT_FOUND, "评审任务不存在");
        }
        return task;
    }

    /** 追加流转日志，记录动作、原因、前后节点、下一步处理人及结束确认角色。 */
    private String mutualName(ReviewTaskRecord task) {
        return task.workflowReviewType() == ReviewType.PCB ? "PCB互检单互检" : "互检单互检";
    }

    private String optionalFiles(ReviewTaskRecord task, ReviewRole restarting) {
        if (restarting != null) return restarting == ReviewRole.STRUCTURE ? "结构" : "工艺";
        if (!hasReviewRole(task, ReviewRole.PROCESS)) return hasReviewRole(task, ReviewRole.STRUCTURE) ? "结构" : "";
        return hasReviewRole(task, ReviewRole.STRUCTURE) ? "工艺、结构" : "工艺";
    }

    private String designerStep(ReviewTaskRecord task, TaskStatus stage) {
        if (stage == TaskStatus.PCB_EXPERT_REVIEWING) {
            String files = optionalFiles(task, null);
            return files.isEmpty() ? "开启PCB互检单分配" : "上传" + files + "文件";
        }
        if (stage == TaskStatus.PCB_PROCESS_STRUCTURE_REVIEWING) return "设计者上传PCB文件";
        if (stage == TaskStatus.MUTUAL_CHECK_REVIEWING && task.workflowReviewType() == ReviewType.SCHEMATIC)
            return hasReviewRole(task, ReviewRole.HARDWARE) ? "提交硬件专家分配" : "开启EMC评审";
        return "提交审核";
    }

    private List<WorkflowRecordTargets.Node> reviewNodes(ReviewTaskRecord task, TaskStatus stage) {
        boolean mutual = stage == TaskStatus.MUTUAL_CHECK_REVIEWING;
        var required = mutual ? mutualCheckSubmissionRequirements(task)
                : stage == TaskStatus.PCB_EXPERT_REVIEWING ? pcbReviewSubmissionRequirements(task)
                : schematicReviewSubmissionRequirements(task);
        var submitted = opinionMapper.findSubmissionsByTaskId(task.getId());
        var byRole = new LinkedHashMap<ReviewRole, List<String>>();
        for (var item : required) {
            if (submitted.stream().noneMatch(s -> s.matches(stage, item.role(), item.employeeNo())))
                byRole.computeIfAbsent(item.role(), k -> new java.util.ArrayList<>()).add(item.employeeNo());
        }
        if (byRole.isEmpty()) return List.of(new WorkflowRecordTargets.Node("DESIGNER_SUBMIT",
                designerStep(task, stage), List.of(task.getDesignerEmployeeNo())));
        return byRole.entrySet().stream().map(e -> new WorkflowRecordTargets.Node(
                mutual ? stage.name() : e.getKey().name(), mutual ? mutualName(task) : e.getKey().displayName(), e.getValue())).toList();
    }

    private String names(List<String> people) {
        return people.stream().map(p -> reviewerWhitelistApplicationService.findDisplayNameOrDefault(p, p))
                .collect(java.util.stream.Collectors.joining("、"));
    }

    private List<WorkflowRecordTargets.Node> transitionNodes(TransitionContext c) {
        var task = c.task();
        var status = c.plan().targetStatus();
        boolean pcb = task.workflowReviewType() == ReviewType.PCB;
        if (status == TaskStatus.PCB_PROCESS_STRUCTURE_REVIEWING) return branches.pendingNodes(task);
        if (status == TaskStatus.PENDING_FINISH) {
            var nodes = new java.util.ArrayList<WorkflowRecordTargets.Node>();
            for (var entry : finishApprovers(task).entrySet()) {
                if (entry.getKey() == c.plan().approvalRole()) continue;
                var people = c.plan().approvalRole() == null ? entry.getValue() : c.plan().pendingApprovers();
                nodes.add(new WorkflowRecordTargets.Node(entry.getKey().code(),
                        entry.getKey() == SystemRole.HARDWARE_MANAGER ? "经理审核" : "组长审核", people));
            }
            return nodes;
        }
        if (c.restartingRole() != null && status == TaskStatus.PCB_EXPERT_REVIEWING)
            return List.of(new WorkflowRecordTargets.Node("DESIGNER_SUBMIT", "上传" + optionalFiles(task, c.restartingRole()) + "文件",
                    List.of(task.getDesignerEmployeeNo())));
        if (status == TaskStatus.PCB_EXPERT_REVIEWING || status == TaskStatus.SCHEMATIC_REVIEWING
                || status == TaskStatus.MUTUAL_CHECK_REVIEWING) return reviewNodes(task, status);
        String name = switch (status) {
            case FINISHED -> "结束";
            case MUTUAL_CHECK_PENDING_ASSIGNMENT -> pcb ? "PCB互检单分配" : "互检单分配";
            case SCHEMATIC_EXPERT_PENDING_ASSIGNMENT -> "分配硬件专家";
            default -> status.displayName();
        };
        return List.of(new WorkflowRecordTargets.Node(status.name(), name,
                TaskReviewerAssignmentCodec.decodeReviewerEmployeeNos(nextOperatorEmployeeNos(c))));
    }

    private void appendHistory(TransitionContext context) {
        WorkflowAction action = context.action();
        String comment = context.comment();
        TaskFlowRecord record = new TaskFlowRecord();
        record.setId(flowMapper.nextId());
        record.setTaskId(context.task().getId());
        record.setAction(action.name());
        var task = context.task();
        boolean pcb = task.workflowReviewType() == ReviewType.PCB;
        String current = context.fromStatus().displayName();
        String result = action.actionName();
        switch (action) {
            case START_PCB_PROCESS_STRUCTURE_REVIEW -> {
                String files = optionalFiles(task, context.restartingRole());
                current = "上传" + files + "文件";
                result = "开启" + files.replace("、", "") + "评审";
            }
            case START_PCB_MATUAL_ASSIGNMENT -> {
                current = designerStep(task, context.fromStatus());
                result = "开启PCB互检单分配";
            }
            case START_PCB_MATUAL_REVIEW, START_SCHEMATIC_MATUAL_REVIEW -> {
                current = pcb ? "PCB互检单分配" : "互检单分配";
                result = "分配" + names(context.reviewerEmployeeNos()) + "进行" + mutualName(task);
            }
            case PENDING_FINISH -> {
                current = "经理与组长审核";
                result = "提交审核";
            }
            case START_SCHEMATIC_EXPERT_ASSIGNMENT, START_SCHEMATIC_EMC_REVIEW -> {
                current = designerStep(task, context.fromStatus());
                result = current;
            }
            case START_SCHEMATIC_EXPERT_REVIEW -> {
                current = "分配硬件专家";
                result = "分配" + names(reviewerEmployeeNosForRoles(task, ReviewRole.HARDWARE)) + "进行硬件评审";
            }
            case FINISH -> {
                current = context.plan().approvalRole() == SystemRole.HARDWARE_MANAGER ? "经理审核" : "组长审核";
                result = "审核通过";
            }
            case RETURN -> {
                result = "驳回";
                if (context.fromStatus() == TaskStatus.PENDING_FINISH && context.plan().approvalRole() != null)
                    current = context.plan().approvalRole() == SystemRole.HARDWARE_MANAGER ? "经理审核" : "组长审核";
                else if (context.fromStatus() == TaskStatus.PENDING_FINISH) current = "审核阶段退回";
                else if (context.currentNode() != null) current = context.currentNode();
                else if (context.fromStatus() == TaskStatus.MUTUAL_CHECK_REVIEWING) current = mutualName(task);
                else if (context.fromStatus() == TaskStatus.FINISHED) current = "结束";
            }
            default -> { }
        }
        record.setOperateEmployeeNo(context.operatorEmployeeNo());
        record.setComment(comment == null || comment.isBlank() ? null : comment);
        record.setFromStatus(context.fromStatus().name());
        record.setToStatus(context.plan().targetStatus().name());
        if (context.plan().approvalRole() != null) record.setApprovalRole(context.plan().approvalRole().code());
        WorkflowRecordTargets.snapshot(record, current, result, transitionNodes(context));
        flowMapper.insert(record);
    }

    /** 为流转日志生成下一步处理人快照，按节点补全设计者、分配组长或硬件部经理。 */
    private String nextOperatorEmployeeNos(TransitionContext context) {
        ReviewTaskRecord task = context.task();
        return switch (context.plan().targetStatus()) {
            case PENDING_INITIATION -> task.getDesignerEmployeeNo();
            case MUTUAL_CHECK_PENDING_ASSIGNMENT -> task.workflowReviewType() == ReviewType.PCB
                    ? TaskReviewerAssignmentCodec.encodeReviewerEmployeeNos(
                            reviewerWhitelistApplicationService.findSystemRoleEmployeeNos(SystemRole.PCB_LEADER))
                    : task.getExpertLeaderEmployeeNo();
            case SCHEMATIC_EXPERT_PENDING_ASSIGNMENT -> TaskReviewerAssignmentCodec.encodeReviewerEmployeeNos(
                    reviewerWhitelistApplicationService.findSystemRoleEmployeeNos(SystemRole.HARDWARE_MANAGER));
            default -> task.getAssignedReviewerEmployeeNos();
        };
    }

    private record TransitionCommand(WorkflowAction action, String comment, List<String> reviewerEmployeeNos,
                                    List<TaskReviewerAssignment> reviewerAssignments) {
        /**
         * 校验人员工号非空白，去除首尾空格并去重。
         * 将省略的列表转为空列表，并复制按角色分配集合。
         */
        public TransitionCommand {
            if (reviewerEmployeeNos != null && reviewerEmployeeNos.stream().anyMatch(employeeNo -> employeeNo == null || employeeNo.isBlank())) {
                throw new BusinessException(ErrorCode.VALIDATION_ERROR, "评审人员工号不能为空");
            }
            reviewerEmployeeNos = reviewerEmployeeNos == null ? List.of() : reviewerEmployeeNos.stream().map(String::trim).distinct().toList();
            reviewerAssignments = reviewerAssignments == null ? List.of() : List.copyOf(reviewerAssignments);
        }

        /**
         * 构造不含按角色分配的单动作命令，用于普通动作或仅按工号分配的互检动作。
         */
        public TransitionCommand(WorkflowAction action, String comment, List<String> reviewerEmployeeNos) {
            this(action, comment, reviewerEmployeeNos, List.of());
        }
    }

    /** 流程推进命令；公开入口根据任务上下文推导动作，动作列表仅用于服务内部组合流程。 */
    public record TransitionBatchCommand(List<WorkflowAction> actions, String comment, List<String> reviewerEmployeeNos,
                                         List<TaskReviewerAssignment> reviewerAssignments) {
        /**
         * 归一化人员列表。
         */
        public TransitionBatchCommand {
            if (actions != null && actions.stream().anyMatch(action -> action == null)) {
                throw new BusinessException(ErrorCode.VALIDATION_ERROR, "流程动作不能为空");
            }
            actions = actions == null ? List.of() : List.copyOf(actions);
            reviewerEmployeeNos = reviewerEmployeeNos == null ? List.of() : reviewerEmployeeNos.stream().map(String::trim).distinct().toList();
            reviewerAssignments = reviewerAssignments == null ? List.of() : List.copyOf(reviewerAssignments);
        }

        /**
         * 构造不含按角色分配的批量命令，保留原有动作顺序及流转说明。
         */
        public TransitionBatchCommand(List<WorkflowAction> actions, String comment, List<String> reviewerEmployeeNos) {
            this(actions, comment, reviewerEmployeeNos, List.of());
        }
    }


    public record WorkflowView(Long taskId, TaskStatus fromStatus, TaskStatus toStatus,
                               List<String> assignedReviewerEmployeeNos) {
        /**
         * 复制当前处理人工号列表，使返回值保留本次流转后的人员快照。
         */
        public WorkflowView {
            assignedReviewerEmployeeNos = List.copyOf(assignedReviewerEmployeeNos);
        }
    }

    /** 某位评审人必须针对 sources 中任一来源完成正式提交；互检固定项和额外意见属于同一提交阶段。 */
    private record ReviewerSubmissionRequirement(String employeeNo, TaskStatus stage, ReviewRole role) { }


    /** 当前动作的状态变更计划；finishing 为 true 时才会执行结束任务的快照、归档和邮件。 */
    private record TransitionPlan(TaskStatus targetStatus, boolean finishing, SystemRole approvalRole,
                                  List<String> pendingApprovers) {
        /**
         * 构造未指定本次确认角色及剩余待确认人员的流转计划。
         */
        private TransitionPlan(TaskStatus targetStatus, boolean finishing) {
            this(targetStatus, finishing, null, List.of());
        }
    }

    /** 保存一次流转已确认的任务、操作人、原状态、目标计划和人员分配，供写入任务及审计时使用。 */
    private record TransitionContext(ReviewTaskRecord task, WorkflowAction action, String comment, String operatorEmployeeNo,
                                     TaskStatus fromStatus, TransitionPlan plan, List<String> reviewerEmployeeNos,
                                     List<TaskReviewerAssignment> reviewerAssignments, ReviewRole restartingRole, String currentNode) {
        /**
         * 根据已更新的任务记录返回任务 ID、前后状态及当前处理人工号。
         */
        private WorkflowView toView() {
            return new WorkflowView(task.getId(), fromStatus, plan.targetStatus(),
                    TaskReviewerAssignmentCodec.decodeReviewerEmployeeNos(task.getAssignedReviewerEmployeeNos()));
        }
    }
}

