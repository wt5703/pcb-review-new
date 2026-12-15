package com.bms.scrap.domain;

/** 创建和重新提交 PCB 报废任务时填写的物料资料。 */
public record PcbScrapMaterial(
        String materialNo,
        String boardPositionNo,
        String scrapReason,
        Long stockQuantity,
        String storageLocation,
        String projectName,
        String boardVersion,
        String materialStatus,
        String boardSupplier,
        String handlingMethod,
        String scrapType) { }
