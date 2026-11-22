package com.bms.task.domain;

import com.bms.review.domain.ReviewRole;

import java.util.List;
import java.util.stream.Stream;

/** ECN 的具体流程、单选变更原因及任务指定的邮件抄送人员。 */
public record TaskReviewOptions(ReviewType ecnReviewType, String changeReason,
                                List<String> processCcEmployeeNos, List<String> structureCcEmployeeNos) {
    public static final TaskReviewOptions EMPTY = new TaskReviewOptions(null, null, List.of(), List.of());

    public TaskReviewOptions {
        if (ecnReviewType == ReviewType.ECN) throw new IllegalArgumentException("ECN 的具体流程只能选择 PCB 或 SCHEMATIC");
        changeReason = changeReason == null ? null : changeReason.trim();
        processCcEmployeeNos = normalize(processCcEmployeeNos);
        structureCcEmployeeNos = normalize(structureCcEmployeeNos);
    }

    private static List<String> normalize(List<String> values) {
        if (values == null) return List.of();
        if (values.stream().anyMatch(value -> value == null || value.isBlank() || value.contains(","))) {
            throw new IllegalArgumentException("抄送人工号不能为空或包含逗号");
        }
        return values.stream().map(String::trim).distinct().toList();
    }

    public List<String> ccEmployeeNos(List<ReviewRole> roles) {
        return Stream.concat(roles.contains(ReviewRole.PROCESS_EXPERT) ? processCcEmployeeNos.stream() : Stream.empty(),
                roles.contains(ReviewRole.STRUCTURE_EXPERT) ? structureCcEmployeeNos.stream() : Stream.empty()).distinct().toList();
    }

    public void validateSubmission(ReviewType reviewType, List<ReviewRole> roles) {
        if (reviewType == ReviewType.ECN) {
            if (ecnReviewType == null) throw new IllegalArgumentException("ECN 变更必须选择 PCB 或原理图流程");
            if (changeReason == null || changeReason.isBlank()) throw new IllegalArgumentException("ECN 变更必须选择变更原因");
        }
        if (roles.contains(ReviewRole.PROCESS_EXPERT) && processCcEmployeeNos.isEmpty()) {
            throw new IllegalArgumentException("选择工艺评审时必须选择工艺邮件抄送人");
        }
        if (roles.contains(ReviewRole.STRUCTURE_EXPERT) && structureCcEmployeeNos.isEmpty()) {
            throw new IllegalArgumentException("选择结构评审时必须选择结构邮件抄送人");
        }
    }
}
