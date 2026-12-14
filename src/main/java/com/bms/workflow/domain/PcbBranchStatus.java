package com.bms.workflow.domain;

/** PCB 可选分支进度，不替代任务主状态。 */
public enum PcbBranchStatus {
    NOT_STARTED, PENDING_RESTART, SELF_CHECK, REVIEWING, PENDING_ASSIGNMENT, MUTUAL_REVIEWING,
    PENDING_DESIGNER_FILE, PENDING_ENGINEER_FILE, FINISHED;

    public String structureStatusName() {
        return switch (this) {
            case SELF_CHECK, REVIEWING -> "自检中";
            case PENDING_ASSIGNMENT -> "待分配互检单";
            case MUTUAL_REVIEWING -> "互检中";
            case PENDING_DESIGNER_FILE -> "待上传结构文件";
            case PENDING_ENGINEER_FILE -> "待装配结构文件";
            case FINISHED -> "评审完成";
            case NOT_STARTED -> "未开启";
            case PENDING_RESTART -> "待重新上传结构文件";
        };
    }
}
