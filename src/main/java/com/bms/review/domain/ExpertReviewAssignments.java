package com.bms.review.domain;

import com.bms.task.domain.TaskReviewerAssignment;
import com.bms.task.domain.ReviewType;

import java.util.List;

/** 专家阶段的角色分配规则，供意见和专家检查单复用。 */
public record ExpertReviewAssignments(
        List<TaskReviewerAssignment> assignments,
        List<String> activeEmployeeNos,
        List<String> configuredRoleCodes,
        String designerEmployeeNo,
        String leaderEmployeeNo,
        boolean schematicExpertReview,
        ReviewType workflowType) {

    public ExpertReviewAssignments {
        assignments = List.copyOf(assignments);
        activeEmployeeNos = List.copyOf(activeEmployeeNos);
        configuredRoleCodes = List.copyOf(configuredRoleCodes);
    }

    public List<ReviewRole> roles(String employeeNo) {
        if (employeeNo == null || employeeNo.isBlank()) return List.of();
        List<ReviewRole> allowed = List.of(ReviewRole.PCB, ReviewRole.EMC, ReviewRole.HARDWARE);
        if (!assignments.isEmpty()) return assignments.stream().filter(a -> a.reviewerEmployeeNos().contains(employeeNo))
                .map(TaskReviewerAssignment::reviewRole).filter(allowed::contains).distinct().toList();
        if (schematicExpertReview && employeeNo.equals(designerEmployeeNo) && !employeeNo.equals(leaderEmployeeNo)) return List.of();
        if (!employeeNo.equals(leaderEmployeeNo) && !activeEmployeeNos.contains(employeeNo)) return List.of();
        if (!configuredRoleCodes.isEmpty()) return allowed.stream().filter(role -> configuredRoleCodes.contains(role.name())).toList();
        return List.of(workflowType == ReviewType.PCB ? ReviewRole.PCB : ReviewRole.HARDWARE);
    }

    public static String templateType(ReviewRole role) {
        return CheckScene.forReviewRole(role).name();
    }

    public boolean isChecklistOwner(ReviewRole role, String employeeNo) {
        if (role == null || !roles(employeeNo).contains(role)) return false;
        if (!assignments.isEmpty()) {
            var owners = assignments.stream().filter(a -> a.reviewRole() == role)
                    .flatMap(a -> a.reviewerEmployeeNos().stream()).distinct().toList();
            return owners.equals(List.of(employeeNo));
        }
        return activeEmployeeNos.isEmpty() ? employeeNo.equals(leaderEmployeeNo) : activeEmployeeNos.equals(List.of(employeeNo));
    }
}
