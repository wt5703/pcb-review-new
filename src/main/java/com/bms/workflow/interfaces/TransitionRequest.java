package com.bms.workflow.interfaces;

import com.bms.review.domain.ReviewRole;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;

import java.util.ArrayList;
import java.util.List;

/** 流程接口使用的 application/json 字段及嵌套表单结构。 */
@Schema(description = "任务流程推进 application/json 请求")
public class TransitionRequest {
    @Schema(description = "流转意见或说明；后端根据任务状态、评审类型、操作人和分支状态推导具体流程动作")
    private String comment;
    @Schema(description = "本次流程推进涉及的人员工号；PCB互检分配单选，原理图互检分配可多人。具体动作由后端结合任务上下文推导。")
    private List<String> reviewerEmployeeNos = new ArrayList<>();
    @Schema(description = "原理图硬件部开发经理分配的评审角色及专家；后端根据任务状态识别为专家分配操作。以 reviewerAssignments 对象数组传递")
    @Valid
    private List<@NotNull TransitionReviewerAssignmentRequest> reviewerAssignments = new ArrayList<>();

    public String getComment() { return comment; }
    public void setComment(String comment) { this.comment = comment; }
    public List<String> getReviewerEmployeeNos() { return reviewerEmployeeNos; }
    public void setReviewerEmployeeNos(List<String> reviewerEmployeeNos) { this.reviewerEmployeeNos = reviewerEmployeeNos == null ? new ArrayList<>() : reviewerEmployeeNos; }
    public List<TransitionReviewerAssignmentRequest> getReviewerAssignments() { return reviewerAssignments; }
    public void setReviewerAssignments(List<TransitionReviewerAssignmentRequest> reviewerAssignments) {
        this.reviewerAssignments = reviewerAssignments == null ? new ArrayList<>() : reviewerAssignments;
    }

    @Schema(description = "原理图硬件评审角色及硬件部开发经理指定的专家")
    public static class TransitionReviewerAssignmentRequest {
        @Schema(description = "评审角色，仅支持 HARDWARE", requiredMode = Schema.RequiredMode.REQUIRED)
        @NotNull
        private ReviewRole reviewRole;
        @Schema(description = "该角色下的专家企业工号，至少一人", requiredMode = Schema.RequiredMode.REQUIRED)
        @NotEmpty
        private List<@NotBlank String> reviewerEmployeeNos = new ArrayList<>();

        public ReviewRole getReviewRole() { return reviewRole; }
        public void setReviewRole(ReviewRole reviewRole) { this.reviewRole = reviewRole; }
        public List<String> getReviewerEmployeeNos() { return reviewerEmployeeNos; }
        public void setReviewerEmployeeNos(List<String> reviewerEmployeeNos) {
            this.reviewerEmployeeNos = reviewerEmployeeNos == null ? new ArrayList<>() : reviewerEmployeeNos;
        }
    }

}
