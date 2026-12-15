package com.bms.workflow.domain;

/** 结构分支内部推进动作，与任务主流程接口隔离。 */
public enum StructureWorkflowAction {
    SUBMIT_STRUCTURE_SELF_CHECK,
    ASSIGN_STRUCTURE_MUTUAL_REVIEWER,
    SUBMIT_STRUCTURE_MUTUAL_REVIEW,
    UPLOAD_STRUCTURE_DESIGNER_FILE,
    SUBMIT_STRUCTURE_ENGINEER_FILE;

}
