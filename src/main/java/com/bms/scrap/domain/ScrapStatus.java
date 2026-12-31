package com.bms.scrap.domain;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;

/** 定义报废流程状态、下一节点和各审核节点的合法退回目标。 */
@Schema(description = ScrapStatus.DESCRIPTION)
public enum ScrapStatus {
    PENDING_INITIATION("待发起"),
    RND_REVIEWING("研发审核"),
    HARDWARE_MANAGER_REVIEWING("硬件部开发经理审核"),
    PROCESS_REVIEWING("工艺审核"),
    WAREHOUSE_PROCESSING("仓库处理"),
    CREATOR_CONFIRMING("待发起人确认"),
    FINISHED("已结束");

    public static final String DESCRIPTION = "报废流程状态（与表单状态字典statusCode独立）：<br/>"
            + "PENDING_INITIATION：待发起（退回或撤回后可修改并重新发起）；<br/>"
            + "RND_REVIEWING：研发审核；<br/>"
            + "HARDWARE_MANAGER_REVIEWING：硬件部开发经理审核；<br/>"
            + "PROCESS_REVIEWING：工艺审核；<br/>"
            + "WAREHOUSE_PROCESSING：仓库处理；<br/>"
            + "CREATOR_CONFIRMING：待发起人确认；<br/>"
            + "FINISHED：已结束。";

    private final String displayName;

    ScrapStatus(String displayName) {
        this.displayName = displayName;
    }

    public String displayName() {
        return displayName;
    }

    public ScrapStatus next() {
        return switch (this) {
            case PENDING_INITIATION -> RND_REVIEWING;
            case RND_REVIEWING -> HARDWARE_MANAGER_REVIEWING;
            case HARDWARE_MANAGER_REVIEWING -> PROCESS_REVIEWING;
            case PROCESS_REVIEWING -> WAREHOUSE_PROCESSING;
            case WAREHOUSE_PROCESSING -> CREATOR_CONFIRMING;
            case CREATOR_CONFIRMING -> FINISHED;
            case FINISHED -> null;
        };
    }

    public List<ScrapStatus> returnTargets() {
        return switch (this) {
            case RND_REVIEWING -> List.of(PENDING_INITIATION);
            case HARDWARE_MANAGER_REVIEWING -> List.of(RND_REVIEWING, PENDING_INITIATION);
            case PROCESS_REVIEWING -> List.of(HARDWARE_MANAGER_REVIEWING, RND_REVIEWING, PENDING_INITIATION);
            default -> List.of();
        };
    }
}
