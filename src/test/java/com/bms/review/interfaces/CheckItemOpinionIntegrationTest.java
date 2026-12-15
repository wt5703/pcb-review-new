package com.bms.review.interfaces;

import com.jayway.jsonpath.JsonPath;
import com.bms.task.domain.ReviewType;
import com.bms.task.domain.TaskStatus;
import com.bms.task.infrastructure.ReviewTaskMapper;
import com.bms.task.infrastructure.ReviewTaskRecord;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * @author 王涛
 * @date 2026-09-15
 * @description 验证互检固定检查项不合格时通过整单提交创建同源意见，防止检查项问题与意见处理脱节。
 */
@SpringBootTest
@com.bms.TestDatabase
@AutoConfigureMockMvc
class CheckItemOpinionIntegrationTest {
    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private ReviewTaskMapper taskMapper;
    @Autowired
    private com.bms.review.application.CheckItemTemplateApplicationService templateService;
    @Autowired
    private com.bms.review.infrastructure.CheckItemTemplateMapper templateMapper;
    @Autowired
    private com.bms.review.infrastructure.TaskCheckItemMapper checkItemMapper;

    @org.junit.jupiter.api.BeforeEach
    void createSheetRoot() {
        var root = new com.bms.review.infrastructure.CheckItemTemplateRecord();
        root.setId(9000L); root.setReviewType("PCB"); root.setItemName("测试工作表");
        root.setEnabled(true); root.setSortNo(1); root.setVersion(0L);
        templateMapper.insert(root);
    }

    @Test
    void documentsTheActualCheckSceneEnumInOpenApi() throws Exception {
        String[] values = {"PCB", "SCHEMATIC", "EMC", "PROCESS", "STRUCTURE", "STRUCTURE_SELF"};
        String parameters = "$.paths['/tasks/{taskId}/check-items'].get.parameters";
        var response = mockMvc.perform(get("/openapi.json"))
                .andExpect(status().isOk())
                .andExpect(jsonPath(parameters + "[*].name", not(hasItem("checkType"))))
                .andExpect(jsonPath(parameters + "[?(@.name == 'checkScene')].description", hasItem(containsString("原理图互检单"))))
                .andExpect(jsonPath(parameters + "[?(@.name == 'checkScene')].schema.enum", hasItem(contains(values))));
        for (String request : new String[]{"SubmitCheckItemRequest", "SubmitCheckItemsRequest", "SaveCheckItemsRequest"}) {
            String field = "$.components.schemas." + request + ".properties.checkScene";
            response.andExpect(jsonPath(field + ".description").value(containsString("STRUCTURE_SELF")))
                    .andExpect(jsonPath(field + ".enum").value(contains(values)));
        }
        response.andExpect(jsonPath("$.components.schemas.SubmitCheckItemRequest.required").value(hasItem("checkScene")))
                .andExpect(jsonPath("$.components.schemas.SaveCheckItemsRequest.required").value(hasItem("checkScene")));
    }

    @ParameterizedTest
    @ValueSource(strings = {"MAIN", "ECN"})
    void rejectsValuesOutsideCheckSceneWhenQueryingCheckItems(String checkScene) throws Exception {
        mockMvc.perform(get("/tasks/8501/check-items").param("checkScene", checkScene))
                .andExpect(status().isBadRequest());
    }

    @Test
    void shouldCompleteFailedCheckItemWithOpinionInOneBatchSubmission() throws Exception {
        long taskId = 8501L;
        taskMapper.insert(task(taskId));

        mockMvc.perform(post("/check-item-templates")
                        .header("userId", "BMS001")
                        .header("userName", "测试用户")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"topLevelCheckItemId\":9000,\"reviewType\":\"PCB\",\"categoryName\":\"集成测试类别\",\"items\":[{\"itemName\":\"线距检查\"}]}"))
                .andExpect(status().isOk());

