package com.bms.file.domain;

import com.bms.identity.domain.Permission;

/**
 * @author 王涛
 * @date 2026-09-16
 * @description 定义评审任务文件的业务类别，并将每类文件映射到权限矩阵中的上传和下载功能权限，避免在接口层散落类别判断。
 */
@io.swagger.v3.oas.annotations.media.Schema(description = "文件类型：<br/>PCB：PCB设计文件；HARDWARE：原理图文件；<br/>STRUCTURE：设计者结构文件；STRUCTURE_EXPERT：结构工程师文件；PROCESS：工艺文件；<br/>OA_SCRAP_PROCESS：OA报废流程；MATERIAL_RETURN_SLIP：退料单。", enumAsRef = true)
public enum FileCategory {
    PCB(Permission.UPLOAD_PCB_SCHEMATIC_FILE, Permission.DOWNLOAD_PCB_SCHEMATIC_FILE),
    PROCESS(Permission.UPLOAD_PROCESS_FILE, Permission.DOWNLOAD_PROCESS_FILE),
    /** PCB设计者开启结构评审前上传的结构文件及意见通过后的结构终版，与结构工程师文件分别保留最新批次。 */
    STRUCTURE(Permission.UPLOAD_STRUCTURE_FILE, Permission.DOWNLOAD_STRUCTURE_FILE),
    STRUCTURE_EXPERT(Permission.UPLOAD_STRUCTURE_FILE, Permission.DOWNLOAD_STRUCTURE_FILE),
    HARDWARE(Permission.UPLOAD_PCB_SCHEMATIC_FILE, Permission.DOWNLOAD_PCB_SCHEMATIC_FILE),
    OA_SCRAP_PROCESS(Permission.UPLOAD_SCRAP_FILE, Permission.DOWNLOAD_SCRAP_FILE),
    MATERIAL_RETURN_SLIP(Permission.UPLOAD_SCRAP_FILE, Permission.DOWNLOAD_SCRAP_FILE);

    public boolean isScrapAttachment() {
        return this == OA_SCRAP_PROCESS || this == MATERIAL_RETURN_SLIP;
    }

    private final Permission uploadPermission;
    private final Permission downloadPermission;

    FileCategory(Permission uploadPermission, Permission downloadPermission) {
        this.uploadPermission = uploadPermission;
        this.downloadPermission = downloadPermission;
    }

    public Permission uploadPermission() {
        return uploadPermission;
    }

    public Permission downloadPermission() {
        return downloadPermission;
    }
}
