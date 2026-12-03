package com.bms.workflow.domain;

import io.swagger.v3.oas.annotations.media.Schema;

/** 结构分支内部推进动作，与任务主流程接口隔离。 */
@Schema(description = "结构分支动作：提交自检并选择组长、分配互检人、设计者提交结构终版、工程师提交装配终版")
public enum StructureWorkflowAction {
    SUBMIT_STRUCTURE_SELF_CHECK,
    ASSIGN_STRUCTURE_MUTUAL_REVIEWER,
    UPLOAD_STRUCTURE_DESIGNER_FILE,
    SUBMIT_STRUCTURE_ENGINEER_FILE;

    public WorkflowAction auditAction() { return WorkflowAction.valueOf(name()); }
}
