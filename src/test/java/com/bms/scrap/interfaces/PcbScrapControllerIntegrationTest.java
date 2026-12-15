package com.bms.scrap.interfaces;

import com.bms.TestDatabase;
import com.bms.notification.domain.MailMessage;
import com.bms.notification.infrastructure.OutboxEventMapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@TestDatabase
@SpringBootTest
@AutoConfigureMockMvc
class PcbScrapControllerIntegrationTest {
    private static final String ROOT = "/pcb-scrap-tasks";
    private static final String MATERIAL = """
            {"materialNo":"PCB-001","boardPositionNo":"BP-11","scrapReason":"外观不良","stockQuantity":12,
             "storageLocation":"A-09","projectName":"测试项目","boardVersion":"V2","materialStatus":"冻结",
             "boardSupplier":"基板供应商","handlingMethod":"退料","scrapType":"质量报废"}
            """;

    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper json;
    @Autowired OutboxEventMapper outbox;

    @BeforeEach
    void registerWhitelist() throws Exception {
        mvc.perform(post("/reviewer-whitelists").header("userId", "BMS001").contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"roleEmployeeNos":[{"reviewRole":"PLANNING","employeeNos":["BMS010"]},
                                {"reviewRole":"RND","employeeNos":["BMS002"]},
                                {"reviewRole":"SCRAP_PROCESS","employeeNos":["BMS003"]},
                                {"reviewRole":"WAREHOUSE","employeeNos":["BMS006"]},
                                {"reviewRole":"QUALITY","employeeNos":["BMS007"]}]}
                                """))
                .andExpect(status().isOk());
        jdbc.update("UPDATE reviewer_whitelist SET roles='PCB-SCRAP-LEADER' WHERE employee_no='BMS011'");
    }

    @Test
    void completesTheScrapWorkflowAndNotifiesEachNextRoleWithLeaderCc() throws Exception {
        create("BMS004").andExpect(status().isForbidden());
        long id = createTask("BMS010");
        mvc.perform(get(ROOT).param("pendingOnly", "true").header("userId", "BMS002"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.items[0].actions[0]").value("APPROVE"));
        mvc.perform(get(ROOT + "/{id}", id).header("userId", "BMS004")).andExpect(status().isForbidden());
        review(id, "BMS001", 0, "APPROVE", "").andExpect(status().isForbidden());
        review(id, "BMS002", 0, "APPROVE", "").andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("PENDING_HARDWARE_MANAGER_REVIEW"));
        review(id, "BMS001", 1, "APPROVE", "").andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("PENDING_PROCESS_REVIEW"));
        review(id, "BMS005", 2, "APPROVE", "").andExpect(status().isForbidden());
        review(id, "BMS003", 2, "APPROVE", "").andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("PENDING_WAREHOUSE"));
        var slip = new MockMultipartFile("file", "退料单.pdf", "application/pdf", new byte[]{1, 2, 3});
        mvc.perform(multipart(ROOT + "/{id}/return-slip", id).file(slip).param("version", "3").header("userId", "BMS007"))
                .andExpect(status().isForbidden());
        mvc.perform(multipart(ROOT + "/{id}/return-slip", id).file(slip).param("version", "3").header("userId", "BMS006"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("PENDING_FINISH"))
                .andExpect(jsonPath("$.data.returnSlip.fileName").value("退料单.pdf"));
        mvc.perform(get(ROOT + "/{id}/return-slip", id).header("userId", "BMS010"))
                .andExpect(status().isOk()).andExpect(content().bytes(new byte[]{1, 2, 3}));
        finish(id, "BMS002").andExpect(status().isForbidden());
        finish(id, "BMS010").andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("FINISHED"))
                .andExpect(jsonPath("$.data.flowRecords.length()").value(6));

        var payloads = outbox.findByAggregate("PCB_SCRAP_TASK", id);
        assertThat(payloads).hasSize(5);
        var expectedTo = List.of(List.of("liu.manhong"), List.of("leader"), List.of("wang.tengfei"),
                List.of("li.shaocai", "li.yang"), List.of("wang.shike"));
        for (int index = 0; index < payloads.size(); index++) {
            var message = json.readValue(payloads.get(index).getPayload(), MailMessage.class);
            assertThat(message.recipients()).extracting(MailMessage.MailRecipient::email)
                    .containsExactlyInAnyOrderElementsOf(expectedTo.get(index).stream().map(name -> name + "@bms.example.com").toList());
            assertThat(message.carbonCopies()).extracting(MailMessage.MailRecipient::email)
                    .containsExactly("guo.zhe@bms.example.com");
        }
    }

    @Test
    void recordsReturnReasonAllowsOnlyCreatorToResubmitAndRejectsStaleReviews() throws Exception {
        long id = createTask("BMS002");
        review(id, "BMS002", 0, "APPROVE", "").andExpect(status().isOk());
        review(id, "BMS001", 1, "RETURN", "  ").andExpect(status().isBadRequest());
        review(id, "BMS001", 1, "RETURN", "请核对数量").andExpect(status().isOk())
                .andExpect(jsonPath("$.data.statusName").value("已退回"))
                .andExpect(jsonPath("$.data.flowRecords[2].comment").value("请核对数量"));
        var request = "{\"version\":2,\"material\":" + MATERIAL.replace("\"stockQuantity\":12", "\"stockQuantity\":18") + "}";
        mvc.perform(post(ROOT + "/{id}/resubmit", id).header("userId", "BMS002")
                        .contentType(MediaType.APPLICATION_JSON).content(request.replace("\"stockQuantity\":18", "\"stockQuantity\":-1")))
                .andExpect(status().isBadRequest());
        mvc.perform(post(ROOT + "/{id}/resubmit", id).header("userId", "BMS010")
                        .contentType(MediaType.APPLICATION_JSON).content(request)).andExpect(status().isForbidden());
        mvc.perform(post(ROOT + "/{id}/resubmit", id).header("userId", "BMS002")
                        .contentType(MediaType.APPLICATION_JSON).content(request)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("PENDING_RND_REVIEW"))
                .andExpect(jsonPath("$.data.material.stockQuantity").value(18));
        review(id, "BMS002", 0, "APPROVE", "").andExpect(status().isConflict());
        assertThat(outbox.findByAggregate("PCB_SCRAP_TASK", id)).hasSize(4);
    }

    @Test
    void rejectsNegativeStockQuantityWhenCreatingATask() throws Exception {
        mvc.perform(post(ROOT).header("userId", "BMS002").contentType(MediaType.APPLICATION_JSON)
                        .content(MATERIAL.replace("\"stockQuantity\":12", "\"stockQuantity\":-1")))
                .andExpect(status().isBadRequest());
    }

    private ResultActions create(String actor) throws Exception {
        return mvc.perform(post(ROOT).header("userId", actor).contentType(MediaType.APPLICATION_JSON).content(MATERIAL));
    }

    private long createTask(String actor) throws Exception {
        String response = create(actor).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("PENDING_RND_REVIEW"))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        return json.readTree(response).path("data").path("id").asLong();
    }

    private ResultActions review(long id, String actor, int version, String decision, String comment) throws Exception {
        return mvc.perform(post(ROOT + "/{id}/review", id).header("userId", actor).contentType(MediaType.APPLICATION_JSON)
                .content(json.createObjectNode().put("version", version).put("decision", decision).put("comment", comment).toString()));
    }

    private ResultActions finish(long id, String actor) throws Exception {
        return mvc.perform(post(ROOT + "/{id}/finish", id).header("userId", actor)
                .contentType(MediaType.APPLICATION_JSON).content("{\"version\":4}"));
    }
}
