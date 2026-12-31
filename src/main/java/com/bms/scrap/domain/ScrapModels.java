package com.bms.scrap.domain;

import com.bms.file.domain.FileCategory;
import io.swagger.v3.oas.annotations.media.Schema;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import com.fasterxml.jackson.databind.deser.std.StdDeserializer;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

import java.io.IOException;
import java.time.LocalDateTime;
import java.util.List;

/** 定义报废任务的请求、响应、附件类别和仓库处理结果。 */
public final class ScrapModels {
    private ScrapModels() {
    }

    @Schema(description = "仓库处理结果：<br/>SCRAPPED：报废；<br/>ISOLATED：隔离；<br/>NORMAL_USE：正常使用。")
    public enum Result { SCRAPPED, ISOLATED, NORMAL_USE }

    @Schema(description = "流程动作：CREATE 发起报废任务；RESUBMIT 重新发起；APPROVE 审核通过；<br/>RETURN 退回；WITHDRAW 撤回；WAREHOUSE_SUBMIT 提交仓库处理结果；FINISH 确认结束。")
    public enum Action {
        CREATE("发起报废任务"),
        RESUBMIT("重新发起"),
        APPROVE("通过"),
        RETURN("退回"),
        WITHDRAW("撤回"),
        WAREHOUSE_SUBMIT("提交仓库处理结果"),
        FINISH("确认结束");

        private final String displayName;

        Action(String displayName) {
            this.displayName = displayName;
        }

        public String displayName() {
            return displayName;
        }
    }

    @Schema(description = "新增、修改报废单的业务信息。<br/>新增后自动进入研发审核；修改仅允许在待发起状态进行。")
    public record Form(
            @Schema(description = "PCB名称，最多200字符", example = "BMS控制板")
            @NotBlank @Size(max = 200) String pcbName,
            @Schema(description = "板位，最多128字符", example = "A-11")
            @NotBlank @Size(max = 128) String boardPosition,
            @Schema(description = "报废原因，支持富文本；UTF-8编码后不超过65535字节", example = "<p>PCB损坏，无法继续使用</p>")
            @NotBlank String scrapReason,
            @Schema(description = "库存数量，必须为大于等于0的整数", example = "3")
            @NotNull @PositiveOrZero @JsonDeserialize(using = InventoryQuantityDeserializer.class) Integer inventoryQuantity,
            @Schema(description = "存放库位，最多128字符", example = "W01")
            @NotBlank @Size(max = 128) String storageLocation,
            @Schema(description = "项目编号，最多100字符", example = "PRJ-001")
            @NotBlank @Size(max = 100) String projectNo,
            @Schema(description = "项目名称，非必填，最多200字符", example = "电池项目")
            @Size(max = 200) String projectName,
            @Schema(description = "基板版本，最多128字符", example = "V2")
            @NotBlank @Size(max = 128) String substrateVersion,
            @Schema(description = "状态字典编码，必填字符串，来源于PCB-SCRAP-STATUS（可通过scrap.dictionary.status配置）。<br/>这是基板版本后的业务状态，不是报废流程状态；流程状态由后端维护。", example = "STATUS_A")
            @NotBlank @Size(max = 64) String statusCode,
            @Schema(description = "基板供应商，最多200字符", example = "PCB供应商")
            @NotBlank @Size(max = 200) String substrateSupplier,
            @Schema(description = "处理方式字典编码，来源于报废处理方式字典；详情返回编码与字典中文名称", example = "METHOD")
            @NotBlank @Size(max = 64) String processingMethodCode,
            @Schema(description = "PCB板类型，最多64字符", example = "BMU")
            @NotBlank @Size(max = 64) String pcbType) { }

    public static final class InventoryQuantityDeserializer extends StdDeserializer<Integer> {
        public InventoryQuantityDeserializer() {
            super(Integer.class);
        }

        @Override
        public Integer deserialize(JsonParser parser, DeserializationContext context) throws IOException {
            if (!parser.hasToken(JsonToken.VALUE_NUMBER_INT)) {
                return (Integer) context.handleUnexpectedToken(Integer.class, parser);
            }
            return parser.getIntValue();
        }
    }

    @Schema(description = "推进报废流程。<br/>当前状态和版本由后端读取，无需前端传入。")
    public record Advance(
            @Schema(description = "流程操作备注，可不传，最多2000字符", example = "审核通过")
            @Size(max = 2000) String comment,
            @Schema(description = "仓库处理结果，仅WAREHOUSE_PROCESSING节点必填，其他节点不传。<br/>SCRAPPED：报废；ISOLATED：隔离；NORMAL_USE：正常使用。")
            Result result) { }

    @Schema(description = "退回报废流程。<br/>当前状态和版本由后端读取；可退回目标先查询return-targets接口。")
    public record ReturnRequest(
            @Schema(description = "退回目标状态，必须是return-targets返回的code。<br/>研发审核可退回待发起；经理审核可退回研发审核或待发起；<br/>工艺审核可退回经理审核、研发审核或待发起。", example = "PENDING_INITIATION")
            @NotNull ScrapStatus targetStatus,
            @Schema(description = "退回备注，可不传，最多2000字符", example = "请补充报废原因")
            @Size(max = 2000) String comment) { }

