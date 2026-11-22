package com.bms.review.interfaces;

import com.bms.common.ApiResponse;
import com.bms.common.TraceIdFilter;
import com.bms.review.application.OpinionApplicationService;
import com.bms.review.domain.OpinionSourceType;
import com.bms.review.domain.OpinionSeverity;
import com.bms.review.domain.ReplyType;
import com.bms.review.domain.OpinionStatus;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.RequestHeader;

import java.nio.charset.StandardCharsets;
import java.util.List;

import static java.net.URLDecoder.decode;

/**
 * @author 王涛
 * @date 2026-09-15
 * @description 对外提供统一评审意见、设计者答复、提出人确认和撤回接口
 */
@RestController
@Validated
@Tag(name = "评审意见", description = "管理专家意见、设计者答复和意见确认闭环；意见可按问题等级和状态筛选。")
public class OpinionController {
    private final OpinionApplicationService opinionApplicationService;

    public OpinionController(OpinionApplicationService opinionApplicationService) {
        this.opinionApplicationService = opinionApplicationService;
    }

    @PostMapping("/tasks/{taskId}/opinions")
    @Operation(summary = "提出评审意见", description = "在当前任务节点提交一条具体意见。comment 保存问题描述；richText 富文本信息")
    ApiResponse<OpinionApplicationService.OpinionView> raise(@PathVariable long taskId, @Valid @RequestBody RaiseOpinionRequest request,
                                                               @NotBlank @RequestHeader("userId") String employeeNo, @NotBlank @RequestHeader("userName") String userName, HttpServletRequest servletRequest) {
        userName = decode(userName, StandardCharsets.UTF_8);
        return ApiResponse.ok(opinionApplicationService.raise(new OpinionApplicationService.RaiseOpinionCommand(taskId, request.sourceType(),
                request.sourceItemId(), request.comment(), request.richText(), request.severity()), employeeNo, userName), traceId(servletRequest));
    }

    @PostMapping("/tasks/{taskId}/opinions/no-opinion")
    @Operation(summary = "评审完成（确认提交评审结果）", description = "评审人明确完成当前来源的评审。没有意见时可直接完成；已提出的意见必须全部确认通过或撤回，且不能有草稿。即使意见全部通过，每位专家仍须调用本接口，设计者才能推进流程。同一人兼任工艺、结构角色时须分别完成两个来源；互检固定项及额外意见共用一次完成。任务退回后须重新完成对应阶段。新版工艺/结构分支还校验本人的检查单已全部提交，完成最后一名工艺专家评审后结束工艺分支，结构互检人员完成后进入等待PCB设计者上传结构终版。主任务状态不变。")
    ApiResponse<OpinionApplicationService.OpinionView> submitNoOpinion(@PathVariable long taskId,
                                                                         @Valid @RequestBody SubmitNoOpinionRequest request,
                                                                         @NotBlank @RequestHeader("userId") String employeeNo, @NotBlank @RequestHeader("userName") String userName, HttpServletRequest servletRequest) {
        userName = decode(userName, StandardCharsets.UTF_8);
        return ApiResponse.ok(opinionApplicationService.submitNoOpinion(taskId, request.sourceType(), employeeNo, userName), traceId(servletRequest));
    }

    @PutMapping("/opinions/{opinionId}")
    @Operation(summary = "编辑待答复评审意见", description = "仅意见提出人可编辑尚未被设计者答复的 PENDING_REPLY 意见，可调整问题等级及富文本内容；意见一旦被答复即不允许编辑。")
    ApiResponse<OpinionApplicationService.OpinionView> update(@PathVariable long opinionId,
                                                                @Valid @RequestBody UpdateOpinionRequest request,
                                                                @NotBlank @RequestHeader("userId") String employeeNo, HttpServletRequest servletRequest) {
        return ApiResponse.ok(opinionApplicationService.update(opinionId,
                new OpinionApplicationService.UpdateOpinionCommand(request.comment(), request.richText(), request.severity()),
                employeeNo), traceId(servletRequest));
    }

    @DeleteMapping("/opinions/{opinionId}")
    @Operation(summary = "删除待答复评审意见", description = "仅意见提出人可删除尚未被设计者答复的 PENDING_REPLY 意见；已答复、待确认或已确认意见不可删除。")
    ApiResponse<Void> delete(@PathVariable long opinionId, @NotBlank @RequestHeader("userId") String employeeNo, HttpServletRequest servletRequest) {
        opinionApplicationService.delete(opinionId, employeeNo);
        return ApiResponse.ok(null, traceId(servletRequest));
    }

