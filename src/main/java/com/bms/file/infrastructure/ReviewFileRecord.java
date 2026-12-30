package com.bms.file.infrastructure;

import java.time.LocalDateTime;

/**
 * @author 王涛
 * @date 2026-09-16
 * @description 评审文件与报废附件共用的持久化记录，以文件类别确定所属任务类型，保存资源路径和元数据。
 */
public class ReviewFileRecord {
    private int branchRound;
    private String branchStep;
    public int getBranchRound() { return branchRound; }
    public void setBranchRound(int value) { branchRound=value; }
    public String getBranchStep() { return branchStep; }
    public void setBranchStep(String value) { branchStep=value; }

    private Long id;
    private Long taskId;
    private String fileCategory;
    private String fileName;
    private String fileFormat;
    private Long fileSize;
    private String md5;
    private String fileId;
    private String resourcePath;
    private Boolean latest;
    private String uploadedByEmployeeNo;
    private LocalDateTime uploadedAt;
    private String uploadedStage;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Long getTaskId() { return taskId; }
    public void setTaskId(Long taskId) { this.taskId = taskId; }
    public String getFileCategory() { return fileCategory; }
    public void setFileCategory(String fileCategory) { this.fileCategory = fileCategory; }
    public String getFileName() { return fileName; }
    public void setFileName(String fileName) { this.fileName = fileName; }
    public String getFileFormat() { return fileFormat; }
    public void setFileFormat(String fileFormat) { this.fileFormat = fileFormat; }
    public Long getFileSize() { return fileSize; }
    public void setFileSize(Long fileSize) { this.fileSize = fileSize; }
    public String getMd5() { return md5; }
    public void setMd5(String md5) { this.md5 = md5; }
    public String getFileId() { return fileId; }
    public void setFileId(String fileId) { this.fileId = fileId; }
    public String getResourcePath() { return resourcePath; }
    public void setResourcePath(String resourcePath) { this.resourcePath = resourcePath; }
    public Boolean getLatest() { return latest; }
    public void setLatest(Boolean latest) { this.latest = latest; }
    public String getUploadedByEmployeeNo() { return uploadedByEmployeeNo; }
    public void setUploadedByEmployeeNo(String uploadedByEmployeeNo) { this.uploadedByEmployeeNo = uploadedByEmployeeNo; }
    public LocalDateTime getUploadedAt() { return uploadedAt; }
    public void setUploadedAt(LocalDateTime uploadedAt) { this.uploadedAt = uploadedAt; }
    public String getUploadedStage() { return uploadedStage; }
    public void setUploadedStage(String uploadedStage) { this.uploadedStage = uploadedStage; }
}
