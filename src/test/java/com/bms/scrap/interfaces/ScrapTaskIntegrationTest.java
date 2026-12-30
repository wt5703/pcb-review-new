package com.bms.scrap.interfaces;

import com.bms.TestDatabase;
import com.bms.identity.infrastructure.UserCenterDictionaryClient;
import com.bms.notification.domain.MailMessage;
import com.bms.notification.infrastructure.OutboxEventMapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = "review-mail.enabled=true")
@TestDatabase
@AutoConfigureMockMvc
class ScrapTaskIntegrationTest {
    private static final String ROOT = "/scrap-tasks";
    private static final String FORM = """
            {"pcbName":"控制板","boardPosition":"A-11","scrapReason":"<p>损坏</p>","inventoryQuantity":3,
             "storageLocation":"W01","projectNo":"SCRAP-001","projectName":"电池项目","substrateVersion":"V2",
             "statusCode":"PENDING_INITIATION","substrateSupplier":"PCB供应商","processingMethodCode":"METHOD",
             "pcbType":"BMU"}
            """;

    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper json;
    @Autowired OutboxEventMapper outbox;
    @MockBean UserCenterDictionaryClient dictionary;

    @BeforeEach
    void seedWhitelist() {
        person("PLAN", "", "PLANNING");
        person("RND", "", "RND");
        person("MANAGER", "HARDWARE-MANAGER", null);
        person("PROCESS", "", "SCRAP_PROCESS");
        person("WAREHOUSE", "", "WAREHOUSE");
        person("QUALITY", "", "QUALITY");
        person("LEADER", "PLAIN-USER, SCRAP-BUSINESS-LEADER", null);
        when(dictionary.findName("PCB-SCRAP-STATUS", "RND_REVIEWING")).thenReturn("研发待审");
        when(dictionary.findName("PCB-SCRAP-PROCESSING-METHOD", "METHOD")).thenReturn("线下处理");
    }

