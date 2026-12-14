package com.bms.scrap.domain;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

/** 创建和重新提交 PCB 报废任务时填写的物料资料。 */
public record PcbScrapMaterial(
        @NotBlank @Size(max = 100) String materialNo,
        @NotBlank @Size(max = 100) String boardPositionNo,
        @NotBlank @Size(max = 2000) String scrapReason,
        @NotNull @PositiveOrZero Long stockQuantity,
        @NotBlank @Size(max = 200) String storageLocation,
        @NotBlank @Size(max = 200) String projectName,
        @NotBlank @Size(max = 100) String boardVersion,
        @NotBlank @Size(max = 100) String materialStatus,
        @NotBlank @Size(max = 200) String boardSupplier,
        @NotBlank @Size(max = 200) String handlingMethod,
        @NotBlank @Size(max = 100) String scrapType) { }
