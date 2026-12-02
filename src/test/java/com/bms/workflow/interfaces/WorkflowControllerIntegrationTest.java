package com.bms.workflow.interfaces;

import com.bms.file.infrastructure.ReviewFileMapper;
import com.bms.file.infrastructure.ReviewFileRecord;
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
import org.springframework.jdbc.core.JdbcTemplate;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * @author 王涛
 * @date 2026-09-18
 * @description 通过真实 REST、Mock 身份、测试数据库和流程服务验证任务结束、归档读取及结束后再次流转被拒绝的全链路行为。
 */
@SpringBootTest
@com.bms.TestDatabase
@org.springframework.boot.test.mock.mockito.MockBean(com.bms.notification.application.ReviewMailNotificationApplicationService.class)
@AutoConfigureMockMvc
class WorkflowControllerIntegrationTest {
    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private ReviewTaskMapper taskMapper;
    @Autowired
    private ReviewFileMapper fileMapper;
    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Test
    void shouldArchiveOnlyAfterBothApproversConfirmAndRejectFurtherTransitions() throws Exception {
        long taskId = 8301L;
        ReviewTaskRecord task = task(taskId);
        task.setStatus(TaskStatus.PENDING_FINISH.name());
        taskMapper.insert(task);
        fileMapper.insert(file(taskId));

        jdbcTemplate.update("UPDATE reviewer_whitelist SET roles=? WHERE employee_no=?", "PCB-LEADER", "BMS001");
        jdbcTemplate.update("UPDATE reviewer_whitelist SET roles=? WHERE employee_no=?", "HARDWARE-MANAGER", "BMS002");

        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/tasks/{taskId}/workflow/transitions", taskId).header("userId", "BMS003")
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                        .content(new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(java.util.Map.of("actions", java.util.Arrays.asList("FINISH")))))
                .andExpect(status().isForbidden());
        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/tasks/{taskId}/workflow/transitions", taskId).header("userId", "BMS001")
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                        .content(new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(java.util.Map.of("actions", java.util.Arrays.asList("FINISH")))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.toStatus").value("PENDING_FINISH"))
                .andExpect(jsonPath("$.data.assignedReviewerEmployeeNos[0]").value("BMS002"));
        mockMvc.perform(get("/tasks/my").header("userId", "BMS001"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.items").isEmpty());
        mockMvc.perform(get("/tasks/my").header("userId", "BMS002"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.items[0].actions[0]").value("FINISH_TASK"));
        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/tasks/{taskId}/workflow/transitions", taskId).header("userId", "BMS001")
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                        .content(new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(java.util.Map.of("actions", java.util.Arrays.asList("FINISH")))))
                .andExpect(status().isConflict());

        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/tasks/{taskId}/workflow/transitions", taskId).header("userId", "BMS002").header("userName", "测试用户")
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                        .content(new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(java.util.Map.of("actions", java.util.Arrays.asList("FINISH"), "comment", "完成"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.toStatus").value("FINISHED"));

        mockMvc.perform(get("/tasks/{taskId}/archive", taskId)
                        .header("userId", "BMS001")
                        .header("userName", "测试用户"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.flowNodes").isArray());

        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/tasks/{taskId}/workflow/transitions", taskId).header("userId", "BMS001").header("userName", "测试用户")
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                        .content(new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(java.util.Map.of("actions", java.util.Arrays.asList("FINISH")))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("TASK_STATUS_CONFLICT"));
    }

    @Test
    void shouldStartProcessAndStructureReviewAfterStageFilesWereUploaded() throws Exception {
        long taskId = 8303L;
        ReviewTaskRecord task = task(taskId);
        task.setStatus(TaskStatus.PCB_EXPERT_REVIEWING.name());
        task.setReviewRoles("PROCESS,STRUCTURE");
        task.setReviewerAssignments("PROCESS:BMS005;STRUCTURE:BMS004");
        taskMapper.insert(task);
        jdbcTemplate.update("INSERT INTO review_opinion (id, task_id, review_stage, review_role, opinion_type, severity, is_no_opinion, opinion_comment, raised_by_employee_no, raised_by_name, opinion_status) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                8306L, taskId, "PCB_EXPERT_REVIEWING", "PCB", "REVIEW", "GENERAL", true, "无意见", "BMS001", "组长", "CONFIRMED_PASS");
        fileMapper.insert(file(taskId, 8304L, "PROCESS"));
        fileMapper.insert(file(taskId, 8305L, "STRUCTURE"));

        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/tasks/{taskId}/workflow/transitions", taskId).header("userId", "BMS010").header("userName", "测试用户")
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                        .content(new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(java.util.Map.of("actions", java.util.Arrays.asList("START_PCB_STRUCTURE_REVIEW", "START_PCB_PROCESS_REVIEW"), "comment", "文件已上传，开启工艺和结构评审"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.toStatus").value("PCB_PROCESS_STRUCTURE_REVIEWING"));
    }

    @Test
    void designerCanWithdrawInitialPcbTaskAndResubmitWithTheSameId() throws Exception {
        long taskId = 8301L;
        ReviewTaskRecord task = task(taskId);
        task.setStatus(TaskStatus.PCB_EXPERT_REVIEWING.name());
        task.setAssignedReviewerEmployeeNos("BMS003");
        taskMapper.insert(task);
        fileMapper.insert(file(taskId));

        mockMvc.perform(workflowRequest(taskId, "withdraw", "BMS003", """
                        {"reason":"更新设计"}
                        """))
                .andExpect(status().isForbidden());
        mockMvc.perform(workflowRequest(taskId, "withdraw", "BMS010", """
                        {"reason":"  "}
                        """))
                .andExpect(status().isBadRequest());
        mockMvc.perform(workflowRequest(taskId, "withdraw", "BMS010", """
                        {"reason":"更新设计"}
                        """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.toStatus").value("PENDING_INITIATION"))
                .andExpect(jsonPath("$.data.assignedReviewerEmployeeNos").isEmpty());
        assertFlow(taskId, "WITHDRAW", "BMS010", "更新设计");

        mockMvc.perform(post("/tasks/submit").param("taskId", String.valueOf(taskId))
                        .header("userId", "BMS010").header("userName", "设计者")
                        .contentType(MediaType.APPLICATION_JSON).content("""
                                {"reviewType":"PCB","taskName":"重新发起","projectName":"BMS","designName":"BMS-P1",
                                 "pcbType":"BMU","reviewRoles":["PCB"],
                                 "reviewerAssignments":[{"reviewRole":"PCB","reviewerEmployeeNos":["BMS003"]}]}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.id").value(taskId))
                .andExpect(jsonPath("$.data.status").value("PCB_EXPERT_REVIEWING"));
        org.assertj.core.api.Assertions.assertThat(fileMapper.findLatestByTaskId(taskId)).hasSize(1);
    }

    @Test
    void schematicWithdrawalRequiresInitialStageAndNoReviewOpinion() throws Exception {
        long taskId = 8301L;
        ReviewTaskRecord task = task(taskId);
        task.setReviewType(ReviewType.SCHEMATIC.name());
        taskMapper.insert(task);
        String reason = """
                {"reason":"补充设计"}
                """;

        mockMvc.perform(workflowRequest(taskId, "withdraw", "BMS010", reason))
                .andExpect(status().isConflict());

        jdbcTemplate.update("UPDATE review_task SET task_status=? WHERE id=?",
                TaskStatus.MUTUAL_CHECK_PENDING_ASSIGNMENT.name(), taskId);
        insertOpinion(taskId);
        mockMvc.perform(workflowRequest(taskId, "withdraw", "BMS010", reason))
                .andExpect(status().isConflict());
        jdbcTemplate.update("DELETE FROM review_opinion WHERE task_id=?", taskId);

        mockMvc.perform(workflowRequest(taskId, "withdraw", "BMS010", reason))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.toStatus").value("PENDING_INITIATION"));
    }

    @Test
    void onlyDesignerCanTerminateAndTaskCannotAdvanceAfterwards() throws Exception {
        long taskId = 8301L;
        ReviewTaskRecord task = task(taskId);
        task.setAssignedReviewerEmployeeNos("BMS003");
        taskMapper.insert(task);
        String reason = """
                {"reason":"项目取消"}
                """;

        mockMvc.perform(workflowRequest(taskId, "terminate", "BMS003", reason))
                .andExpect(status().isForbidden());
        mockMvc.perform(workflowRequest(taskId, "terminate", "BMS010", "{}"))
                .andExpect(status().isBadRequest());
        mockMvc.perform(workflowRequest(taskId, "terminate", "BMS010", reason))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.toStatus").value("TERMINATED"))
                .andExpect(jsonPath("$.data.assignedReviewerEmployeeNos").isEmpty());
        assertFlow(taskId, "TERMINATE", "BMS010", "项目取消");

        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/tasks/{taskId}/workflow/transitions", taskId).header("userId", "BMS010")
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                        .content(new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(java.util.Map.of("actions", java.util.Arrays.asList("PENDING_FINISH")))))
                .andExpect(status().isConflict());
        mockMvc.perform(workflowRequest(taskId, "terminate", "BMS010", reason))
                .andExpect(status().isConflict());
    }

    @Test
    void assignedExpertCanReturnToPreviousNodeWithoutRemovingFilesOrOpinions() throws Exception {
        long taskId = 8301L;
        ReviewTaskRecord task = task(taskId);
        task.setStatus(TaskStatus.PENDING_FINISH.name());
        task.setReviewerAssignments("PCB:BMS003");
        task.setMutualCheckReviewerEmployeeNos("BMS006");
        taskMapper.insert(task);
        fileMapper.insert(file(taskId));
        insertOpinion(taskId);
        String request = """
                {"targetStatus":"MUTUAL_CHECK_REVIEWING","reason":"重新核对检查项"}
                """;

        mockMvc.perform(get("/tasks/{taskId}/workflow/return-targets", taskId).header("userId", "BMS009"))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/tasks/{taskId}/workflow/return-targets", taskId).header("userId", "BMS003"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data").value(org.hamcrest.Matchers.contains("PENDING_INITIATION",
                        "PCB_EXPERT_REVIEWING", "PCB_PROCESS_STRUCTURE_REVIEWING",
                        "MUTUAL_CHECK_PENDING_ASSIGNMENT", "MUTUAL_CHECK_REVIEWING")));

        mockMvc.perform(workflowRequest(taskId, "return", "BMS009", request))
                .andExpect(status().isForbidden());
        mockMvc.perform(workflowRequest(taskId, "return", "BMS003", """
                        {"targetStatus":"SCHEMATIC_REVIEWING","reason":"重新核对检查项"}
                        """))
                .andExpect(status().isConflict());
        mockMvc.perform(workflowRequest(taskId, "return", "BMS003", request))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.toStatus").value("MUTUAL_CHECK_REVIEWING"))
                .andExpect(jsonPath("$.data.assignedReviewerEmployeeNos[0]").value("BMS006"));

        mockMvc.perform(get("/tasks/{taskId}/flow-records", taskId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].fromStatus").value("PENDING_FINISH"))
                .andExpect(jsonPath("$.data[0].toStatus").value("MUTUAL_CHECK_REVIEWING"))
                .andExpect(jsonPath("$.data[0].nextOperators[0].employeeNo").value("BMS006"))
                .andExpect(jsonPath("$.data[0].stageDurationSeconds").doesNotExist())
                .andExpect(jsonPath("$.data[0].comment").value("重新核对检查项"));
        assertFlow(taskId, "RETURN", "BMS003", "重新核对检查项");
        org.assertj.core.api.Assertions.assertThat(fileMapper.findLatestByTaskId(taskId)).hasSize(1);
        org.assertj.core.api.Assertions.assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM review_opinion WHERE task_id=?", Integer.class, taskId)).isEqualTo(1);
    }

    @ParameterizedTest
    @ValueSource(strings = {"HARDWARE-MANAGER", "SCHEMATIC-LEADER", "PCB-LEADER"})
    void managerOrLeaderCanReturnAcrossMultipleNodes(String role) throws Exception {
        long taskId = 8301L;
        ReviewTaskRecord task = task(taskId);
        task.setStatus(TaskStatus.PENDING_FINISH.name());
        task.setReviewerAssignments("PCB:BMS003");
        taskMapper.insert(task);
        jdbcTemplate.update("UPDATE reviewer_whitelist SET roles=? WHERE employee_no=?", role, "BMS001");

        mockMvc.perform(workflowRequest(taskId, "return", "BMS001", """
                        {"targetStatus":"PCB_EXPERT_REVIEWING","reason":"重新做首轮评审"}
                        """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.fromStatus").value("PENDING_FINISH"))
                .andExpect(jsonPath("$.data.toStatus").value("PCB_EXPERT_REVIEWING"))
                .andExpect(jsonPath("$.data.assignedReviewerEmployeeNos[0]").value("BMS003"));

        assertFlow(taskId, "RETURN", "BMS001", "重新做首轮评审");
    }

    @Test
    void schematicFinishRequiresTheDesignatedLeaderAndHardwareManager() throws Exception {
        long taskId = 8301L;
        ReviewTaskRecord task = task(taskId);
        task.setReviewType(ReviewType.SCHEMATIC.name());
        task.setStatus(TaskStatus.PENDING_FINISH.name());
        taskMapper.insert(task);
        jdbcTemplate.update("UPDATE reviewer_whitelist SET roles=? WHERE employee_no=?", "SCHEMATIC-LEADER", "BMS001");
        jdbcTemplate.update("UPDATE reviewer_whitelist SET roles=? WHERE employee_no=?", "SCHEMATIC-LEADER", "BMS002");
        jdbcTemplate.update("UPDATE reviewer_whitelist SET roles=? WHERE employee_no=?", "HARDWARE-MANAGER", "BMS004");

        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/tasks/{taskId}/workflow/transitions", taskId).header("userId", "BMS002")
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                        .content(new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(java.util.Map.of("actions", java.util.Arrays.asList("FINISH")))))
                .andExpect(status().isForbidden());
        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/tasks/{taskId}/workflow/transitions", taskId).header("userId", "BMS004")
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                        .content(new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(java.util.Map.of("actions", java.util.Arrays.asList("FINISH")))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.assignedReviewerEmployeeNos").value(org.hamcrest.Matchers.contains("BMS001")));
        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/tasks/{taskId}/workflow/transitions", taskId).header("userId", "BMS001")
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                        .content(new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(java.util.Map.of("actions", java.util.Arrays.asList("FINISH")))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.toStatus").value("FINISHED"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"PCB", "SCHEMATIC"})
    void allExpertsMustExplicitlyFinishEvenWhenEveryOpinionPassed(String reviewType) throws Exception {
        long taskId = 8390L;
        boolean pcb = reviewType.equals("PCB");
        String source = pcb ? "PCB" : "HARDWARE";
        var task = task(taskId);
        task.setReviewType(reviewType);
        task.setStatus(pcb ? "PCB_EXPERT_REVIEWING" : "SCHEMATIC_REVIEWING");
        task.setReviewRoles("PCB,EMC,HARDWARE,PROCESS,STRUCTURE");
        task.setReviewerAssignments("PCB:BMS001;EMC:BMS002;HARDWARE:BMS003;PROCESS:BMS004;STRUCTURE:BMS005");
        task.setAssignedReviewerEmployeeNos("BMS001,BMS002,BMS003");
        taskMapper.insert(task);
        for (int i = 1; i <= 3; i++) {
            jdbcTemplate.update("INSERT INTO review_opinion (id,task_id,review_stage,review_role,opinion_type,severity,raised_by_employee_no,raised_by_name,opinion_status) VALUES (?,?,?,?, 'REVIEW','GENERAL',?,?,'CONFIRMED_PASS')",
                    8390L + i, taskId, task.getStatus(), new String[]{"PCB", "EMC", "HARDWARE"}[i - 1], "BMS00" + i, "专家" + i);
        }
        if (!pcb) {
            var finalFile = file(taskId, 8399L, source);
            finalFile.setUploadedStage(task.getStatus());
            fileMapper.insert(finalFile);
        }
        if (pcb) {
            fileMapper.insert(file(taskId, 8398L, "PROCESS"));
            fileMapper.insert(file(taskId, 8399L, "STRUCTURE"));
        }
        String[] actions = pcb ? new String[]{"START_PCB_PROCESS_REVIEW", "START_PCB_STRUCTURE_REVIEW"}
                : new String[]{"PENDING_FINISH"};

        for (int i = 1; i <= 3; i++) {
            mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/tasks/{taskId}/workflow/transitions", taskId).header("userId", "BMS010")
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                        .content(new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(java.util.Map.of("actions", java.util.Arrays.asList(actions)))))
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.msg").value(org.hamcrest.Matchers.containsString("尚未确认提交")));
            completeReview(taskId, pcb ? "PCB" : "HARDWARE", "BMS00" + i);
        }
        mockMvc.perform(get("/tasks/{taskId}/opinions/summary", taskId)
                        .header("userId", "BMS010"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.unsubmittedReviewers.length()").value(0));
        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/tasks/{taskId}/workflow/transitions", taskId).header("userId", "BMS010")
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                        .content(new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(java.util.Map.of("actions", java.util.Arrays.asList(actions)))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.toStatus").value(pcb ? "PCB_PROCESS_STRUCTURE_REVIEWING" : "PENDING_FINISH"));

        if (pcb) {
            // 进入工艺结构阶段可以没有文件，离开此阶段的文件校验仍然存在。
            completeReview(taskId, "PROCESS", "BMS004");
            completeReview(taskId, "STRUCTURE_EXPERT", "BMS005");
            mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/tasks/{taskId}/workflow/transitions", taskId).header("userId", "BMS010")
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                        .content(new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(java.util.Map.of("actions", java.util.Arrays.asList("START_PCB_MATUAL_ASSIGNMENT")))))
                    .andExpect(status().isOk());
            mockMvc.perform(workflowRequest(taskId, "return", "BMS001",
                            "{\"targetStatus\":\"PCB_EXPERT_REVIEWING\",\"reason\":\"重新评审\"}"))
                    .andExpect(status().isOk());
            org.assertj.core.api.Assertions.assertThat(jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM review_submission WHERE task_id=? AND delete_status=0", Integer.class, taskId)).isZero();
            org.assertj.core.api.Assertions.assertThat(jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM review_submission WHERE task_id=? AND delete_status=1", Integer.class, taskId)).isEqualTo(5);
            org.assertj.core.api.Assertions.assertThat(jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM review_opinion WHERE task_id=? AND review_stage='PCB_EXPERT_REVIEWING'", Integer.class, taskId)).isEqualTo(3);
            mockMvc.perform(get("/tasks/{taskId}/opinions/summary", taskId)
                            .header("userId", "BMS010"))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.data.unsubmittedReviewers.length()").value(3));
            mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/tasks/{taskId}/workflow/transitions", taskId).header("userId", "BMS010")
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                        .content(new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(java.util.Map.of("actions", java.util.Arrays.asList(actions)))))
                    .andExpect(status().isConflict());
            fileMapper.markLatestAsHistorical(taskId, "PROCESS");
            fileMapper.markLatestAsHistorical(taskId, "STRUCTURE");
            fileMapper.insert(file(taskId, 8396L, "PROCESS"));
            fileMapper.insert(file(taskId, 8397L, "STRUCTURE"));
            for (int i = 1; i <= 3; i++) completeReview(taskId, pcb ? "PCB" : "HARDWARE", "BMS00" + i);
            mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/tasks/{taskId}/workflow/transitions", taskId).header("userId", "BMS010")
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                        .content(new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(java.util.Map.of("actions", java.util.Arrays.asList(actions)))))
                    .andExpect(status().isOk());
        }
    }

    @Test
    void schematicMutualCompletionMustAllowExpertAssignmentAfterLatestFileUpload() throws Exception {
        long taskId = 8390L;
        var task = task(taskId);
        task.setReviewType("SCHEMATIC");
        task.setStatus("MUTUAL_CHECK_REVIEWING");
        task.setAssignedReviewerEmployeeNos("BMS003");
        task.setMutualCheckReviewerEmployeeNos("BMS003");
        taskMapper.insert(task);
        var latest=file(taskId, 8399L, "HARDWARE"); latest.setUploadedStage("MUTUAL_CHECK_REVIEWING"); fileMapper.insert(latest);
        completeReview(taskId, "HARDWARE", "BMS003");

        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/tasks/{taskId}/workflow/transitions", taskId).header("userId", "BMS010")
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                        .content(new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(java.util.Map.of("actions", java.util.Arrays.asList("START_SCHEMATIC_EXPERT_ASSIGNMENT")))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.toStatus").value("SCHEMATIC_EXPERT_PENDING_ASSIGNMENT"));
    }

    private void completeReview(long taskId, String sourceType, String employeeNo) throws Exception {
        var task = taskMapper.findById(taskId);
        var role = switch (sourceType) {
            case "PROCESS" -> com.bms.review.domain.ReviewRole.PROCESS;
            case "STRUCTURE_EXPERT" -> com.bms.review.domain.ReviewRole.STRUCTURE;
            default -> task.getStatus().equals("MUTUAL_CHECK_REVIEWING")
                    ? com.bms.review.domain.ReviewRole.HARDWARE
                    : com.bms.review.domain.ExpertReviewAssignments.roles(task, employeeNo).get(0);
        };
        mockMvc.perform(post("/tasks/{taskId}/opinions/no-opinion", taskId).contentType(MediaType.APPLICATION_JSON).content("{\"reviewRole\":\"" + role.name() + "\",\"opinionType\":\"REVIEW\"}")
                        .header("userId", employeeNo).header("userName", "专家"))
                .andExpect(status().isOk());
    }

    private org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder workflowRequest(
            long taskId, String action, String employeeNo, String json) {
        return post("/tasks/{taskId}/workflow/{action}", taskId, action)
                .header("userId", employeeNo).contentType(MediaType.APPLICATION_JSON).content(json);
    }

    private void assertFlow(long taskId, String action, String employeeNo, String reason) {
        org.assertj.core.api.Assertions.assertThat(jdbcTemplate.queryForList(
                "SELECT flow_comment FROM task_flow_record WHERE task_id=? AND action_code=? AND operate_employee_no=?",
                String.class, taskId, action, employeeNo)).containsExactly(reason);
    }

    private void insertOpinion(long taskId) {
        jdbcTemplate.update("INSERT INTO review_opinion (id, task_id, review_stage, review_role, opinion_type, severity, is_no_opinion, "
                        + "opinion_comment, raised_by_employee_no, raised_by_name, opinion_status) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                8306L, taskId, "PCB_EXPERT_REVIEWING", "PCB", "REVIEW", "GENERAL", false, "检查意见", "BMS003", "专家", "PENDING_REPLY");
    }

    private ReviewTaskRecord task(long taskId) {
        ReviewTaskRecord task = new ReviewTaskRecord();
        task.setId(taskId);
        task.setReviewType(ReviewType.PCB.name());
        task.setTaskName("流程集成测试任务");
        task.setProjectName("BMS");
        task.setDesignerEmployeeNo("BMS010");
        task.setExpertLeaderEmployeeNo("BMS001");
        task.setExpertLeaderName("组长");
        task.setDesignName("BMS-P1");
        task.setPcbType("BMU");
        task.setStatus(TaskStatus.MUTUAL_CHECK_REVIEWING.name());
        task.setInitialFileIds("8302");
        task.setVersion(0L);
        return task;
    }

    private ReviewFileRecord file(long taskId) {
        return file(taskId, 8302L, "PCB");
    }

    private ReviewFileRecord file(long taskId, long fileId, String category) {
        ReviewFileRecord file = new ReviewFileRecord();
        file.setId(fileId);
        file.setTaskId(taskId);
        file.setFileCategory(category);
        file.setFileName("BMS.pcb");
        file.setFileFormat("pcb");
        file.setFileSize(100L);
        file.setMd5("workflow-md5");
        file.setFileId("mock-file-" + fileId);
        file.setResourcePath("mock-" + fileId);
        file.setLatest(true);
        file.setUploadedByEmployeeNo("BMS010");
        return file;
    }
}
