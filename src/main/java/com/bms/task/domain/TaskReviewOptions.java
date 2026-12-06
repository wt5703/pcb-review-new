package com.bms.task.domain;

import com.bms.review.domain.ReviewRole;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;

/** ECN 的具体流程、单选变更原因及任务指定的邮件抄送人员。 */
public record TaskReviewOptions(ReviewType ecnReviewType, String changeReason,
                                List<CcRecipient> ccRecipients) {
    public static final TaskReviewOptions EMPTY = new TaskReviewOptions(null, null, List.of(), List.of());

    /** 抄送人员统一模型；category 使用 PROCESS 或 STRUCTURE。 */
    public record CcRecipient(String category, String employeeNo) {
        public CcRecipient {
            category = category == null ? "" : category.trim().toUpperCase();
            employeeNo = employeeNo == null ? "" : employeeNo.trim();
            if (!category.equals("PROCESS") && !category.equals("STRUCTURE")) {
                throw new IllegalArgumentException("抄送类别必须是 PROCESS 或 STRUCTURE");
            }
            if (employeeNo.isBlank() || employeeNo.contains(",") || employeeNo.contains(";")) {
                throw new IllegalArgumentException("抄送人工号不能为空或包含分隔符");
            }
        }
    }

    /** 兼容旧调用方；新代码应使用带类别的统一抄送人员集合。 */
    public TaskReviewOptions(ReviewType ecnReviewType, String changeReason,
                             List<String> processCcEmployeeNos, List<String> structureCcEmployeeNos) {
        this(ecnReviewType, changeReason, merge(processCcEmployeeNos, structureCcEmployeeNos));
    }

    public TaskReviewOptions {
        if (ecnReviewType == ReviewType.ECN) throw new IllegalArgumentException("ECN 的具体流程只能选择 PCB 或 SCHEMATIC");
        changeReason = changeReason == null ? null : changeReason.trim();
        ccRecipients = normalize(ccRecipients);
    }

    private static List<CcRecipient> merge(List<String> process, List<String> structure) {
        List<CcRecipient> result = new java.util.ArrayList<>();
        normalizeLegacy(process).forEach(employeeNo -> result.add(new CcRecipient("PROCESS", employeeNo)));
        normalizeLegacy(structure).forEach(employeeNo -> result.add(new CcRecipient("STRUCTURE", employeeNo)));
        return result;
    }

    private static List<String> normalizeLegacy(List<String> values) {
        if (values == null) return List.of();
        if (values.stream().anyMatch(value -> value == null || value.isBlank() || value.contains(",") || value.contains(";"))) {
            throw new IllegalArgumentException("抄送人工号不能为空或包含分隔符");
        }
        return values.stream().filter(Objects::nonNull).map(String::trim).filter(value -> !value.isBlank()).distinct().toList();
    }

    private static List<CcRecipient> normalize(List<CcRecipient> values) {
        if (values == null) return List.of();
        LinkedHashSet<String> keys = new LinkedHashSet<>();
        List<CcRecipient> result = new java.util.ArrayList<>();
        for (CcRecipient value : values) {
            if (value == null) continue;
            if (keys.add(value.category() + ":" + value.employeeNo())) result.add(value);
        }
        return List.copyOf(result);
    }

    /** 兼容已有业务代码，按类别读取抄送人员。 */
    public List<String> processCcEmployeeNos() {
        return ccRecipients.stream().filter(item -> item.category().equals("PROCESS")).map(CcRecipient::employeeNo).toList();
    }

    /** 兼容已有业务代码，按类别读取抄送人员。 */
    public List<String> structureCcEmployeeNos() {
        return ccRecipients.stream().filter(item -> item.category().equals("STRUCTURE")).map(CcRecipient::employeeNo).toList();
    }

    public List<String> ccEmployeeNos(List<ReviewRole> roles) {
        return ccRecipients.stream()
                .filter(item -> (item.category().equals("PROCESS") && roles.contains(ReviewRole.PROCESS))
                        || (item.category().equals("STRUCTURE") && roles.contains(ReviewRole.STRUCTURE)))
                .map(CcRecipient::employeeNo).distinct().toList();
    }

    public void validateSubmission(ReviewType reviewType, List<ReviewRole> roles) {
        if (reviewType == ReviewType.ECN) {
            if (ecnReviewType == null) throw new IllegalArgumentException("ECN 变更必须选择 PCB 或原理图流程");
            if (changeReason == null || changeReason.isBlank()) throw new IllegalArgumentException("ECN 变更必须选择变更原因");
        }
        if (roles.contains(ReviewRole.PROCESS) && processCcEmployeeNos().isEmpty()) {
            throw new IllegalArgumentException("选择工艺评审时必须选择工艺邮件抄送人");
        }
        if (roles.contains(ReviewRole.STRUCTURE) && structureCcEmployeeNos().isEmpty()) {
            throw new IllegalArgumentException("选择结构评审时必须选择结构邮件抄送人");
        }
    }
}
