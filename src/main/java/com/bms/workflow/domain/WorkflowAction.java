package com.bms.workflow.domain;

/**
 * @author 王涛
 * @date 2026-09-18
 * @description 枚举任务流程域允许执行的状态推进动作；动作名称表达业务语义，避免在接口或应用服务中散落状态字符串。
 */
public enum WorkflowAction {
    SUBMIT_PCB_EXPERT_REVIEW("提交PCB专家评审"),
    COMPLETE_STRUCTURE_EXPERT_REVIEW("完成结构首轮评审"),
    SUBMIT_STRUCTURE_SELF_CHECK("提交结构自检并选择组长"),
    ASSIGN_STRUCTURE_MUTUAL_REVIEWER("分配结构互检人员"),
    COMPLETE_PROCESS_REVIEW("完成工艺评审"),
    COMPLETE_STRUCTURE_MUTUAL_REVIEW("完成结构互检评审"),
    UPLOAD_STRUCTURE_DESIGNER_FILE("PCB设计者提交结构终版"),
    COMPLETE_STRUCTURE_REVIEW("结构工程师提交终版并结束结构评审"),
    CREATE("创建任务"),
    START_PCB_STRUCTURE_REVIEW("开启结构评审"),
    START_PCB_PROCESS_REVIEW("开启工艺评审"),
    START_PCB_PROCESS_STRUCTURE_REVIEW("开启工艺结构评审"),
    START_PCB_MATUAL_ASSIGNMENT("开启互检单分配"),
    START_PCB_MATUAL_REVIEW("开启互检单评审"),
    START_SCHEMATIC_MATUAL_REVIEW("开启互检单评审"),
    START_SCHEMATIC_EXPERT_ASSIGNMENT("开启硬件专家分配"),
    START_SCHEMATIC_EXPERT_REVIEW("开启原理图专家评审"),
    /** 设计者提交终版并将任务流转至待结束；与同名的任务状态分别表示动作和结果。 */
    PENDING_FINISH("提交审核"),
    FINISH("结束任务"),
    FINISH_CONFIRM("确认结束"),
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
