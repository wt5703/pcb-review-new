package com.bms.review.domain;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * @author 王涛
 * @date 2026-09-15
 * @description 任务创建时选择的业务评审角色。该枚举只表达“由谁评审什么”，不承担流程节点分配或权限控制职责。
 */
@Schema(description = "业务评审专业：HARDWARE 硬件、EMC EMC、PCB PCB、PROCESS 工艺、STRUCTURE 结构。用于任务角色和意见专业分类，不表示流程阶段。", enumAsRef = true)
public enum ReviewRole {
    HARDWARE("硬件评审"),
    EMC("EMC评审"),
    PCB("PCB评审"),
    PROCESS("工艺评审"),
    STRUCTURE("结构评审");

    private final String displayName;

    ReviewRole(String displayName) {
        this.displayName = displayName;
    }

    public String displayName() {
        return displayName;
    }
}
