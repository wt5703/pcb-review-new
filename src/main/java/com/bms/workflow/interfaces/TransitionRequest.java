package com.bms.workflow.interfaces;

import com.bms.review.domain.ReviewRole;
import com.bms.workflow.domain.WorkflowAction;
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
    @Schema(description = "流程动作数组。PCB 首轮完成由设计者传 SUBMIT_PCB_EXPERT_REVIEW，后端按已选角色同时开启可选分支或直接转互检分配；结构工程师终版上传后传 COMPLETE_STRUCTURE_REVIEW。兼容旧的工艺、结构动作组合", requiredMode = Schema.RequiredMode.REQUIRED)
    @NotEmpty
    private List<@NotNull WorkflowAction> actions = new ArrayList<>();
    @Schema(description = "流转意见或说明")
    private String comment;
    @Schema(description = "随本次动作分配的人员工号。ASSIGN_STRUCTURE_MUTUAL_REVIEWER 单选结构互检人，须来自 STRUCTURE_EXPERT 白名单且不能与结构工程师相同；START_PCB_MATUAL_REVIEW 必须单选，原理图互检可多人；SUBMIT_STRUCTURE_SELF_CHECK 单选结构组长，校验已记录的评审完成结果后推进到待分配互检单，以 reviewerEmployeeNos 数组传递。")
    private List<String> reviewerEmployeeNos = new ArrayList<>();
    @Schema(description = "原理图硬件部开发经理分配的评审角色及专家；仅 START_SCHEMATIC_EXPERT_REVIEW 使用。以 reviewerAssignments 对象数组传递")
    @Valid
    private List<@NotNull TransitionReviewerAssignmentRequest> reviewerAssignments = new ArrayList<>();

    public List<WorkflowAction> getActions() { return actions; }
    public void setActions(List<WorkflowAction> actions) { this.actions = actions == null ? new ArrayList<>() : actions; }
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
