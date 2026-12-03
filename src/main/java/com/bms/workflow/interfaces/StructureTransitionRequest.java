package com.bms.workflow.interfaces;

import com.bms.workflow.domain.StructureWorkflowAction;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.util.List;

/** 结构分支单步推进请求，文件须通过文件接口提前上传。 */
@Schema(description = "结构评审内部流程推进，只接受一个结构动作")
public record StructureTransitionRequest(
        @NotNull @Schema(description = "本次结构分支动作", requiredMode = Schema.RequiredMode.REQUIRED) StructureWorkflowAction action,
        @Schema(description = "SUBMIT_STRUCTURE_SELF_CHECK 单选结构组长；ASSIGN_STRUCTURE_MUTUAL_REVIEWER 单选结构互检人，且必须与结构工程师不同。均从 STRUCTURE_EXPERT 白名单选择。其他动作不传人员。") List<@NotBlank String> reviewerEmployeeNos) {
    public StructureTransitionRequest {
        reviewerEmployeeNos = reviewerEmployeeNos == null ? List.of() : List.copyOf(reviewerEmployeeNos);
    }
}
