package com.bms.task.domain;

/**
 * @author 王涛
 * @date 2026-09-11
 * @description 区分 PCB、原理图及 ECN 变更任务；ECN 根据用户选择复用 PCB 或原理图流程。
 */


public enum ReviewType {
    PCB,
    SCHEMATIC,
    ECN;

    /** ECN 的任务类型保持独立，业务流程使用其选定的 PCB 或原理图类型；未完成选择的草稿返回 null。 */
    public ReviewType workflowType(ReviewType ecnReviewType) {
        if (ecnReviewType == ECN) throw new IllegalArgumentException("ECN 的具体流程只能选择 PCB 或 SCHEMATIC");
        return this == ECN ? ecnReviewType : this;
    }
}