    @Schema(description = "撤回报废单。请求体可不传；不需要当前状态或version。")
    public record WithdrawRequest(
            @Schema(description = "撤回备注，可不传，最多2000字符", example = "需要补充报废信息")
            @Size(max = 2000) String comment) { }

    public record DictionaryValue(
            @Schema(description = "状态或字典项编码") String code,
            @Schema(description = "状态或字典项中文名称") String name) { }

    @Schema(description = "报废单列表数据")
    public record TaskSummary(
            @Schema(description = "报废任务ID") long id,
            @Schema(description = "PCB名称") String pcbName,
            @Schema(description = "板位") String boardPosition,
            @Schema(description = "项目编号") String projectNo,
            @Schema(description = "项目名称，可为空") String projectName,
            @Schema(description = ScrapStatus.DESCRIPTION) DictionaryValue status,
            @Schema(description = "发起人员工工号") String creatorEmployeeNo,
            @Schema(description = "发起人姓名") String creatorName,
            @Schema(description = "创建时间") LocalDateTime createdAt,
            @Schema(description = "数据版本号，修改表单时使用；推进、退回流程无需传入") long version) { }

    @Schema(description = "报废单详情，包含业务信息、仓库附件和完整流程日志")
    public record TaskDetail(
            @Schema(description = "报废任务ID") long id,
            @Schema(description = "PCB名称") String pcbName,
            @Schema(description = "板位") String boardPosition,
            @Schema(description = "报废原因，支持富文本") String scrapReason,
            @Schema(description = "库存数量，非负整数") Integer inventoryQuantity,
            @Schema(description = "存放库位") String storageLocation,
            @Schema(description = "项目编号") String projectNo,
            @Schema(description = "项目名称，可为空") String projectName,
            @Schema(description = "基板版本") String substrateVersion,
            @Schema(description = "状态字典编码，与新增、修改表单的statusCode对应；历史未维护的记录可为空") String statusCode,
            @Schema(description = "状态字典中文名称，通过状态字典查询；不代表流程状态") String statusName,
            @Schema(description = ScrapStatus.DESCRIPTION) DictionaryValue status,
            @Schema(description = "基板供应商") String substrateSupplier,
            @Schema(description = "处理方式的字典编码和中文名称") DictionaryValue processingMethod,
            @Schema(description = "PCB板类型") String pcbType,
            @Schema(description = "仓库处理结果，提交仓库处理前为空") Result warehouseResult,
            @Schema(description = "发起人员工工号") String creatorEmployeeNo,
            @Schema(description = "发起人姓名") String creatorName,
            @Schema(description = "创建时间") LocalDateTime createdAt,
            @Schema(description = "最后修改时间") LocalDateTime updatedAt,
            @Schema(description = "数据版本号，修改表单时使用；推进、退回流程无需传入") long version,
            @Schema(description = "仓库上传的OA报废流程及退料单，可通过fileId下载") List<AttachmentView> attachments,
            @Schema(description = "按操作时间顺序排列的流程日志") List<FlowView> flowLogs) { }

    public record Page(
            @Schema(description = "本页报废单列表") List<TaskSummary> items,
            @Schema(description = "符合筛选条件的总条数") long total,
            @Schema(description = "当前页码，从1开始") int pageNum,
            @Schema(description = "每页条数，1至100") int pageSize) { }

    public record AttachmentView(
            @Schema(description = "review_file文件记录主键，下载请使用fileId") long id,
            @Schema(description = "文件类型：OA_SCRAP_PROCESS为OA报废流程；MATERIAL_RETURN_SLIP为退料单") FileCategory type,
            @Schema(description = "文件名称") String fileName,
            @Schema(description = "文件大小，单位字节") long fileSize,
            @Schema(description = "上传人员工工号") String uploadedByEmployeeNo,
            @Schema(description = "上传时间") LocalDateTime uploadedAt,
            @Schema(description = "文件UUID，调用/files/download时传此值") String fileId) { }

    public record FlowView(
            @Schema(description = "流程动作编码") Action actionCode,
            @Schema(description = "流程动作中文名称") String actionName,
            @Schema(description = "操作人员工工号") String operatorEmployeeNo,
            @Schema(description = "操作备注") String comment,
            @Schema(description = "操作前状态，首次创建时为空") DictionaryValue fromStatus,
            @Schema(description = "操作后状态") DictionaryValue toStatus,
            @Schema(description = "下一节点处理人员工工号列表") List<String> nextOperatorEmployeeNos,
            @Schema(description = "仓库提交时记录的处理结果，其他操作为空") Result warehouseResult,
            @Schema(description = "流程操作时间") LocalDateTime operatedAt) { }
}
