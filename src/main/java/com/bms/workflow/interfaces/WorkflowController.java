package com.bms.workflow.interfaces;

import com.bms.common.ApiResponse;
import com.bms.common.TraceIdFilter;
import com.bms.review.application.ReviewerWhitelistApplicationService;
import com.bms.task.domain.ReviewType;
import com.bms.task.domain.TaskStatus;
import com.bms.workflow.application.WorkflowApplicationService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.validation.annotation.Validated;
import jakarta.validation.constraints.NotBlank;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.http.MediaType;

import java.util.List;

/**
 * @author 王涛
 * @date 2026-09-18
 * @description 任务流程推进
 */
@RestController
@Validated
@RequestMapping
@Tag(name = "任务流程", description = "推进 PCB 或原理图评审任务的当前流程节点")
public class WorkflowController {
    private final com.bms.workflow.application.StructureWorkflowApplicationService branches;

    private final WorkflowApplicationService workflowApplicationService;
    private final WorkflowTransitionRequestMapper transitionRequestMapper;

    public WorkflowController(WorkflowApplicationService workflowApplicationService,
                              WorkflowTransitionRequestMapper transitionRequestMapper) {
        this(workflowApplicationService, transitionRequestMapper, null);
    }

    @org.springframework.beans.factory.annotation.Autowired
    public WorkflowController(WorkflowApplicationService workflowApplicationService,
                              WorkflowTransitionRequestMapper transitionRequestMapper,
                              com.bms.workflow.application.StructureWorkflowApplicationService branches) {
        this.workflowApplicationService = workflowApplicationService;
        this.transitionRequestMapper = transitionRequestMapper;
        this.branches = branches;
    }

    @PostMapping(value = "/tasks/{taskId}/workflow/transitions", consumes = MediaType.APPLICATION_JSON_VALUE)
    @Operation(summary = "推进任务主流程", description = "请求方式：POST JSON。<br/><br/>"
            + "请求参数说明：<br/>"
            + "1. comment：流程意见，可不传。<br/>"
            + "2. reviewerEmployeeNos：互检人员工号。PCB 互检分配时必须传 1 人；原理图互检分配时可传多人；其他阶段不传。<br/>"
            + "3. reviewerAssignments：原理图硬件专家分配时传递，按评审角色分组；当前支持 HARDWARE，每个角色至少 1 名专家。其他阶段不传。<br/><br/>"
            + "适用流程：<br/>"
            + "- PCB 专家评审完成后，设计者提交。<br/>"
            + "- 工艺、结构分支全部完成后，设计者提交进入 PCB 互检单分配。<br/>"
            + "- PCB 组长分配互检人员。该流程需要传 reviewerEmployeeNos。<br/>"
            + "- 原理图互检完成后，设计者提交进入硬件专家分配。<br/>"
            + "- 硬件部开发经理分配专家，该流程需要传 reviewerAssignments。<br/>"
            + "- 设计者提交最终文件后进入审核。<br/><br/>")
    ApiResponse<WorkflowApplicationService.WorkflowView> transition(@PathVariable long taskId,
            @Valid @RequestBody TransitionRequest request,
            @NotBlank @RequestHeader("userId") String employeeNo, HttpServletRequest servletRequest) {
        var transition = transitionRequestMapper.map(request);
        var result = workflowApplicationService.transition(taskId, transition, employeeNo);
        return ApiResponse.ok(result, traceId(servletRequest));
    }

    @PostMapping(value = "/tasks/{taskId}/workflow/structure/transitions", consumes = MediaType.APPLICATION_JSON_VALUE)
    @Operation(summary = "推进结构评审分支", description = "请求方式：POST JSON。<br/><br/>"
            + "reviewerEmployeeNos 参数规则：<br/>"
            + "1. 结构工程师自检阶段：传 1 名结构组长工号。<br/>"
            + "2. 结构组长分配互检人员阶段：传 1 名结构互检人员工号。<br/>"
            + "3. 结构互检阶段：互检人填写完全部检查项、意见闭环后提交，不传参数。<br/>"
            + "4. 设计者上传结构最终版阶段：不传参数。<br/>"
            + "5. 结构工程师提交装配文件阶段：不传参数。<br/><br/>"
            + "流程顺序：结构自检 → 分配互检人员 → 提交结构互检 → 设计者上传 STRUCTURE → 结构工程师上传 STRUCTURE_EXPERT。<br/>")
    ApiResponse<BranchProgressView> transitionStructure(@PathVariable long taskId,
            @Valid @RequestBody StructureTransitionRequest request,
            @NotBlank @RequestHeader("userId") String employeeNo, HttpServletRequest servletRequest) {
        branches.transitionStructure(taskId, request.reviewerEmployeeNos(), employeeNo, request.comment());
        return ApiResponse.ok(new BranchProgressView(branches.views(taskId)), traceId(servletRequest));
    }

