package com.bms.common.interfaces;

import com.bms.common.ApiResponse;
import com.bms.common.TraceIdFilter;
import com.bms.review.domain.ReviewRole;
import com.bms.review.domain.ReviewerWhitelistRole;
import com.bms.task.domain.TaskStatus;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.validation.annotation.Validated;

import java.util.List;

/**
 * @author 王涛
 * @date 2026-09-18
 * @description 向前端统一提供评审任务创建和筛选所需的固定字典值，避免页面硬编码 PCB 类型和评审角色枚举。
 */
@RestController
@Validated
@RequestMapping("/dictionaries")
@Tag(name = "系统字典", description = "提供前端下拉框和多选框使用的固定业务字典。")
public class DictionaryController {
    private static final List<DictionaryItem> REVIEWER_WHITELIST_ROLES = List.of(
            new DictionaryItem(ReviewerWhitelistRole.HARDWARE_EXPERT.name(), ReviewerWhitelistRole.HARDWARE_EXPERT.displayName()),
            new DictionaryItem(ReviewerWhitelistRole.EMC_EXPERT.name(), ReviewerWhitelistRole.EMC_EXPERT.displayName()),
            new DictionaryItem(ReviewerWhitelistRole.STRUCTURE_EXPERT.name(), ReviewerWhitelistRole.STRUCTURE_EXPERT.displayName()),
            new DictionaryItem(ReviewerWhitelistRole.PROCESS_EXPERT.name(), ReviewerWhitelistRole.PROCESS_EXPERT.displayName()),
            new DictionaryItem(ReviewerWhitelistRole.PCB_EXPERT.name(), ReviewerWhitelistRole.PCB_EXPERT.displayName()),
            new DictionaryItem(ReviewerWhitelistRole.PCB_MUTUAL_CHECK.name(), ReviewerWhitelistRole.PCB_MUTUAL_CHECK.displayName()),
            new DictionaryItem(ReviewerWhitelistRole.SCHEMATIC_MUTUAL_CHECK.name(), ReviewerWhitelistRole.SCHEMATIC_MUTUAL_CHECK.displayName()));

    private static final List<DictionaryItem> TASK_STATUSES = java.util.Arrays.stream(TaskStatus.values())
            .map(status -> new DictionaryItem(status.name(), status.displayName()))
            .toList();

    @GetMapping("/task-options")
    @Operation(summary = "查询任务字典", description = "返回任务类型、ECN 具体流程、变更原因及 PCB 板类型、创建任务可选的评审角色、白名单可配置角色和全部任务状态。code 是接口传参值，name 是前端显示中文名称；PCB/原理图互检职责只在白名单及分配流程使用，不在创建页选择。")
    public ApiResponse<TaskOptionsView> taskOptions(HttpServletRequest request) {
        return ApiResponse.ok(new TaskOptionsView(
                List.of("BMU板", "BSU板", "分流器板", "高压板", "转接板", "储能板", "其他"),
                List.of(
                        new DictionaryItem(ReviewRole.HARDWARE_EXPERT.name(), ReviewRole.HARDWARE_EXPERT.displayName()),
                        new DictionaryItem(ReviewRole.EMC_EXPERT.name(), ReviewRole.EMC_EXPERT.displayName()),
                        new DictionaryItem(ReviewRole.PCB_EXPERT.name(), ReviewRole.PCB_EXPERT.displayName()),
                        new DictionaryItem(ReviewRole.PROCESS_EXPERT.name(), ReviewRole.PROCESS_EXPERT.displayName()),
                        new DictionaryItem(ReviewRole.STRUCTURE_EXPERT.name(), ReviewRole.STRUCTURE_EXPERT.displayName())),
                REVIEWER_WHITELIST_ROLES,
                TASK_STATUSES,
                List.of(new DictionaryItem("PCB", "PCB评审"), new DictionaryItem("SCHEMATIC", "原理图评审"), new DictionaryItem("ECN", "ECN变更")),
                List.of(new DictionaryItem("PCB", "PCB评审"), new DictionaryItem("SCHEMATIC", "原理图评审")),
                List.of()), traceId(request));
    }

