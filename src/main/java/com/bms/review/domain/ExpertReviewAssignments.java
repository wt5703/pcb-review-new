package com.bms.review.domain;

import com.bms.task.domain.TaskReviewerAssignment;
import com.bms.task.domain.TaskReviewerAssignmentCodec;
import com.bms.task.domain.ReviewType;
import com.bms.task.infrastructure.ReviewTaskRecord;
import java.util.Arrays;
import java.util.List;

/** 专家阶段的角色分配规则，供意见和专家检查单复用。 */
public final class ExpertReviewAssignments {
    private ExpertReviewAssignments() { }

    public static List<ReviewRole> roles(ReviewTaskRecord task, String employeeNo) {
        if (employeeNo == null || employeeNo.isBlank()) return List.of();
        List<ReviewRole> allowed = List.of(ReviewRole.PCB, ReviewRole.EMC, ReviewRole.HARDWARE);
        var assignments = TaskReviewerAssignmentCodec.decode(task.getReviewerAssignments());
        if (!assignments.isEmpty()) return assignments.stream().filter(a -> a.reviewerEmployeeNos().contains(employeeNo))
                .map(TaskReviewerAssignment::reviewRole).filter(allowed::contains).distinct().toList();
        if (employeeNo.equals(task.getDesignerEmployeeNo()) && !employeeNo.equals(task.getExpertLeaderEmployeeNo())
                && "SCHEMATIC_REVIEWING".equals(task.getStatus())) return List.of();
        if (!employeeNo.equals(task.getExpertLeaderEmployeeNo()) && !TaskReviewerAssignmentCodec.decodeReviewerEmployeeNos(task.getAssignedReviewerEmployeeNos()).contains(employeeNo)) return List.of();
        if (task.getReviewRoles() != null && !task.getReviewRoles().isBlank()) return allowed.stream()
                .filter(role -> Arrays.stream(task.getReviewRoles().split(",")).anyMatch(value -> role.name().equals(value.trim()))).toList();
        return List.of(task.workflowReviewType() == ReviewType.PCB ? ReviewRole.PCB : ReviewRole.HARDWARE);
    }

    public static String templateType(ReviewRole role) {
        return switch (role) {
            case PCB -> "PCB";
            case HARDWARE -> "SCHEMATIC";
            case EMC -> "EMC";
            case PROCESS -> "PROCESS";
            case STRUCTURE -> "STRUCTURE";
            default -> throw new IllegalArgumentException("该角色没有设计评审检查单");
        };
    }
}