        String itemsResponse = mockMvc.perform(get("/tasks/{taskId}/check-items", taskId)
                        .header("userId", "BMS020")
                .header("userName", "测试用户"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].items[?(@.itemName == '集成测试类别')].items[0].opinion").doesNotExist())
                .andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        long itemId = ((java.util.List<Number>) JsonPath.read(itemsResponse,
                "$.data[0].items[?(@.itemName == '集成测试类别')].items[0].id")).get(0).longValue();

        mockMvc.perform(put("/tasks/{taskId}/check-items/batch", taskId)
                        .header("userId", "BMS020")
                        .header("userName", "测试用户")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"checkScene\":\"PCB\",\"items\":[{\"itemId\":" + itemId + ",\"result\":\"FAIL\",\"comment\":\"线距不足\",\"richText\":\"线距不满足要求\"}]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].result").value("FAIL"))
                .andExpect(jsonPath("$.data[0].status").value("COMPLETED"))
                .andExpect(jsonPath("$.data[0].opinion.id").isNumber());

        mockMvc.perform(get("/tasks/{taskId}/check-items", taskId)
                        .header("userId", "BMS020")
                .header("userName", "测试用户"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].items[?(@.itemName == '集成测试类别')].items[0].opinion.result").value("FAIL"))
                .andExpect(jsonPath("$.data[0].items[?(@.itemName == '集成测试类别')].items[0].opinion.comment").value("线距不足"))
                .andExpect(jsonPath("$.data[0].items[?(@.itemName == '集成测试类别')].items[0].opinion.richText").value("线距不满足要求"))
                .andExpect(jsonPath("$.data[0].items[?(@.itemName == '集成测试类别')].items[0].opinion.content").doesNotExist())
                .andExpect(jsonPath("$.data[0].items[?(@.itemName == '集成测试类别')].items[0].opinion.status").doesNotExist());
    }

    @Test
    void shouldListTemplateCategoriesAndLogicallyDisableCategoryWithChildren() throws Exception {
        String created = mockMvc.perform(post("/check-item-templates")
                        .header("userId", "BMS001")
                        .header("userName", "测试用户")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"topLevelCheckItemId\":9000,\"reviewType\":\"PCB\",\"categoryName\":\"模板树类别\",\"items\":[{\"itemName\":\"模板树检查项\"}]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.category.itemName").value("模板树类别"))
                .andExpect(jsonPath("$.data.items[0].itemName").value("模板树检查项"))
                .andReturn().getResponse().getContentAsString();
        long categoryId = ((Number) JsonPath.read(created, "$.data.category.id")).longValue();
        long itemId = ((Number) JsonPath.read(created, "$.data.items[0].id")).longValue();

