package com.bms.scrap.interfaces;

import com.bms.common.ApiResponse;
import com.bms.common.TraceIdFilter;
import com.bms.scrap.application.ScrapTaskApplicationService;
import com.bms.scrap.domain.ScrapModels.Advance;
import com.bms.scrap.domain.ScrapModels.DictionaryValue;
import com.bms.scrap.domain.ScrapModels.Form;
import com.bms.scrap.domain.ScrapModels.Page;
import com.bms.scrap.domain.ScrapModels.ReturnRequest;
import com.bms.scrap.domain.ScrapModels.WithdrawRequest;
import com.bms.scrap.domain.ScrapModels.TaskDetail;
import com.bms.scrap.domain.ScrapStatus;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import java.util.List;

/** 提供 PCB 报废任务和流程操作接口；仓库附件统一使用 FileController。 */
@RestController
@Validated
@RequestMapping("/scrap-tasks")
@Tag(name = "PCB 报废任务", description = "报废单新增、修改、分页查询及审批流程。<br/>仓库附件通过/files/upload上传、/files/download下载。")
public class ScrapTaskController {
    private final ScrapTaskApplicationService service;

    public ScrapTaskController(ScrapTaskApplicationService service) {
        this.service = service;
    }

    @PostMapping
    @Operation(summary = "新增并发起报废单", description = "仅计划或研发人员可新增。<br/>"
            + "提交表单后自动进入RND_REVIEWING（研发审核），并通知下一节点处理人。<br/>"
            + "项目名称projectName非必填。statusCode为基板版本后的状态字典编码，与processingMethodCode一样传字符串编码，不传流程状态。<br/>"
            + "表单字段含义见请求模型；OA报废流程和退料单由仓库在仓库处理节点上传。")
    ApiResponse<Created> create(@Valid @RequestBody Form form,
                                @Parameter(description = "当前操作人员工工号") @NotBlank @RequestHeader("userId") String employeeNo,
                                HttpServletRequest request) {
        return ok(new Created(service.create(form, employeeNo)), request);
    }

    @PutMapping("/{taskId}")
    @Operation(summary = "修改待发起的报废单", description = "仅报废单发起人可修改，且当前状态必须为PENDING_INITIATION（待发起）。<br/>"
            + "version使用详情返回的数据版本号，防止覆盖他人修改；projectName非必填，statusCode为业务状态字典编码。<br/>"
            + "本接口只保存表单；保存后需调用推进流程接口重新发起，进入研发审核。")
    ApiResponse<Void> update(@Parameter(description = "报废任务ID") @PathVariable long taskId,
                             @Parameter(description = "详情返回的数据版本号，仅修改表单需要", example = "1") @RequestParam long version,
                             @Valid @RequestBody Form form,
                             @Parameter(description = "当前操作人员工工号，必须为发起人") @NotBlank @RequestHeader("userId") String employeeNo, HttpServletRequest request) {
        service.update(taskId, version, form, employeeNo);
        return ok(null, request);
    }

    @GetMapping
    @Operation(summary = "分页查询报废单", description = "按任务ID倒序分页返回，不按当前用户做数据隔离。<br/>"
            + "项目编号、项目名称支持包含匹配；流程状态支持多选，不传则查询全部，不能使用表单字典statusCode筛选流程状态。<br/>"
            + "多选示例：statuses=RND_REVIEWING&statuses=FINISHED。<br/>" + ScrapStatus.DESCRIPTION)
    ApiResponse<Page> page(@Parameter(description = ScrapStatus.DESCRIPTION) @RequestParam(required = false) List<ScrapStatus> statuses,
                           @Parameter(description = "项目编号，支持包含匹配") @RequestParam(required = false) String projectNo,
                           @Parameter(description = "项目名称，支持包含匹配") @RequestParam(required = false) String projectName,
                           @Parameter(description = "页码，从1开始，默认1") @RequestParam(defaultValue = "1") @Min(1) int pageNum,
                           @Parameter(description = "每页条数，1至100，默认20") @RequestParam(defaultValue = "20") @Min(1) @Max(100) int pageSize,
                           @Parameter(description = "当前登录人员工工号") @NotBlank @RequestHeader("userId") String employeeNo, HttpServletRequest request) {
        return ok(service.page(statuses, projectNo, projectName, pageNum, pageSize), request);
    }

    @GetMapping("/my")
    @Operation(summary = "分页查询我的报废待办任务", description = "根据请求头userId返回当前用户需要处理的报废单，按任务ID倒序排列。<br/>"
            + "PENDING_INITIATION（待发起）、CREATOR_CONFIRMING（待发起人确认）：仅该报废单发起人可见。<br/>"
            + "RND_REVIEWING（研发审核）：研发角色RND；HARDWARE_MANAGER_REVIEWING（经理审核）：系统角色HARDWARE-MANAGER。<br/>"
            + "PROCESS_REVIEWING（工艺审核）：SCRAP_PROCESS角色；WAREHOUSE_PROCESSING（仓库处理）：WAREHOUSE角色。<br/>"
            + "按当前有效角色判断，多角色用户返回各节点待办的并集；仅收到抄送通知的人员不因此获得待办。<br/>"
            + "已结束、已删除以及当前无需该用户处理的任务不返回；项目编号、项目名称支持包含匹配，状态支持多选。<br/>"
            + "响应结构与报废单列表一致：items、total、pageNum、pageSize。<br/>" + ScrapStatus.DESCRIPTION)
    ApiResponse<Page> myTasks(
            @Parameter(description = ScrapStatus.DESCRIPTION + "<br/>仅筛选我的当前待办，选择FINISHED返回空列表。") @RequestParam(required = false) List<ScrapStatus> statuses,
            @Parameter(description = "项目编号，支持包含匹配") @RequestParam(required = false) String projectNo,
            @Parameter(description = "项目名称，支持包含匹配") @RequestParam(required = false) String projectName,
            @Parameter(description = "页码，从1开始，默认1") @RequestParam(defaultValue = "1") @Min(1) int pageNum,
            @Parameter(description = "每页条数，1至100，默认20") @RequestParam(defaultValue = "20") @Min(1) @Max(100) int pageSize,
            @Parameter(description = "当前登录人员工工号，必填；不需要userName") @NotBlank @RequestHeader("userId") String employeeNo,
            HttpServletRequest request) {
        return ok(service.myTasks(employeeNo, statuses, projectNo, projectName, pageNum, pageSize), request);
    }

