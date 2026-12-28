package com.bms.task.interfaces;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import com.bms.file.infrastructure.ReviewFileMapper;
import com.bms.file.infrastructure.ReviewFileRecord;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * @author 王涛
 * @date 2026-09-14
 * @description 通过 HTTP 请求验证评审任务创建、提交和分页查询接口能够正确贯通 Mock 身份、应用服务、数据库迁移与统一响应结构。
 */
@SpringBootTest
@com.bms.TestDatabase
@org.springframework.boot.test.mock.mockito.MockBean(com.bms.notification.application.ReviewMailNotificationApplicationService.class)
@AutoConfigureMockMvc
class TaskControllerIntegrationTest {
    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private ReviewFileMapper reviewFileMapper;
    @Autowired
    private org.springframework.jdbc.core.JdbcTemplate jdbcTemplate;

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"/tasks", "/tasks/my"})
    void shouldFilterMultipleTaskStatusesBeforePagination(String endpoint) throws Exception {
        String insert = """
                INSERT INTO review_task (id, review_type, task_name, project_no, project_name,
                    designer_employee_no, design_name, task_status, initial_file_ids, version)
                VALUES (?, 'PCB', '状态筛选任务', 'STATUS-TEST', '筛选测试', ?, '测试PCB', ?, '', 0)
                """;
        jdbcTemplate.update(insert, 99101L, "BMS010", "PENDING_INITIATION");
        jdbcTemplate.update(insert, 99102L, "BMS010", "PCB_EXPERT_REVIEWING");
        jdbcTemplate.update(insert, 99103L, "BMS010", "FINISHED");
        jdbcTemplate.update(insert, 99104L, "BMS099", "PENDING_INITIATION");

        boolean myTasks = endpoint.endsWith("/my");
        mockMvc.perform(get(endpoint).header("userId", "BMS010").param("projectNo", "STATUS-TEST")
                        .param("statuses", "PENDING_INITIATION", "PCB_EXPERT_REVIEWING").param("pageSize", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(myTasks ? 2 : 3))
                .andExpect(jsonPath("$.data.items.length()").value(1))
                .andExpect(jsonPath("$.data.items[0].id").value(myTasks ? 99102 : 99104));

        mockMvc.perform(get(endpoint).header("userId", "BMS010").param("projectNo", "STATUS-TEST")
                        .param("statuses", "PENDING_INITIATION,PCB_EXPERT_REVIEWING").param("pageSize", "1")
                        .param("pageNum", myTasks ? "2" : "3"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(myTasks ? 2 : 3))
                .andExpect(jsonPath("$.data.items[0].id").value(99101))
                .andExpect(jsonPath("$.data.items[0].status").value("PENDING_INITIATION"));
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void shouldPreserveLongHtmlDescriptionWhenCreatingEditingAndReadingTask(boolean edit) throws Exception {
        String fileId = "c778c14e-6f1a-4f4f-9f11-100000000099";
        reviewFileMapper.insert(pending(fileId, "富文本任务.pcb", 99L, "company-rich-text"));
        var json = new com.fasterxml.jackson.databind.ObjectMapper();
        var request = json.createObjectNode();
        request.put("reviewType", "PCB");
        request.put("taskName", "富文本评审任务");
        request.put("projectName", "BMS");
        request.put("designName", "BMS-P1");
        request.put("pcbType", "BMU");
        request.put("expectedCompletedDate", "2026-11-30");
        request.putArray("reviewRoles").add("PCB");
        request.putArray("reviewerAssignments").addObject().put("reviewRole", "PCB")
                .putArray("reviewerEmployeeNos").add("BMS003");
        request.putArray("files").add(fileId);
        String html = "<p><strong>检查电源与信号</strong>，版本 A&amp;B</p>\n".repeat(1500)
                + "<a href=\"https://example.com/spec?a=1&amp;b=2\">规范</a>"
                + "<img src=\"/files/example.png\" alt=\"示意图\" style=\"width:100px\">";
        request.put("reviewDescription", html);
        String response = mockMvc.perform(post("/tasks/submit").contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsBytes(request)).header("userId", "BMS010").header("userName", "测试用户"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.reviewDescription").value(html))
                .andReturn().getResponse().getContentAsString();
        long taskId = ((Number) com.jayway.jsonpath.JsonPath.read(response, "$.data.id")).longValue();
        if (edit) {
            withdraw(taskId);
            html = "<h2>编辑后的评审描述</h2>" + html;
            request.put("reviewDescription", html);
            mockMvc.perform(post("/tasks/submit").param("taskId", Long.toString(taskId))
                                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsBytes(request))
                                .header("userId", "BMS010").header("userName", "测试用户"))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.data.reviewDescription").value(html));
        }
        org.assertj.core.api.Assertions.assertThat(jdbcTemplate.queryForObject(
                "SELECT review_description FROM review_task WHERE id=?", String.class, taskId)).isEqualTo(html);
        mockMvc.perform(get("/tasks/{taskId}", taskId)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.reviewDescription").value(html));
        mockMvc.perform(get("/tasks").param("taskName", "富文本评审任务")).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[0].reviewDescription").value(html));
        mockMvc.perform(get("/tasks/my").header("userId", "BMS003").param("taskName", "富文本评审任务"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.items[0].reviewDescription").value(html));
    }

    @Test
    void shouldReturnWorkbenchTaskStatisticsForCurrentUser() throws Exception {
        mockMvc.perform(get("/tasks/workbench/statistics")
                        .header("userId", "BMS010"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.myTaskCount").isNumber())
                .andExpect(jsonPath("$.data.reviewingTaskCount").isNumber())
                .andExpect(jsonPath("$.data.pendingReplyTaskCount").isNumber())
                .andExpect(jsonPath("$.data.pendingConfirmationTaskCount").isNumber())
                .andExpect(jsonPath("$.data.finishedThisMonthCount").isNumber());
    }

    @Test
    void rejectsTwoStructureEngineersAtTaskCreation() throws Exception {
        String request = """
                {"reviewType":"PCB","taskName":"结构评审","projectName":"BMS","designName":"BMS-P2","pcbType":"BMU",
                 "reviewRoles":["STRUCTURE"],"reviewerAssignments":[{"reviewRole":"STRUCTURE","reviewerEmployeeNos":["BMS003","BMS007"]}]}
                """;
        mockMvc.perform(post("/tasks/submit").contentType(MediaType.APPLICATION_JSON).content(request)
                        .header("userId", "BMS010").header("userName", "测试用户"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.msg").value("结构评审必须且只能分配一名工程师"));
    }

    @Test
    void shouldCreateAndSubmitTaskWithCompanyFileReferences() throws Exception {
        String pcbFileId = "c778c14e-6f1a-4f4f-9f11-100000000001";
        String schematicFileId = "c778c14e-6f1a-4f4f-9f11-100000000002";
        reviewFileMapper.insert(pending(pcbFileId, "BMS-P2.pcb", 8L, "company-p2-pcb"));
        reviewFileMapper.insert(pending(schematicFileId, "BMS-P2.sch", 13L, "company-p2-sch"));
        String request = """
                {"reviewType":"PCB","taskName":"多文件一体化创建","projectName":"BMS","designName":"BMS-P2","pcbType":"BMU","expectedCompletedDate":"2026-09-30","reviewRoles":["PCB"],"reviewerAssignments":[{"reviewRole":"PCB","reviewerEmployeeNos":["BMS003"]}],"files":[%d,%d]}
                """.formatted(reviewFileMapper.findByFileId("c778c14e-6f1a-4f4f-9f11-100000000001").getId(), reviewFileMapper.findByFileId("c778c14e-6f1a-4f4f-9f11-100000000002").getId());

        String response = mockMvc.perform(post("/tasks/submit").contentType(MediaType.APPLICATION_JSON).content(request)
                        .header("userId", "BMS010")
                        .header("userName", "测试用户"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("PCB_EXPERT_REVIEWING"))
                .andReturn().getResponse().getContentAsString();
        long taskId = ((Number) com.jayway.jsonpath.JsonPath.read(response, "$.data.id")).longValue();
        org.assertj.core.api.Assertions.assertThat(reviewFileMapper.findLatestByTaskId(taskId))
                .hasSize(2)
                .extracting(item -> item.getResourcePath())
                .containsExactlyInAnyOrder("company-p2-pcb", "company-p2-sch");
    }

    @Test
    void shouldResubmitWithMultipleCompanyFileReferences() throws Exception {
        String firstFileId = "c778c14e-6f1a-4f4f-9f11-100000000021";
        String secondFileId = "c778c14e-6f1a-4f4f-9f11-100000000022";
        reviewFileMapper.insert(pending(firstFileId, "BMS-DRAFT-A.pcb", 8L, "company-draft-a"));
        reviewFileMapper.insert(pending(secondFileId, "BMS-DRAFT-B.sch", 13L, "company-draft-b"));
        String request = """
                {"reviewType":"PCB","taskName":"多文件草稿保存","projectName":"BMS","designName":"BMS-DRAFT","pcbType":"BMU","expectedCompletedDate":"2026-09-30","reviewRoles":["PCB"],"reviewerAssignments":[{"reviewRole":"PCB","reviewerEmployeeNos":["BMS003"]}],"files":[%d,%d]}
                """.formatted(reviewFileMapper.findByFileId("c778c14e-6f1a-4f4f-9f11-100000000021").getId(), reviewFileMapper.findByFileId("c778c14e-6f1a-4f4f-9f11-100000000022").getId());

        String response = mockMvc.perform(post("/tasks/submit").contentType(MediaType.APPLICATION_JSON).content(request)
                        .header("userId", "BMS010")
                        .header("userName", "测试用户"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("PCB_EXPERT_REVIEWING"))
                .andReturn().getResponse().getContentAsString();
        long taskId = ((Number) com.jayway.jsonpath.JsonPath.read(response, "$.data.id")).longValue();

        org.assertj.core.api.Assertions.assertThat(reviewFileMapper.findLatestByTaskId(taskId))
                .hasSize(2)
                .extracting(ReviewFileRecord::getFileId)
                .containsExactlyInAnyOrder(firstFileId, secondFileId);

        withdraw(taskId);
        mockMvc.perform(post("/tasks/submit").contentType(MediaType.APPLICATION_JSON).content(request)
                        .param("taskId", String.valueOf(taskId))
                        .header("userId", "BMS010")
                        .header("userName", "测试用户"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.id").value(taskId));

        org.assertj.core.api.Assertions.assertThat(reviewFileMapper.findLatestByTaskId(taskId))
                .hasSize(2)
                .extracting(ReviewFileRecord::getFileId)
                .containsExactlyInAnyOrder(firstFileId, secondFileId);
    }

    @Test
    void shouldCreateSubmitAndQueryTaskThroughRestApi() throws Exception {
        String taskRequest = """
                {"reviewType":"PCB","taskName":"REST-BMS PCB评审","projectNo":"PRJ-REST-001","projectName":"BMS","designName":"BMS-P1","pcbType":"BMU","reviewRoles":["PCB"],"reviewerAssignments":[{"reviewRole":"PCB","reviewerEmployeeNos":["BMS003"]}]}
                """;
        String createResponse = mockMvc.perform(post("/tasks/submit").contentType(MediaType.APPLICATION_JSON).content(withInitialFile(taskRequest))
                        .header("userId", "BMS010")
                        .header("userName", "测试用户"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("PCB_EXPERT_REVIEWING"))
                .andReturn().getResponse().getContentAsString();
        long taskId = ((Number) com.jayway.jsonpath.JsonPath.read(createResponse, "$.data.id")).longValue();

        withdraw(taskId);
        reviewFileMapper.insert(pending("c778c14e-6f1a-4f4f-9f11-100000000003", "BMS-P1.pcb", 8L, "company-p1"));
        String submitTaskRequest = """
                {"reviewType":"PCB","taskName":"REST-BMS PCB评审（已编辑）","projectNo":"PRJ-REST-002","projectName":"BMS","designName":"BMS-P1","pcbType":"BMU","reviewRoles":["PCB"],"reviewerAssignments":[{"reviewRole":"PCB","reviewerEmployeeNos":["BMS003"]}],"files":[%d]}
                """.formatted(reviewFileMapper.findByFileId("c778c14e-6f1a-4f4f-9f11-100000000003").getId());
        mockMvc.perform(post("/tasks/submit").contentType(MediaType.APPLICATION_JSON).content(submitTaskRequest)
                        .param("taskId", String.valueOf(taskId))
                        .header("userId", "BMS010")
                        .header("userName", "测试用户"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("PCB_EXPERT_REVIEWING"));

        mockMvc.perform(get("/tasks").param("taskName", "REST-BMS").param("projectNo", "REST-002").param("pageNum", "1").param("pageSize", "10")
                        .header("userId", "BMS010")
                        .header("userName", "测试用户"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.items[0].id").value(taskId))
                .andExpect(jsonPath("$.data.items[0].projectNo").value("PRJ-REST-002"));

        mockMvc.perform(get("/tasks").param("taskName", "REST-BMS").param("pageNum", "2").param("pageSize", "1")
                        .header("userId", "BMS010")
                        .header("userName", "测试用户"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.pageNum").value(2))
                .andExpect(jsonPath("$.data.items.length()").value(0));

        mockMvc.perform(get("/tasks/{taskId}", taskId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.id").value(taskId))
                .andExpect(jsonPath("$.data.taskName").value("REST-BMS PCB评审（已编辑）"))
                .andExpect(jsonPath("$.data.projectNo").value("PRJ-REST-002"))
                .andExpect(jsonPath("$.data.createdDate").isNotEmpty())
                .andExpect(jsonPath("$.data.createdTime").isNotEmpty());
    }

    @Test
    void shouldPreferDesignerNameFromRequestBodyOverRequestHeader() throws Exception {
        String taskRequest = """
                {"reviewType":"PCB","taskName":"设计者名称来源","projectName":"BMS","designerName":"设计师张三","designName":"BMS-P1","pcbType":"BMU","reviewRoles":["PCB"],"reviewerAssignments":[{"reviewRole":"PCB","reviewerEmployeeNos":["BMS003"]}]}
                """;
        mockMvc.perform(post("/tasks/submit").contentType(MediaType.APPLICATION_JSON).content(withInitialFile(taskRequest))
                        .header("userId", "BMS010")
                        .header("userName", "header-user-name"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.designerEmployeeNo").value("BMS010"))
                .andExpect(jsonPath("$.data.designerName").value("设计师张三"));
    }

    @Test
    void shouldUploadMultipleLatestFilesAndDeleteTaskDataOnlyForDesigner() throws Exception {
        String response = mockMvc.perform(post("/tasks/submit").contentType(MediaType.APPLICATION_JSON)
                        .content(withInitialFile("""
                                {"reviewType":"PCB","taskName":"批量文件任务","projectName":"BMS","designName":"BMS-P1",
                                 "pcbType":"BMU","reviewRoles":["PCB"],
                                 "reviewerAssignments":[{"reviewRole":"PCB","reviewerEmployeeNos":["BMS003"]}]}
                                """))
                        .header("userId", "BMS010").header("userName", "设计者"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        long taskId = ((Number) com.jayway.jsonpath.JsonPath.read(response, "$.data.id")).longValue();
        var first = new org.springframework.mock.web.MockMultipartFile("files", "A.pcb", "application/octet-stream", new byte[]{1});
        var second = new org.springframework.mock.web.MockMultipartFile("files", "B.pcb", "application/octet-stream", new byte[]{2});
        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart("/files/upload/batch")
                        .file(first).file(second).param("taskId", String.valueOf(taskId)).param("fileCategory", "PCB")
                        .header("userId", "BMS010"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.length()").value(2));
        org.assertj.core.api.Assertions.assertThat(reviewFileMapper.findLatestByTaskId(taskId))
                .extracting(ReviewFileRecord::getFileName).containsExactly("A.pcb", "B.pcb");

        mockMvc.perform(get("/tasks").param("taskId", String.valueOf(taskId))).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[0].designerAction").value("WITHDRAW"));
        jdbcTemplate.update("INSERT INTO review_opinion (id, task_id, review_role, opinion_type, severity, raised_by_employee_no, raised_by_name, opinion_status) "
                + "VALUES (10001, ?, 'PCB', 'REVIEW', 'GENERAL', 'BMS003', '专家', 'PENDING_REPLY')", taskId);
        jdbcTemplate.update("INSERT INTO task_flow_record (id, task_id, action_code, action_name, operate_employee_no) "
                + "VALUES (10001, ?, 'CREATE', '创建任务', 'BMS010')", taskId);
        jdbcTemplate.update("INSERT INTO review_submission (task_id, review_stage, review_role, reviewer_employee_no) VALUES (?, 'PCB_EXPERT_REVIEWING', 'PCB', 'BMS003')", taskId);
        mockMvc.perform(get("/tasks").param("taskId", String.valueOf(taskId))).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[0].designerAction").value("TERMINATE"));
        jdbcTemplate.update("UPDATE review_task SET task_status=? WHERE id=?", "FINISHED", taskId);
        mockMvc.perform(get("/tasks").param("taskId", String.valueOf(taskId))).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[0].designerAction").value("NONE"));

        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete("/tasks/{taskId}", taskId)
                        .header("userId", "BMS003")).andExpect(status().isForbidden());
        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete("/tasks/{taskId}", taskId)
                        .header("userId", "BMS010")).andExpect(status().isOk());
        for (String table : java.util.List.of("review_file", "review_opinion", "task_flow_record", "review_submission")) {
            org.assertj.core.api.Assertions.assertThat(jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM " + table + " WHERE task_id=? AND delete_status=0", Integer.class, taskId)).isZero();
            org.assertj.core.api.Assertions.assertThat(jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM " + table + " WHERE task_id=? AND delete_status=1", Integer.class, taskId)).isPositive();
        }
        org.assertj.core.api.Assertions.assertThat(jdbcTemplate.queryForObject(
                "SELECT delete_status FROM review_task WHERE id=?", Integer.class, taskId)).isEqualTo(1);
        mockMvc.perform(get("/tasks/{taskId}", taskId).header("userId", "BMS010")).andExpect(status().isNotFound());
    }

    private ReviewFileRecord pending(String fileId, String fileName, long fileSize, String resourcePath) {
        ReviewFileRecord record = new ReviewFileRecord();
        record.setId(reviewFileMapper.nextId()); record.setFileId(fileId); record.setTaskId(null); record.setFileCategory("PCB");
        record.setFileName(fileName); record.setFileFormat("pcb"); record.setLatest(true);
        record.setFileSize(fileSize); record.setMd5("test-md5-" + fileId); record.setResourcePath(resourcePath); record.setUploadedByEmployeeNo("BMS010");
        return record;
    }

    private String withInitialFile(String request) throws Exception {
        String fileId = java.util.UUID.randomUUID().toString();
        reviewFileMapper.insert(pending(fileId, "initial.pcb", 1L, "company-initial"));
        var json = new com.fasterxml.jackson.databind.ObjectMapper();
        var form = (com.fasterxml.jackson.databind.node.ObjectNode) json.readTree(request);
        form.putArray("files").add(reviewFileMapper.findByFileId(fileId).getId());
        return json.writeValueAsString(form);
    }

    private void withdraw(long taskId) throws Exception {
        mockMvc.perform(post("/tasks/{id}/workflow/withdraw", taskId).header("userId", "BMS010")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"编辑任务\"}"))
                .andExpect(status().isOk());
    }
}
