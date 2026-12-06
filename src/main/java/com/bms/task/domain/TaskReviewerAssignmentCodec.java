package com.bms.task.domain;

import com.bms.review.domain.ReviewRole;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.stream.Collectors;

/**
 * @author 王涛
 * @date 2026-09-28
 * @description 负责任务评审角色与专家映射的轻量序列化，避免重新引入已废弃的任务评审人关联表。
 */
public final class TaskReviewerAssignmentCodec {
    private TaskReviewerAssignmentCodec() { }

    /** 格式为 ROLE:employeeNo,employeeNo;ROLE:employeeNo，角色和人员工号均来自受控输入。 */
    public static String encode(List<TaskReviewerAssignment> assignments) {
        if (assignments == null || assignments.isEmpty()) {
            return "";
        }
        return assignments.stream()
                .map(assignment -> assignment.reviewRole().name() + ":" + String.join(",", assignment.reviewerEmployeeNos()))
                .collect(Collectors.joining(";"));
    }

    /** 兼容历史任务的空字段；非法历史片段忽略，不阻塞既有任务查看。 */
    public static List<TaskReviewerAssignment> decode(String persistedValue) {
        if (persistedValue == null || persistedValue.isBlank()) {
            return List.of();
        }
        List<TaskReviewerAssignment> assignments = new ArrayList<>();
        for (String segment : persistedValue.split(";")) {
            String[] pair = segment.split(":", 2);
            if (pair.length != 2 || pair[0].isBlank()) {
                continue;
            }
            try {
                ReviewRole role = ReviewRole.valueOf(pair[0].trim());
                List<String> reviewerEmployeeNos = pair[1].isBlank() ? List.of() : java.util.Arrays.stream(pair[1].split(","))
                        .filter(value -> !value.isBlank())
                        .map(String::trim)
                        .distinct()
                        .toList();
                assignments.add(new TaskReviewerAssignment(role, reviewerEmployeeNos));
            } catch (IllegalArgumentException ignored) {
                // 历史数据异常时按无该角色处理，避免单条旧数据阻塞任务列表。
            }
        }
        return List.copyOf(assignments);
    }

    /**
     * assigned_reviewer_employee_nos 是当前流程节点仍待处理人员的快照，和创建时的角色—人员配置分开保存。
     * 使用 LinkedHashSet 保持人员加入顺序，便于接口返回和排查流程流转。
     */
    public static List<String> decodeReviewerEmployeeNos(String persistedValue) {
        if (persistedValue == null || persistedValue.isBlank()) {
            return List.of();
        }
        LinkedHashSet<String> employeeNos = new LinkedHashSet<>();
        for (String value : persistedValue.split(",")) {
            if (value == null || value.isBlank()) {
                continue;
            }
            try {
                employeeNos.add(value.trim());
            } catch (RuntimeException ignored) {
                // 容错读取历史脏数据，避免单条任务阻塞待办列表。
            }
        }
        return List.copyOf(employeeNos);
    }

    public static String encodeReviewerEmployeeNos(Collection<String> reviewerEmployeeNos) {
        if (reviewerEmployeeNos == null || reviewerEmployeeNos.isEmpty()) {
            return "";
        }
        return reviewerEmployeeNos.stream()
                .filter(employeeNo -> employeeNo != null && !employeeNo.isBlank())
                .map(String::trim)
                .distinct()
                .collect(Collectors.joining(","));
    }

    /** 将统一抄送人员编码为 CATEGORY:employeeNo;CATEGORY:employeeNo。 */
    public static String encodeCcRecipients(List<TaskReviewOptions.CcRecipient> recipients) {
        if (recipients == null || recipients.isEmpty()) return "";
        return recipients.stream()
                .map(item -> item.category() + ":" + item.employeeNo())
                .distinct()
                .collect(Collectors.joining(";"));
    }

    /** 读取新格式，并兼容升级前仅保存工号逗号串的记录。 */
    public static List<TaskReviewOptions.CcRecipient> decodeCcRecipients(String persistedValue) {
        if (persistedValue == null || persistedValue.isBlank()) return List.of();
        List<TaskReviewOptions.CcRecipient> result = new ArrayList<>();
        for (String segment : persistedValue.split(";")) {
            String value = segment == null ? "" : segment.trim();
            if (value.isBlank()) continue;
            String[] pair = value.split(":", 2);
            if (pair.length == 2 && !pair[0].isBlank() && !pair[1].isBlank()) {
                try {
                    result.add(new TaskReviewOptions.CcRecipient(pair[0], pair[1]));
                } catch (IllegalArgumentException ignored) {
                    // 忽略非法历史片段，不阻塞任务读取。
                }
                continue;
            }
            // 未标注类别的历史人员同时适用于工艺和结构邮件。
            for (String employeeNo : value.split(",")) {
                if (!employeeNo.isBlank()) {
                    result.add(new TaskReviewOptions.CcRecipient("PROCESS", employeeNo));
                    result.add(new TaskReviewOptions.CcRecipient("STRUCTURE", employeeNo));
                }
            }
        }
        return result.stream().distinct().toList();
    }

    /** 兼容升级前分开的工艺/结构抄送字段。 */
    public static List<TaskReviewOptions.CcRecipient> decodeCcRecipients(String process, String structure) {
        List<TaskReviewOptions.CcRecipient> result = new ArrayList<>();
        if (process != null) {
            for (String employeeNo : process.split(",")) {
                if (!employeeNo.isBlank()) result.add(new TaskReviewOptions.CcRecipient("PROCESS", employeeNo));
            }
        }
        if (structure != null) {
            for (String employeeNo : structure.split(",")) {
                if (!employeeNo.isBlank()) result.add(new TaskReviewOptions.CcRecipient("STRUCTURE", employeeNo));
            }
        }
        return result.stream().distinct().toList();
    }
}