        mockMvc.perform(get("/check-item-templates")
                        .param("reviewType", "PCB")
                        .header("userId", "BMS001")
                        .header("userName", "测试用户"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.reviewType").value("PCB"))
                .andExpect(jsonPath("$.data.categories[0].items[?(@.id == " + categoryId + ")].items[0].itemName").value("模板树检查项"));

        mockMvc.perform(put("/check-item-templates")
                        .header("userId", "BMS001")
                        .header("userName", "测试用户")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"itemId\":" + itemId + ",\"itemName\":\"已修改检查项\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.item.id").value(itemId))
                .andExpect(jsonPath("$.data.item.itemName").value("已修改检查项"));

        mockMvc.perform(delete("/check-item-templates/{id}", itemId)
                        .param("category", "CATEGORY")
                        .header("userId", "BMS001")
                        .header("userName", "测试用户"))
                .andExpect(status().isBadRequest());

        mockMvc.perform(delete("/check-item-templates/{id}", itemId)
                        .param("category", "ITEM")
                        .header("userId", "BMS001")
                        .header("userName", "测试用户"))
                .andExpect(status().isOk());

        mockMvc.perform(get("/check-item-templates")
                        .param("reviewType", "PCB")
                        .header("userId", "BMS001")
                        .header("userName", "测试用户"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.categories[0].items[?(@.id == " + categoryId + ")].items[0].enabled").doesNotExist())
                .andExpect(jsonPath("$.data.categories[0].items[?(@.id == " + categoryId + ")].items[0].reviewType").doesNotExist())
                .andExpect(jsonPath("$.data.categories[0].items[?(@.id == " + categoryId + ")].items[0].opinion").doesNotExist());

        mockMvc.perform(delete("/check-item-templates/{id}", categoryId)
                        .param("category", "CATEGORY")
                        .header("userId", "BMS001")
                        .header("userName", "测试用户"))
                .andExpect(status().isOk());

        mockMvc.perform(get("/check-item-templates")
                .param("reviewType", "PCB")
                .header("userId", "BMS001")
                .header("userName", "测试用户"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.categories[0].items[?(@.id == " + categoryId + ")]").isEmpty());
    }

    @Test
    void shouldCreateCategoryWithoutItems() throws Exception {
        mockMvc.perform(post("/check-item-templates")
                        .header("userId", "BMS001")
                        .header("userName", "测试用户")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"topLevelCheckItemId\":9000,\"reviewType\":\"PCB\",\"categoryName\":\"暂未配置子项的大类\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.category.itemName").value("暂未配置子项的大类"))
                .andExpect(jsonPath("$.data.items").isEmpty());
    }

    @Test
    void shouldKeepOldSnapshotAndMaterializeNewThreeLevelChecklist() throws Exception {
        taskMapper.insert(task(8501L));
        mockMvc.perform(post("/check-item-templates").header("userId", "BMS001")
                        .contentType(MediaType.APPLICATION_JSON).content("""
                                {"topLevelCheckItemId":9000,"reviewType":"PCB","categoryName":"旧类别","items":[{"itemName":"旧检查项"}]}
                                """))
                .andExpect(status().isOk());
        String oldSnapshot = mockMvc.perform(get("/tasks/{taskId}/check-items", 8501L))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].items[0].items[0].itemName").value("旧检查项"))
                .andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        long oldItemId = ((Number) JsonPath.read(oldSnapshot, "$.data[0].items[0].items[0].id")).longValue();
        mockMvc.perform(put("/tasks/8501/check-items/batch/save").header("userId", "BMS020")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"checkScene\":\"PCB\",\"items\":[{\"itemId\":" + oldItemId + ",\"result\":\"PASS\",\"comment\":\"保留结果\"}]}"))
                .andExpect(status().isOk());

        try (var workbook = new org.apache.poi.xssf.usermodel.XSSFWorkbook();
             var bytes = new java.io.ByteArrayOutputStream()) {
            var sheet = workbook.createSheet("通用");
            var header = sheet.createRow(0);
            header.createCell(0).setCellValue("类别");
            header.createCell(1).setCellValue("检查项");
            var row = sheet.createRow(1);
            row.createCell(0).setCellValue("新类别");
            row.createCell(1).setCellValue("新检查项");
            workbook.createSheet("高压板");
            workbook.write(bytes);
            templateService.importWorkbook(bytes.toByteArray(), com.bms.review.domain.CheckScene.PCB, true);
        }

        mockMvc.perform(get("/tasks/{taskId}/check-items", 8501L))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].category.itemName").value("测试工作表"))
                .andExpect(jsonPath("$.data[0].items[0].items[0].itemName").value("旧检查项"))
                .andExpect(jsonPath("$.data[0].items[0].items[0].opinion.comment").value("保留结果"));
        taskMapper.insert(task(8502L));
        mockMvc.perform(get("/tasks/{taskId}/check-items", 8502L).header("userId", "BMS020"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].category.itemName").value("通用"))
                .andExpect(jsonPath("$.data[0].items[0].itemName").value("新类别"))
                .andExpect(jsonPath("$.data[0].items[0].items[0].itemName").value("新检查项"))
                .andExpect(jsonPath("$.data[1].category.itemName").value("高压板"))
                .andExpect(jsonPath("$.data[1].items").isEmpty());
    }

    @ParameterizedTest
    @ValueSource(strings = {"{}", "{\"result\":null}", "{\"result\":\"\"}", "{\"result\":\"  \"}"})
    void shouldSubmitEmptyContentThroughSingleAndBatchEndpoints(String content) throws Exception {
        long itemId = createCheckItem(8501L);
        String fields = content.substring(1, content.length() - 1);
        mockMvc.perform(put("/tasks/8501/check-items/{itemId}", itemId)
                        .header("userId", "BMS020").header("userName", "测试用户")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"checkScene\":\"PCB\"" + (fields.isEmpty() ? "" : "," + fields) + "}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.result").doesNotExist())
                .andExpect(jsonPath("$.data.status").value("COMPLETED"))
                .andExpect(jsonPath("$.data.opinion").doesNotExist());

        // 使用另一个任务实例验证批量提交，避免单项提交后的结果掩盖批量写入问题。
        taskMapper.insert(task(8502L));
        String response = mockMvc.perform(get("/tasks/8502/check-items"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        long batchItemId = ((Number) JsonPath.read(response, "$.data[0].items[0].items[0].id")).longValue();
        mockMvc.perform(put("/tasks/8502/check-items/batch")
                        .header("userId", "BMS020").header("userName", "测试用户")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"checkScene\":\"PCB\",\"items\":[{\"itemId\":" + batchItemId + (fields.isEmpty() ? "" : "," + fields) + "}]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].result").doesNotExist())
                .andExpect(jsonPath("$.data[0].status").value("COMPLETED"))
                .andExpect(jsonPath("$.data[0].opinion").doesNotExist());
        assertThat(checkItemMapper.findByTaskIdAndId(8501L, itemId).getCheckResult()).isNull();
        assertThat(checkItemMapper.findByTaskIdAndId(8502L, batchItemId).getStatus()).isEqualTo("COMPLETED");
        assertThat(checkItemMapper.findByTaskIdAndId(8502L, batchItemId).getCheckResult()).isNull();
    }

    @ParameterizedTest
    @ValueSource(strings = {"{}", "{\"items\":null}", "{\"items\":[]}"})
    void shouldAcceptEmptyBatchWithoutChangingExistingResults(String content) throws Exception {
        long itemId = createCheckItem(8501L);
        mockMvc.perform(put("/tasks/8501/check-items/{itemId}", itemId)
                        .header("userId", "BMS020").header("userName", "测试用户")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"checkScene\":\"PCB\",\"result\":\"PASS\",\"comment\":\"保留结果\"}"))
                .andExpect(status().isOk());
        mockMvc.perform(put("/tasks/8501/check-items/batch")
                        .header("userId", "BMS020").header("userName", "测试用户")
                        .contentType(MediaType.APPLICATION_JSON).content(content))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data").isEmpty());
        var stored = checkItemMapper.findByTaskIdAndId(8501L, itemId);
        assertThat(stored.getCheckResult()).isEqualTo("PASS");
        assertThat(stored.getComment()).isEqualTo("保留结果");
    }