    @PostMapping(value = "/tasks/{taskId}/workflow/withdraw", consumes = MediaType.APPLICATION_JSON_VALUE)
    @Operation(summary = "撤回评审任务", description = "仅任务设计者可撤回本人创建的任务。PCB 须处于专家评审，原理图须处于互检单待分配，且任务尚未产生评审意见。填写撤回原因后任务回到待发起，可按原任务 ID 重新提交。")
    ApiResponse<WorkflowApplicationService.WorkflowView> withdraw(@PathVariable long taskId,
            @Valid @RequestBody WorkflowReasonRequest request, @NotBlank @RequestHeader("userId") String employeeNo,
            HttpServletRequest servletRequest) {
        return ApiResponse.ok(workflowApplicationService.withdraw(taskId, request.reason(), employeeNo), traceId(servletRequest));
    }

    @PostMapping(value = "/tasks/{taskId}/workflow/terminate", consumes = MediaType.APPLICATION_JSON_VALUE)
    @Operation(summary = "终止评审任务", description = "仅任务设计者可终止本人创建且未结束、未终止的任务。终止原因必填。任务进入终止状态，原因及操作人记录到流转日志。")
    ApiResponse<WorkflowApplicationService.WorkflowView> terminate(@PathVariable long taskId,
            @Valid @RequestBody WorkflowReasonRequest request, @NotBlank @RequestHeader("userId") String employeeNo,
            HttpServletRequest servletRequest) {
        return ApiResponse.ok(workflowApplicationService.terminate(taskId, request.reason(), employeeNo), traceId(servletRequest));
    }

    @PostMapping(value = "/tasks/{taskId}/workflow/return", consumes = MediaType.APPLICATION_JSON_VALUE)
    @Operation(summary = "退回评审任务", description = "退回到 return-targets 返回的节点。工艺结构阶段按操作人身份推导退回分支，显式指定 reviewRole 时优先使用。")
    ApiResponse<WorkflowApplicationService.WorkflowView> returnTo(@PathVariable long taskId,
            @Valid @RequestBody ReturnTaskRequest request, @NotBlank @RequestHeader("userId") String employeeNo,
            HttpServletRequest servletRequest) {
        return ApiResponse.ok(workflowApplicationService.returnTo(taskId, request.targetStatus(), request.reason(), request.structureReturn(), employeeNo, request.reviewRole()),
                traceId(servletRequest));
    }

    @PostMapping(value = "/tasks/{taskId}/workflow/admin-return", consumes = MediaType.APPLICATION_JSON_VALUE)
    @Operation(summary = "管理员退回已完成任务", description = "仅具备 ADMIN 角色的用户可以将已完成的评审任务退回到当前流程的前序节点。退回原因必填，退回后按目标节点重新生成待办并保留原有历史记录。")
    ApiResponse<WorkflowApplicationService.WorkflowView> adminReturnTo(@PathVariable long taskId,
            @Valid @RequestBody ReturnTaskRequest request, @NotBlank @RequestHeader("userId") String employeeNo,
            HttpServletRequest servletRequest) {
        return ApiResponse.ok(workflowApplicationService.adminReturnTo(taskId, request.targetStatus(), request.reason(), employeeNo),
                traceId(servletRequest));
    }

    @GetMapping("/tasks/{taskId}/workflow/return-targets")
    @Operation(summary = "查询任务可退回节点", description = "返回可退回节点的状态编码和中文名称。当前阶段不能退回时返回空列表。")
    ApiResponse<List<ReturnTargetView>> listReturnTargets(@PathVariable long taskId,
            @NotBlank @RequestHeader("userId") String employeeNo, HttpServletRequest servletRequest) {
        List<ReturnTargetView> targets = workflowApplicationService.listReturnTargets(taskId, employeeNo).stream()
                .map(status -> new ReturnTargetView(status, status.displayName()))
                .toList();
        return ApiResponse.ok(targets, traceId(servletRequest));
    }

