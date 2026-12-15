package com.bms.review.interfaces;

import com.bms.common.ApiResponse;
import com.bms.common.TraceIdFilter;
import com.bms.review.application.CheckItemTemplateApplicationService;
import com.bms.review.domain.CheckScene;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.util.List;

/**
 * @author 王涛
 * @date 2026-09-15
 * @description 互检单模板管理，会同步更新到任务的互检单
 */
@RestController
@Validated
@RequestMapping("/check-item-templates")
@Tag(name = "互检检查项模板", description = "支持 PCB、原理图、EMC、工艺、结构五种模板，按工作表、类别、检查项三级导入及查询，兼容已有两级模板。")
public class CheckItemTemplateController {
    private final CheckItemTemplateApplicationService templateApplicationService;

    public CheckItemTemplateController(CheckItemTemplateApplicationService templateApplicationService) {
        this.templateApplicationService = templateApplicationService;
    }

    @GetMapping("/existence")
    @Operation(summary = "检查互检单模板是否存在", description = "导入 Excel 前调用。exists=true 时，页面须经用户确认后才可在导入接口传 confirmed=true 替换旧模板。")
    ApiResponse<CheckItemTemplateApplicationService.TemplateExistenceView> checkExistence(
            @Parameter(description = "模板类型：PCB、SCHEMATIC（原理图）、EMC、PROCESS（工艺）、STRUCTURE（结构互检）、STRUCTURE_SELF（结构自检）", required = true) @RequestParam @NotNull CheckScene reviewType,
            HttpServletRequest servletRequest) {
        return ApiResponse.ok(templateApplicationService.checkExistence(reviewType), traceId(servletRequest));
    }

    @PostMapping(value = "/import", consumes = "multipart/form-data")
    @Operation(summary = "Excel 批量导入互检检查项模板", description = "支持 PCB、SCHEMATIC、EMC、PROCESS、STRUCTURE、STRUCTURE_SELF 六种模板类型。EMC、工艺和结构沿用现有“类别、检查项”表头及解析、新增规则。导入前先调用 existence 接口；同类型存在旧模板时，只有 confirmed=true 才会停用该类型旧模板并导入新模板，不影响其他类型。工作表名作为一级分类，空工作表保留空分类。导入会跳过“...”等占位检查项，并自动移除行首展示序号，例如“8.检查内容”会保存为“检查内容”。")
    ApiResponse<CheckItemTemplateApplicationService.ImportResult> importWorkbook(@RequestPart("file") MultipartFile file,
                                                                                 @Parameter(description = "模板类型：PCB、SCHEMATIC（原理图）、EMC、PROCESS（工艺）、STRUCTURE（结构互检）、STRUCTURE_SELF（结构自检）；ECN 复用具体流程模板，不单独导入", required = true)
                                                                                 @RequestParam("reviewType") @NotNull CheckScene reviewType,
                                                                                 @RequestParam(value = "confirmed", defaultValue = "false") boolean confirmed,
                                                                                 HttpServletRequest servletRequest) throws IOException {
        return ApiResponse.ok(templateApplicationService.importWorkbook(file.getBytes(), reviewType, confirmed), traceId(servletRequest));
    }

    @GetMapping
    @Operation(summary = "查询互检检查项模板", description = "按指定类型返回 PCB、原理图、EMC、工艺或结构的当前启用模板，不混合其他类型数据。")
    ApiResponse<CheckItemTemplateApplicationService.TemplateListView> get(
            @Parameter(description = "模板类型：PCB、SCHEMATIC（原理图）、EMC、PROCESS（工艺）、STRUCTURE（结构互检）、STRUCTURE_SELF（结构自检）", required = true) @RequestParam @NotNull CheckScene reviewType,
            HttpServletRequest servletRequest) {
        return ApiResponse.ok(templateApplicationService.get(reviewType), traceId(servletRequest));
    }


    @PostMapping
    @Operation(summary = "新增检查项大类及子检查项", description = "在 topLevelCheckItemId 指定的 Sheet 顶级节点下新增大类及其可选的多个小类。父级必须启用且与 reviewType 一致；同一 Sheet 下大类名称不可重复。categoryName 必填")
    ApiResponse<CheckItemTemplateApplicationService.TemplateCategoryView> create(@Valid @RequestBody CreateTemplateRequest request,
                                                                                 HttpServletRequest servletRequest) {

        CheckItemTemplateApplicationService.CreateCategoryCommand command = toCreateCategoryCommand(request);

        CheckItemTemplateApplicationService.TemplateCategoryView created = templateApplicationService.create(command);

        return ApiResponse.ok(created, traceId(servletRequest));
    }

    @PostMapping("/{categoryId}/items")
    @Operation(summary = "新增检查项小类", description = "向指定检查项大类追加一个子检查项。categoryId 必须是当前启用的大类 ID。")
    ApiResponse<CheckItemTemplateApplicationService.TemplateView> createItem(
            @PathVariable long categoryId, @Valid @RequestBody CreateTemplateItemRequest request,
            HttpServletRequest servletRequest) {
        return ApiResponse.ok(templateApplicationService.createItem(categoryId, request.itemName()), traceId(servletRequest));
    }


