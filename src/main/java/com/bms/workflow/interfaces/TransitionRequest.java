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
    @Schema(description = "流程说明或操作原因，可不传。")
    private String comment;
    @Schema(description = "互检人员工号。PCB 互检分配时传 1 人；原理图互检分配时可传多人；其他流程阶段传空数组或不传。")
    private List<String> reviewerEmployeeNos = new ArrayList<>();
    @Schema(description = "原理图硬件专家分配参数。仅在原理图互检完成、进入硬件专家分配阶段时传递；按评审角色分组，每个角色至少指定 1 名专家。")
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
