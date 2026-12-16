package com.bms.workflow.domain;

/**
 * @author 王涛
 * @date 2026-09-18
 * @description 枚举任务流程域允许执行的状态推进动作；动作名称表达业务语义，避免在接口或应用服务中散落状态字符串。
 */
public enum WorkflowAction {
    CREATE("创建任务"),

    // PCB：首轮专家评审 → 工艺/结构并行评审 → PCB互检。
    START_PCB_PROCESS_STRUCTURE_REVIEW("开启工艺结构评审"),
    START_PCB_MATUAL_ASSIGNMENT("开启互检单分配"),
    START_PCB_MATUAL_REVIEW("开启互检单评审"),

    // 原理图：互检 → 硬件专家分配 → 硬件/EMC评审。
    START_SCHEMATIC_MATUAL_REVIEW("开启互检单评审"),
    START_SCHEMATIC_EMC_REVIEW("开启EMC评审"),
    START_SCHEMATIC_EXPERT_ASSIGNMENT("开启硬件专家分配"),
    START_SCHEMATIC_EXPERT_REVIEW("开启原理图专家评审"),

    // 两类任务共用：设计者提交审核 → 审核人确认 → 任务结束。
    PENDING_FINISH("提交审核"),
    FINISH("结束任务"),

    // 流程控制动作，可在允许的节点执行。
    WITHDRAW("撤回任务"),
    TERMINATE("终止任务"),
    RETURN("退回任务");

    private final String actionName;

    WorkflowAction(String actionName) {
        this.actionName = actionName;
    }

    public String actionName() {
        return actionName;
    }

}
