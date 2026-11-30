package com.bms.review.interfaces;

import com.bms.common.ApiResponse;
import com.bms.common.TraceIdFilter;
import com.bms.review.application.OpinionApplicationService;
import com.bms.review.domain.OpinionType;
import com.bms.review.domain.ReviewCompletionSource;
import com.bms.review.domain.ReviewRole;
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
    @Operation(summary = "提出评审意见", description = "使用 reviewRole（五种专业）与 opinionType（两种类型）组合分类。手工新增的额外意见使用 REVIEW；关联检查项的问题使用 MUTUAL_CHECK_ITEM 并传 sourceItemId。后端校验当前阶段的人员角色和检查项归属，并自动记录 reviewStage。")
    ApiResponse<OpinionApplicationService.OpinionView> raise(@PathVariable long taskId, @Valid @RequestBody RaiseOpinionRequest request,
                                                               @NotBlank @RequestHeader("userId") String employeeNo, @NotBlank @RequestHeader("userName") String userName, HttpServletRequest servletRequest) {
        userName = decode(userName, StandardCharsets.UTF_8);
        return ApiResponse.ok(opinionApplicationService.raise(new OpinionApplicationService.RaiseOpinionCommand(taskId, request.reviewRole(), request.opinionType(),
                request.sourceItemId(), request.comment(), request.richText(), request.severity()), employeeNo, userName), traceId(servletRequest));
    }

    @PostMapping("/tasks/{taskId}/opinions/no-opinion")
    @Operation(summary = "评审完成（确认提交评审结果）", description = "沿用原请求 sourceType，不新增 reviewRole、opinionType 或 reviewStage 参数。后端根据当前阶段及人员分配确定角色。本人当前阶段两类意见必须全部通过或撤回且无草稿；无意见也必须显式确认完成。全部专家完成后设计者才能推进流程。工艺、结构仍执行检查单及分支完成条件。返回结构保留原 sourceType 字段。")
    ApiResponse<ReviewCompletionView> submitNoOpinion(@PathVariable long taskId,
                                                                         @Valid @RequestBody SubmitNoOpinionRequest request,
                                                                         @NotBlank @RequestHeader("userId") String employeeNo, @NotBlank @RequestHeader("userName") String userName, HttpServletRequest servletRequest) {
        userName = decode(userName, StandardCharsets.UTF_8);
        return ApiResponse.ok(ReviewCompletionView.from(opinionApplicationService.submitNoOpinion(taskId, request.sourceType(), employeeNo, userName)), traceId(servletRequest));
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
    @Operation(summary = "分页查询任务意见列表", description = "reviewRole 与 opinionType 独立筛选、同时传时取交集。仅传 reviewRole=EMC_EXPERT 返回 EMC 的全部评审意见与互检单意见；再传 opinionType=MUTUAL_CHECK_ITEM 只返回 EMC 互检单意见。两者都不传返回全部专业、全部类型。额外意见归 REVIEW。后端根据任务当前状态确定阶段，前端不传 reviewStage；处于专家、工艺结构或互检评审阶段时只查询当前阶段，其余状态展示全部阶段意见。无意见审计记录及草稿不展示。保留等级、状态、工作台人员及分页筛选，返回全部答复与确认记录。")
    ApiResponse<OpinionApplicationService.OpinionPage> list(@PathVariable long taskId,
            @RequestParam(required = false) @Parameter(description = "问题等级：SERIOUS 严重、GENERAL 一般、MINOR 轻微") OpinionSeverity severity,
            @RequestParam(required = false) @Parameter(description = "问题状态：PENDING_REPLY 待答复、PENDING_CONFIRMATION 待确认、CONFIRMED_PASS 通过、CONFIRMED_REJECTED 不通过、WITHDRAWN 撤回") OpinionStatus status,
            @RequestParam(required = false) @Parameter(description = "意见专业，省略查询五个专业。EMC_EXPERT EMC、HARDWARE_EXPERT 硬件、STRUCTURE_EXPERT 结构、PROCESS_EXPERT 工艺、PCB_EXPERT PCB", example = "EMC_EXPERT") ReviewRole reviewRole,
            @RequestParam(required = false) @Parameter(description = "意见类型，省略包含两种。REVIEW 评审意见（含额外意见）；MUTUAL_CHECK_ITEM 互检单意见", example = "MUTUAL_CHECK_ITEM") OpinionType opinionType,
            @RequestParam(defaultValue = "DESIGNER_REPLY") @Parameter(description = "REVIEW_WORKSPACE 仅登录专家本人提出的意见；DESIGNER_REPLY 展示筛选范围内任务全部意见") String scene,
            @RequestParam(defaultValue = "1") @Parameter(description = "页码，从 1 开始") @Min(1) int pageNum,
            @RequestParam(defaultValue = "20") @Parameter(description = "每页条数，1～100") @Min(1) @Max(100) int pageSize,
            @NotBlank @RequestHeader("userId") String employeeNo, HttpServletRequest servletRequest) {
        return ApiResponse.ok(opinionApplicationService.listPage(taskId, severity, status, reviewRole, opinionType, scene, pageNum, pageSize,
                employeeNo), traceId(servletRequest));
    }

    @GetMapping("/tasks/{taskId}/opinions/summary")
    @Operation(summary = "查询设计者答复页意见汇总", description = "意见数量及未确认意见与列表使用相同的 reviewRole、opinionType 筛选规则，阶段由后端根据任务当前状态确定，前端不传 reviewStage。未提交人员按当前阶段、角色统计；opinionType 不拆分完成次数，同一角色的两种意见共用一次评审完成。非评审状态不限制意见产生阶段。")
    ApiResponse<OpinionApplicationService.OpinionSummary> summary(@PathVariable long taskId,
            @RequestParam(required = false) @Parameter(description = "评审专业；省略包含全部专业") ReviewRole reviewRole,
            @RequestParam(required = false) @Parameter(description = "意见类型；省略包含评审意见、互检单意见") OpinionType opinionType,
            HttpServletRequest servletRequest) {
        return ApiResponse.ok(opinionApplicationService.summary(taskId, reviewRole, opinionType), traceId(servletRequest));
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

    @Schema(description = "提出评审意见请求：五种 ReviewRole × 两种 OpinionType")
    record RaiseOpinionRequest(
            @Schema(description = "意见专业，必须是当前人员在当前阶段获分配的评审角色", requiredMode = Schema.RequiredMode.REQUIRED) @NotNull ReviewRole reviewRole,
            @Schema(description = "REVIEW 评审意见（包含额外意见）；MUTUAL_CHECK_ITEM 互检单意见", requiredMode = Schema.RequiredMode.REQUIRED) @NotNull OpinionType opinionType,
            @Schema(description = "MUTUAL_CHECK_ITEM 必填：任务检查项实例 ID，不能传模板 ID；REVIEW 不允许传此字段") Long sourceItemId,
            @Schema(description = "问题描述", requiredMode = Schema.RequiredMode.REQUIRED) @NotBlank String comment,
            @Schema(description = "富文本 HTML，可内嵌 data URI 图片；为空时使用 comment") String richText,
            @Schema(description = "问题等级：SERIOUS 严重、GENERAL 一般、MINOR 轻微；不传默认 GENERAL") OpinionSeverity severity) { }

    @Schema(description = "评审完成请求，沿用原有 sourceType 参数")
    record SubmitNoOpinionRequest(@Schema(description = "当前评审来源：PCB_REVIEW、SCHEMATIC_REVIEW、PCB_PROCESS_REVIEW、PCB_STRUCTURE_REVIEW；互检阶段使用 MUTUAL_CHECK_ITEM 或 MUTUAL_EXTRA，原理图互检也可使用 SCHEMATIC_REVIEW", requiredMode = Schema.RequiredMode.REQUIRED)
                                  @NotNull ReviewCompletionSource sourceType) { }

    @Schema(description = "评审完成响应，保留原有字段；不改变其他意见接口的两维分类")
    record ReviewCompletionView(Long id, Long taskId, ReviewCompletionSource sourceType, Long sourceItemId,
                                String comment, String richText, String raisedByEmployeeNo, String raisedByName,
                                OpinionSeverity severity, java.time.LocalDateTime createdAt, OpinionStatus status,
                                List<OpinionApplicationService.ReplyView> replies) {
        static ReviewCompletionView from(OpinionApplicationService.ReviewCompletionResult result) {
            var view = result.opinion();
            return new ReviewCompletionView(view.id(), view.taskId(), result.sourceType(), view.sourceItemId(), view.comment(), view.richText(),
                    view.raisedByEmployeeNo(), view.raisedByName(), view.severity(), view.createdAt(), view.status(), view.replies());
        }
    }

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
