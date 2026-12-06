package com.bms.task.interfaces;

import com.bms.common.ApiResponse;
import com.bms.common.TraceIdFilter;
import com.bms.file.application.TaskLatestFileService;
import com.bms.file.domain.FileCategory;
import com.bms.review.application.ReviewerWhitelistApplicationService;
import com.bms.review.domain.ReviewerWhitelistRole;
import com.bms.task.application.TaskApplicationService;
import com.bms.task.application.MyTaskApplicationService;
import com.bms.task.domain.ReviewType;
import com.bms.task.domain.TaskReviewOptions;
import com.bms.task.domain.TaskStatus;
import com.bms.task.domain.TaskReviewerAssignment;
import com.bms.review.domain.ReviewRole;
import com.fasterxml.jackson.annotation.JsonFormat;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.RequestHeader;

import java.util.List;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.Map;

import static java.net.URLDecoder.decode;

/**
 * @author 王涛
 * @date 2026-09-14
 * @description 对外提供评审任务提交、分页查询和我的待办接口
 */


@RestController
@Validated
@RequestMapping("/tasks")
@Tag(name = "评审任务", description = "提交评审任务、分页查询任务和查询当前用户待办。")
public class TaskController {
    private final TaskApplicationService taskService;
    private final MyTaskApplicationService myTaskApplicationService;
    private final ReviewerWhitelistApplicationService whitelistApplicationService;
    private final TaskLatestFileService taskLatestFileService;

    public TaskController(TaskApplicationService taskService, MyTaskApplicationService myTaskApplicationService,
                          ReviewerWhitelistApplicationService whitelistApplicationService, TaskLatestFileService taskLatestFileService) {
        this.taskService = taskService;
        this.myTaskApplicationService = myTaskApplicationService;
        this.whitelistApplicationService = whitelistApplicationService;
        this.taskLatestFileService = taskLatestFileService;
    }

    @GetMapping("/{taskId}/files/designer-upload-status")
    @Operation(summary = "查询设计者工艺及结构文件上传情况", description = "返回 STRUCTURE、PROCESS 两个布尔值。仅统计当前关联本任务、未删除、处于最新批次且上传人为任务设计者的文件；无文件返回 false。STRUCTURE_EXPERT 文件不计入。此查询不替代流程推进时对文件时效性的校验。")
    ApiResponse<Map<FileCategory, Boolean>> designerUploadStatus(@PathVariable long taskId, HttpServletRequest request) {
        return ApiResponse.ok(taskLatestFileService.designerUploadStatus(taskId), getTraceId(request));
    }

    @GetMapping("/{taskId}/files/latest")
    @Operation(summary = "查询任务各文件类型最新文件", description = "按文件类别返回最新批次，key 为 PCB、HARDWARE、STRUCTURE（设计者）、STRUCTURE_EXPERT（结构工程师）、PROCESS；无文件的类别返回空列表")
    ApiResponse<Map<FileCategory, List<TaskLatestFileService.TaskFileView>>> listLatestFiles(
            @Parameter(description = "评审任务 ID", required = true) @PathVariable long taskId,
            @Parameter(description = "当前用户工号", required = true) @NotBlank @RequestHeader("userId") String employeeNo,
            HttpServletRequest servletRequest) {
        return ApiResponse.ok(taskLatestFileService.list(taskId, employeeNo), getTraceId(servletRequest));
    }

    @PostMapping("/submit")
    @Operation(summary = "直接提交评审任务", description = "前端填写完整任务信息后直接提交，不提供保存草稿操作；新建任务不传 taskId，撤回或退回到待发起的任务可传原 taskId 重新发起")
    ApiResponse<TaskApplicationService.TaskView> submitTask(@RequestParam(required = false) @Parameter(description = "提交草稿或待发起任务时传任务 ID；直接新建提交不传") Long taskId,
                                                             @Valid @RequestBody CreateTaskRequest request,
                                                             @NotBlank @RequestHeader("userId") String employeeNo, @NotBlank @RequestHeader("userName") String userName, HttpServletRequest servletRequest) {
        userName = decode(userName, StandardCharsets.UTF_8);
        return ApiResponse.ok(saveTaskForm(taskId, request, true, employeeNo, userName), getTraceId(servletRequest));
    }

