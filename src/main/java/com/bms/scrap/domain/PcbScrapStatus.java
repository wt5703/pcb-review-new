package com.bms.scrap.domain;

/** PCB 报废流程节点及其展示名称。 */
public enum PcbScrapStatus {
    PENDING_RND_REVIEW("待研发审核"),
    PENDING_HARDWARE_MANAGER_REVIEW("待硬件经理审核"),
    PENDING_PROCESS_REVIEW("待工艺审核"),
    PENDING_WAREHOUSE("待仓库处理"),
    RETURNED("已退回"),
    PENDING_FINISH("待发起人结束"),
    FINISHED("已结束");

    private final String displayName;

    PcbScrapStatus(String displayName) {
        this.displayName = displayName;
    }

    public String displayName() {
        return displayName;
    }
}
