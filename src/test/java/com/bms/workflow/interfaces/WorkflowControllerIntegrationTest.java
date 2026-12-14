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
    @Autowired
    private com.bms.task.application.TaskApplicationService taskService;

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
        task.setOptionalWorkflowVersion(2);
        task.setReviewRoles("PROCESS,STRUCTURE");
        task.setReviewerAssignments("PROCESS:BMS005;STRUCTURE:BMS004");
        taskMapper.insert(task);
        jdbcTemplate.update("INSERT INTO review_opinion (id, task_id, review_role, opinion_type, severity, is_no_opinion, opinion_comment, raised_by_employee_no, raised_by_name, opinion_status) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                8306L, taskId, "PCB", "REVIEW", "GENERAL", true, "无意见", "BMS001", "组长", "CONFIRMED_PASS");
        fileMapper.insert(file(taskId, 8304L, "PROCESS"));
        fileMapper.insert(file(taskId, 8305L, "STRUCTURE"));

        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/tasks/{taskId}/workflow/transitions", taskId).header("userId", "BMS010").header("userName", "测试用户")
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                        .content(new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(java.util.Map.of("comment", "文件已上传，开启工艺和结构评审"))))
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
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].status").value("MUTUAL_CHECK_REVIEWING"))
                .andExpect(jsonPath("$.data[0].statusName").value("互检单评审"));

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
    void managerOrLeaderCanReturnToMutualReview(String role) throws Exception {
        long taskId = 8301L;
        ReviewTaskRecord task = task(taskId);
        task.setStatus(TaskStatus.PENDING_FINISH.name());
        task.setReviewerAssignments("PCB:BMS003");
        task.setMutualCheckReviewerEmployeeNos("BMS006");
        taskMapper.insert(task);
        jdbcTemplate.update("UPDATE reviewer_whitelist SET roles=? WHERE employee_no=?", role, "BMS001");

        mockMvc.perform(workflowRequest(taskId, "return", "BMS001", """
                        {"targetStatus":"MUTUAL_CHECK_REVIEWING","reason":"重新互检"}
                        """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.fromStatus").value("PENDING_FINISH"))
                .andExpect(jsonPath("$.data.toStatus").value("MUTUAL_CHECK_REVIEWING"))
                .andExpect(jsonPath("$.data.assignedReviewerEmployeeNos[0]").value("BMS006"));

        assertFlow(taskId, "RETURN", "BMS001", "重新互检");
    }

    @ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({"PCB,PCB_EXPERT_REVIEWING,PENDING_INITIATION,待发起",
            "PCB,PCB_PROCESS_STRUCTURE_REVIEWING,PCB_EXPERT_REVIEWING,专家评审", "PCB,PENDING_FINISH,MUTUAL_CHECK_REVIEWING,互检单评审",
            "PCB,MUTUAL_CHECK_REVIEWING,NONE,", "PCB,FINISHED,NONE,",
            "SCHEMATIC,MUTUAL_CHECK_REVIEWING,PENDING_INITIATION,待发起", "SCHEMATIC,SCHEMATIC_REVIEWING,MUTUAL_CHECK_REVIEWING,互检单评审",
            "SCHEMATIC,PENDING_FINISH,SCHEMATIC_REVIEWING,原理图评审", "SCHEMATIC,SCHEMATIC_EXPERT_PENDING_ASSIGNMENT,NONE,"})
    void returnsOnlyTheConfiguredTarget(String type, String current, String target, String targetName) throws Exception {
        long id = 8301L;
        var task = task(id);
        task.setReviewType(type);
        task.setStatus(current);
        task.setReviewerAssignments("PCB:BMS003;HARDWARE:BMS003");
        taskMapper.insert(task);
        var result = mockMvc.perform(get("/tasks/{taskId}/workflow/return-targets", id).header("userId", "BMS003"))
                .andExpect(status().isOk());
        if (target.equals("NONE")) {
            result.andExpect(jsonPath("$.data").isEmpty());
        } else {
            result.andExpect(jsonPath("$.data.length()").value(1))
                    .andExpect(jsonPath("$.data[0].status").value(target))
                    .andExpect(jsonPath("$.data[0].statusName").value(targetName));
        }
    }

    @Test
    void pcbReturnToInitiationResetsEachExpertUntilExplicitCompletion() throws Exception {
        long id = 8301L;
        var task = task(id);
        task.setStatus("PCB_EXPERT_REVIEWING");
        task.setReviewRoles("HARDWARE,EMC,PCB");
        task.setReviewerAssignments("HARDWARE:BMS002;EMC:BMS009;PCB:BMS003");
        taskMapper.insert(task);
        fileMapper.insert(file(id));
        jdbcTemplate.update("INSERT INTO review_submission(task_id,review_stage,review_role,reviewer_employee_no) VALUES "
                + "(?,'PCB_EXPERT_REVIEWING','HARDWARE','BMS002'),(?,'PCB_EXPERT_REVIEWING','EMC','BMS009'),(?,'PCB_EXPERT_REVIEWING','PCB','BMS003')", id, id, id);
        mockMvc.perform(workflowRequest(id, "return", "BMS003", """
                {"targetStatus":"PENDING_INITIATION","reason":"重审"}
                """)).andExpect(status().isOk()).andExpect(jsonPath("$.data.toStatus").value("PENDING_INITIATION"));
        taskService.submitTask(id, java.util.List.of(), "BMS010");
        mockMvc.perform(get("/tasks/{id}", id)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.statuses[*].status").value(org.hamcrest.Matchers.contains("REVIEWING", "REVIEWING", "REVIEWING")));
        mockMvc.perform(post("/tasks/{id}/opinions/no-opinion", id).header("userId", "BMS009").header("userName", "EMC")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"reviewRole\":\"EMC\",\"opinionType\":\"REVIEW\"}"))
                .andExpect(status().isOk());
        mockMvc.perform(get("/tasks/{id}", id)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.statuses[*].status").value(org.hamcrest.Matchers.contains("REVIEWING", "FINISHED", "REVIEWING")));
    }

    @ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({"PCB,PENDING_FINISH,PCB", "SCHEMATIC,SCHEMATIC_REVIEWING,HARDWARE"})
    void returnToMutualClearsCompletionAndRestoresOriginalReviewer(String type, String current, String role) throws Exception {
        long id = 8301L;
        var task = task(id);
        task.setReviewType(type);
        task.setStatus(current);
        if (type.equals("PCB")) task.setMutualCheckReviewerEmployeeNos("BMS006");
        else task.setAssignedReviewerEmployeeNos("BMS006");
        taskMapper.insert(task);
        if (type.equals("SCHEMATIC")) {
            jdbcTemplate.update("INSERT INTO task_flow_record(id,task_id,action_code,action_name,operate_employee_no,to_status,next_operator_employee_nos) "
                    + "VALUES (8451,?,'START_SCHEMATIC_MATUAL_REVIEW','分配互检','BMS001','MUTUAL_CHECK_REVIEWING','BMS006')", id);
        }
        jdbcTemplate.update("INSERT INTO review_submission(task_id,review_stage,review_role,reviewer_employee_no) VALUES "
                + "(?,'MUTUAL_CHECK_REVIEWING',?,'BMS006')", id, role);
        jdbcTemplate.update("INSERT INTO task_check_item(id,task_id,item_id,check_scene,check_result) VALUES (8450,?,123,'MAIN','PASS')", id);
        mockMvc.perform(workflowRequest(id, "return", "BMS006", """
                {"targetStatus":"MUTUAL_CHECK_REVIEWING","reason":"重新互检"}
                """)).andExpect(status().isOk()).andExpect(jsonPath("$.data.assignedReviewerEmployeeNos[0]").value("BMS006"));
        org.assertj.core.api.Assertions.assertThat(jdbcTemplate.queryForObject(
                "SELECT delete_status FROM task_check_item WHERE id=8450", Integer.class)).isOne();
        mockMvc.perform(get("/tasks/my").param("taskId", Long.toString(id)).header("userId", "BMS006"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.items[0].actions[0]").value("REVIEW"));
        mockMvc.perform(get("/tasks/my").param("taskId", Long.toString(id)).header("userId", "BMS010"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.items").isEmpty());
        mockMvc.perform(post("/tasks/{id}/opinions/no-opinion", id).header("userId", "BMS006").header("userName", "互检人")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"reviewRole\":\"" + role + "\",\"opinionType\":\"REVIEW\"}"))
                .andExpect(status().isOk());
        mockMvc.perform(get("/tasks/my").param("taskId", Long.toString(id)).header("userId", "BMS010"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.items[0].actions[0]").value("SUBMIT_WORKFLOW"));
    }

    @Test
    void schematicMutualReturnRestoresDesignerInitiation() throws Exception {
        long id = 8301L;
        var task = task(id);
        task.setReviewType("SCHEMATIC");
        task.setMutualCheckReviewerEmployeeNos("BMS006");
        taskMapper.insert(task);
        mockMvc.perform(workflowRequest(id, "return", "BMS006", """
                {"targetStatus":"PENDING_INITIATION","reason":"重新发起"}
                """)).andExpect(status().isOk()).andExpect(jsonPath("$.data.toStatus").value("PENDING_INITIATION"));
        mockMvc.perform(get("/tasks/my").param("taskId", Long.toString(id)).header("userId", "BMS010"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.items[0].actions[0]").value("INITIATE_TASK"));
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
        if (pcb) task.setOptionalWorkflowVersion(2);
        task.setReviewRoles("PCB,EMC,HARDWARE,PROCESS,STRUCTURE");
        task.setReviewerAssignments("PCB:BMS001;EMC:BMS002;HARDWARE:BMS003;PROCESS:BMS004;STRUCTURE:BMS005");
        task.setAssignedReviewerEmployeeNos("BMS001,BMS002,BMS003");
        taskMapper.insert(task);
        for (int i = 1; i <= 3; i++) {
            jdbcTemplate.update("INSERT INTO review_opinion (id,task_id,review_role,opinion_type,severity,raised_by_employee_no,raised_by_name,opinion_status) VALUES (?,?,?, 'REVIEW','GENERAL',?,?,'CONFIRMED_PASS')",
                    8390L + i, taskId, new String[]{"PCB", "EMC", "HARDWARE"}[i - 1], "BMS00" + i, "专家" + i);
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
        for (int i = 1; i <= 3; i++) {
            mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/tasks/{taskId}/workflow/transitions", taskId).header("userId", "BMS010")
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                        .content(new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(java.util.Map.of())))
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.msg").value(org.hamcrest.Matchers.containsString("尚未确认提交")));
            completeReview(taskId, pcb ? "PCB" : "HARDWARE", "BMS00" + i);
        }
        mockMvc.perform(get("/tasks/{taskId}/opinions/summary", taskId)
                        .header("userId", "BMS010"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.unsubmittedReviewers.length()").value(0));
        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/tasks/{taskId}/workflow/transitions", taskId).header("userId", "BMS010")
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                        .content(new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(java.util.Map.of())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.toStatus").value(pcb ? "PCB_PROCESS_STRUCTURE_REVIEWING" : "PENDING_FINISH"));

        if (pcb) {
            // 分支进入后仍需先维护对应互检模板，模板缺失时由意见接口给出明确错误。
            mockMvc.perform(post("/tasks/{taskId}/opinions/no-opinion", taskId)
                            .header("userId", "BMS004").header("userName", "专家")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"reviewRole\":\"PROCESS\",\"opinionType\":\"REVIEW\"}"))
                    .andExpect(status().isConflict());
            mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/tasks/{taskId}/workflow/transitions", taskId).header("userId", "BMS010")
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                        .content(new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(java.util.Map.of("actions", java.util.Arrays.asList("START_PCB_MATUAL_ASSIGNMENT")))))
                    .andExpect(status().isConflict());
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
        jdbcTemplate.update("INSERT INTO review_opinion (id, task_id, review_role, opinion_type, severity, is_no_opinion, "
                        + "opinion_comment, raised_by_employee_no, raised_by_name, opinion_status) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                8306L, taskId, "PCB", "REVIEW", "GENERAL", false, "检查意见", "BMS003", "专家", "PENDING_REPLY");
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
