package com.bms.workflow.application;

import com.bms.common.BusinessException;
import com.bms.common.ErrorCode;
import com.bms.review.domain.ReviewRole;
import com.bms.task.domain.ReviewType;
import com.bms.task.domain.TaskStatus;
import com.bms.task.infrastructure.ReviewTaskRecord;
import com.bms.workflow.domain.WorkflowAction;

/**
 * 根据任务当前主阶段和已配置评审角色推导下一步主流程动作。
 * <p>该类只负责规划，不执行数据库写入、不校验操作者权限，也不处理结构分支内部状态。</p>
 */
public final class WorkflowTransitionPlanner {

    public WorkflowAction plan(ReviewTaskRecord task) {
        TaskStatus status = TaskStatus.valueOf(task.getStatus());
        return switch (status) {
            case PCB_EXPERT_REVIEWING -> {
                if (task.workflowReviewType() == ReviewType.PCB
                        && (hasReviewRole(task, ReviewRole.PROCESS) || hasReviewRole(task, ReviewRole.STRUCTURE))) {
                    yield WorkflowAction.START_PCB_PROCESS_STRUCTURE_REVIEW;
                }
                yield task.workflowReviewType() == ReviewType.PCB
                        ? WorkflowAction.START_PCB_MATUAL_ASSIGNMENT
                        : WorkflowAction.START_SCHEMATIC_MATUAL_REVIEW;
            }
            case PCB_PROCESS_STRUCTURE_REVIEWING -> WorkflowAction.START_PCB_MATUAL_ASSIGNMENT;
            case MUTUAL_CHECK_PENDING_ASSIGNMENT -> task.workflowReviewType() == ReviewType.PCB
                    ? WorkflowAction.START_PCB_MATUAL_REVIEW : WorkflowAction.START_SCHEMATIC_MATUAL_REVIEW;
            case MUTUAL_CHECK_REVIEWING -> task.workflowReviewType() == ReviewType.PCB
                    ? WorkflowAction.PENDING_FINISH : WorkflowAction.START_SCHEMATIC_EXPERT_ASSIGNMENT;
            case SCHEMATIC_EXPERT_PENDING_ASSIGNMENT -> WorkflowAction.START_SCHEMATIC_EXPERT_REVIEW;
            case SCHEMATIC_REVIEWING -> WorkflowAction.PENDING_FINISH;
            case PENDING_FINISH -> WorkflowAction.FINISH;
            default -> throw new BusinessException(ErrorCode.TASK_STATUS_CONFLICT,
                    "当前任务状态没有可推导的流程推进动作");
        };
    }

    private boolean hasReviewRole(ReviewTaskRecord task, ReviewRole role) {
        return task.getReviewRoles() != null && java.util.Arrays.stream(task.getReviewRoles().split(","))
                .map(String::trim).anyMatch(role.name()::equals);
    }
}