    @GetMapping("/{taskId}")
    @Operation(summary = "查询报废单详情", description = "返回报废业务信息、当前流程状态、仓库附件及流程日志。<br/>"
            + "基板版本后的statusCode/statusName为表单状态字典编码和名称；status仍为流程状态，不要混用。<br/>"
            + "附件使用fileId通过/files/download下载；version仅用于修改表单。")
    ApiResponse<TaskDetail> detail(@Parameter(description = "报废任务ID") @PathVariable long taskId,
                                   @Parameter(description = "当前登录人员工工号") @NotBlank @RequestHeader("userId") String employeeNo,
                                   HttpServletRequest request) {
        return ok(service.detail(taskId), request);
    }

    @PostMapping("/{taskId}/workflow/transitions")
    @Operation(summary = "推进报废流程", description = "后端读取并锁定当前任务，根据当前状态自动推进，不传当前状态或version。<br/>"
            + "流程顺序：待发起 → 研发审核 → 硬件部开发经理审核 → 工艺审核 → 仓库处理 → 待发起人确认 → 已结束。<br/>"
            + "待发起、待发起人确认由发起人操作；其他节点由对应角色人员操作。<br/>"
            + "仓库处理时必须先上传OA报废流程和退料单，再传result：SCRAPPED（报废）、ISOLATED（隔离）、NORMAL_USE（正常使用）。<br/>"
            + "其他节点只传可选comment，例如{}或{\"comment\":\"审核通过\"}。")
    ApiResponse<Void> advance(@Parameter(description = "报废任务ID") @PathVariable long taskId, @Valid @RequestBody Advance command,
                              @Parameter(description = "当前操作人员工工号") @NotBlank @RequestHeader("userId") String employeeNo, HttpServletRequest request) {
        service.advance(taskId, command, employeeNo);
        return ok(null, request);
    }

    @PostMapping("/{taskId}/workflow/return")
    @Operation(summary = "退回报废流程到指定节点", description = "后端读取并锁定当前任务，不传当前状态或version。<br/>"
            + "先调用return-targets获取允许的目标，再将目标code作为targetStatus提交，comment为可选退回备注。<br/>"
            + "仅研发审核、经理审核、工艺审核支持退回；仓库处理、发起人确认、已结束不支持退回。")
    ApiResponse<Void> returnTo(@Parameter(description = "报废任务ID") @PathVariable long taskId, @Valid @RequestBody ReturnRequest command,
                               @Parameter(description = "当前操作人员工工号") @NotBlank @RequestHeader("userId") String employeeNo, HttpServletRequest request) {
        service.returnTo(taskId, command, employeeNo);
        return ok(null, request);
    }

    @PostMapping("/{taskId}/workflow/withdraw")
    @Operation(summary = "撤回报废单", description = "仅该报废单的发起人可以撤回，其他审核人员或管理员不因角色获得撤回权限。<br/>"
            + "后端读取并锁定当前任务，不需要前端传当前状态或version，请求体可不传。<br/>"
            + "进行中的任务撤回后进入PENDING_INITIATION（待发起），由发起人修改后调用推进流程接口重新发起。<br/>"
            + "已结束或已待发起的任务不可撤回。表单、附件、历史日志保留；清空当前仓库处理结果，取消尚未投递的旧流程邮件。")
    ApiResponse<Void> withdraw(@Parameter(description = "报废任务ID") @PathVariable long taskId,
                               @Valid @RequestBody(required = false) WithdrawRequest command,
                               @Parameter(description = "当前登录人员工工号，必须为报废单发起人") @NotBlank @RequestHeader("userId") String employeeNo,
                               HttpServletRequest request) {
        service.withdraw(taskId, command == null ? null : command.comment(), employeeNo);
        return ok(null, request);
    }

    @GetMapping("/{taskId}/workflow/return-targets")
    @Operation(summary = "查询当前节点可退回的节点", description = "返回目标状态的code及中文name，执行退回时将code传入targetStatus。<br/>当前节点不能退回时返回空列表。")
    ApiResponse<List<DictionaryValue>> returnTargets(@Parameter(description = "报废任务ID") @PathVariable long taskId,
                                                     @Parameter(description = "当前操作人员工工号") @NotBlank @RequestHeader("userId") String employeeNo,
                                                     HttpServletRequest request) {
        return ok(service.returnTargets(taskId, employeeNo), request);
    }

    private static <T> ApiResponse<T> ok(T data, HttpServletRequest request) {
        return ApiResponse.ok(data, request.getAttribute(TraceIdFilter.TRACE_ID_ATTRIBUTE).toString());
    }

    public record Created(@Schema(description = "新增的报废任务ID") long id) { }
}
