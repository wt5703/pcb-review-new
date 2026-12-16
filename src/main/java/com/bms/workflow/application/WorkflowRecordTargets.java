package com.bms.workflow.application;

import com.bms.review.domain.ReviewRole;
import com.bms.task.domain.ReviewType;
import com.bms.task.domain.TaskStatus;
import com.bms.task.infrastructure.ReviewTaskRecord;
import com.bms.workflow.infrastructure.TaskFlowRecord;

import java.util.Arrays;
import java.util.List;

/** 使用实际流转记录和任务所选角色推导审计界面的下一业务节点。 */
public final class WorkflowRecordTargets {
    private static final Node PCB_MUTUAL_ASSIGNMENT = new Node("MUTUAL_CHECK_PENDING_ASSIGNMENT", "PCB互检单待分配");
    private static final Node HARDWARE_ASSIGNMENT = new Node("SCHEMATIC_EXPERT_PENDING_ASSIGNMENT", "待分配硬件专家");
    private static final Node APPROVAL = new Node("PENDING_FINISH", "待审核");

    private WorkflowRecordTargets() { }

    public static List<Node> forRecord(ReviewTaskRecord task, TaskFlowRecord record, TaskStatus to) {
        if (record.getTargetNodes() != null) {
            try {
                return JSON.readValue(record.getTargetNodes(), new com.fasterxml.jackson.core.type.TypeReference<List<Node>>() {});
            } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
                throw new IllegalStateException("流程日志下一节点格式错误", e);
            }
        }
        boolean pcb = task.workflowReviewType() == ReviewType.PCB;
        var targets = switch (record.getAction()) {
            case "CREATE" -> pcb ? selectedRoles(task, ReviewRole.HARDWARE, ReviewRole.PCB, ReviewRole.EMC)
                    : List.of(new Node("MUTUAL_CHECK_PENDING_ASSIGNMENT", "互检单待分配"));
            case "EXPERT_REVIEW_COMPLETED" -> pcb ? optionalReviews(task) : List.of(APPROVAL);
            case "START_PCB_PROCESS_STRUCTURE_REVIEW" -> optionalReviews(task);
            case "START_PCB_MATUAL_ASSIGNMENT", "SUBMIT_STRUCTURE_ENGINEER_FILE" -> List.of(PCB_MUTUAL_ASSIGNMENT);
            case "SUBMIT_STRUCTURE_SELF_CHECK" -> List.of(new Node("STRUCTURE_MUTUAL_CHECK_PENDING_ASSIGNMENT", "结构互检单待分配"));
            case "ASSIGN_STRUCTURE_MUTUAL_REVIEWER" -> List.of(new Node("STRUCTURE_MUTUAL_REVIEWING", "结构互检单互检"));
            case "REVIEW_COMPLETED" -> "完成工艺评审".equals(record.getActionName()) ? List.of(PCB_MUTUAL_ASSIGNMENT)
                    : List.of(new Node("PENDING_DESIGNER_FILE", "待设计者上传文件"));
            case "UPLOAD_STRUCTURE_DESIGNER_FILE" -> List.of(new Node("PENDING_ENGINEER_FILE", "待结构专家上传文件"));
            case "START_PCB_MATUAL_REVIEW" -> List.of(new Node("MUTUAL_CHECK_REVIEWING", "PCB互检单互检"));
            case "START_SCHEMATIC_MATUAL_REVIEW", "START_SCHEMATIC_EXPERT_ASSIGNMENT" -> List.of(HARDWARE_ASSIGNMENT);
            case "MUTUAL_REVIEW_COMPLETED" -> List.of(pcb ? APPROVAL : HARDWARE_ASSIGNMENT);
            case "START_SCHEMATIC_EXPERT_REVIEW" -> selectedRoles(task, ReviewRole.EMC, ReviewRole.HARDWARE);
            case "FINISH" -> List.of(to == TaskStatus.FINISHED ? new Node("FINISHED", "结束") : APPROVAL);
            default -> List.<Node>of();
        };
        return targets.isEmpty() && to != null ? List.of(new Node(to.name(), to.displayName())) : targets;
    }

    private static List<Node> optionalReviews(ReviewTaskRecord task) {
        var selected = selectedRoles(task, ReviewRole.STRUCTURE, ReviewRole.PROCESS);
        return selected.isEmpty() ? List.of(PCB_MUTUAL_ASSIGNMENT) : selected;
    }

    private static List<Node> selectedRoles(ReviewTaskRecord task, ReviewRole... roles) {
        if (task.getReviewRoles() == null) return List.of();
        var selected = Arrays.stream(task.getReviewRoles().split(",")).map(String::trim).toList();
        return Arrays.stream(roles).filter(role -> selected.contains(role.name()))
                .map(role -> new Node(role.name(), role.displayName())).toList();
    }

    private static final com.fasterxml.jackson.databind.ObjectMapper JSON = new com.fasterxml.jackson.databind.ObjectMapper();

    public record Node(String code, String name, List<String> employeeNos) {
        public Node(String code, String name) { this(code, name, List.of()); }
    }

    public static void snapshot(TaskFlowRecord record, String current, String result, List<Node> nodes) {
        record.setFromStatusName(current);
        record.setActionName(result);
        record.setNextOperatorEmployeeNos(com.bms.task.infrastructure.TaskReviewerAssignmentCodec.encodeReviewerEmployeeNos(
                nodes.stream().flatMap(node -> node.employeeNos().stream()).distinct().toList()));
        try {
            record.setTargetNodes(JSON.writeValueAsString(nodes));
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new IllegalStateException("流程日志下一节点无法保存", e);
        }
    }
}
