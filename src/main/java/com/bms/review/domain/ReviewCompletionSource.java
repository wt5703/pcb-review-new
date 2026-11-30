package com.bms.review.domain;

import io.swagger.v3.oas.annotations.media.Schema;

/** 仅用于兼容评审完成接口的原有 sourceType 参数，不作为意见分类或存储字段。 */
@Schema(description = "评审完成接口沿用的来源参数；意见分类仍使用 ReviewRole 和 OpinionType")
public enum ReviewCompletionSource {
    PCB_REVIEW,
    SCHEMATIC_REVIEW,
    PCB_PROCESS_REVIEW,
    PCB_STRUCTURE_REVIEW,
    MUTUAL_CHECK_ITEM,
    MUTUAL_EXTRA
}
