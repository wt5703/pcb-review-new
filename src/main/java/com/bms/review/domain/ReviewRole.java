package com.bms.review.domain;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * @author 王涛
 * @date 2026-09-15
 * @description 任务创建时选择的业务评审角色。该枚举只表达“由谁评审什么”，不承担流程节点分配或权限控制职责。
 */
@Schema(description = "设计评审专业及 PCB 报废白名单职责。报废职责仅用于报废流程。", enumAsRef = true)
public enum ReviewRole {
    HARDWARE("硬件评审"),
    EMC("EMC评审"),
    PCB("PCB评审"),
    PROCESS("工艺评审"),
    STRUCTURE("结构评审"),
    PLANNING("计划"),
    RND("研发"),
    SCRAP_PROCESS("工艺"),
    QUALITY("质量"),
    WAREHOUSE("仓库");

    public static final java.util.List<ReviewRole> DESIGN_REVIEW_ROLES = java.util.List.of(HARDWARE, EMC, PCB, PROCESS, STRUCTURE);

    private final String displayName;

    ReviewRole(String displayName) {
        this.displayName = displayName;
    }

    public String displayName() {
        return displayName;
    }
}