    @GetMapping("/tasks/{taskId}/opinions")
    @Operation(summary = "分页查询任务意见列表", description = "每条记录在同一个扁平模型中返回专家意见、冗余的提出人姓名 raisedByName、全部设计者答复及各答复的确认结果，默认按意见提出时间倒序。severity 可按 SERIOUS、GENERAL、MINOR 筛选；无意见确认审计记录不在问题列表中展示。sourceType 可筛选单一来源，sourceTypes 可传多个逗号分隔的来源（如 PCB_PROCESS_REVIEW,PCB_STRUCTURE_REVIEW 或 MUTUAL_CHECK_ITEM,MUTUAL_EXTRA）；scene=REVIEW_WORKSPACE 仅返回当前登录专家提出的意见，scene=DESIGNER_REPLY 返回当前筛选范围内的任务意见。请求 pageNum 从 1 开始，pageSize 最大为 100；响应分页字段为 pageNum、pageSize、total。")
    ApiResponse<OpinionApplicationService.OpinionPage> list(@PathVariable long taskId,
            @RequestParam(required = false) @Parameter(description = "问题等级：SERIOUS 严重、GENERAL 一般、MINOR 轻微") OpinionSeverity severity,
            @RequestParam(required = false) @Parameter(description = "意见状态：PENDING_REPLY  待答复、PENDING_CONFIRMATION 待确认、CONFIRMED_PASS 确认通过、CONFIRMED_REJECTED 确认不通过、WITHDRAWN 撤回") OpinionStatus status,
            @RequestParam(required = false) @Parameter(description = "意见来源：PCB_REVIEW=PCB专家评审、SCHEMATIC_REVIEW=原理图评审、PCB_PROCESS_REVIEW=PCB工艺评审、PCB_STRUCTURE_REVIEW=PCB结构评审、MUTUAL_CHECK_ITEM=互检固定项、MUTUAL_EXTRA=互检额外项") OpinionSourceType sourceType,
            @RequestParam(required = false) @Parameter(description = "多个意见来源，使用逗号分隔：PCB_PROCESS_REVIEW,PCB_STRUCTURE_REVIEW 或 MUTUAL_CHECK_ITEM,MUTUAL_EXTRA") List<OpinionSourceType> sourceTypes,
            @RequestParam(required = false, defaultValue = "DESIGNER_REPLY") @Parameter(description = "查询场景：REVIEW_WORKSPACE 仅当前登录专家提出的意见；DESIGNER_REPLY 展示任务全部意见") String scene,
            @RequestParam(name = "pageNum", defaultValue = "1") @Parameter(description = "页码，从 1 开始") @Min(1) int pageNum,
            @RequestParam(defaultValue = "20") @Parameter(description = "每页条数，最大 100") @Min(1) @Max(100) int pageSize,
            @NotBlank @RequestHeader("userId") String employeeNo, HttpServletRequest servletRequest) {
        return ApiResponse.ok(opinionApplicationService.listPage(taskId, severity, status, sourceType, sourceTypes, scene, pageNum, pageSize,
                employeeNo), traceId(servletRequest));
    }

    @GetMapping("/tasks/{taskId}/opinions/summary")
    @Operation(summary = "查询设计者答复页意见汇总", description = "设计者答复页面的意见汇总；sourceTypes 可使用逗号分隔多个来源，以与意见列表保持相同的阶段范围。")
    ApiResponse<OpinionApplicationService.OpinionSummary> summary(@PathVariable long taskId,
            @RequestParam(required = false) @Parameter(description = "多个意见来源，使用逗号分隔：PCB_PROCESS_REVIEW,PCB_STRUCTURE_REVIEW") List<OpinionSourceType> sourceTypes,
            HttpServletRequest servletRequest) {
        return ApiResponse.ok(opinionApplicationService.summary(taskId, sourceTypes), traceId(servletRequest));
    }

    @PostMapping("/opinions/{opinionId}/reply")
    @Operation(summary = "设计者答复专家意见", description = "任务设计者答复意见；新版结构互检阶段，创建时指定的结构工程师也可答复结构意见。任一人答复一次即可，由该意见提出人确认；待确认状态不能重复答复。")
    ApiResponse<OpinionApplicationService.OpinionView> reply(@PathVariable long opinionId, @Valid @RequestBody ReplyOpinionRequest request,
                                                               @NotBlank @RequestHeader("userId") String employeeNo, HttpServletRequest servletRequest) {
        return ApiResponse.ok(opinionApplicationService.reply(opinionId, new OpinionApplicationService.ReplyOpinionCommand(
                request.replyType(), request.reason()), employeeNo), traceId(servletRequest));
    }

