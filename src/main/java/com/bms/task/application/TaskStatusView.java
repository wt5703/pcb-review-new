package com.bms.task.application;

import com.bms.review.domain.ReviewRole;
import io.swagger.v3.oas.annotations.media.Schema;

/** 列表、详情和待办共用的主流程或并行分支显示状态。 */
@Schema(description="任务当前状态：并行阶段每个已选评审角色一项；非并行阶段仅返回一项，reviewRole 为空")
public record TaskStatusView(
        @Schema(description="评审专业：HARDWARE、EMC、PCB、PROCESS、STRUCTURE；主流程节点为空") ReviewRole reviewRole,
        @Schema(description="评审专业中文名称；主流程节点为空") String reviewRoleName,
        @Schema(description="并行专家分支：PENDING_REVIEW 待评审、FINISHED 评审完成；结构额外包含 PENDING_ASSIGNMENT、MUTUAL_REVIEWING、PENDING_DESIGNER_FILE、PENDING_ENGINEER_FILE；非并行阶段使用原 TaskStatus 编码") String status,
        @Schema(description="可直接展示的中文状态名称") String statusName) { }