    @GetMapping("/opinion-options")
    @Operation(summary = "查询意见分类字典", description = "reviewRoles 五个专业与 opinionTypes 两种产生方式自由组合为十种分类。额外意见统一归 REVIEW；code 用于接口传参，name 用于展示。")
    public ApiResponse<OpinionOptionsView> opinionOptions(HttpServletRequest request) {
        return ApiResponse.ok(new OpinionOptionsView(
                java.util.Arrays.stream(ReviewRole.values()).map(r -> new DictionaryItem(r.name(), r.displayName())).toList(),
                java.util.Arrays.stream(com.bms.review.domain.OpinionType.values()).map(t -> new DictionaryItem(t.name(), t.displayName())).toList()), traceId(request));
    }
    @Schema(description = "意见的两个独立分类维度")
    public record OpinionOptionsView(@Schema(description = "五种评审专业") List<DictionaryItem> reviewRoles,
                                      @Schema(description = "两种意见类型") List<DictionaryItem> opinionTypes) { }

    @GetMapping("/pcb-branch-options")
    @Operation(summary="查询工艺结构分支字典", description="模板类型独立于任务类型；结构自检和互检共用 STRUCTURE 模板，检查结果按 checkScene、人员和轮次隔离。")
    public ApiResponse<BranchOptionsView> pcbBranchOptions(HttpServletRequest request) {
        return ApiResponse.ok(new BranchOptionsView(
                List.of(new DictionaryItem("PCB","PCB互检"), new DictionaryItem("SCHEMATIC","原理图互检"),
                        new DictionaryItem("PROCESS","工艺自检"), new DictionaryItem("STRUCTURE","结构检查单"),
                        new DictionaryItem("EMC","EMC评审")),
                List.of(new DictionaryItem("MAIN","PCB/原理图互检"), new DictionaryItem("EXPERT_REVIEW","专家按角色填写检查单"), new DictionaryItem("PROCESS_SELF","工艺自检"),
                        new DictionaryItem("STRUCTURE_SELF","结构自检"), new DictionaryItem("STRUCTURE_MUTUAL","结构互检")),
                List.of(new DictionaryItem("NOT_STARTED","未开启"), new DictionaryItem("SELF_CHECK","结构自检"),
                        new DictionaryItem("REVIEWING","工艺自检及评审"), new DictionaryItem("PENDING_ASSIGNMENT","待结构组长分配"),
                        new DictionaryItem("MUTUAL_REVIEWING","结构互检及答复"), new DictionaryItem("PENDING_DESIGNER_FILE","待PCB设计者上传结构终版"),
                        new DictionaryItem("PENDING_ENGINEER_FILE","待结构工程师上传终版"), new DictionaryItem("FINISHED","分支已结束")),
                List.of(new DictionaryItem("PCB_STRUCTURE_REVIEW","结构工程师结构文件"),
                        new DictionaryItem("PCB_STRUCTURE_DESIGNER_REVIEW","PCB设计者结构文件"))),traceId(request));
    }
    @Schema(description="PCB工艺结构分支页面所需字典")
    public record BranchOptionsView(@Schema(description="模板管理 reviewType 参数选项") List<DictionaryItem> templateTypes,
            @Schema(description="检查单 checkScene 查询参数选项") List<DictionaryItem> checkScenes,
            @Schema(description="分支进度状态") List<DictionaryItem> branchStatuses,
            @Schema(description="两位结构文件上传者各自使用的文件类型") List<DictionaryItem> structureFileCategories) { }

    private String traceId(HttpServletRequest request) { return request.getAttribute(TraceIdFilter.TRACE_ID_ATTRIBUTE).toString(); }

    @Schema(description = "任务创建页面所需字典集合")
    public record TaskOptionsView(@Schema(description = "PCB 评审类型下拉选项") List<String> pcbTypes,
                                  @Schema(description = "评审角色多选选项") List<DictionaryItem> reviewRoles,
                                  @Schema(description = "评审人员白名单允许配置的角色选项") List<DictionaryItem> reviewerWhitelistRoles,
                                  @Schema(description = "任务状态枚举选项，可用于任务列表状态筛选和状态中文展示") List<DictionaryItem> taskStatuses,
                                  @Schema(description = "任务评审类型：PCB、原理图和 ECN 变更") List<DictionaryItem> reviewTypes,
                                  @Schema(description = "ECN 具体流程选项：PCB 或原理图") List<DictionaryItem> ecnReviewTypes,
                                  @Schema(description = "ECN 单选变更原因选项；当前尚未确定，返回空列表，接口暂接收单个非空原因字符串") List<DictionaryItem> changeReasons) { }
    @Schema(description = "字典选项")
    public record DictionaryItem(@Schema(description = "提交给接口的枚举编码") String code,
                                 @Schema(description = "页面展示中文名称") String name) { }
}