    @GetMapping
    @Operation(summary = "分页查询评审任务", description = "查询全部符合条件的任务，不按当前用户做数据隔离。taskName、projectNo、projectName 支持模糊匹配；designerId 按设计者工号精确匹配；任务状态可多选。请求页码参数为 pageNum，响应分页字段为 pageNum、pageSize、total。")
    ApiResponse<TaskApplicationService.TaskPage> list(
            @RequestParam(required = false) @Parameter(description = "任务名称，支持模糊匹配") String taskName,
            @RequestParam(required = false) @Parameter(description = "项目编号，支持模糊匹配") String projectNo,
            @RequestParam(required = false) @Parameter(description = "项目名称，支持模糊匹配") String projectName,
            @RequestParam(name = "designerId", required = false) @Parameter(description = "设计者工号，精确匹配") String designerId,
            @RequestParam(required = false) @Parameter(description = "评审类型：PCB、SCHEMATIC 或 ECN；ECN 按变更任务筛选") ReviewType reviewType,
            @RequestParam(required = false) @Parameter(description = "任务状态，可传多个同名参数；PENDING_FINISH 表示待结束，FINISHED 表示已结束") List<TaskStatus> statuses,
            @RequestParam(name = "pageNum", defaultValue = "1") @Parameter(description = "页码，从 1 开始") Integer pageNum,
            @RequestParam(defaultValue = "20") @Parameter(description = "每页条数，最大 100") Integer pageSize,
            HttpServletRequest servletRequest) {
        return ApiResponse.ok(taskService.listTasks(new TaskApplicationService.TaskQuery(taskName, projectNo, projectName, designerId,
                reviewType, statuses, pageNum, pageSize, null)), getTraceId(servletRequest));
    }

    @GetMapping("/{taskId}")
    @Operation(summary = "查询评审任务详情", description = "返回任务基础信息、流程记录及关联文件；关联文件包含文件名称、类型、UUID 和上传时间。")
    ApiResponse<TaskApplicationService.TaskView> detail(@PathVariable long taskId, HttpServletRequest servletRequest) {
        return ApiResponse.ok(taskService.getTaskDetail(taskId), getTraceId(servletRequest));
    }

    @GetMapping("/{taskId}/flow-records")
    @Operation(summary = "查询任务流转日志", description = "按时间倒序返回操作人、操作时间、动作、原因、前后节点、下一节点处理人和当前阶段用时（秒）。历史记录缺失的快照字段可能为空。")
    ApiResponse<List<TaskApplicationService.TaskFlowRecordView>> listFlowRecords(@PathVariable long taskId, HttpServletRequest servletRequest) {
        return ApiResponse.ok(taskService.listTaskFlowRecords(taskId), getTraceId(servletRequest));
    }

    @DeleteMapping("/{taskId}")
    @Operation(summary = "逻辑删除评审任务", description = "仅任务设计者可删除本人创建的任务。将任务及其意见、回复、确认、评审完成记录、互检单、文件记录、流转日志、通知和归档的 delete_status 从 0 改为 1，保留数据库记录；已删除的数据不再出现在业务查询中，也不允许普通更新或恢复。")
    ApiResponse<Void> deleteTask(@PathVariable long taskId, @NotBlank @RequestHeader("userId") String employeeNo,
                                 HttpServletRequest servletRequest) {
        taskService.deleteTask(taskId, employeeNo);
        return ApiResponse.ok(null, getTraceId(servletRequest));
    }

    @PutMapping("/{taskId}")
    @Operation(summary = "修改任务并发起评审", description = "仅设计者可修改草稿或待发起任务并发起与创建相同的流程；进行中任务须先撤回。files 为更新后的初始文件 UUID 列表。待发起任务专家分配不变时不重复发邮件，变更时通知新分配人员并说明任务撤回后重新发起。")
    ApiResponse<TaskApplicationService.TaskView> updateBasicInfo(@PathVariable long taskId,
                                                                  @Valid @RequestBody UpdateTaskRequest request,
                                                                  @NotBlank @RequestHeader("userId") String employeeNo,
                                                                  HttpServletRequest servletRequest) {
        List<TaskReviewOptions.CcRecipient> ccRecipients = splitCcRecipients(request.ccRecipients());
        return ApiResponse.ok(taskService.updateTaskBasicInfo(taskId,
                new TaskApplicationService.UpdateTaskCommand(request.projectNo(), request.projectName(), request.files(), request.reviewRoles(),
                        request.reviewerAssignments() == null ? null : request.reviewerAssignments().stream()
                                .map(item -> new TaskReviewerAssignment(item.reviewRole(), item.reviewerEmployeeNos())).toList(), request.expertLeaderEmployeeNo(), request.ecnReviewType(), request.changeReason(),
                         ccRecipients.stream().filter(item -> item.category().equals("PROCESS")).map(TaskReviewOptions.CcRecipient::employeeNo).toList(),
                         ccRecipients.stream().filter(item -> item.category().equals("STRUCTURE")).map(TaskReviewOptions.CcRecipient::employeeNo).toList()), employeeNo),
                getTraceId(servletRequest));
    }

