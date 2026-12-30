package com.bms.review.interfaces;

import java.util.List;

import com.bms.review.domain.*;
import com.bms.review.infrastructure.*;
import com.bms.task.domain.TaskStatus;
import com.bms.task.infrastructure.ReviewTaskMapper;
import com.bms.task.infrastructure.ReviewTaskRecord;
import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** 验证五个专业×两种意见、专家模板接入、角色隔离及专家逐人完成的真实 HTTP/数据库闭环。 */
@SpringBootTest
@com.bms.TestDatabase
@AutoConfigureMockMvc
class OpinionClassificationIntegrationTest {
    private static final long TASK = 19500L;
    @Autowired MockMvc mvc;
    @Autowired ReviewTaskMapper tasks;
    @Autowired ReviewOpinionMapper opinions;
    @Autowired CheckItemTemplateMapper templates;
    @Autowired TaskCheckItemMapper checks;

    @ParameterizedTest
    @EnumSource(value = ReviewRole.class, names = {"HARDWARE", "EMC", "PCB", "PROCESS", "STRUCTURE"})
    void shouldFilterEachProfessionAcrossBothTypesAndKeepCountAndSummaryConsistent(ReviewRole role) throws Exception {
        tasks.insert(task());
        for (ReviewRole r : ReviewRole.DESIGN_REVIEW_ROLES) {
            for (OpinionType type : OpinionType.values()) {
                var opinion = new ReviewOpinionRecord();
                opinion.setId(opinions.nextOpinionId()); opinion.setTaskId(TASK);
                opinion.setReviewRole(r); opinion.setOpinionType(type);

                opinion.setSourceItemId(type == OpinionType.MUTUAL_CHECK_ITEM ? 19900L + r.ordinal() : null);
                opinion.setSeverity(OpinionSeverity.GENERAL); opinion.setComment(r + ":" + type);
                opinion.setRaisedByEmployeeNo("BMS003"); opinion.setRaisedByName("专家");
                opinion.setStatus("PENDING_REPLY"); opinions.insert(opinion);
            }
        }
        if (role == ReviewRole.EMC) {
            mvc.perform(get("/tasks/{id}/opinions", TASK).header("userId", "BMS010")
                            .param("reviewRole", "EMC", "HARDWARE").param("opinionType", "REVIEW,EXTRA").param("pageSize", "2"))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.data.total").value(4))
                    .andExpect(jsonPath("$.data.items.length()").value(2));
            mvc.perform(get("/tasks/{id}/opinions/summary", TASK)
                            .param("reviewRole", "EMC,HARDWARE").param("opinionType", "REVIEW", "EXTRA"))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.data.total").value(4));
        }
        mvc.perform(get("/tasks/{id}/opinions", TASK).header("userId", "BMS010")
                        .param("reviewRole", role.name()).param("pageSize", "1"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.total").value(3))
                .andExpect(jsonPath("$.data.items.length()").value(1))
                .andExpect(jsonPath("$.data.items[0].reviewRole").value(role.name()))
                .andExpect(jsonPath("$.data.items[0].sourceType").doesNotExist());
        for (OpinionType type : OpinionType.values()) {
            mvc.perform(get("/tasks/{id}/opinions", TASK).header("userId", "BMS010")
                            .param("reviewRole", role.name()).param("opinionType", type.name()))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.data.total").value(1))
                    .andExpect(jsonPath("$.data.items[0].opinionType").value(type.name()));
            mvc.perform(get("/tasks/{id}/opinions/summary", TASK)
                            .param("reviewRole", role.name()).param("opinionType", type.name()))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.data.total").value(1))
                    .andExpect(jsonPath("$.data.pendingReply").value(1));
        }
        mvc.perform(get("/tasks/{id}/opinions", TASK).header("userId", "BMS010")
                        .param("opinionType", "MUTUAL_CHECK_ITEM"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.total").value(5));
        mvc.perform(get("/tasks/{id}/opinions", TASK).header("userId", "BMS010"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.total").value(15));
        mvc.perform(get("/tasks/{id}/opinions", TASK).header("userId", "BMS004")
                        .param("reviewRole", role.name()).param("scene", "REVIEW_WORKSPACE"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.total").value(0));
        mvc.perform(get("/tasks/{id}/opinions", TASK).header("userId", "BMS010")
                        .param("reviewRole", role.name()).param("reviewStage", "MUTUAL_CHECK_REVIEWING"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.total").value(3));
    }

    @ParameterizedTest
    @EnumSource(value = ReviewRole.class, names = {"EMC", "HARDWARE", "PCB"})
    void shouldUseRoleTemplateAndCreateClassifiedChecklistOpinion(ReviewRole role) throws Exception {
        tasks.insert(task()); template(role, 19600L);
        long itemId = expertItem(role);
        mvc.perform(put("/tasks/{id}/check-items/batch/save", TASK).header("userId", reviewer(role)).header("userName", "专家")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"items\":[{\"itemId\":" + itemId + ",\"result\":\"FAIL\"}]}"))
                .andExpect(status().isOk());
        mvc.perform(get("/tasks/{id}/opinions", TASK).header("userId", "BMS010").param("reviewRole", role.name()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.total").value(0));
        mvc.perform(post("/tasks/{id}/opinions/no-opinion", TASK).contentType(MediaType.APPLICATION_JSON).content("{\"reviewRole\":\"" + role.name() + "\",\"opinionType\":\"REVIEW\"}").header("userId", reviewer(role)).header("userName", "专家"))
                .andExpect(status().isConflict());
        String response = mvc.perform(put("/tasks/{id}/check-items/batch", TASK).header("userId", reviewer(role)).header("userName", "专家")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"items\":[{\"itemId\":" + itemId + ",\"result\":\"FAIL\",\"comment\":\"不合格\"}]}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data[0].opinion.reviewRole").value(role.name()))
                .andExpect(jsonPath("$.data[0].opinion.opinionType").value("MUTUAL_CHECK_ITEM"))
                .andReturn().getResponse().getContentAsString();
        long opinionId = ((Number) JsonPath.read(response, "$.data[0].opinion.id")).longValue();
        closeOpinion(opinionId);
        complete(role);
        assertThat(opinions.findSubmissionsByTaskId(TASK)).anySatisfy(submission -> {
            assertThat(submission.reviewRole()).isEqualTo(role);
            assertThat(submission.reviewerEmployeeNo()).isEqualTo(reviewer(role));
        });
        assertThat(checks.findByTaskIdAndId(TASK, itemId).getCheckResult()).isEqualTo("PASS");
        assertThat(opinions.findByTaskId(TASK)).hasSize(1);
        mvc.perform(put("/tasks/{id}/check-items/{itemId}", TASK, itemId).header("userId", "BMS006").header("userName", "其他专家")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"result\":\"PASS\"}"))
                .andExpect(status().isForbidden());
    }

    @Test
    void shouldKeepRolesIsolatedAndRequireEveryReviewerToCompleteBothTypes() throws Exception {
        tasks.insert(task()); template(ReviewRole.EMC, 19600L); template(ReviewRole.HARDWARE, 19700L);
        long emcItem = expertItem(ReviewRole.EMC), hardwareItem = expertItem(ReviewRole.HARDWARE);
        assertThat(emcItem).isNotEqualTo(hardwareItem);
        for (String path : List.of("/batch", "/batch/save")) {
            mvc.perform(put("/tasks/{id}/check-items" + path, TASK).header("userId", "BMS003").header("userName", "专家")
                            .contentType(MediaType.APPLICATION_JSON).content("""
                                    {"items":[{"itemId":%d,"result":"FAIL"},{"itemId":%d,"result":"PASS"}]}
                                    """.formatted(emcItem, hardwareItem)))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.msg").value("同一批次的检查项必须属于同一张检查单"));
        }
        assertThat(checks.findByTaskIdAndId(TASK, emcItem).getCheckResult()).isNull();
        assertThat(opinions.findByTaskId(TASK)).isEmpty();
        mvc.perform(post("/tasks/{id}/opinions", TASK).header("userId", "BMS003").header("userName", "专家")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"reviewRole\":\"EMC\",\"opinionType\":\"MUTUAL_CHECK_ITEM\",\"checkScene\":\"EMC\",\"sourceItemId\":" + hardwareItem + ",\"comment\":\"不能关联其他专业\"}"))
                .andExpect(status().isBadRequest());
        mvc.perform(put("/tasks/{id}/check-items/{itemId}", TASK, emcItem).header("userId", "BMS003").header("userName", "专家")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"result\":\"FAIL\",\"comment\":\"EMC检查项问题\"}"))
                .andExpect(status().isOk());
        mvc.perform(post("/tasks/{id}/opinions", TASK).header("userId", "BMS003").header("userName", "专家")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"reviewRole\":\"EMC\",\"opinionType\":\"REVIEW\",\"comment\":\"额外意见\"}"))
                .andExpect(status().isOk());
        assertThat(checks.findByTaskIdAndId(TASK, hardwareItem).getCheckResult()).isNull();
        mvc.perform(get("/tasks/{id}/opinions", TASK).header("userId", "BMS010").param("reviewRole", "EMC"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.total").value(2));
        for (var opinion : opinions.findByTaskId(TASK)) closeOpinion(opinion.getId());
        complete(ReviewRole.EMC);
        assertThat(tasks.findById(TASK).getAssignedReviewerEmployeeNos()).contains("BMS003", "BMS004", "BMS005");
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/tasks/{id}/workflow/transitions", TASK).header("userId", "BMS010")
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                        .content(new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(java.util.Map.of("actions", java.util.Arrays.asList("START_PCB_MATUAL_ASSIGNMENT")))))
                .andExpect(status().isConflict());
        mvc.perform(get("/tasks/{id}/opinions/summary", TASK).param("reviewRole", "EMC"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.unsubmittedReviewers").isEmpty());
        mvc.perform(get("/tasks/{id}/opinions/summary", TASK).param("reviewRole", "HARDWARE"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.unsubmittedReviewers.length()").value(1));
        mvc.perform(put("/tasks/{id}/check-items/{itemId}", TASK, emcItem).header("userId", "BMS003").header("userName", "专家")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"result\":\"PASS\"}"))
                .andExpect(status().isConflict());
        complete(ReviewRole.HARDWARE); complete(ReviewRole.PCB);
        assertThat(tasks.findById(TASK).getAssignedReviewerEmployeeNos()).contains("BMS003", "BMS004", "BMS005");
        assertThat(opinions.findSubmissionsByTaskId(TASK)).hasSize(3);
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/tasks/{id}/workflow/transitions", TASK).header("userId", "BMS010")
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                        .content(new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(java.util.Map.of("actions", java.util.Arrays.asList("START_PCB_MATUAL_ASSIGNMENT")))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.toStatus").value("MUTUAL_CHECK_PENDING_ASSIGNMENT"));
    }

    @Test
    void shouldExposeTwoDimensionsInDictionaryAndSwagger() throws Exception {
        mvc.perform(get("/dictionaries/opinion-options"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.reviewRoles.length()").value(5))
                .andExpect(jsonPath("$.data.opinionTypes.length()").value(3));
        mvc.perform(get("/openapi.json"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.components.schemas.OpinionType.enum", org.hamcrest.Matchers.containsInAnyOrder("REVIEW", "MUTUAL_CHECK_ITEM", "EXTRA")))
                .andExpect(jsonPath("$.components.schemas.ReviewRole.enum", org.hamcrest.Matchers.containsInAnyOrder(
                        "PCB", "HARDWARE", "EMC", "PROCESS", "STRUCTURE", "PLANNING", "RND", "SCRAP_PROCESS", "QUALITY", "WAREHOUSE")))
                .andExpect(jsonPath("$.components.schemas.FileCategory.enum", org.hamcrest.Matchers.containsInAnyOrder(
                        "PCB", "HARDWARE", "PROCESS", "STRUCTURE", "STRUCTURE_EXPERT", "OA_SCRAP_PROCESS", "MATERIAL_RETURN_SLIP")))
                .andExpect(jsonPath("$.components.schemas.TransitionRequest.properties.actions").doesNotExist())
                .andExpect(jsonPath("$.components.schemas.StructureTransitionRequest.properties.action").doesNotExist())
                .andExpect(jsonPath("$.components.schemas.StructureTransitionRequest.properties.reviewerEmployeeNos.type").value("array"))
                .andExpect(jsonPath("$.components.schemas.TransitionRequest.properties.files").doesNotExist())
                .andExpect(jsonPath("$.paths['/tasks/{taskId}/workflow/transitions'].post.requestBody.content['application/json']").exists())
                .andExpect(jsonPath("$.paths['/tasks/{taskId}/workflow/transitions'].post.requestBody.content['multipart/form-data']").doesNotExist())
                .andExpect(jsonPath("$.paths['/files/upload/grouped'].post.parameters[*].name", org.hamcrest.Matchers.not(org.hamcrest.Matchers.hasItem("sendMail"))))
                .andExpect(jsonPath("$.paths['/tasks/{taskId}/opinions'].get.parameters[*].name", org.hamcrest.Matchers.not(org.hamcrest.Matchers.hasItem("reviewStage"))))
                .andExpect(jsonPath("$.paths['/tasks/{taskId}/opinions/summary'].get.parameters[*].name", org.hamcrest.Matchers.not(org.hamcrest.Matchers.hasItem("reviewStage"))))
                .andExpect(jsonPath("$.components.schemas.SubmitNoOpinionRequest.required", org.hamcrest.Matchers.containsInAnyOrder("reviewRole", "opinionType")))
                .andExpect(jsonPath("$.components.schemas.SubmitNoOpinionRequest.properties.sourceType").doesNotExist())
                .andExpect(jsonPath("$.components.schemas.RaiseOpinionRequest.properties.reviewStage").doesNotExist())
                .andExpect(jsonPath("$.components.schemas.OpinionView.properties.reviewStage").doesNotExist())
                .andExpect(jsonPath("$.components.schemas.RaiseOpinionRequest.required", org.hamcrest.Matchers.hasItems("reviewRole", "opinionType")));
    }

    @ParameterizedTest
    @EnumSource(value = TaskStatus.class, names = {"PCB_EXPERT_REVIEWING", "SCHEMATIC_REVIEWING", "PCB_PROCESS_STRUCTURE_REVIEWING", "MUTUAL_CHECK_REVIEWING", "PENDING_FINISH", "FINISHED"})
    void shouldListAllRoleOpinionsRegardlessOfTaskStatus(TaskStatus currentStatus) throws Exception {
        var task = task(); task.setStatus(currentStatus.name());
        if (currentStatus == TaskStatus.SCHEMATIC_REVIEWING) task.setReviewType("SCHEMATIC");
        tasks.insert(task);
        for (TaskStatus stage : java.util.List.of(TaskStatus.PCB_EXPERT_REVIEWING, TaskStatus.SCHEMATIC_REVIEWING,
                TaskStatus.PCB_PROCESS_STRUCTURE_REVIEWING, TaskStatus.MUTUAL_CHECK_REVIEWING)) {
            var opinion = new ReviewOpinionRecord(); opinion.setId(opinions.nextOpinionId()); opinion.setTaskId(TASK);
            opinion.setReviewRole(ReviewRole.EMC); opinion.setOpinionType(OpinionType.REVIEW);
            opinion.setComment("按专业展示"); opinion.setSeverity(OpinionSeverity.GENERAL);
            opinion.setRaisedByEmployeeNo("BMS003"); opinion.setRaisedByName("专家"); opinion.setStatus("PENDING_REPLY");
            opinions.insert(opinion);
        }
        int expected = 4;
        mvc.perform(get("/tasks/{id}/opinions", TASK).header("userId", "BMS010").param("reviewRole", "EMC")
                        .param("reviewStage", "IGNORED_CLIENT_VALUE"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.total").value(expected));
        mvc.perform(get("/tasks/{id}/opinions/summary", TASK).param("reviewRole", "EMC")
                        .param("reviewStage", "IGNORED_CLIENT_VALUE"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.total").value(expected))
                .andExpect(jsonPath("$.data.pendingReply").value(expected));
    }

    @Test
    void shouldIgnoreClientStageWhenCreatingOpinion() throws Exception {
        tasks.insert(task());
        String response = mvc.perform(post("/tasks/{id}/opinions", TASK).header("userId", "BMS003").header("userName", "专家")
                        .contentType(MediaType.APPLICATION_JSON).content("""
                                {"reviewRole":"EMC","opinionType":"REVIEW","comment":"不保存阶段","reviewStage":"FINISHED"}
                                """))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.reviewStage").doesNotExist())
                .andReturn().getResponse().getContentAsString();
        long id = ((Number) JsonPath.read(response, "$.data.id")).longValue();
        assertThat(opinions.findById(id).getReviewRole()).isEqualTo(ReviewRole.EMC);
    }

    @ParameterizedTest
    @EnumSource(OpinionType.class)
    void shouldCompleteWithSingleRoleAndType(OpinionType type) throws Exception {
        tasks.insert(task());
        mvc.perform(post("/tasks/{id}/opinions/no-opinion", TASK)
                        .header("userId", "BMS003").header("userName", "专家")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"reviewRole\":\"EMC\",\"opinionType\":\"" + type + "\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.reviewRole").value("EMC"))
                .andExpect(jsonPath("$.data.opinionType").value(type.name()))
                .andExpect(jsonPath("$.data.sourceType").doesNotExist());
        assertThat(opinions.findSubmissionsByTaskId(TASK)).hasSize(1);
    }

    @Test
    void shouldRejectMissingOrUnassignedCompletionDimensions() throws Exception {
        tasks.insert(task());
        for (String body : java.util.List.of("{}", "{\"reviewRole\":\"EMC\"}", "{\"sourceType\":\"PCB_REVIEW\"}")) {
            mvc.perform(post("/tasks/{id}/opinions/no-opinion", TASK)
                            .header("userId", "BMS003").header("userName", "专家")
                            .contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(status().isBadRequest());
        }
        mvc.perform(post("/tasks/{id}/opinions/no-opinion", TASK)
                        .header("userId", "BMS003").header("userName", "专家")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"reviewRole\":\"HARDWARE\",\"opinionType\":\"REVIEW\"}"))
                .andExpect(status().isForbidden());
        assertThat(opinions.findSubmissionsByTaskId(TASK)).isEmpty();
    }

    @ParameterizedTest
    @EnumSource(OpinionType.class)
    void completionMustCheckAllThreeTypesEvenWhenRequestUsesReview(OpinionType pendingType) throws Exception {
        tasks.insert(task());
        var opinion = new ReviewOpinionRecord(); opinion.setId(opinions.nextOpinionId()); opinion.setTaskId(TASK);
        opinion.setReviewRole(ReviewRole.EMC); opinion.setOpinionType(pendingType);
        opinion.setSeverity(OpinionSeverity.GENERAL);
        opinion.setRaisedByEmployeeNo("BMS003"); opinion.setRaisedByName("专家"); opinion.setComment("未闭环意见");
        opinion.setStatus("PENDING_REPLY"); opinions.insert(opinion);
        mvc.perform(post("/tasks/{id}/opinions/no-opinion", TASK).header("userId", "BMS003").header("userName", "专家")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"reviewRole\":\"EMC\",\"opinionType\":\"REVIEW\"}"))
                .andExpect(status().isConflict());
        assertThat(opinions.findSubmissionsByTaskId(TASK)).isEmpty();
        assertThat(tasks.findById(TASK).getAssignedReviewerEmployeeNos()).contains("BMS003");
    }

    private void complete(ReviewRole role) throws Exception {
        mvc.perform(post("/tasks/{id}/opinions/no-opinion", TASK).contentType(MediaType.APPLICATION_JSON).content("{\"reviewRole\":\"" + role.name() + "\",\"opinionType\":\"REVIEW\"}").header("userId", reviewer(role)).header("userName", "专家"))
                .andExpect(status().isOk());
    }

    private void closeOpinion(long id) throws Exception {
        mvc.perform(post("/opinions/{id}/reply", id).header("userId", "BMS010")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"replyType\":\"ACCEPT\",\"reason\":\"已修改\"}"))
                .andExpect(status().isOk());
        mvc.perform(post("/opinions/{id}/confirm", id).header("userId", opinions.findById(id).getRaisedByEmployeeNo())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"passed\":true}"))
                .andExpect(status().isOk());
    }

    private long expertItem(ReviewRole role) throws Exception {
        String response = mvc.perform(get("/tasks/{id}/check-items", TASK)
                        .param("reviewRole", com.bms.review.domain.CheckScene.forReviewRole(role).name())
                        .header("userId", reviewer(role)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data[0].category.itemName").value(role.name()))
                .andReturn().getResponse().getContentAsString();
        return ((Number) JsonPath.read(response, "$.data[0].items[0].items[0].id")).longValue();
    }

    @Test
    void requiresSpecificChecklistTypeWhenRaisingAnItemOpinion() throws Exception {
        tasks.insert(task());
        template(ReviewRole.HARDWARE, 19700L);
        long itemId = expertItem(ReviewRole.HARDWARE);
        mvc.perform(get("/tasks/{id}/check-items", TASK).param("reviewRole", "HARDWARE"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].items[0].items[0].id").value(itemId));
        String payload = "{\"reviewRole\":\"HARDWARE\",\"opinionType\":\"MUTUAL_CHECK_ITEM\",\"sourceItemId\":"
                + itemId + ",\"comment\":\"检查连接器\"";
        var request = post("/tasks/{id}/opinions", TASK).header("userId", reviewer(ReviewRole.HARDWARE))
                .header("userName", "专家").contentType(MediaType.APPLICATION_JSON);
        mvc.perform(request.content(payload + "}")).andExpect(status().isBadRequest());
        mvc.perform(request.content(payload + ",\"checkScene\":\"EXPERT_REVIEW\"}")).andExpect(status().isBadRequest());
        mvc.perform(request.content(payload + ",\"checkScene\":\"PCB\"}")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.msg").value("互检单类型与关联检查项不一致，应为 SCHEMATIC"));
        mvc.perform(request.content(payload + ",\"checkScene\":\"SCHEMATIC\"}")).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.reviewRole").value("HARDWARE"))
                .andExpect(jsonPath("$.data.sourceItemId").value(itemId));
    }

    private void template(ReviewRole role, long root) {
        for (int i = 0; i < 3; i++) {
            var record = new CheckItemTemplateRecord(); record.setId(root + i);
            record.setReviewType(ExpertReviewAssignments.templateType(role)); record.setItemName(i == 0 ? role.name() : "检查" + i);
            record.setParentId(i == 0 ? null : root + i - 1); record.setEnabled(true); record.setSortNo(i); record.setVersion(0L);
            templates.insert(record);
        }
    }

    private String reviewer(ReviewRole role) {
        return switch (role) {
            case EMC -> "BMS003";
            case HARDWARE -> "BMS004";
            case PCB -> "BMS005";
            default -> throw new IllegalArgumentException("非初始专家角色");
        };
    }

    private ReviewTaskRecord task() {
        var task = new ReviewTaskRecord(); task.setId(TASK); task.setReviewType("PCB"); task.setTaskName("意见分类测试");
        task.setProjectName("BMS"); task.setDesignerEmployeeNo("BMS010"); task.setDesignName("PCB"); task.setPcbType("BMU");
        task.setStatus("PCB_EXPERT_REVIEWING"); task.setInitialFileIds(""); task.setVersion(0L);
        task.setReviewRoles("EMC,HARDWARE,PCB");
        task.setReviewerAssignments("EMC:BMS003;HARDWARE:BMS004;PCB:BMS005");
        task.setAssignedReviewerEmployeeNos("BMS003,BMS004,BMS005"); return task;
    }
}
