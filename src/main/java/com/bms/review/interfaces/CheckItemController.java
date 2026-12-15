package com.bms.review.interfaces;

import com.bms.common.ApiResponse;
import com.bms.common.TraceIdFilter;
import com.bms.review.application.TaskCheckItemApplicationService;
import com.bms.review.domain.CheckResult;
import com.bms.review.domain.CheckScene;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;
import java.util.List;

import static java.net.URLDecoder.decode;

/**
 * @author 王涛
 * @date 2026-09-15
 * @description 提供任务内互检固定检查项的查询和意见提交接口
 */
@RestController
@Validated
@RequestMapping("/tasks/{taskId}/check-items")
@Tag(name = "任务互检检查项", description = "查询任务内固定互检检查项，填写互检单意见。")
public class CheckItemController {
    private final TaskCheckItemApplicationService taskCheckItemApplicationService;

    public CheckItemController(TaskCheckItemApplicationService taskCheckItemApplicationService) {
        this.taskCheckItemApplicationService = taskCheckItemApplicationService;
    }

    @GetMapping
    @Operation(summary = "查询任务互检单详情", description = """
            按工作表、类别、检查项三级返回，子节点位于 `items`。
            省略 `checkScene` 时返回任务主互检单。

            历史两级数据包装到对应评审类型的第一个启用顶级模板下；无对应类型时取全部启用模板中按 `sortNo`、`id` 排序的第一个顶级节点。
            包装层 ID 为模板 ID，类别和检查项仍返回任务检查项 ID，历史快照保持原样。
            """)
    ApiResponse<List<TaskCheckItemApplicationService.CheckItemCategoryView>> list(
            @PathVariable long taskId,
            @Parameter(description = """
                    要查询的检查单类型。省略时返回任务主互检单。

                    - `SCHEMATIC` 原理图互检单
                    - `PCB` PCB互检单
                    - `EMC` EMC互检单
                    - `PROCESS` 工艺互检单
                    - `STRUCTURE` 结构互检单
                    - `STRUCTURE_SELF` 结构自检单
                    """, example = "STRUCTURE")
            @RequestParam(required = false) CheckScene checkScene,
            HttpServletRequest servletRequest) {
        return ApiResponse.ok(taskCheckItemApplicationService.listCurrent(taskId, checkScene, servletRequest.getHeader("userId")), traceId(servletRequest));
    }

    @PutMapping("/{itemId}")
    @Operation(summary = "提交互检检查项结论", description = """
            请求体必传 `checkScene`，填写 `itemId` 所属检查单的类型。例如结构互检传 `STRUCTURE`。

            `result`、`comment`、`richText` 可省略。`result` 的空白字符串按 null 处理，非空值支持 PASS、FAIL、NC。
            """)
    ApiResponse<TaskCheckItemApplicationService.CheckItemView> submit(
            @PathVariable long taskId, @PathVariable long itemId,
            @Valid @RequestBody SubmitCheckItemRequest request,
            @NotBlank @RequestHeader("userId") String employeeNo,
            @NotBlank @RequestHeader("userName") String userName,
            HttpServletRequest servletRequest) {
        userName = decode(userName, StandardCharsets.UTF_8);
        return ApiResponse.ok(taskCheckItemApplicationService.submit(taskId, itemId,
                new TaskCheckItemApplicationService.SubmitCheckItemCommand(request.result(), request.comment(), request.richText(), request.checkScene()),
                employeeNo, userName), traceId(servletRequest));
    }

    @PutMapping("/batch")
    @Operation(summary = "批量提交整张互检单", description = """
            提交非空 `items` 时，请求体顶层必传 `checkScene`，所有检查项均须属于该类型。

            每项接收 `itemId`、`result`、`comment`、`richText`。
            空批次返回空列表。FAIL 检查项按现有流程生成正式意见。
            """)
    ApiResponse<List<TaskCheckItemApplicationService.CheckItemView>> submitBatch(
            @PathVariable long taskId,
            @Valid @RequestBody SubmitCheckItemsRequest request,
            @NotBlank @RequestHeader("userId") String employeeNo,
            @NotBlank @RequestHeader("userName") String userName,
            HttpServletRequest servletRequest) {
        userName = decode(userName, StandardCharsets.UTF_8);
        return ApiResponse.ok(taskCheckItemApplicationService.submitBatch(taskId, request.checkScene(), request.items().stream()
                .map(item -> new TaskCheckItemApplicationService.SubmitBatchItemCommand(item.itemId(), item.result(), item.comment(), item.richText())).toList(),
                employeeNo, userName), traceId(servletRequest));
    }