    @PostMapping("/opinions/{opinionId}/confirm")
    @Operation(summary = "专家确认设计者答复", description = "意见提出人确认答复通过或不通过，不通过后设计者可重新答复")
    ApiResponse<OpinionApplicationService.OpinionView> confirm(@PathVariable long opinionId,
                                                                 @Valid @RequestBody ConfirmOpinionRequest request,
                                                                 @NotBlank @RequestHeader("userId") String employeeNo, HttpServletRequest servletRequest) {
        return ApiResponse.ok(opinionApplicationService.confirm(opinionId, new OpinionApplicationService.ConfirmOpinionCommand(
                request.passed(), request.comment()), employeeNo), traceId(servletRequest));
    }

    @PostMapping("/opinions/{opinionId}/withdraw")
    @Operation(summary = "撤回评审意见", description = "仅意见提出人可撤回未关闭意见，必须填写撤回原因")
    ApiResponse<OpinionApplicationService.OpinionView> withdraw(@PathVariable long opinionId,
                                                                  @Valid @RequestBody WithdrawOpinionRequest request,
                                                                  @NotBlank @RequestHeader("userId") String employeeNo, HttpServletRequest servletRequest) {
        return ApiResponse.ok(opinionApplicationService.withdraw(opinionId, new OpinionApplicationService.WithdrawOpinionCommand(request.reason()),
                employeeNo), traceId(servletRequest));
    }

    private String traceId(HttpServletRequest request) {
        return request.getAttribute(TraceIdFilter.TRACE_ID_ATTRIBUTE).toString();
    }

    @Schema(description = "提出评审意见请求")
    record RaiseOpinionRequest(@Schema(description = "意见来源：PCB_REVIEW PCB专家评审、SCHEMATIC_REVIEW 原理图评审、PCB_PROCESS_REVIEW PCB工艺评审、PCB_STRUCTURE_REVIEW PCB结构评审、MUTUAL_CHECK_ITEM 互检固定项、MUTUAL_EXTRA 互检额外项", requiredMode = Schema.RequiredMode.REQUIRED) @NotNull OpinionSourceType sourceType,
                               @Schema(description = "来源检查项 ID；固定互检检查项意见时必填") Long sourceItemId,
                               @Schema(description = "问题描述，原样保存到 review_opinion.comment", requiredMode = Schema.RequiredMode.REQUIRED) @NotBlank String comment,
                               @Schema(description = "富文本意见，支持文字与内嵌 data URI 图片；为空时使用 comment 保存到 rich_text", requiredMode = Schema.RequiredMode.NOT_REQUIRED) String richText,
                               @Schema(description = "问题等级：SERIOUS 严重、GENERAL 一般、MINOR 轻微") OpinionSeverity severity) {
    }
    @Schema(description = "评审完成请求，有意见或无意见均通过本请求明确确认当前来源评审完成")
    record SubmitNoOpinionRequest(@Schema(description = "当前评审来源，仅允许 PCB_REVIEW、PCB_PROCESS_REVIEW、PCB_STRUCTURE_REVIEW 或 SCHEMATIC_REVIEW；原理图互检阶段使用 SCHEMATIC_REVIEW", requiredMode = Schema.RequiredMode.REQUIRED)
                                  @NotNull OpinionSourceType sourceType) { }
    @Schema(description = "编辑评审意见请求")
    record UpdateOpinionRequest(@Schema(description = "具体、可执行的评审意见内容", requiredMode = Schema.RequiredMode.REQUIRED) @NotBlank String comment,
                                @Schema(description = "富文本意见，支持文字和内嵌截图；为空时使用 comment") String richText,
                                @Schema(description = "问题等级：SERIOUS 严重、GENERAL 一般、MINOR 轻微") OpinionSeverity severity) { }
    @Schema(description = "设计者答复意见请求")
    record ReplyOpinionRequest(@Schema(description = "答复结论", requiredMode = Schema.RequiredMode.REQUIRED) @NotNull ReplyType replyType,
                               @Schema(description = "答复说明或整改说明；不支持上传文件或粘贴图片") String reason) {
    }
    @Schema(description = "专家确认答复请求")
    record ConfirmOpinionRequest(@Schema(description = "是否确认通过", requiredMode = Schema.RequiredMode.REQUIRED) boolean passed, @Schema(description = "确认意见") String comment) {
    }
    @Schema(description = "撤回意见请求")
    record WithdrawOpinionRequest(@Schema(description = "撤回原因", requiredMode = Schema.RequiredMode.REQUIRED) @NotBlank String reason) {
    }
}
