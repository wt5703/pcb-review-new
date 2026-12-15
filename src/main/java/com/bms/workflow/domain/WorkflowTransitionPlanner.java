package com.bms.workflow.domain;

import com.bms.common.BusinessException;
import com.bms.common.ErrorCode;
import com.bms.task.domain.ReviewType;
import com.bms.task.domain.TaskStatus;

import java.util.List;

/**
 * 根据任务主阶段、实际流程和评审角色，确定可推进的动作及可退回的节点。
 */
public final class WorkflowTransitionPlanner {

    public WorkflowAction plan(TaskStatus status, ReviewType workflowType, boolean hasProcessOrStructureReview) {
        return switch (status) {
            case PCB_EXPERT_REVIEWING -> {
                if (workflowType == ReviewType.PCB && hasProcessOrStructureReview) {
                    yield WorkflowAction.START_PCB_PROCESS_STRUCTURE_REVIEW;
                }
                yield workflowType == ReviewType.PCB
                        ? WorkflowAction.START_PCB_MATUAL_ASSIGNMENT
                        : WorkflowAction.START_SCHEMATIC_MATUAL_REVIEW;
            }
            case PCB_PROCESS_STRUCTURE_REVIEWING -> WorkflowAction.START_PCB_MATUAL_ASSIGNMENT;
            case MUTUAL_CHECK_PENDING_ASSIGNMENT -> workflowType == ReviewType.PCB
                    ? WorkflowAction.START_PCB_MATUAL_REVIEW : WorkflowAction.START_SCHEMATIC_MATUAL_REVIEW;
            case MUTUAL_CHECK_REVIEWING -> workflowType == ReviewType.PCB
                    ? WorkflowAction.PENDING_FINISH : WorkflowAction.START_SCHEMATIC_EXPERT_ASSIGNMENT;
            case SCHEMATIC_EXPERT_PENDING_ASSIGNMENT -> WorkflowAction.START_SCHEMATIC_EXPERT_REVIEW;
            case SCHEMATIC_REVIEWING -> WorkflowAction.PENDING_FINISH;
            case PENDING_FINISH -> WorkflowAction.FINISH;
            default -> throw new BusinessException(ErrorCode.TASK_STATUS_CONFLICT,
                    "当前任务状态没有可推导的流程推进动作");
        };
    }

    public List<TaskStatus> returnTargets(TaskStatus current, ReviewType workflowType) {
        if (workflowType == null) return List.of();
        return switch (workflowType) {
            case PCB -> switch (current) {
                case PCB_EXPERT_REVIEWING -> List.of(TaskStatus.PENDING_INITIATION);
                case PCB_PROCESS_STRUCTURE_REVIEWING -> List.of(TaskStatus.PCB_EXPERT_REVIEWING);
                case PENDING_FINISH -> List.of(TaskStatus.MUTUAL_CHECK_REVIEWING);
                default -> List.of();
            };
            case SCHEMATIC -> switch (current) {
                case MUTUAL_CHECK_REVIEWING -> List.of(TaskStatus.PENDING_INITIATION);
                case SCHEMATIC_REVIEWING -> List.of(TaskStatus.MUTUAL_CHECK_REVIEWING);
                case PENDING_FINISH -> List.of(TaskStatus.SCHEMATIC_REVIEWING);
                default -> List.of();
            };
            default -> List.of();
        };
    }
}
