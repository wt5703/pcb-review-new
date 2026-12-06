package com.bms.workflow.interfaces;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import java.util.List;

/** 结构分支推进请求，文件须通过文件接口提前上传。 */
@Schema(description = "结构评审流程推进请求，后端根据结构分支当前状态和操作人推导动作")
public record StructureTransitionRequest(
        @Schema(description = "结构自检阶段传 1 名结构组长工号；结构组长分配互检人员阶段传 1 名互检人员工号；设计者和结构工程师提交文件阶段不传。") List<@NotBlank String> reviewerEmployeeNos) {
    public StructureTransitionRequest {
        reviewerEmployeeNos = reviewerEmployeeNos == null ? List.of() : List.copyOf(reviewerEmployeeNos);
    }
}
