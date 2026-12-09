package com.bms.task.infrastructure;

import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * @author 王涛
 * @date 2026-09-11
 * @description 任务表字段及查询关联字段的数据记录对象，仅负责数据库读写映射，不包含领域状态流转行为。
 */
public class ReviewTaskRecord {
    private int optionalWorkflowVersion = 1;
    public int getOptionalWorkflowVersion() { return optionalWorkflowVersion; }
    public void setOptionalWorkflowVersion(int value) { optionalWorkflowVersion = value; }
    public boolean usesPcbBranches() { return optionalWorkflowVersion >= 2 && workflowReviewType() == com.bms.task.domain.ReviewType.PCB; }

    /** 从 pcb_review_branch 查询得到的结构互检人；不参与任务表新增、更新。 */
    private String structureMutualCheckReviewerEmployeeNo;
    public String getStructureMutualCheckReviewerEmployeeNo() { return structureMutualCheckReviewerEmployeeNo; }
    private String structureLeaderEmployeeNo;
    private String pcbLeaderEmployeeNo;
    public String getStructureLeaderEmployeeNo() { return structureLeaderEmployeeNo; }
    public void setStructureLeaderEmployeeNo(String value) { structureLeaderEmployeeNo = value; }
    public String getPcbLeaderEmployeeNo() { return pcbLeaderEmployeeNo; }
    public void setPcbLeaderEmployeeNo(String value) { pcbLeaderEmployeeNo = value; }
    public void setStructureMutualCheckReviewerEmployeeNo(String value) { structureMutualCheckReviewerEmployeeNo = value; }

