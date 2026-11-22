package com.bms.workflow.infrastructure;

import com.bms.workflow.domain.PcbBranchStatus;

/** 一个任务每个可选分支一条当前进度；退回时递增轮次，历史检查结果仍保留。 */
public class PcbBranchRecord {
    private Long taskId;
    private String branchType;
    private int roundNo;
    private PcbBranchStatus status;
    private String engineerEmployeeNo;
    private String leaderEmployeeNo;
    private String reviewerEmployeeNo;
    private boolean initialFilesUploaded;
    public Long getTaskId() { return taskId; }
    public void setTaskId(Long value) { taskId = value; }
    public String getBranchType() { return branchType; }
    public void setBranchType(String value) { branchType = value; }
    public int getRoundNo() { return roundNo; }
    public void setRoundNo(int value) { roundNo = value; }
    public PcbBranchStatus getStatus() { return status; }
    public void setStatus(PcbBranchStatus value) { status = value; }
    public String getEngineerEmployeeNo() { return engineerEmployeeNo; }
    public void setEngineerEmployeeNo(String value) { engineerEmployeeNo = value; }
    public String getLeaderEmployeeNo() { return leaderEmployeeNo; }
    public void setLeaderEmployeeNo(String value) { leaderEmployeeNo = value; }
    public String getReviewerEmployeeNo() { return reviewerEmployeeNo; }
    public void setReviewerEmployeeNo(String value) { reviewerEmployeeNo = value; }
    public boolean isInitialFilesUploaded() { return initialFilesUploaded; }
    public void setInitialFilesUploaded(boolean value) { initialFilesUploaded = value; }
}