    @PutMapping("/{taskId}/admin-edit")
    @Operation(summary = "管理员编辑已完成任务", description = "仅 ADMIN 角色可以修改已完成任务的完整基础信息；流程状态、历史意见和流程记录保持不变。")
    ApiResponse<TaskApplicationService.TaskView> adminEdit(@PathVariable long taskId,
            @Valid @RequestBody CreateTaskRequest request,
            @NotBlank @RequestHeader("userId") String employeeNo, HttpServletRequest servletRequest) {
        return ApiResponse.ok(taskService.adminUpdateTask(taskId, toTaskCommand(request, employeeNo, request.designerName()), request.files(), employeeNo), getTraceId(servletRequest));
    }

    @GetMapping("/my")
    @Operation(summary = "分页查询我的待办任务", description = "筛选参数与任务列表相同，返回 total、pageNum、pageSize、items。仅返回当前用户需要评审、提交流程、答复、确认、分配或结束的任务，items 包含与任务列表规则一致的 designerAction。原理图互检闭环并上传最新原理图文件后，设计者提交 START_SCHEMATIC_EXPERT_ASSIGNMENT 进入硬件专家分配。")
    ApiResponse<MyTaskApplicationService.MyTaskPage> myTasks(
            @RequestParam(required = false) @Parameter(description = "任务名称，模糊查询") String taskName,
            @RequestParam(required = false) @Parameter(description = "项目编号，模糊查询") String projectNo,
            @RequestParam(required = false) @Parameter(description = "项目名称，模糊查询") String projectName,
            @RequestParam(name = "designerId", required = false) @Parameter(description = "设计者工号，精确查询") String designerId,
            @RequestParam(required = false) @Parameter(description = "评审类型") ReviewType reviewType,
            @RequestParam(required = false) @Parameter(description = "任务状态，可多选") List<TaskStatus> statuses,
            @RequestParam(defaultValue = "1") @Parameter(description = "页码，从1开始") Integer pageNum,
            @RequestParam(defaultValue = "20") @Parameter(description = "每页数量，最大100") Integer pageSize,
            @NotBlank @RequestHeader("userId") String employeeNo, HttpServletRequest servletRequest) {
        return ApiResponse.ok(myTaskApplicationService.list(employeeNo, new TaskApplicationService.TaskQuery(
                taskName, projectNo, projectName, designerId, reviewType, statuses, pageNum, pageSize, null)), getTraceId(servletRequest));
    }

    @GetMapping("/workbench/statistics")
    @Operation(summary = "查询当前用户工作台任务统计", description = "返回当前用户的待办任务数、其中待评审数、待答复任务数、待确认任务数，以及当前用户作为设计者在本月已结束的任务数。")
    ApiResponse<MyTaskApplicationService.WorkbenchTaskStatistics> workbenchStatistics(
            @NotBlank @RequestHeader("userId") String employeeNo, HttpServletRequest servletRequest) {
        return ApiResponse.ok(myTaskApplicationService.statistics(employeeNo), getTraceId(servletRequest));
    }

    private String getTraceId(HttpServletRequest request) {
        return request.getAttribute(TraceIdFilter.TRACE_ID_ATTRIBUTE).toString();
    }

    /**
     * 将页面表单转换为任务命令，并根据入口决定“只保存草稿”还是“保存后立即提交”。
     */
    private TaskApplicationService.TaskView saveTaskForm(Long taskId, CreateTaskRequest request, boolean submitAfterSave, String employeeNo, String userName) {
        List<String> pendingFileIds = extractPendingFileIds(request.files());
        TaskApplicationService.CreateTaskCommand command = toTaskCommand(request, employeeNo, userName);
        if (taskId == null) {
            return taskService.saveNewTask(command, pendingFileIds, submitAfterSave, employeeNo);
        }
        return taskService.saveExistingTask(taskId, command, pendingFileIds, submitAfterSave, employeeNo);
    }

    private List<String> extractPendingFileIds(List<String> files) {
        if (files == null) {
            return List.of();
        }
        return List.copyOf(files);
    }