    private Long id;
    private String reviewType;
    private String ecnReviewType;
    private String changeReason;
    /** @deprecated 仅用于读取历史数据；新任务只使用 ccEmployeeNos。 */
    @Deprecated
    private String processCcEmployeeNos;
    /** @deprecated 仅用于读取历史数据；新任务只使用 ccEmployeeNos。 */
    @Deprecated
    private String structureCcEmployeeNos;
    /** 任务统一邮件抄送人员，按 CATEGORY:employeeNo 编码；不再按评审角色拆分字段存储。 */
    private String ccEmployeeNos;
    private String taskName;
    private String projectNo;
    private String projectName;
    private String designerEmployeeNo;
    private String designerName;
    private String designName;
    private String pcbType;
    private LocalDate expectedCompletedDate;
    private String expertLeaderEmployeeNo;
    private String expertLeaderName;
    private String reviewRoles;
    private String reviewerAssignments;
    private String assignedReviewerEmployeeNos;
    /** 互检单实际分配人员，独立于当前待办，任务完成后仍用于列表展示和追溯。 */
    private String mutualCheckReviewerEmployeeNos;
    private String reviewDescription;
    private String status;
    private String initialFileIds;
    private boolean hasReviewOpinions;
    private boolean finishApprovalInitialized;
    private boolean returnedToMutualCheck;
    private Long version;
    private LocalDateTime createdAt;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public String getReviewType() { return reviewType; }
    public void setReviewType(String reviewType) { this.reviewType = reviewType; }
    public String getEcnReviewType() { return ecnReviewType; }
    public void setEcnReviewType(String value) { this.ecnReviewType = value; }
    public String getChangeReason() { return changeReason; }
    public void setChangeReason(String value) { this.changeReason = value; }
    public String getProcessCcEmployeeNos() { return processCcEmployeeNos; }
    public void setProcessCcEmployeeNos(String value) { this.processCcEmployeeNos = value; }
    public String getStructureCcEmployeeNos() { return structureCcEmployeeNos; }
    public void setStructureCcEmployeeNos(String value) { this.structureCcEmployeeNos = value; }
    public String getCcEmployeeNos() { return ccEmployeeNos; }
    public void setCcEmployeeNos(String value) { this.ccEmployeeNos = value; }
    public com.bms.task.domain.TaskReviewOptions reviewOptions() {
        String persisted = ccEmployeeNos;
        if (persisted == null || persisted.isBlank()) {
            // 仅兼容升级前的两列数据；新写入数据不会再回填这两个字段。
            return new com.bms.task.domain.TaskReviewOptions(ecnReviewType == null ? null : com.bms.task.domain.ReviewType.valueOf(ecnReviewType), changeReason,
                    com.bms.task.domain.TaskReviewerAssignmentCodec.decodeCcRecipients(processCcEmployeeNos, structureCcEmployeeNos));
        }
        return new com.bms.task.domain.TaskReviewOptions(ecnReviewType == null ? null : com.bms.task.domain.ReviewType.valueOf(ecnReviewType), changeReason,
                com.bms.task.domain.TaskReviewerAssignmentCodec.decodeCcRecipients(persisted));
    }
    public com.bms.task.domain.ReviewType workflowReviewType() {
        return com.bms.task.domain.ReviewType.valueOf(reviewType).workflowType(reviewOptions().ecnReviewType());
    }
    public String getTaskName() { return taskName; }
    public void setTaskName(String taskName) { this.taskName = taskName; }
    public String getProjectNo() { return projectNo; }
    public void setProjectNo(String projectNo) { this.projectNo = projectNo; }
    public String getProjectName() { return projectName; }
    public void setProjectName(String projectName) { this.projectName = projectName; }
    public String getDesignerEmployeeNo() { return designerEmployeeNo; }
    public void setDesignerEmployeeNo(String designerEmployeeNo) { this.designerEmployeeNo = designerEmployeeNo; }
    public String getDesignerName() { return designerName; }
    public void setDesignerName(String designerName) { this.designerName = designerName; }
    public String getDesignName() { return designName; }
    public void setDesignName(String designName) { this.designName = designName; }
    public String getPcbType() { return pcbType; }
    public void setPcbType(String pcbType) { this.pcbType = pcbType; }
    public LocalDate getExpectedCompletedDate() { return expectedCompletedDate; }
    public void setExpectedCompletedDate(LocalDate expectedCompletedDate) { this.expectedCompletedDate = expectedCompletedDate; }
    public String getExpertLeaderEmployeeNo() { return expertLeaderEmployeeNo; }
    public void setExpertLeaderEmployeeNo(String expertLeaderEmployeeNo) { this.expertLeaderEmployeeNo = expertLeaderEmployeeNo; }
    public String getExpertLeaderName() { return expertLeaderName; }
    public void setExpertLeaderName(String expertLeaderName) { this.expertLeaderName = expertLeaderName; }
    public String getReviewRoles() { return reviewRoles; }
    public void setReviewRoles(String reviewRoles) { this.reviewRoles = reviewRoles; }
    public String getReviewerAssignments() { return reviewerAssignments; }
    public void setReviewerAssignments(String reviewerAssignments) { this.reviewerAssignments = reviewerAssignments; }
    public String getAssignedReviewerEmployeeNos() { return assignedReviewerEmployeeNos; }
    public void setAssignedReviewerEmployeeNos(String assignedReviewerEmployeeNos) { this.assignedReviewerEmployeeNos = assignedReviewerEmployeeNos; }
    public String getMutualCheckReviewerEmployeeNos() { return mutualCheckReviewerEmployeeNos; }
    public void setMutualCheckReviewerEmployeeNos(String mutualCheckReviewerEmployeeNos) { this.mutualCheckReviewerEmployeeNos = mutualCheckReviewerEmployeeNos; }
    public String getReviewDescription() { return reviewDescription; }
    public void setReviewDescription(String reviewDescription) { this.reviewDescription = reviewDescription; }
    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }
    public String getInitialFileIds() { return initialFileIds; }
    public void setInitialFileIds(String initialFileIds) { this.initialFileIds = initialFileIds; }
    public boolean isHasReviewOpinions() { return hasReviewOpinions; }
    public void setHasReviewOpinions(boolean hasReviewOpinions) { this.hasReviewOpinions = hasReviewOpinions; }
    public boolean isFinishApprovalInitialized() { return finishApprovalInitialized; }
    public void setFinishApprovalInitialized(boolean finishApprovalInitialized) { this.finishApprovalInitialized = finishApprovalInitialized; }
    public boolean isReturnedToMutualCheck() { return returnedToMutualCheck; }
    public void setReturnedToMutualCheck(boolean returnedToMutualCheck) { this.returnedToMutualCheck = returnedToMutualCheck; }
    public Long getVersion() { return version; }
    public void setVersion(Long version) { this.version = version; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }
}