    @Test
    void shouldPublishFailedItemWithoutExplanation() throws Exception {
        long itemId = createCheckItem(8501L);
        mockMvc.perform(put("/tasks/8501/check-items/batch")
                        .header("userId", "BMS020").header("userName", "测试用户")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"checkScene\":\"PCB\",\"items\":[{\"itemId\":" + itemId + ",\"result\":\"FAIL\"}]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].opinion.id").isNumber())
                .andExpect(jsonPath("$.data[0].opinion.comment").value(""));
        assertThat(checkItemMapper.findByTaskIdAndId(8501L, itemId).getCheckResult()).isEqualTo("FAIL");
    }

    @Test
    void shouldStillRejectUnauthorizedEmptySubmissionsAndInvalidItemData() throws Exception {
        long itemId = createCheckItem(8501L);
        mockMvc.perform(put("/tasks/8501/check-items/batch")
                        .header("userId", "BMS999").header("userName", "无关人员")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"items\":[]}"))
                .andExpect(status().isForbidden());
        mockMvc.perform(put("/tasks/8501/check-items/{itemId}", itemId)
                        .header("userId", "BMS999").header("userName", "无关人员")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"checkScene\":\"PCB\"}"))
                .andExpect(status().isForbidden());
        for (String content : new String[]{"{\"items\":[{}]}", "{\"items\":[null]}",
                "{\"items\":[{\"itemId\":" + itemId + ",\"result\":\"UNKNOWN\"}]}"}) {
            mockMvc.perform(put("/tasks/8501/check-items/batch")
                            .header("userId", "BMS020").header("userName", "测试用户")
                            .contentType(MediaType.APPLICATION_JSON).content(content))
                    .andExpect(status().isBadRequest());
        }
        assertThat(checkItemMapper.findByTaskIdAndId(8501L, itemId).getStatus()).isEqualTo("PENDING");
    }

    @Test
    void rejectsMissingAndMismatchedCheckTypesWithoutUpdatingTheItem() throws Exception {
        long itemId = createCheckItem(8501L);
        mockMvc.perform(put("/tasks/8501/check-items/{itemId}", itemId)
                        .header("userId", "BMS020").header("userName", "测试用户")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"result\":\"PASS\"}"))
                .andExpect(status().isBadRequest());
        mockMvc.perform(put("/tasks/8501/check-items/batch")
                        .header("userId", "BMS020").header("userName", "测试用户")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"checkScene\":\"SCHEMATIC\",\"items\":[{\"itemId\":" + itemId + ",\"result\":\"FAIL\"}]}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.msg").value("互检单类型与关联检查项不一致，应为 PCB"));
        mockMvc.perform(put("/tasks/8501/check-items/batch")
                        .header("userId", "BMS020").header("userName", "测试用户")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"checkScene":"EXPERT_REVIEW","items":[{"itemId":%d,"result":"PASS"}]}
                                """.formatted(itemId)))
                .andExpect(status().isBadRequest());
        assertThat(checkItemMapper.findByTaskIdAndId(8501L, itemId).getStatus()).isEqualTo("PENDING");
    }

    @ParameterizedTest
    @ValueSource(strings = {"/batch", "/batch/save"})
    void checksItemTypeBeforeRejectingMainChecklistDuringBranchReview(String path) throws Exception {
        long taskId = 8501L;
        long itemId = createCheckItem(taskId);
        var task = task(taskId);
        task.setStatus(TaskStatus.PCB_PROCESS_STRUCTURE_REVIEWING.name());
        task.setReviewRoles("PROCESS,STRUCTURE");
        task.setReviewerAssignments("PROCESS:BMS020;STRUCTURE:BMS030");
        taskMapper.update(task);
        String body = """
                {"checkScene":"%s","items":[{"itemId":%d,"result":"PASS"}]}
                """;

        mockMvc.perform(put("/tasks/8501/check-items" + path)
                        .header("userId", "BMS020").header("userName", "测试用户")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body.formatted("PROCESS", itemId)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.msg").value("互检单类型与关联检查项不一致，应为 PCB"));
        mockMvc.perform(put("/tasks/8501/check-items" + path)
                        .header("userId", "BMS020").header("userName", "测试用户")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body.formatted("PCB", itemId)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.msg").value("当前处于工艺/结构评审阶段，不能修改 PCB 主互检单，请打开当前分支的检查单"));
        assertThat(checkItemMapper.findByTaskIdAndId(taskId, itemId).getStatus()).isEqualTo("PENDING");
    }

    private long createCheckItem(long taskId) throws Exception {
        taskMapper.insert(task(taskId));
        mockMvc.perform(post("/check-item-templates").header("userId", "BMS001")
                        .contentType(MediaType.APPLICATION_JSON).content("""
                                {"topLevelCheckItemId":9000,"reviewType":"PCB","categoryName":"提交测试","items":[{"itemName":"线距检查"}]}
                                """))
                .andExpect(status().isOk());
        String response = mockMvc.perform(get("/tasks/{taskId}/check-items", taskId))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return ((Number) JsonPath.read(response, "$.data[0].items[0].items[0].id")).longValue();
    }

    private ReviewTaskRecord task(long taskId) {
        ReviewTaskRecord task = new ReviewTaskRecord();
        task.setId(taskId);
        task.setReviewType(ReviewType.PCB.name());
        task.setTaskName("检查项意见联动测试");
        task.setProjectName("BMS");
        task.setDesignerEmployeeNo("BMS010");
        task.setDesignName("BMS-P1");
        task.setPcbType("BMU");
        task.setStatus(TaskStatus.MUTUAL_CHECK_REVIEWING.name());
        task.setAssignedReviewerEmployeeNos("BMS020");
        task.setInitialFileIds("8503");
        task.setVersion(0L);
        return task;
    }

}