    private TaskApplicationService.CreateTaskCommand toTaskCommand(CreateTaskRequest request, String employeeNo, String userName) {
        if (request.reviewType().workflowType(request.ecnReviewType()) == ReviewType.SCHEMATIC
                && (request.expertLeaderEmployeeNo() == null || request.expertLeaderEmployeeNo().isBlank())) {
            throw new IllegalArgumentException("原理图评审必须选择硬件部开发经理并传入其工号");
        }
        String designerEmployeeNo = request.designerEmployeeNo() == null || request.designerEmployeeNo().isBlank()
                ? employeeNo : request.designerEmployeeNo().trim();
        String designerName = designerName(request.designerName(), userName);
        List<TaskReviewOptions.CcRecipient> ccRecipients = splitCcRecipients(request.ccRecipients());
        ReviewerWhitelistApplicationService.WhitelistPersonView leader = request.expertLeaderEmployeeNo() == null || request.expertLeaderEmployeeNo().isBlank()
                ? new ReviewerWhitelistApplicationService.WhitelistPersonView(employeeNo, designerName, null, null, null)
                : whitelistApplicationService.findByEmployeeNo(request.expertLeaderEmployeeNo());
        return new TaskApplicationService.CreateTaskCommand(request.reviewType(), request.taskName(), request.projectNo(), request.projectName(), designerEmployeeNo,
                designerName, request.designName(), request.pcbType(), request.expectedCompletedDate() == null ? LocalDate.now() : request.expectedCompletedDate(),
                leader.employeeNo(), leader.displayName(),
                request.reviewRoles() == null || request.reviewRoles().isEmpty() ? List.of(ReviewRole.PCB) : request.reviewRoles(),
                (request.reviewerAssignments() == null ? List.<ReviewerAssignmentRequest>of() : request.reviewerAssignments()).stream()
                        .map(assignment -> new TaskReviewerAssignment(assignment.reviewRole(), whitelistApplicationService
                                .findByRoleAndEmployeeNos(ReviewerWhitelistRole.fromReviewRole(assignment.reviewRole()), assignment.reviewerEmployeeNos()).stream()
                                .map(ReviewerWhitelistApplicationService.WhitelistPersonView::employeeNo).toList())).toList(),
                request.reviewDescription(), new TaskReviewOptions(request.ecnReviewType(), request.changeReason(), ccRecipients));
    }

    /** 将前端统一提交的抄送人员按类别拆分给现有任务和邮件领域逻辑。 */
    private List<TaskReviewOptions.CcRecipient> splitCcRecipients(List<CcRecipientRequest> recipients) {
        List<CcRecipientRequest> values = recipients == null ? List.of() : recipients;
        return values.stream()
                .filter(item -> item != null && item.category() != null && item.employeeNo() != null)
                .map(item -> new TaskReviewOptions.CcRecipient(item.category().name(), item.employeeNo()))
                .distinct().toList();
    }

    /**
     * 设计者姓名由任务表单的 JSON 正文传入，避免中文姓名经过 HTTP 请求头或网关时发生字符集转换。
     * 保留请求头作为旧版前端未传 designerName 时的兼容兜底。
     */
    private String designerName(String requestDesignerName, String headerUserName) {
        return requestDesignerName != null && !requestDesignerName.isBlank() ? requestDesignerName.trim() : headerUserName;
    }