    @PutMapping("/batch/save")
    @Operation(summary = "保存互检单", description = """
            暂存时，请求体顶层必传 `checkScene` 和非空 `items`。所有检查项均须属于该类型。

            `comment` 和 `richText` 可留空。FAIL 产生的意见暂存为草稿，仅填写人可见，正式批量提交后发布。
            """)
    ApiResponse<List<TaskCheckItemApplicationService.CheckItemView>> saveBatch(
            @PathVariable long taskId,
            @Valid @RequestBody SaveCheckItemsRequest request,
            @NotBlank @RequestHeader("userId") String employeeNo,
            @NotBlank @RequestHeader("userName") String userName,
            HttpServletRequest servletRequest) {
        userName = decode(userName, StandardCharsets.UTF_8);
        return ApiResponse.ok(taskCheckItemApplicationService.saveBatch(taskId, request.checkScene(), request.items().stream()
                .map(item -> new TaskCheckItemApplicationService.SubmitBatchItemCommand(item.itemId(), item.result(), item.comment(), item.richText())).toList(),
                employeeNo, userName), traceId(servletRequest));
    }

    private String traceId(HttpServletRequest request) {
        return request.getAttribute(TraceIdFilter.TRACE_ID_ATTRIBUTE).toString();
    }

    @Schema(description = "提交检查项结论请求")
    record SubmitCheckItemRequest(
            @Schema(description = "检查结论：PASS 合格、FAIL 不合格、NC；非空校验由前端负责，空白字符串按 null 处理")
            @JsonDeserialize(using = CheckItemJacksonConfiguration.DraftCheckResultDeserializer.class) CheckResult result,
            @Schema(description = "用户填写的文字意见；非空校验由前端负责") String comment,
            @Schema(description = "富文本补充说明；支持文字与内嵌 data URI 图片") String richText,
            @NotNull
            @Schema(description = """
                    必填。填写路径中 `itemId` 所属检查单的类型。

                    - `SCHEMATIC` 原理图互检单
                    - `PCB` PCB互检单
                    - `EMC` EMC互检单
                    - `PROCESS` 工艺互检单
                    - `STRUCTURE` 结构互检单
                    - `STRUCTURE_SELF` 结构自检单
                    """, example = "STRUCTURE", requiredMode = Schema.RequiredMode.REQUIRED)
            CheckScene checkScene) { }

    @Schema(description = "整张互检单批量提交请求")
    record SubmitCheckItemsRequest(
            @Schema(description = """
                    `items` 非空时必填。填写整批检查项所属的检查单类型。

                    - `SCHEMATIC` 原理图互检单
                    - `PCB` PCB互检单
                    - `EMC` EMC互检单
                    - `PROCESS` 工艺互检单
                    - `STRUCTURE` 结构互检单
                    - `STRUCTURE_SELF` 结构自检单
                    """, example = "SCHEMATIC", requiredMode = Schema.RequiredMode.NOT_REQUIRED)
            CheckScene checkScene,
            @Schema(description = "待提交的检查项结果列表；不传、null 或空数组均视为空列表，不修改已有结果")
            List<@NotNull @Valid BatchCheckItemRequest> items) {
        SubmitCheckItemsRequest { items = items == null ? List.of() : items; }
    }
    @Schema(description = "互检单中的单条检查项结果")
    record BatchCheckItemRequest(@Schema(description = "任务检查项实例 ID", requiredMode = Schema.RequiredMode.REQUIRED) @NotNull Long itemId,
                                 @Schema(description = "检查结果：PASS 合格、FAIL 不合格、NC；非空校验由前端负责，空白字符串按 null 处理")
                                 @JsonDeserialize(using = CheckItemJacksonConfiguration.DraftCheckResultDeserializer.class) CheckResult result,
                                 @Schema(description = "用户填写的文字意见；非空校验由前端负责") String comment,
                                 @Schema(description = "富文本补充说明，可包含文字和内嵌 data URI 图片，可为空") String richText) { }
    @Schema(description = "整张互检单批量暂存请求")
    record SaveCheckItemsRequest(
            @NotNull
            @Schema(description = """
                    必填。填写整批暂存检查项所属的检查单类型。

                    - `SCHEMATIC` 原理图互检单
                    - `PCB` PCB互检单
                    - `EMC` EMC互检单
                    - `PROCESS` 工艺互检单
                    - `STRUCTURE` 结构互检单
                    - `STRUCTURE_SELF` 结构自检单
                    """, example = "PROCESS", requiredMode = Schema.RequiredMode.REQUIRED)
            CheckScene checkScene,
            @NotEmpty List<@Valid SaveCheckItemRequest> items) { }

    record SaveCheckItemRequest(@NotNull Long itemId,
                                @Schema(description = "检查结果：PASS、FAIL、NC，未选择时可为空")
                                @JsonDeserialize(using = CheckItemJacksonConfiguration.DraftCheckResultDeserializer.class)
                                CheckResult result,
                                String comment,
                                String richText) { }
}
