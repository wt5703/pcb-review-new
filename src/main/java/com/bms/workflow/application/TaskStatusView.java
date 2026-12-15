package com.bms.workflow.application;

import com.bms.review.domain.ReviewRole;
import io.swagger.v3.oas.annotations.media.Schema;

/** 列表、详情和待办共用的主流程或并行分支显示状态。 */
@Schema(description="任务当前状态：并行阶段每个已选评审角色一项；非并行阶段仅返回一项，reviewRole 为空")
public record TaskStatusView(
        @Schema(description="评审专业：HARDWARE、EMC、PCB、PROCESS、STRUCTURE；主流程节点为空") ReviewRole reviewRole,
        @Schema(description="评审专业中文名称；主流程节点为空") String reviewRoleName,
        @Schema(description="结构评审使用具体分支状态，其他评审角色使用 REVIEWING 或 FINISHED，主流程节点使用 TaskStatus 编码") String status,
        @Schema(description="可直接展示的中文状态名称") String statusName,
        @Schema(description="工艺或结构分支的具体工作节点") String branchStatus) {
    public TaskStatusView(ReviewRole reviewRole, String reviewRoleName, String status, String statusName) {
        this(reviewRole, reviewRoleName, status, statusName, null);
    }
}