    @PutMapping
    @Operation(summary = "修改检查项", description = "itemId 指向大类时可通过 items 新增或修改子项，并通过 deletedItemIds 删除指定子项；指向小类时仅传 itemId、itemName")
    ApiResponse<CheckItemTemplateApplicationService.TemplateUpdateView> update(@Valid @RequestBody UpdateTemplateRequest request,
                                                                               HttpServletRequest servletRequest) {
        return ApiResponse.ok(templateApplicationService.update(new CheckItemTemplateApplicationService.UpdateTemplateCommand(
                        request.itemId(), request.itemName(), (request.items() == null ? List.<UpdateTemplateItemRequest>of() : request.items()).stream()
                        .map(item -> new CheckItemTemplateApplicationService.UpdateItemCommand(item.itemId(), item.itemName())).toList(),
                        request.deletedItemIds())), traceId(servletRequest));
    }

    @DeleteMapping("/{checkItemId}")
    @Operation(summary = "删除检查项大类或小类", description = "必须同时传检查项 ID 与 category。category=CATEGORY 时传大类 ID，逻辑停用该大类及其全部子项，category=ITEM 时仅接受小类 ID，逻辑停用该小类")
    ApiResponse<Void> disable(
            @Parameter(description = "待删除检查项记录 ID", required = true) @PathVariable("checkItemId") long checkItemId,
            @Parameter(description = "删除目标类别：CATEGORY=大类，ITEM=小类", required = true)
            @RequestParam("category") CheckItemTemplateApplicationService.DeleteTargetCategory category,
            HttpServletRequest servletRequest) {
        templateApplicationService.disable(checkItemId, category);
        return ApiResponse.ok(null, traceId(servletRequest));
    }

    private String traceId(HttpServletRequest request) {
        return request.getAttribute(TraceIdFilter.TRACE_ID_ATTRIBUTE).toString();
    }

    private CheckItemTemplateApplicationService.CreateCategoryCommand toCreateCategoryCommand(CreateTemplateRequest request) {
        return new CheckItemTemplateApplicationService.CreateCategoryCommand(
                request.reviewType(),
                request.topLevelCheckItemId(),
                request.categoryName(),
                toCreateItemCommands(request.items()));
    }

    private List<CheckItemTemplateApplicationService.CreateItemCommand> toCreateItemCommands(List<TemplateItemRequest> items) {
        if (items == null || items.isEmpty()) {
            return List.of();
        }
        return items.stream()
                .map(item -> new CheckItemTemplateApplicationService.CreateItemCommand(item.itemName()))
                .toList();
    }

    @Schema(description = "新增检查项类别请求")
    record CreateTemplateRequest(
            @Schema(description = "Sheet 顶级检查项 ID，作为新增大类的父级；须启用且与评审类型一致", requiredMode = Schema.RequiredMode.REQUIRED) @NotNull Long topLevelCheckItemId,
            @Schema(description = "模板类型：PCB、SCHEMATIC（原理图）、EMC、PROCESS（工艺）、STRUCTURE（结构互检）、STRUCTURE_SELF（结构自检）", requiredMode = Schema.RequiredMode.REQUIRED) @NotNull CheckScene reviewType,
            @Schema(description = "检查项大类名称", requiredMode = Schema.RequiredMode.REQUIRED) @NotBlank String categoryName,
            @Schema(description = "该大类包含的检查项子类；可不传或传空数组，提交顺序即展示顺序") List<@Valid TemplateItemRequest> items) {
    }

    @Schema(description = "统一修改检查项请求")
    record UpdateTemplateRequest(
            @Schema(description = "待修改的大类或小类 itemId", requiredMode = Schema.RequiredMode.REQUIRED) @NotNull Long itemId,
            @Schema(description = "修改后的名称", requiredMode = Schema.RequiredMode.REQUIRED) @NotBlank String itemName,
            @Schema(description = "仅修改大类时可传：待新增或修改的子项列表；已有子项传 itemId，新增子项不传") List<@Valid UpdateTemplateItemRequest> items,
            @Schema(description = "仅修改大类时可传：需要删除的既有子项 itemId 列表") List<@NotNull Long> deletedItemIds) {
    }

    @Schema(description = "检查项子类内容")
    record TemplateItemRequest(
            @Schema(description = "检查项名称", requiredMode = Schema.RequiredMode.REQUIRED) @NotBlank String itemName) {
    }

    @Schema(description = "新增检查项小类请求")
    record CreateTemplateItemRequest(
            @Schema(description = "检查项小类名称", requiredMode = Schema.RequiredMode.REQUIRED) @NotBlank String itemName) {
    }

    @Schema(description = "修改检查项子类内容")
    record UpdateTemplateItemRequest(@Schema(description = "已有子检查项 itemId；新增子检查项不传") Long itemId,
                                     @Schema(description = "检查项名称", requiredMode = Schema.RequiredMode.REQUIRED) @NotBlank String itemName) {
    }
}
