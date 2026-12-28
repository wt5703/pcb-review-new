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
    void completesWorkflowWithVersionChecksBothAttachmentsAndStageEmails() throws Exception {
        mvc.perform(post(ROOT).header("userId", "QUALITY").contentType("application/json").content(FORM))
                .andExpect(status().isForbidden());

        mvc.perform(post(ROOT).header("userId", "PLAN").contentType("application/json")
                        .content(FORM.replace("\"inventoryQuantity\":3", "\"inventoryQuantity\":3.5")))
                .andExpect(status().isBadRequest());

        long id = create();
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

        long rndVersion = detail.get("version").asLong();
        advance(id, "QUALITY", "RND_REVIEWING", rndVersion, null).andExpect(status().isForbidden());
        advance(id, "RND", "RND_REVIEWING", rndVersion, null).andExpect(status().isOk());
        advance(id, "RND", "RND_REVIEWING", rndVersion, null).andExpect(status().isConflict());
        advance(id, "MANAGER", "HARDWARE_MANAGER_REVIEWING", version(id), null).andExpect(status().isOk());
        advance(id, "PROCESS", "PROCESS_REVIEWING", version(id), null).andExpect(status().isOk());

        targets(id, "WAREHOUSE").andExpect(jsonPath("$.data.length()").value(0));
        advance(id, "WAREHOUSE", "WAREHOUSE_PROCESSING", version(id), "SCRAPPED").andExpect(status().isBadRequest());
        long attachment = upload(id, "OA_SCRAP_PROCESS");
        advance(id, "WAREHOUSE", "WAREHOUSE_PROCESSING", version(id), "SCRAPPED").andExpect(status().isBadRequest());
        upload(id, "MATERIAL_RETURN_SLIP");
        mvc.perform(get(ROOT + "/{id}/attachments/{attachmentId}", id, attachment).header("userId", "PLAN"))
                .andExpect(status().isOk()).andExpect(content().bytes(new byte[]{1, 2, 3}));
        advance(id, "WAREHOUSE", "WAREHOUSE_PROCESSING", version(id), "ISOLATED").andExpect(status().isOk());
        targets(id, "PLAN").andExpect(jsonPath("$.data.length()").value(0));
        advance(id, "QUALITY", "CREATOR_CONFIRMING", version(id), null).andExpect(status().isForbidden());
        advance(id, "PLAN", "CREATOR_CONFIRMING", version(id), null).andExpect(status().isOk());

        JsonNode finished = detail(id);
        assertThat(finished.at("/status/code").asText()).isEqualTo("FINISHED");
        assertThat(finished.at("/warehouseResult").asText()).isEqualTo("ISOLATED");
        assertThat(finished.at("/flowLogs/4/actionCode").asText()).isEqualTo("WAREHOUSE_SUBMIT");
        assertThat(finished.at("/flowLogs/5/actionCode").asText()).isEqualTo("FINISH");
        assertThat(finished.get("attachments").size()).isEqualTo(2);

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
        advance(id, "RND", "RND_REVIEWING", version(id), null).andExpect(status().isOk());
        targets(id, "MANAGER").andExpect(jsonPath("$.data[*].code")
                .value(org.hamcrest.Matchers.contains("RND_REVIEWING", "PENDING_INITIATION")));
        advance(id, "MANAGER", "HARDWARE_MANAGER_REVIEWING", version(id), null).andExpect(status().isOk());
        targets(id, "PROCESS").andExpect(jsonPath("$.data[*].code")
                .value(org.hamcrest.Matchers.contains("HARDWARE_MANAGER_REVIEWING", "RND_REVIEWING", "PENDING_INITIATION")));
        returnTo(id, "PROCESS", "PROCESS_REVIEWING", "CREATOR_CONFIRMING").andExpect(status().isConflict());
        returnTo(id, "PROCESS", "PROCESS_REVIEWING", "RND_REVIEWING").andExpect(status().isOk());
        returnTo(id, "RND", "RND_REVIEWING", "PENDING_INITIATION").andExpect(status().isOk());

        mvc.perform(put(ROOT + "/{id}", id).header("userId", "PLAN").param("version", "" + version(id))
                        .contentType("application/json").content(FORM.replace("A-11", "A-12")))
                .andExpect(status().isOk());
        advance(id, "PLAN", "PENDING_INITIATION", version(id), null).andExpect(status().isOk());
        JsonNode detail = detail(id);
        assertThat(detail.get("boardPosition").asText()).isEqualTo("A-12");
        assertThat(detail.at("/status/code").asText()).isEqualTo("RND_REVIEWING");
        assertThat(detail.at("/flowLogs/3/comment").asText()).isEqualTo("补充信息");
        assertThat(detail.at("/flowLogs/5/actionCode").asText()).isEqualTo("RESUBMIT");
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

    private ResultActions advance(long id, String user, String state, long version, String result) throws Exception {
        var command = new java.util.HashMap<String, Object>(Map.of("expectedStatus", state, "version", version));
        if (result != null) {
            command.put("result", result);
        }
        return mvc.perform(post(ROOT + "/{id}/workflow/transitions", id).header("userId", user)
                .contentType("application/json").content(json.writeValueAsBytes(command)));
    }

    private ResultActions returnTo(long id, String user, String state, String target) throws Exception {
        var command = Map.of("expectedStatus", state, "targetStatus", target, "version", version(id), "comment", "补充信息");
        return mvc.perform(post(ROOT + "/{id}/workflow/return", id).header("userId", user)
                .contentType("application/json").content(json.writeValueAsBytes(command)));
    }

    private long upload(long id, String type) throws Exception {
        MockMultipartFile file = new MockMultipartFile("file", type + ".pdf", "application/pdf", new byte[]{1, 2, 3});
        return json.readTree(mvc.perform(multipart(ROOT + "/{id}/attachments", id).file(file).param("type", type)
                .header("userId", "WAREHOUSE")).andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray())
                .at("/data/id").asLong();
    }
}