    @Test
    void completesWorkflowUsingServerStateAndUnifiedFileEndpoints() throws Exception {
        mvc.perform(post(ROOT).header("userId", "QUALITY").contentType("application/json").content(FORM))
                .andExpect(status().isForbidden());

        mvc.perform(post(ROOT).header("userId", "PLAN").contentType("application/json")
                        .content(FORM.replace("\"inventoryQuantity\":3", "\"inventoryQuantity\":3.5")))
                .andExpect(status().isBadRequest());

        long id = create();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM review_task", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM scrap_task WHERE id=?", Integer.class, id)).isEqualTo(1);
        JsonNode detail = detail(id);
        assertThat(detail.at("/status/name").asText()).isEqualTo("研发待审");
        assertThat(detail.at("/processingMethod/code").asText()).isEqualTo("METHOD");
        assertThat(detail.at("/processingMethod/name").asText()).isEqualTo("线下处理");
        assertThat(detail.at("/scrapReason").asText()).isEqualTo("<p>损坏</p>");
        assertThat(detail.at("/inventoryQuantity").asInt()).isEqualTo(3);
        assertThat(detail.at("/flowLogs/0/nextOperatorEmployeeNos/0").asText()).isEqualTo("RND");

        mvc.perform(get(ROOT).header("userId", "PLAN").param("projectNo", "SCRAP")
                        .param("projectName", "电池").param("statuses", "RND_REVIEWING", "FINISHED"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.total").value(1));
        mvc.perform(get(ROOT).header("userId", "PLAN").param("statuses", "FINISHED"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.total").value(0));
        mvc.perform(get("/tasks/{id}", id).header("userId", "PLAN")).andExpect(status().isNotFound());

        advance(id, "QUALITY", null).andExpect(status().isForbidden());
        advance(id, "RND", null).andExpect(status().isOk());
        // 重复操作按数据库最新节点重新校验身份，不能沿用前一节点的权限继续推进。
        advance(id, "RND", null).andExpect(status().isForbidden());
        advance(id, "MANAGER", null).andExpect(status().isOk());
        advance(id, "PROCESS", null).andExpect(status().isOk());

        targets(id, "WAREHOUSE").andExpect(jsonPath("$.data.length()").value(0));
        advance(id, "WAREHOUSE", "SCRAPPED").andExpect(status().isBadRequest());
        String attachment = upload(id, "OA_SCRAP_PROCESS");
        advance(id, "WAREHOUSE", "SCRAPPED").andExpect(status().isBadRequest());
        upload(id, "MATERIAL_RETURN_SLIP");
        mvc.perform(get("/files/download").param("fileId", attachment).header("userId", "PLAN"))
                .andExpect(status().isOk()).andExpect(content().bytes(new byte[]{1, 2, 3}));
        mvc.perform(get("/files/latest").param("taskId", "" + id).param("fileCategory", "OA_SCRAP_PROCESS")
                        .header("userId", "PLAN"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data[0].fileId").value(attachment));
        advance(id, "WAREHOUSE", "ISOLATED").andExpect(status().isOk());
        targets(id, "PLAN").andExpect(jsonPath("$.data.length()").value(0));
        advance(id, "QUALITY", null).andExpect(status().isForbidden());
        advance(id, "PLAN", null).andExpect(status().isOk());

        JsonNode finished = detail(id);
        assertThat(finished.at("/status/code").asText()).isEqualTo("FINISHED");
        assertThat(finished.at("/warehouseResult").asText()).isEqualTo("ISOLATED");
        assertThat(finished.at("/flowLogs/4/actionCode").asText()).isEqualTo("WAREHOUSE_SUBMIT");
        assertThat(finished.at("/flowLogs/5/actionCode").asText()).isEqualTo("FINISH");
        assertThat(finished.get("attachments").size()).isEqualTo(2);
        assertThat(finished.at("/attachments/0/fileId").asText()).isEqualTo(attachment);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM review_file WHERE task_id=? AND file_category IN ('OA_SCRAP_PROCESS','MATERIAL_RETURN_SLIP')", Integer.class, id)).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT md5 FROM review_file WHERE file_id=?", String.class, attachment)).hasSize(32);
        advance(id, "PLAN", null).andExpect(status().isConflict());

        var mails = outbox.findByAggregate("PCB_SCRAP", id);
        assertThat(mails).hasSize(6);
        List<List<String>> recipients = new java.util.ArrayList<>();
        for (var mail : mails) {
            recipients.add(json.readValue(mail.getPayload(), MailMessage.class).recipients().stream()
                    .map(MailMessage.MailRecipient::email).toList());
        }
        assertThat(recipients).containsExactly(
                List.of("RND@example.com"), List.of("leader@bms.example.com", "MANAGER@example.com"), List.of("PROCESS@example.com"),
                List.of("QUALITY@example.com", "WAREHOUSE@example.com"), List.of("PLAN@example.com"),
                List.of("PLAN@example.com"));
        assertThat(json.readValue(mails.get(5).getPayload(), MailMessage.class).carbonCopies())
                .extracting(MailMessage.MailRecipient::email).containsExactly("LEADER@example.com");
    }

    @Test
    void returnsOnlyToAllowedNodesAndPreservesLogsWhenCreatorEditsAndResubmits() throws Exception {
        long id = create();
        targets(id, "RND").andExpect(jsonPath("$.data[*].code").value(org.hamcrest.Matchers.contains("PENDING_INITIATION")));
        advance(id, "RND", null).andExpect(status().isOk());
        targets(id, "MANAGER").andExpect(jsonPath("$.data[*].code")
                .value(org.hamcrest.Matchers.contains("RND_REVIEWING", "PENDING_INITIATION")));
        advance(id, "MANAGER", null).andExpect(status().isOk());
        targets(id, "PROCESS").andExpect(jsonPath("$.data[*].code")
                .value(org.hamcrest.Matchers.contains("HARDWARE_MANAGER_REVIEWING", "RND_REVIEWING", "PENDING_INITIATION")));
        returnTo(id, "PROCESS", "CREATOR_CONFIRMING").andExpect(status().isConflict());
        returnTo(id, "QUALITY", "RND_REVIEWING").andExpect(status().isForbidden());
        returnTo(id, "PROCESS", "RND_REVIEWING").andExpect(status().isOk());
        returnTo(id, "RND", "PENDING_INITIATION").andExpect(status().isOk());

        mvc.perform(put(ROOT + "/{id}", id).header("userId", "PLAN").param("version", "" + version(id))
                        .contentType("application/json").content(FORM.replace("A-11", "A-12")))
                .andExpect(status().isOk());
        advance(id, "PLAN", null).andExpect(status().isOk());
        JsonNode detail = detail(id);
        assertThat(detail.get("boardPosition").asText()).isEqualTo("A-12");
        assertThat(detail.at("/status/code").asText()).isEqualTo("RND_REVIEWING");
        assertThat(detail.at("/flowLogs/3/comment").asText()).isEqualTo("补充信息");
        assertThat(detail.at("/flowLogs/5/actionCode").asText()).isEqualTo("RESUBMIT");
    }

    @Test
    void enforcesWarehouseUploadRulesAndRechecksCancelledAttachments() throws Exception {
        long id = create();
        MockMultipartFile file = new MockMultipartFile("file", "OA流程.pdf", "application/pdf", new byte[]{1, 2, 3});
        mvc.perform(multipart("/files/upload").file(file).param("taskId", "" + id)
                        .param("fileCategory", "OA_SCRAP_PROCESS").header("userId", "WAREHOUSE"))
                .andExpect(status().isConflict());
        mvc.perform(multipart("/files/upload").file(file).param("fileCategory", "OA_SCRAP_PROCESS")
                        .header("userId", "WAREHOUSE"))
                .andExpect(status().isBadRequest());
        advance(id, "RND", "SCRAPPED").andExpect(status().isBadRequest());
        advance(id, "RND", null).andExpect(status().isOk());
        advance(id, "MANAGER", null).andExpect(status().isOk());
        advance(id, "PROCESS", null).andExpect(status().isOk());
        mvc.perform(multipart("/files/upload").file(file).param("taskId", "" + id)
                        .param("fileCategory", "OA_SCRAP_PROCESS").header("userId", "PLAN"))
                .andExpect(status().isForbidden());

        String oa = upload(id, "OA_SCRAP_PROCESS");
        MockMultipartFile slip = new MockMultipartFile("files", "退料单.pdf", "application/pdf", new byte[]{4, 5});
        mvc.perform(multipart("/files/upload/batch").file(slip).param("taskId", "" + id)
                        .param("fileCategory", "MATERIAL_RETURN_SLIP").header("userId", "WAREHOUSE"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data[0].fileId").isNotEmpty());
        advance(id, "WAREHOUSE", null).andExpect(status().isBadRequest());
        mvc.perform(delete("/files").param("taskId", "" + id).param("fileId", oa).header("userId", "WAREHOUSE"))
                .andExpect(status().isOk());
        mvc.perform(get("/files/download").param("fileId", oa).header("userId", "PLAN"))
                .andExpect(status().isNotFound());
        assertThat(detail(id).get("attachments").size()).isEqualTo(1);
        advance(id, "WAREHOUSE", "NORMAL_USE").andExpect(status().isBadRequest());
        upload(id, "OA_SCRAP_PROCESS");
        advance(id, "WAREHOUSE", "NORMAL_USE").andExpect(status().isOk());
    }

    @Test
    void myTasksFollowCurrentWorkflowStageAndDisappearAfterFinishing() throws Exception {
        person("PLAN2", "", "PLANNING");
        long id = create();
        myTasks("RND").andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.items[0].id").value(id))
                .andExpect(jsonPath("$.data.items[0].status.name").value("研发待审"));
        myTasks("PLAN").andExpect(jsonPath("$.data.total").value(0));
        myTasks("MANAGER").andExpect(jsonPath("$.data.total").value(0));
        myTasks("PROCESS").andExpect(jsonPath("$.data.total").value(0));
        myTasks("WAREHOUSE").andExpect(jsonPath("$.data.total").value(0));

        advance(id, "RND", null).andExpect(status().isOk());
        myTasks("RND").andExpect(jsonPath("$.data.total").value(0));
        myTasks("MANAGER").andExpect(jsonPath("$.data.items[0].id").value(id));
        advance(id, "MANAGER", null).andExpect(status().isOk());
        myTasks("MANAGER").andExpect(jsonPath("$.data.total").value(0));
        myTasks("PROCESS").andExpect(jsonPath("$.data.items[0].id").value(id));
        advance(id, "PROCESS", null).andExpect(status().isOk());
        myTasks("PROCESS").andExpect(jsonPath("$.data.total").value(0));
        myTasks("WAREHOUSE").andExpect(jsonPath("$.data.items[0].id").value(id));
        myTasks("QUALITY").andExpect(jsonPath("$.data.total").value(0));

        upload(id, "OA_SCRAP_PROCESS");
        upload(id, "MATERIAL_RETURN_SLIP");
        advance(id, "WAREHOUSE", "SCRAPPED").andExpect(status().isOk());
        myTasks("WAREHOUSE").andExpect(jsonPath("$.data.total").value(0));
        myTasks("PLAN").andExpect(jsonPath("$.data.items[0].id").value(id));
        myTasks("PLAN2").andExpect(jsonPath("$.data.total").value(0));
        advance(id, "PLAN", null).andExpect(status().isOk());
        myTasks("PLAN").andExpect(jsonPath("$.data.total").value(0));
        mvc.perform(get(ROOT + "/my").header("userId", "PLAN").param("statuses", "FINISHED"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.items").isEmpty());
    }

    @Test
    void returnedTasksBelongOnlyToTheCreatorUntilResubmitted() throws Exception {
        person("PLAN2", "", "PLANNING");
        long id = create();
        returnTo(id, "RND", "PENDING_INITIATION").andExpect(status().isOk());

        myTasks("PLAN").andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.items[0].status.code").value("PENDING_INITIATION"));
        myTasks("PLAN2").andExpect(jsonPath("$.data.total").value(0));
        myTasks("RND").andExpect(jsonPath("$.data.total").value(0));
        advance(id, "PLAN", null).andExpect(status().isOk());
        myTasks("PLAN").andExpect(jsonPath("$.data.total").value(0));
        myTasks("RND").andExpect(jsonPath("$.data.items[0].id").value(id));
    }

    @Test
    void myTasksUseDatabaseFilteringSortingAndPaginationAndExcludeDeletedRows() throws Exception {
        long first = create();
        long second = create();
        long third = create();
        long deleted = create();
        long finished = create();
        jdbc.update("UPDATE scrap_task SET project_no='P-001',project_name='项目甲' WHERE id=?", first);
        jdbc.update("UPDATE scrap_task SET project_no='P-002',project_name='项目甲' WHERE id=?", second);
        jdbc.update("UPDATE scrap_task SET project_no='P-003',project_name='项目乙' WHERE id=?", third);
        jdbc.update("UPDATE scrap_task SET delete_status=1 WHERE id=?", deleted);
        jdbc.update("UPDATE scrap_task SET task_status='FINISHED' WHERE id=?", finished);

        mvc.perform(get(ROOT + "/my").header("userId", "RND").param("pageSize", "2"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.total").value(3)).andExpect(jsonPath("$.data.pageNum").value(1))
                .andExpect(jsonPath("$.data.pageSize").value(2)).andExpect(jsonPath("$.data.items.length()").value(2))
                .andExpect(jsonPath("$.data.items[0].id").value(third)).andExpect(jsonPath("$.data.items[1].id").value(second));
        mvc.perform(get(ROOT + "/my").header("userId", "RND").param("pageNum", "2").param("pageSize", "2"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.total").value(3))
                .andExpect(jsonPath("$.data.items.length()").value(1)).andExpect(jsonPath("$.data.items[0].id").value(first));
        mvc.perform(get(ROOT + "/my").header("userId", "RND").param("pageNum", "3").param("pageSize", "2"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.total").value(3)).andExpect(jsonPath("$.data.items").isEmpty());
        mvc.perform(get(ROOT + "/my").header("userId", "RND").param("projectNo", "P-00").param("projectName", "甲")
                        .param("statuses", "RND_REVIEWING", "PROCESS_REVIEWING").param("pageSize", "1"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.total").value(2))
                .andExpect(jsonPath("$.data.items.length()").value(1)).andExpect(jsonPath("$.data.items[0].id").value(second));
        myTasks("UNKNOWN").andExpect(jsonPath("$.data.total").value(0)).andExpect(jsonPath("$.data.items").isEmpty());
        myTasks("RND").andExpect(jsonPath("$.data.pageSize").value(20));
        mvc.perform(get(ROOT + "/my").header("userId", "RND").param("pageNum", "0")).andExpect(status().isBadRequest());
        mvc.perform(get(ROOT + "/my").header("userId", "RND").param("pageSize", "101")).andExpect(status().isBadRequest());
        mvc.perform(get(ROOT + "/my").header("userId", " ")).andExpect(status().isBadRequest());
    }

    @Test
    void myTasksUseCurrentValidRolesAndReturnAUnionWithoutDuplicates() throws Exception {
        person("MULTI", "HARDWARE-MANAGER", "RND");
        jdbc.update("INSERT INTO reviewer_whitelist_role (employee_no,review_role,created_by_employee_no) VALUES "
                + "('MULTI','SCRAP_PROCESS','MULTI'),('MULTI','WAREHOUSE','MULTI')");
        long rnd = create();
        long manager = create();
        advance(manager, "RND", null).andExpect(status().isOk());
        long process = create();
        advance(process, "RND", null).andExpect(status().isOk());
        advance(process, "MANAGER", null).andExpect(status().isOk());
        long warehouse = create();
        advance(warehouse, "RND", null).andExpect(status().isOk());
        advance(warehouse, "MANAGER", null).andExpect(status().isOk());
        advance(warehouse, "PROCESS", null).andExpect(status().isOk());
        // 处理人快照过时不影响当前有效角色；待办与实际节点操作权限保持一致。
        jdbc.update("UPDATE scrap_task SET assigned_employee_nos='OLD_EMPLOYEE' WHERE id=?", rnd);
        myTasks("MULTI").andExpect(jsonPath("$.data.total").value(4))
                .andExpect(jsonPath("$.data.items[*].id").value(org.hamcrest.Matchers.contains(
                        (int) warehouse, (int) process, (int) manager, (int) rnd)));
        jdbc.update("UPDATE reviewer_whitelist_role SET delete_status=1 WHERE employee_no='MULTI' AND review_role='RND'");
        myTasks("MULTI").andExpect(jsonPath("$.data.total").value(3));
        jdbc.update("UPDATE reviewer_whitelist SET roles='' WHERE employee_no='MULTI'");
        myTasks("MULTI").andExpect(jsonPath("$.data.total").value(2));
        jdbc.update("UPDATE reviewer_whitelist SET delete_status=1 WHERE employee_no='MULTI'");
        myTasks("MULTI").andExpect(jsonPath("$.data.total").value(0));
    }

    @Test
    void documentsScrapFieldsAndRemovesStateVersionAndDedicatedFileRoutes() throws Exception {
        JsonNode api = json.readTree(mvc.perform(get("/openapi.json")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsByteArray());
        JsonNode schemas = api.at("/components/schemas");
        assertThat(schemas.at("/Advance/properties").has("expectedStatus")).isFalse();
        assertThat(schemas.at("/Advance/properties").has("version")).isFalse();
        assertThat(schemas.at("/ReturnRequest/properties").has("expectedStatus")).isFalse();
        assertThat(schemas.at("/ReturnRequest/properties").has("version")).isFalse();
        assertThat(schemas.at("/ReturnRequest/properties/targetStatus").isMissingNode()).isFalse();
        schemas.at("/Form/properties").forEach(field -> assertThat(field.path("description").asText()).isNotBlank());
        assertThat(api.at("/paths").has(ROOT + "/{taskId}/attachments")).isFalse();
        assertThat(api.at("/paths").has(ROOT + "/{taskId}/attachments/{attachmentId}")).isFalse();
        assertThat(schemas.at("/FileCategory/enum").toString()).contains("OA_SCRAP_PROCESS", "MATERIAL_RETURN_SLIP");
        assertThat(api.at("/paths").path(ROOT).at("/get/description").asText())
                .contains("PENDING_INITIATION", "待发起", "FINISHED", "已结束", "<br/>");
        assertThat(api.at("/paths").path(ROOT + "/my").path("get").path("summary").asText()).isEqualTo("分页查询我的报废待办任务");
    }

    @Test
    void reviewAndScrapTasksWithTheSameIdKeepTheirDataAndNotificationsIndependent() throws Exception {
        long id = create();
        jdbc.update("INSERT INTO review_task (id,review_type,task_name,project_name,designer_employee_no,design_name,task_status,initial_file_ids,version) "
                + "VALUES (?,'PCB','评审任务','评审项目','PLAN','PCB','DRAFT','',0)", id);
        var scrapMail = outbox.findByAggregate("PCB_SCRAP", id).get(0);
        jdbc.update("INSERT INTO notification_send_record (outbox_event_id,task_id,event_type,template_code,delivery_status) "
                + "VALUES (?,?,'PCB_SCRAP_RND_REVIEWING','PCB_SCRAP_RND_REVIEWING','SUCCESS')", scrapMail.getId(), id);

        mvc.perform(get("/tasks/{id}", id)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.taskName").value("评审任务"));
        assertThat(detail(id).path("pcbName").asText()).isEqualTo("控制板");
        advance(id, "RND", null).andExpect(status().isOk());
        assertThat(jdbc.queryForObject("SELECT task_status FROM review_task WHERE id=?", String.class, id)).isEqualTo("DRAFT");
        advance(id, "MANAGER", null).andExpect(status().isOk());
        advance(id, "PROCESS", null).andExpect(status().isOk());
        String scrapFile = upload(id, "OA_SCRAP_PROCESS");
        var reviewUpload = mvc.perform(multipart("/files/upload")
                        .file(new MockMultipartFile("file", "评审文件.pcb", "application/octet-stream", new byte[]{7, 8}))
                        .param("taskId", "" + id).param("fileCategory", "PCB").header("userId", "PLAN"))
                .andExpect(status().isOk()).andReturn();
        String reviewFile = json.readTree(reviewUpload.getResponse().getContentAsByteArray()).at("/data/fileId").asText();
        mvc.perform(multipart("/files/upload/grouped")
                        .file(new MockMultipartFile("OA_SCRAP_PROCESS", "绕过权限.pdf", "application/pdf", new byte[]{1}))
                        .param("taskId", "" + id).param("fileCategories", "OA_SCRAP_PROCESS").header("userId", "PLAN"))
                .andExpect(status().isBadRequest());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM review_file WHERE task_id=? AND delete_status=0", Integer.class, id)).isEqualTo(2);
        assertThat(detail(id).get("attachments")).hasSize(1);
        assertThat(detail(id).at("/attachments/0/fileId").asText()).isEqualTo(scrapFile);
        mvc.perform(get("/tasks/{id}", id)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.files.length()").value(1))
                .andExpect(jsonPath("$.data.files[0].fileId").value(reviewFile));
        mvc.perform(get("/tasks/{id}/files/latest", id).header("userId", "PLAN"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.PCB.length()").value(1))
                .andExpect(jsonPath("$.data.OA_SCRAP_PROCESS").doesNotExist());
        mvc.perform(delete("/files").param("taskId", "" + id).param("fileId", scrapFile).header("userId", "PLAN"))
                .andExpect(status().isForbidden());
        mvc.perform(delete("/files").param("taskId", "" + id).param("fileId", reviewFile).header("userId", "WAREHOUSE"))
                .andExpect(status().isForbidden());

        mvc.perform(delete("/tasks/{id}", id).header("userId", "PLAN")).andExpect(status().isOk());
        assertThat(detail(id).at("/status/code").asText()).isEqualTo("WAREHOUSE_PROCESSING");
        assertThat(outbox.findByAggregate("PCB_SCRAP", id)).hasSize(4);
        assertThat(jdbc.queryForObject("SELECT delete_status FROM notification_send_record WHERE outbox_event_id=?", Integer.class, scrapMail.getId())).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM scrap_task_flow_record WHERE task_id=?", Integer.class, id)).isEqualTo(4);
        mvc.perform(get("/files/download").param("fileId", scrapFile).header("userId", "PLAN"))
                .andExpect(status().isOk()).andExpect(content().bytes(new byte[]{1, 2, 3}));
        assertThat(jdbc.queryForObject("SELECT delete_status FROM review_file WHERE file_id=?", Integer.class, scrapFile)).isZero();
        assertThat(jdbc.queryForObject("SELECT delete_status FROM review_file WHERE file_id=?", Integer.class, reviewFile)).isEqualTo(1);
    }

    private void person(String id, String systemRoles, String role) {
        jdbc.update("INSERT INTO reviewer_whitelist (employee_no,display_name,email,roles,created_by_employee_no) "
                + "VALUES (?,?,?,?,?)", id, id, id + "@example.com", systemRoles, id);
        if (role != null) {
            jdbc.update("INSERT INTO reviewer_whitelist_role (employee_no,review_role,created_by_employee_no) "
                    + "VALUES (?,?,?)", id, role, id);
        }
    }

    private long create() throws Exception {
        return json.readTree(mvc.perform(post(ROOT).header("userId", "PLAN").contentType("application/json")
                .content(FORM)).andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray())
                .at("/data/id").asLong();
    }

    private JsonNode detail(long id) throws Exception {
        return json.readTree(mvc.perform(get(ROOT + "/{id}", id).header("userId", "PLAN")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsByteArray()).get("data");
    }

    private long version(long id) throws Exception {
        return detail(id).get("version").asLong();
    }

    private ResultActions targets(long id, String user) throws Exception {
        return mvc.perform(get(ROOT + "/{id}/workflow/return-targets", id).header("userId", user))
                .andExpect(status().isOk());
    }

    private ResultActions myTasks(String user) throws Exception {
        return mvc.perform(get(ROOT + "/my").header("userId", user)).andExpect(status().isOk());
    }

    private ResultActions advance(long id, String user, String result) throws Exception {
        var command = new java.util.HashMap<String, Object>();
        if (result != null) {
            command.put("result", result);
        }
        return mvc.perform(post(ROOT + "/{id}/workflow/transitions", id).header("userId", user)
                .contentType("application/json").content(json.writeValueAsBytes(command)));
    }

    private ResultActions returnTo(long id, String user, String target) throws Exception {
        var command = Map.of("targetStatus", target, "comment", "补充信息");
        return mvc.perform(post(ROOT + "/{id}/workflow/return", id).header("userId", user)
                .contentType("application/json").content(json.writeValueAsBytes(command)));
    }

    private String upload(long id, String type) throws Exception {
        MockMultipartFile file = new MockMultipartFile("file", type + ".pdf", "application/pdf", new byte[]{1, 2, 3});
        return json.readTree(mvc.perform(multipart("/files/upload").file(file).param("taskId", "" + id).param("fileCategory", type)
                .header("userId", "WAREHOUSE")).andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray())
                .at("/data/fileId").asText();
    }
}
