package com.bms.scrap.domain;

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

    public enum AttachmentType { OA_SCRAP_PROCESS, MATERIAL_RETURN_SLIP }

    public enum Result { SCRAPPED, ISOLATED, NORMAL_USE }

    public enum Action {
        CREATE("发起报废任务"),
        RESUBMIT("重新发起"),
        APPROVE("通过"),
        RETURN("退回"),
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

    public record Form(
            @NotBlank @Size(max = 200) String pcbName,
            @NotBlank @Size(max = 128) String boardPosition,
            @NotBlank String scrapReason,
            @NotNull @PositiveOrZero @JsonDeserialize(using = InventoryQuantityDeserializer.class) Integer inventoryQuantity,
            @NotBlank @Size(max = 128) String storageLocation,
            @NotBlank @Size(max = 100) String projectNo,
            @NotBlank @Size(max = 200) String projectName,
            @NotBlank @Size(max = 128) String substrateVersion,
            ScrapStatus statusCode,
            @NotBlank @Size(max = 200) String substrateSupplier,
            @NotBlank @Size(max = 64) String processingMethodCode,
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

    public record Advance(@NotNull ScrapStatus expectedStatus, @NotNull Long version,
                          @Size(max = 2000) String comment, Result result) { }

    public record ReturnRequest(@NotNull ScrapStatus expectedStatus, @NotNull Long version,
                                @NotNull ScrapStatus targetStatus, @Size(max = 2000) String comment) { }

    public record DictionaryValue(String code, String name) { }

    public record TaskSummary(long id, String pcbName, String boardPosition, String projectNo, String projectName,
                              DictionaryValue status, String creatorEmployeeNo, String creatorName,
                              LocalDateTime createdAt, long version) { }

    public record TaskDetail(long id, String pcbName, String boardPosition, String scrapReason, Integer inventoryQuantity,
                             String storageLocation, String projectNo, String projectName, String substrateVersion,
                             DictionaryValue status, String substrateSupplier, DictionaryValue processingMethod,
                             String pcbType, Result warehouseResult, String creatorEmployeeNo, String creatorName,
                             LocalDateTime createdAt, LocalDateTime updatedAt, long version, List<AttachmentView> attachments,
                             List<FlowView> flowLogs) { }

    public record Page(List<TaskSummary> items, long total, int pageNum, int pageSize) { }

    public record AttachmentView(long id, AttachmentType type, String fileName, long fileSize,
                                 String uploadedByEmployeeNo, LocalDateTime uploadedAt) { }

    public record FlowView(Action actionCode, String actionName, String operatorEmployeeNo, String comment,
                           DictionaryValue fromStatus, DictionaryValue toStatus, List<String> nextOperatorEmployeeNos,
                           Result warehouseResult, LocalDateTime operatedAt) { }

    public record Download(String fileName, byte[] content) { }
}
