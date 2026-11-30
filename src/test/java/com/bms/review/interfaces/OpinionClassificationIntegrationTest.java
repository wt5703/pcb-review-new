package com.bms.review.interfaces;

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
    @EnumSource(ReviewRole.class)
    void shouldFilterEachProfessionAcrossBothTypesAndKeepCountAndSummaryConsistent(ReviewRole role) throws Exception {
        tasks.insert(task());
        for (ReviewRole r : ReviewRole.values()) {
            for (OpinionType type : OpinionType.values()) {
                var opinion = new ReviewOpinionRecord();
                opinion.setId(opinions.nextOpinionId()); opinion.setTaskId(TASK);
                opinion.setReviewRole(r); opinion.setOpinionType(type);
                opinion.setReviewStage(TaskStatus.PCB_EXPERT_REVIEWING);
                opinion.setSourceItemId(type == OpinionType.MUTUAL_CHECK_ITEM ? 19900L + r.ordinal() : null);
                opinion.setSeverity(OpinionSeverity.GENERAL); opinion.setComment(r + ":" + type);
                opinion.setRaisedByEmployeeNo("BMS003"); opinion.setRaisedByName("专家");
                opinion.setStatus("PENDING_REPLY"); opinions.insert(opinion);
            }
        }
        mvc.perform(get("/tasks/{id}/opinions", TASK).header("userId", "BMS010")
                        .param("reviewRole", role.name()).param("pageSize", "1"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.total").value(2))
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
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.total").value(10));
        mvc.perform(get("/tasks/{id}/opinions", TASK).header("userId", "BMS004")
                        .param("reviewRole", role.name()).param("scene", "REVIEW_WORKSPACE"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.total").value(0));
        mvc.perform(get("/tasks/{id}/opinions", TASK).header("userId", "BMS010")
                        .param("reviewRole", role.name()).param("reviewStage", "MUTUAL_CHECK_REVIEWING"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.total").value(2));
    }

    @ParameterizedTest
    @EnumSource(value = ReviewRole.class, names = {"EMC_EXPERT", "HARDWARE_EXPERT", "PCB_EXPERT"})
    void shouldUseRoleTemplateAndCreateClassifiedChecklistOpinion(ReviewRole role) throws Exception {
        tasks.insert(task()); template(role, 19600L);
        long itemId = expertItem(role);
        mvc.perform(put("/tasks/{id}/check-items/batch/save", TASK).header("userId", reviewer(role)).header("userName", "专家")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"items\":[{\"itemId\":" + itemId + ",\"result\":\"FAIL\"}]}"))
                .andExpect(status().isOk());
        mvc.perform(get("/tasks/{id}/opinions", TASK).header("userId", "BMS010").param("reviewRole", role.name()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.total").value(0));
        mvc.perform(post("/tasks/{id}/opinions/no-opinion", TASK).contentType(MediaType.APPLICATION_JSON).content("{\"sourceType\":\"PCB_REVIEW\"}").header("userId", reviewer(role)).header("userName", "专家"))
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
        tasks.insert(task()); template(ReviewRole.EMC_EXPERT, 19600L); template(ReviewRole.HARDWARE_EXPERT, 19700L);
        long emcItem = expertItem(ReviewRole.EMC_EXPERT), hardwareItem = expertItem(ReviewRole.HARDWARE_EXPERT);
        assertThat(emcItem).isNotEqualTo(hardwareItem);
        mvc.perform(post("/tasks/{id}/opinions", TASK).header("userId", "BMS003").header("userName", "专家")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"reviewRole\":\"EMC_EXPERT\",\"opinionType\":\"MUTUAL_CHECK_ITEM\",\"sourceItemId\":" + hardwareItem + ",\"comment\":\"不能关联其他专业\"}"))
                .andExpect(status().isBadRequest());
        mvc.perform(put("/tasks/{id}/check-items/{itemId}", TASK, emcItem).header("userId", "BMS003").header("userName", "专家")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"result\":\"FAIL\",\"comment\":\"EMC检查项问题\"}"))
                .andExpect(status().isOk());
        mvc.perform(post("/tasks/{id}/opinions", TASK).header("userId", "BMS003").header("userName", "专家")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"reviewRole\":\"EMC_EXPERT\",\"opinionType\":\"REVIEW\",\"comment\":\"额外意见\"}"))
                .andExpect(status().isOk());
        assertThat(checks.findByTaskIdAndId(TASK, hardwareItem).getCheckResult()).isNull();
        mvc.perform(get("/tasks/{id}/opinions", TASK).header("userId", "BMS010").param("reviewRole", "EMC_EXPERT"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.total").value(2));
        for (var opinion : opinions.findByTaskId(TASK)) closeOpinion(opinion.getId());
        complete(ReviewRole.EMC_EXPERT);
        assertThat(tasks.findById(TASK).getAssignedReviewerEmployeeNos()).doesNotContain("BMS003").contains("BMS004", "BMS005");
        mvc.perform(multipart("/tasks/{id}/workflow/transitions", TASK).header("userId", "BMS010")
                        .param("actions", "START_PCB_MATUAL_ASSIGNMENT"))
                .andExpect(status().isConflict());
        mvc.perform(get("/tasks/{id}/opinions/summary", TASK).param("reviewRole", "EMC_EXPERT"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.unsubmittedReviewers").isEmpty());
        mvc.perform(get("/tasks/{id}/opinions/summary", TASK).param("reviewRole", "HARDWARE_EXPERT"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.unsubmittedReviewers.length()").value(1));
        mvc.perform(put("/tasks/{id}/check-items/{itemId}", TASK, emcItem).header("userId", "BMS003").header("userName", "专家")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"result\":\"PASS\"}"))
                .andExpect(status().isForbidden());
        complete(ReviewRole.HARDWARE_EXPERT); complete(ReviewRole.PCB_EXPERT);
        assertThat(tasks.findById(TASK).getAssignedReviewerEmployeeNos()).isEmpty();
        assertThat(opinions.findSubmissionsByTaskId(TASK)).hasSize(3);
        mvc.perform(multipart("/tasks/{id}/workflow/transitions", TASK).header("userId", "BMS010")
                        .param("actions", "START_PCB_MATUAL_ASSIGNMENT"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.toStatus").value("MUTUAL_CHECK_PENDING_ASSIGNMENT"));
    }

    @Test
    void shouldExposeTwoDimensionsInDictionaryAndSwagger() throws Exception {
        mvc.perform(get("/dictionaries/opinion-options"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.reviewRoles.length()").value(5))
                .andExpect(jsonPath("$.data.opinionTypes.length()").value(2));
        mvc.perform(get("/openapi.json"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.components.schemas.OpinionType.enum", org.hamcrest.Matchers.containsInAnyOrder("REVIEW", "MUTUAL_CHECK_ITEM")))
                .andExpect(jsonPath("$.components.schemas.ReviewRole.enum.length()").value(5))
                .andExpect(jsonPath("$.paths['/tasks/{taskId}/opinions'].get.parameters[*].name", org.hamcrest.Matchers.not(org.hamcrest.Matchers.hasItem("reviewStage"))))
                .andExpect(jsonPath("$.paths['/tasks/{taskId}/opinions/summary'].get.parameters[*].name", org.hamcrest.Matchers.not(org.hamcrest.Matchers.hasItem("reviewStage"))))
                .andExpect(jsonPath("$.components.schemas.SubmitNoOpinionRequest.required", org.hamcrest.Matchers.contains("sourceType")))
                .andExpect(jsonPath("$.components.schemas.SubmitNoOpinionRequest.properties.reviewRole").doesNotExist())
                .andExpect(jsonPath("$.components.schemas.RaiseOpinionRequest.properties.reviewStage").doesNotExist())
                .andExpect(jsonPath("$.components.schemas.RaiseOpinionRequest.required", org.hamcrest.Matchers.hasItems("reviewRole", "opinionType")));
    }

    @ParameterizedTest
    @EnumSource(value = TaskStatus.class, names = {"PCB_EXPERT_REVIEWING", "SCHEMATIC_REVIEWING", "PCB_PROCESS_STRUCTURE_REVIEWING", "MUTUAL_CHECK_REVIEWING", "PENDING_FINISH", "FINISHED"})
    void shouldDetermineListAndSummaryStageFromStoredTaskStatus(TaskStatus currentStatus) throws Exception {
        var task = task(); task.setStatus(currentStatus.name());
        if (currentStatus == TaskStatus.SCHEMATIC_REVIEWING) task.setReviewType("SCHEMATIC");
        tasks.insert(task);
        for (TaskStatus stage : java.util.List.of(TaskStatus.PCB_EXPERT_REVIEWING, TaskStatus.SCHEMATIC_REVIEWING,
                TaskStatus.PCB_PROCESS_STRUCTURE_REVIEWING, TaskStatus.MUTUAL_CHECK_REVIEWING)) {
            var opinion = new ReviewOpinionRecord(); opinion.setId(opinions.nextOpinionId()); opinion.setTaskId(TASK);
            opinion.setReviewRole(ReviewRole.EMC_EXPERT); opinion.setOpinionType(OpinionType.REVIEW);
            opinion.setReviewStage(stage); opinion.setComment("阶段隔离"); opinion.setSeverity(OpinionSeverity.GENERAL);
            opinion.setRaisedByEmployeeNo("BMS003"); opinion.setRaisedByName("专家"); opinion.setStatus("PENDING_REPLY");
            opinions.insert(opinion);
        }
        int expected = currentStatus == TaskStatus.FINISHED || currentStatus == TaskStatus.PENDING_FINISH ? 4 : 1;
        mvc.perform(get("/tasks/{id}/opinions", TASK).header("userId", "BMS010").param("reviewRole", "EMC_EXPERT")
                        .param("reviewStage", "IGNORED_CLIENT_VALUE"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.total").value(expected));
        mvc.perform(get("/tasks/{id}/opinions/summary", TASK).param("reviewRole", "EMC_EXPERT")
                        .param("reviewStage", "IGNORED_CLIENT_VALUE"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.total").value(expected))
                .andExpect(jsonPath("$.data.pendingReply").value(expected));
    }

    @Test
    void shouldIgnoreClientStageWhenCreatingOpinion() throws Exception {
        tasks.insert(task());
        String response = mvc.perform(post("/tasks/{id}/opinions", TASK).header("userId", "BMS003").header("userName", "专家")
                        .contentType(MediaType.APPLICATION_JSON).content("""
                                {"reviewRole":"EMC_EXPERT","opinionType":"REVIEW","comment":"后端记录阶段","reviewStage":"FINISHED"}
                                """))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.reviewStage").value("PCB_EXPERT_REVIEWING"))
                .andReturn().getResponse().getContentAsString();
        long id = ((Number) JsonPath.read(response, "$.data.id")).longValue();
        assertThat(opinions.findById(id).getReviewStage()).isEqualTo(TaskStatus.PCB_EXPERT_REVIEWING);
    }

    @ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({
            "PCB_REVIEW,PCB,PCB_EXPERT_REVIEWING",
            "SCHEMATIC_REVIEW,SCHEMATIC,SCHEMATIC_REVIEWING",
            "SCHEMATIC_REVIEW,SCHEMATIC,MUTUAL_CHECK_REVIEWING",
            "MUTUAL_CHECK_ITEM,PCB,MUTUAL_CHECK_REVIEWING",
            "MUTUAL_EXTRA,PCB,MUTUAL_CHECK_REVIEWING"})
    void shouldPreserveOriginalCompletionRequestAndResponse(String source, String type, String stage) throws Exception {
        var task = task(); task.setReviewType(type); task.setStatus(stage);
        task.setMutualCheckReviewerEmployeeNos("BMS003"); tasks.insert(task);
        mvc.perform(post("/tasks/{id}/opinions/no-opinion", TASK)
                        .header("userId", "BMS003").header("userName", "专家")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"sourceType\":\"" + source + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.sourceType").value(source))
                .andExpect(jsonPath("$.data.reviewRole").doesNotExist())
                .andExpect(jsonPath("$.data.opinionType").doesNotExist())
                .andExpect(jsonPath("$.data.reviewStage").doesNotExist())
                .andExpect(jsonPath("$.data.status").value("CONFIRMED_PASS"));
    }

    @Test
    void shouldRejectMissingOrWrongCompletionSourceWithoutMarkingCompletion() throws Exception {
        tasks.insert(task());
        for (String body : java.util.List.of("{}", "{\"reviewRole\":\"EMC_EXPERT\"}", "{\"sourceType\":\"INVALID\"}")) {
            mvc.perform(post("/tasks/{id}/opinions/no-opinion", TASK)
                            .header("userId", "BMS003").header("userName", "专家")
                            .contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(status().isBadRequest());
        }
        mvc.perform(post("/tasks/{id}/opinions/no-opinion", TASK)
                        .header("userId", "BMS003").header("userName", "专家")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"sourceType\":\"PCB_STRUCTURE_REVIEW\"}"))
                .andExpect(status().isConflict());
        assertThat(opinions.findSubmissionsByTaskId(TASK)).isEmpty();
    }

    private void complete(ReviewRole role) throws Exception {
        mvc.perform(post("/tasks/{id}/opinions/no-opinion", TASK).contentType(MediaType.APPLICATION_JSON).content("{\"sourceType\":\"PCB_REVIEW\"}").header("userId", reviewer(role)).header("userName", "专家"))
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
        String response = mvc.perform(get("/tasks/{id}/check-items", TASK).param("checkScene", "EXPERT_REVIEW")
                        .param("reviewRole", role.name()).param("checkerEmployeeNo", reviewer(role)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data[0].category.itemName").value(role.name()))
                .andReturn().getResponse().getContentAsString();
        return ((Number) JsonPath.read(response, "$.data[0].items[0].items[0].id")).longValue();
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
            case EMC_EXPERT -> "BMS003";
            case HARDWARE_EXPERT -> "BMS004";
            case PCB_EXPERT -> "BMS005";
            default -> throw new IllegalArgumentException("非初始专家角色");
        };
    }

    private ReviewTaskRecord task() {
        var task = new ReviewTaskRecord(); task.setId(TASK); task.setReviewType("PCB"); task.setTaskName("意见分类测试");
        task.setOptionalWorkflowVersion(2);
        task.setProjectName("BMS"); task.setDesignerEmployeeNo("BMS010"); task.setDesignName("PCB"); task.setPcbType("BMU");
        task.setStatus("PCB_EXPERT_REVIEWING"); task.setInitialFileIds(""); task.setVersion(0L);
        task.setReviewRoles("EMC_EXPERT,HARDWARE_EXPERT,PCB_EXPERT");
        task.setReviewerAssignments("EMC_EXPERT:BMS003;HARDWARE_EXPERT:BMS004;PCB_EXPERT:BMS005");
        task.setAssignedReviewerEmployeeNos("BMS003,BMS004,BMS005"); return task;
    }
}