    @GetMapping("/workflow/assignable-reviewers")
    @Operation(summary = "按评审类型查询可选专家", description = "PCB任务返回硬件、EMC、PCB 评审白名单；原理图任务返回硬件评审白名单，供硬件部开发经理在互检结束后分配。每人一条，whitelistRoles 为该人员全部有效白名单角色。")
    ApiResponse<List<ReviewerWhitelistApplicationService.AssignableReviewerView>> listAssignableReviewers(
            @RequestParam @Schema(description = "PCB、SCHEMATIC 或 ECN", requiredMode = Schema.RequiredMode.REQUIRED) ReviewType reviewType,
            @RequestParam(required = false) @Schema(description = "ECN 实际复用的流程，reviewType=ECN 时必填：PCB 或 SCHEMATIC") ReviewType ecnReviewType,
            HttpServletRequest servletRequest) {
        return ApiResponse.ok(workflowApplicationService.listAssignableReviewers(reviewType.workflowType(ecnReviewType)), traceId(servletRequest));
    }

    @GetMapping("/workflow/mutual-check-reviewers")
    @Operation(summary = "按评审专业查询互检可分配人员", description = "reviewRole 必填，支持 HARDWARE、EMC、PCB、PROCESS、STRUCTURE。每人一条，whitelistRoles 返回该人员的全部有效 ReviewRole 编码。")
    ApiResponse<List<ReviewerWhitelistApplicationService.AssignableReviewerView>> listMutualCheckReviewers(
            @RequestParam @Schema(description = "评审专业：EMC、HARDWARE、STRUCTURE、PROCESS、PCB。原理图传 HARDWARE", requiredMode = Schema.RequiredMode.REQUIRED) com.bms.review.domain.ReviewRole reviewRole,
            HttpServletRequest servletRequest) {
        return ApiResponse.ok(workflowApplicationService.listMutualCheckReviewers(reviewRole), traceId(servletRequest));
    }

    private String traceId(HttpServletRequest request) {
        return request.getAttribute(TraceIdFilter.TRACE_ID_ATTRIBUTE).toString();
    }

    /** 结构分支返回的当前版本和各分支状态。 */
    record BranchProgressView(@Schema(description="API 兼容字段，固定返回 2") int version,
            @Schema(description="当前已开启的工艺和结构分支") List<com.bms.workflow.application.StructureWorkflowApplicationService.BranchView> branches) {
        private static final int RESPONSE_VERSION = 2;

        BranchProgressView(List<com.bms.workflow.application.StructureWorkflowApplicationService.BranchView> branches) {
            this(RESPONSE_VERSION, branches);
        }
    }

    record ReturnTargetView(
            @Schema(description = "状态编码，执行退回时用作 targetStatus", example = "PENDING_INITIATION") TaskStatus status,
            @Schema(description = "状态中文名称", example = "待发起") String statusName) { }

    /** 撤回或终止任务时提交的原因。 */
    record WorkflowReasonRequest(
            @Schema(description = "撤回或终止原因，最多 2000 字符", requiredMode = Schema.RequiredMode.REQUIRED)
            @NotBlank @Size(max = 2000) String reason) { }

    /** 退回任务时指定目标节点和退回原因。 */
    record ReturnTaskRequest(
            @Schema(description = "退回目标状态", requiredMode = Schema.RequiredMode.REQUIRED)
            @NotNull TaskStatus targetStatus,
            @Schema(description = "退回原因，最多 2000 字符", requiredMode = Schema.RequiredMode.REQUIRED)
            @NotBlank @Size(max = 2000) String reason,
            @Schema(description = "旧版兼容参数：true 为结构，false 为工艺；省略时自动推导", deprecated = true) Boolean structureReturn,
            @Schema(description = "本次驳回的专业；工艺结构阶段可指定 PROCESS 或 STRUCTURE，优先于旧参数和身份推导") com.bms.review.domain.ReviewRole reviewRole) { }

}

