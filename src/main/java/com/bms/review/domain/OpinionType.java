package com.bms.review.domain;

import io.swagger.v3.oas.annotations.media.Schema;

/** 意见的产生方式；与 ReviewRole 组合表达五个专业、三种意见类型。 */
@Schema(description = "意见类型：REVIEW 评审意见；MUTUAL_CHECK_ITEM 互检单意见（关联任务检查项）；EXTRA 额外意见。专业由 reviewRole 单独表达。", enumAsRef = true)
public enum OpinionType {
    REVIEW("评审意见"),
    MUTUAL_CHECK_ITEM("互检单意见"),
    EXTRA("额外意见");

    private final String displayName;

    OpinionType(String displayName) { this.displayName = displayName; }

    public String displayName() { return displayName; }
}