    @Schema(description = "创建评审任务草稿请求")
    record CreateTaskRequest(
            @Schema(description = "评审类型：PCB 表示 PCB 评审，SCHEMATIC 表示原理图评审，ECN 表示变更评审（需通过 ecnReviewType 选择具体流程）", requiredMode = Schema.RequiredMode.REQUIRED) @NotNull ReviewType reviewType,
            @Schema(description = "任务名称", requiredMode = Schema.RequiredMode.REQUIRED) @NotBlank String taskName,
            @Schema(description = "项目编号") String projectNo,
            @Schema(description = "项目名称，可不传") String projectName,
            @Schema(description = "设计者工号；普通创建时默认当前登录用户，管理员编辑已完成任务时可修改") String designerEmployeeNo,
            @Schema(description = "设计者姓名；优先使用该 JSON 字段保存，避免中文姓名通过请求头传输时乱码", requiredMode = Schema.RequiredMode.REQUIRED) String designerName,
            @Schema(description = "原理图名称或 PCB 名称；随评审类型在页面显示不同标签", requiredMode = Schema.RequiredMode.REQUIRED) @NotBlank String designName,
            @Schema(description = "PCB 板类型。PCB 评审必填，可选 BMU板、BSU板、分流器板、高压板、转接板、储能板、其他；原理图评审可不传") String pcbType,
            @Schema(description = "期望完成日期，格式 yyyy-MM-dd", example = "2026-09-30", requiredMode = Schema.RequiredMode.REQUIRED) @JsonFormat(pattern = "yyyy-MM-dd") LocalDate expectedCompletedDate,
            @Schema(description = "原理图组长的企业工号；必须具备 SCHEMATIC-LEADER 角色，原理图互检单待分配任务仅归属于该人员。PCB 任务不需要传，默认使用当前登录设计者", example = "10002") String expertLeaderEmployeeNo,
            @Schema(description = "评审角色，可多选；PCB 仅支持硬件、EMC、PCB、工艺、结构，原理图仅支持硬件、EMC", requiredMode = Schema.RequiredMode.REQUIRED) List<ReviewRole> reviewRoles,
            @Schema(description = "创建时分配的白名单专家；原理图只需分配 EMC 评审专家，硬件评审专家由硬件部开发经理在互检结束后分配") List<@Valid ReviewerAssignmentRequest> reviewerAssignments,
            @Schema(description = "评审描述，非必填；支持 HTML 富文本字符串，包括段落、样式、链接及图片 URL。后端原样保存并返回；请通过 JSON 序列化传递字符串，不传编辑器 JSON 对象", example = "<p>请重点检查<strong>电源布局</strong>。</p>") String reviewDescription,
            @Schema(description = "前端调用文件上传接口后返回的文件 UUID 列表；后端按 UUID 读取并保存文件元数据，同一任务不可重复传入相同 UUID") List<@NotBlank String> files,
            @Schema(description = "ECN 实际复用的评审流程：PCB 或 SCHEMATIC；提交 ECN 时必填，普通任务不传") ReviewType ecnReviewType,
            @Schema(description = "ECN 单选变更原因，提交 ECN 时必填；以单个字符串传递，选项尚未固定") String changeReason,
            @Schema(description = "任务邮件抄送人员，统一使用一个数组传递；每项必须标明抄送类别：PROCESS 工艺抄送、STRUCTURE 结构抄送") List<@Valid CcRecipientRequest> ccRecipients) { }

    @Schema(description = "一个评审角色及其已选专家")
    record ReviewerAssignmentRequest(
            @Schema(description = "评审角色", requiredMode = Schema.RequiredMode.REQUIRED) @NotNull ReviewRole reviewRole,
            @Schema(description = "该角色下的白名单专家企业工号，至少一人", requiredMode = Schema.RequiredMode.REQUIRED) List<@NotBlank String> reviewerEmployeeNos) { }

    @Schema(description = "任务邮件抄送人员及其类别")
    record CcRecipientRequest(
            @Schema(description = "抄送类别：PROCESS 工艺评审相关邮件；STRUCTURE 结构评审相关邮件", requiredMode = Schema.RequiredMode.REQUIRED)
            @NotNull CcCategory category,
            @Schema(description = "抄送人员工号，必须来自有效白名单", requiredMode = Schema.RequiredMode.REQUIRED)
            @NotBlank String employeeNo) { }

    @Schema(description = "任务邮件抄送类别")
    enum CcCategory {
        PROCESS,
        STRUCTURE
    }

    @Schema(description = "修改草稿或待发起任务并发起流程；未传专家分配、角色或组长时沿用原值")
    record UpdateTaskRequest(
            @Schema(description = "项目编号，可为空") String projectNo,
            @Schema(description = "项目名称，可为空") String projectName,
            @Schema(description = "更新后的初始文件 UUID 列表，可包含当前任务旧文件及新上传文件；为空时保留现有文件") List<@NotBlank String> files,
            @Schema(description = "评审角色，不传保留原值") List<ReviewRole> reviewRoles,
            @Schema(description = "专家分配，不传保留原值") List<@Valid ReviewerAssignmentRequest> reviewerAssignments,
            @Schema(description = "专家组长或硬件部开发经理工号，不传保留原值") String expertLeaderEmployeeNo,
            @Schema(description = "ECN 实际复用的评审流程：PCB 或 SCHEMATIC；提交 ECN 时必填，普通任务不传") ReviewType ecnReviewType,
            @Schema(description = "ECN 单选变更原因，提交 ECN 时必填；以单个字符串传递，选项尚未固定") String changeReason,
            @Schema(description = "任务邮件抄送人员，统一使用一个数组传递；每项必须标明抄送类别：PROCESS 工艺抄送、STRUCTURE 结构抄送") List<@Valid CcRecipientRequest> ccRecipients) { }
}
