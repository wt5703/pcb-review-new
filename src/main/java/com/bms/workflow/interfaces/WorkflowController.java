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
    @org.springframework.beans.factory.annotation.Autowired
    private com.bms.workflow.application.PcbBranchApplicationService branches;

    private final WorkflowApplicationService workflowApplicationService;
    private final WorkflowTransitionRequestMapper transitionRequestMapper;

    public WorkflowController(WorkflowApplicationService workflowApplicationService,
                              WorkflowTransitionRequestMapper transitionRequestMapper) {
        this.workflowApplicationService = workflowApplicationService;
        this.transitionRequestMapper = transitionRequestMapper;
    }

    record BranchProgressView(@Schema(description="可选分支流程版本，1历史，2新版") int version,
            @Schema(description="当前已开启的工艺和结构分支") List<com.bms.workflow.application.PcbBranchApplicationService.BranchView> branches) { }

    @PostMapping(value = "/tasks/{taskId}/workflow/transitions", consumes = MediaType.APPLICATION_JSON_VALUE)
    @Operation(summary = "推进任务主流程", description = "仅接收 application/json，不接收文件。请求不传 WorkflowAction，后端根据任务状态、评审类型、已选评审角色、操作人、分支状态和人员参数推导唯一流程动作。设计者提交首轮专家评审后，后端按已选 PROCESS/STRUCTURE 和文件开启对应分支；可选分支完成后由设计者提交进入 PCB 互检分配。组长分配互检人员、原理图经理分配硬件专家时只传人员数据。设计者提交终版后进入待审核，组长和经理确认结束。意见完成统一调用 no-opinion 接口，结构内部动作使用 /workflow/structure/transitions。本接口不接收动作枚举。")
    ApiResponse<WorkflowApplicationService.WorkflowView> transition(@PathVariable long taskId,
            @Valid @RequestBody TransitionRequest request,
            @NotBlank @RequestHeader("userId") String employeeNo, HttpServletRequest servletRequest) {
        var transition = transitionRequestMapper.map(request);
        var result = workflowApplicationService.transition(taskId, transition, employeeNo);
        return ApiResponse.ok(result, traceId(servletRequest));
    }

    @PostMapping(value = "/tasks/{taskId}/workflow/structure/transitions", consumes = MediaType.APPLICATION_JSON_VALUE)
    @Operation(summary = "推进结构评审分支", description = "action 单值。1 SUBMIT_STRUCTURE_SELF_CHECK：工程师确认评审完成、自检合格或不适用并上传初始 STRUCTURE_EXPERT 后选择组长；2 ASSIGN_STRUCTURE_MUTUAL_REVIEWER：组长选择不同于工程师的互检人；结构互检人通过意见 no-opinion 接口确认完成后转待设计者上传文件；3 UPLOAD_STRUCTURE_DESIGNER_FILE：设计者上传本轮 STRUCTURE 终版后提交；4 SUBMIT_STRUCTURE_ENGINEER_FILE：工程师上传本轮 STRUCTURE_EXPERT 装配终版后提交。文件上传不自动推进，两个终版步骤必须顺序执行。本接口只改变结构分支，返回各分支最新进度。")
    ApiResponse<BranchProgressView> transitionStructure(@PathVariable long taskId,
            @Valid @RequestBody StructureTransitionRequest request,
            @NotBlank @RequestHeader("userId") String employeeNo, HttpServletRequest servletRequest) {
        branches.transitionStructure(taskId, request.action(), request.reviewerEmployeeNos(), employeeNo);
        return ApiResponse.ok(new BranchProgressView(branches.version(taskId), branches.views(taskId)), traceId(servletRequest));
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
    @Operation(summary = "退回评审任务", description = "任务评审专家、硬件部开发经理、原理图组长或 PCB 组长可选择同一评审流程中的任意前序节点，可跨多个节点。退回原因必填，保留文件和意见，退回目标及原因记录到流转日志。")
    ApiResponse<WorkflowApplicationService.WorkflowView> returnTo(@PathVariable long taskId,
            @Valid @RequestBody ReturnTaskRequest request, @NotBlank @RequestHeader("userId") String employeeNo,
            HttpServletRequest servletRequest) {
        return ApiResponse.ok(workflowApplicationService.returnTo(taskId, request.targetStatus(), request.reason(), employeeNo),
                traceId(servletRequest));
    }

    @GetMapping("/tasks/{taskId}/workflow/return-targets")
    @Operation(summary = "查询任务可退回节点", description = "按流程顺序返回当前节点之前的所有可退回状态。与退回接口使用相同的操作权限；没有可选节点时返回空列表。")
    ApiResponse<List<TaskStatus>> listReturnTargets(@PathVariable long taskId,
            @NotBlank @RequestHeader("userId") String employeeNo, HttpServletRequest servletRequest) {
        return ApiResponse.ok(workflowApplicationService.listReturnTargets(taskId, employeeNo), traceId(servletRequest));
    }

    record WorkflowReasonRequest(
            @Schema(description = "撤回或终止原因，最多 2000 字符", requiredMode = Schema.RequiredMode.REQUIRED)
            @NotBlank @Size(max = 2000) String reason) { }

    record ReturnTaskRequest(
            @Schema(description = "退回目标状态，可选择同一评审流程中的任意前序节点", requiredMode = Schema.RequiredMode.REQUIRED)
            @NotNull TaskStatus targetStatus,
            @Schema(description = "退回原因，最多 2000 字符", requiredMode = Schema.RequiredMode.REQUIRED)
            @NotBlank @Size(max = 2000) String reason) { }

    @GetMapping("/workflow/assignable-reviewers")
    @Operation(summary = "按评审类型查询可选专家", description = "PCB任务返回硬件、EMC、PCB 评审白名单；原理图任务返回硬件评审白名单，供硬件部开发经理在互检结束后分配。每人一条，whitelistRoles 为该人员全部有效白名单角色。")
    ApiResponse<List<ReviewerWhitelistApplicationService.AssignableReviewerView>> listAssignableReviewers(
            @RequestParam @Schema(description = "PCB、SCHEMATIC 或 ECN", requiredMode = Schema.RequiredMode.REQUIRED) ReviewType reviewType,
            @RequestParam(required = false) @Schema(description = "ECN 实际复用的流程，reviewType=ECN 时必填：PCB 或 SCHEMATIC") ReviewType ecnReviewType,
            HttpServletRequest servletRequest) {
        return ApiResponse.ok(workflowApplicationService.listAssignableReviewers(reviewType.workflowType(ecnReviewType)), traceId(servletRequest));
    }

    @GetMapping("/workflow/mutual-check-reviewers")
    @Operation(summary = "按评审专业查询互检可分配人员", description = "reviewRole 必填：EMC→EMC_EXPERT，HARDWARE（硬件/原理图）→HARDWARE_EXPERT，STRUCTURE→STRUCTURE_EXPERT，PROCESS→PROCESS_EXPERT，PCB→PCB_EXPERT。仅返回有效白名单人员，每人一条。互检不再使用独立白名单角色；不再传 reviewType、ecnReviewType。")
    ApiResponse<List<ReviewerWhitelistApplicationService.AssignableReviewerView>> listMutualCheckReviewers(
            @RequestParam @Schema(description = "评审专业：EMC、HARDWARE、STRUCTURE、PROCESS、PCB。原理图传 HARDWARE", requiredMode = Schema.RequiredMode.REQUIRED) com.bms.review.domain.ReviewRole reviewRole,
            HttpServletRequest servletRequest) {
        return ApiResponse.ok(workflowApplicationService.listMutualCheckReviewers(reviewRole), traceId(servletRequest));
    }

    private String traceId(HttpServletRequest request) {
        return request.getAttribute(TraceIdFilter.TRACE_ID_ATTRIBUTE).toString();
    }
}
