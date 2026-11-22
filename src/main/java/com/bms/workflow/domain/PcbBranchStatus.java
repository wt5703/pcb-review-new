package com.bms.workflow.domain;

/** PCB 可选分支进度，不替代任务主状态。 */
public enum PcbBranchStatus {
    NOT_STARTED, SELF_CHECK, REVIEWING, PENDING_ASSIGNMENT, MUTUAL_REVIEWING,
    PENDING_DESIGNER_FILE, PENDING_ENGINEER_FILE, FINISHED
}
