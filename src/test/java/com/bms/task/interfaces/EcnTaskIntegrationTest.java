package com.bms.task.interfaces;

import com.bms.file.infrastructure.ReviewFileMapper;
import com.bms.file.infrastructure.ReviewFileRecord;
import com.bms.identity.infrastructure.UserCenterFeignClient;
import com.bms.notification.domain.MailMessage;
import com.bms.notification.infrastructure.OutboxEventMapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@com.bms.TestDatabase
@AutoConfigureMockMvc
class EcnTaskIntegrationTest {
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate jdbc;
    @Autowired ReviewFileMapper files;
    @Autowired OutboxEventMapper outbox;
    @MockBean UserCenterFeignClient userCenter;

    @Test
    void taskDetailReturnsDictionaryNamesAlongsideStoredCodes() throws Exception {
        when(userCenter.queryDictCode("LEAPENERGY_PCB", "PCB-DESIGN-TYPE", "BMU"))
                .thenReturn(new UserCenterFeignClient.RestResult(0, new UserCenterFeignClient.DictEntry("BMU板")));
        when(userCenter.queryDictCode("LEAPENERGY_PCB", "PCB-CHANGE-REASON", "DESIGN_CHANGE"))
                .thenReturn(new UserCenterFeignClient.RestResult(0, new UserCenterFeignClient.DictEntry("设计变更")));
        long taskId = save("submit", request("PCB").put("changeReason", "DESIGN_CHANGE"));

        mvc.perform(get("/tasks/{id}", taskId)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.pcbType").value("BMU"))
                .andExpect(jsonPath("$.data.pcbTypeName").value("BMU板"))
                .andExpect(jsonPath("$.data.changeReason").value("DESIGN_CHANGE"))
                .andExpect(jsonPath("$.data.changeReasonName").value("设计变更"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"PCB", "SCHEMATIC"})
    void ecnUsesSelectedWorkflowForCreationQueriesFilesTemplatesMailAndTransitions(String flow) throws Exception {
        ObjectNode request = request(flow);
        long taskId = save("submit", request);
        String expectedStatus = flow.equals("PCB") ? "PCB_EXPERT_REVIEWING" : "MUTUAL_CHECK_PENDING_ASSIGNMENT";
        String operator = flow.equals("PCB") ? "BMS003" : "BMS001";
        mvc.perform(get("/tasks/{id}", taskId)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.reviewType").value("ECN"))
                .andExpect(jsonPath("$.data.ecnReviewType").value(flow))
                .andExpect(jsonPath("$.data.changeReason").value("测试变更原因"))
                .andExpect(jsonPath("$.data.status").value(expectedStatus));
        mvc.perform(get("/tasks").param("reviewType", "ECN")).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[0].id").value(taskId))
                .andExpect(jsonPath("$.data.items[0].ecnReviewType").value(flow))
                .andExpect(jsonPath("$.data.items[0].designerAction").value("WITHDRAW"));
        mvc.perform(get("/tasks").param("reviewType", flow)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(0));
        mvc.perform(get("/tasks/my").header("userId", operator).param("reviewType", "ECN"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.items[0].id").value(taskId))
                .andExpect(jsonPath("$.data.items[0].reviewType").value("ECN"))
                .andExpect(jsonPath("$.data.items[0].ecnReviewType").value(flow));
        assertThat(files.findLatestByTaskId(taskId)).singleElement()
                .extracting(ReviewFileRecord::getFileCategory).isEqualTo((flow.equals("PCB") ? "PCB" : "HARDWARE"));
        MailMessage mail = mail(taskId);
        assertThat(mail.notificationType()).isEqualTo(flow + "_TASK_CREATED");
        assertThat(mail.subject()).isEqualTo("ECN测试任务");

        // 两套模板同时存在时，ECN 必须选择具体流程对应的三级模板。
        long templateId = 9100;
        for (String type : List.of("PCB", "SCHEMATIC")) {
            jdbc.update("INSERT INTO check_item_template(id,review_type,item_name) VALUES (?,?,?)", templateId, type, type + "顶级模板");
            jdbc.update("INSERT INTO check_item_template(id,review_type,parent_id,item_name) VALUES (?,?,?,?)", templateId + 1, type, templateId, "大类");
            jdbc.update("INSERT INTO check_item_template(id,review_type,parent_id,item_name) VALUES (?,?,?,?)", templateId + 2, type, templateId + 1, "检查项");
            templateId += 10;
        }
        mvc.perform(get("/tasks/{id}/check-items", taskId)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].category.itemName").value(flow + "顶级模板"));

        if (flow.equals("PCB")) {
            mvc.perform(post("/tasks/{id}/opinions/no-opinion", taskId).contentType(MediaType.APPLICATION_JSON).content("{\"reviewRole\":\"PCB\",\"opinionType\":\"REVIEW\"}").header("userId", "BMS003").header("userName", "专家"))
                    .andExpect(status().isOk());
            // 未选工艺/结构时，不需要上传这些分支文件即可进入 PCB 互检分配。
            mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/tasks/{id}/workflow/transitions", taskId).header("userId", "BMS010")
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                        .content(new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(java.util.Map.of("actions", java.util.Arrays.asList("START_PCB_MATUAL_ASSIGNMENT")))))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.data.toStatus").value("MUTUAL_CHECK_PENDING_ASSIGNMENT"));
        } else {
            mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/tasks/{id}/workflow/transitions", taskId).header("userId", "BMS001")
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                        .content(new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(java.util.Map.of("actions", java.util.Arrays.asList("START_SCHEMATIC_MATUAL_REVIEW"), "reviewerEmployeeNos", java.util.Arrays.asList("BMS007")))))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.data.toStatus").value("MUTUAL_CHECK_REVIEWING"));
            mvc.perform(post("/tasks/{id}/opinions", taskId).header("userId", "BMS007").header("userName", "互检专家")
                            .contentType(MediaType.APPLICATION_JSON).content("{\"reviewRole\":\"HARDWARE\",\"opinionType\":\"REVIEW\",\"comment\":\"检查信号\",\"severity\":\"GENERAL\"}"))
                    .andExpect(status().isOk());
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"ecnReviewType", "changeReason"})
    void ecnSubmissionRequiresFlowAndReason(String missing) throws Exception {
        ObjectNode request = request("PCB");
        request.remove(missing);
        if (missing.equals("ecnReviewType")) request.remove("files");
        rejected(request);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM review_task", Integer.class)).isZero();
    }

    @Test
    void rejectsNestedEcnFlowAndMultipleReasons() throws Exception {
        ObjectNode request = request("PCB");
        request.put("ecnReviewType", "ECN");
        rejected(request);
        request.put("ecnReviewType", "PCB");
        request.putArray("changeReason").add("原因一").add("原因二");
        rejected(request);
    }

    @ParameterizedTest
    @ValueSource(strings = {"PCB", "ECN"})
    void selectedCopiesAreRequiredOnSubmissionPersistedAndExcludeRecipientsWhileEmcLeaderRemains(String reviewType) throws Exception {
        jdbc.update("UPDATE reviewer_whitelist SET department_name='其他部门' WHERE employee_no IN ('BMS006','BMS007','BMS011','BMS020')");
        jdbc.update("UPDATE reviewer_whitelist SET roles='EMC-LEADER' WHERE employee_no='BMS011'");
        jdbc.update("UPDATE reviewer_whitelist SET roles='STRUCTURE-LEADER' WHERE employee_no='BMS020'");
        ObjectNode request = request("PCB");
        request.put("reviewType", reviewType);
        if (reviewType.equals("PCB")) {
            request.remove("ecnReviewType");
            request.remove("changeReason");
        }
        addRole(request, "EMC", "BMS009");
        addRole(request, "PROCESS", "BMS005");
        addRole(request, "STRUCTURE", "BMS004");
        rejected(request);
        var recipients = request.putArray("ccRecipients");
        var process = recipients.addObject().put("reviewRole", "PROCESS").putArray("employeeNos").add("BMS006");
        rejected(request);
        recipients.addObject().put("reviewRole", "STRUCTURE").putArray("employeeNos").add("BMS007");
        process.add(" BMS006 ").add("BMS003");
        long taskId = save("submit", request);
        mvc.perform(get("/tasks/{id}", taskId)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.ccRecipients.length()").value(2))
                .andExpect(jsonPath("$.data.ccRecipients[0].reviewRole").value("PROCESS"))
                .andExpect(jsonPath("$.data.ccRecipients[0].employeeNos").value(contains("BMS006", "BMS003")))
                .andExpect(jsonPath("$.data.ccRecipients[1].reviewRole").value("STRUCTURE"))
                .andExpect(jsonPath("$.data.ccRecipients[1].employeeNos").value(contains("BMS007")))
                .andExpect(jsonPath("$.data.ccRecipients[1].recipients[0].employeeNo").value("BMS007"))
                .andExpect(jsonPath("$.data.ccRecipients[1].recipients[0].displayName").value("李阳"))
                .andExpect(jsonPath("$.data.ccRecipients[1].recipients[0].email").value("li.yang@bms.example.com"))
                .andExpect(jsonPath("$.data.ccRecipients[1].recipients[0].deptName").value("其他部门"));
        mvc.perform(get("/tasks/my").header("userId", "BMS003").param("taskId", Long.toString(taskId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[0].ccRecipients[0].reviewRole").value("PROCESS"))
                .andExpect(jsonPath("$.data.items[0].ccRecipients[0].employeeNos").value(contains("BMS006", "BMS003")));
        assertThat(mail(taskId).carbonCopies()).extracting(MailMessage.MailRecipient::email)
                .contains("li.shaocai@bms.example.com", "li.yang@bms.example.com", "guo.zhe@bms.example.com")
                .doesNotContain("reviewer20@bms.example.com", "wang.tengfei@bms.example.com", "zhang.tengyu@bms.example.com");
        mvc.perform(post("/tasks/{id}/workflow/withdraw", taskId).header("userId", "BMS010")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"修改抄送名单\"}"))
                .andExpect(status().isOk());
        ObjectNode update = json.createObjectNode().put("projectName", "BMS");
        update.set("files", request.get("files"));
        mvc.perform(put("/tasks/{id}", taskId).header("userId", "BMS010").contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsBytes(update))).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.ccRecipients[0].employeeNos").value(contains("BMS006", "BMS003")));
        // 工艺结构阶段上传后产生的邮件仍使用任务保存的两类名单。
        for (var entry : java.util.Map.of("PCB", "BMS003", "EMC", "BMS009").entrySet()) {
            mvc.perform(post("/tasks/{id}/opinions/no-opinion", taskId).header("userId", entry.getValue()).header("userName", "专家")
                            .contentType(MediaType.APPLICATION_JSON).content("{\"reviewRole\":\"" + entry.getKey() + "\",\"opinionType\":\"REVIEW\"}"))
                    .andExpect(status().isOk());
        }
        mvc.perform(multipart("/files/upload/grouped")
                        .file(new org.springframework.mock.web.MockMultipartFile("PROCESS", "process.pdf", "application/pdf", new byte[]{1,2}))
                        .file(new org.springframework.mock.web.MockMultipartFile("STRUCTURE", "structure.pdf", "application/pdf", new byte[]{1,2}))
                        .header("userId", "BMS010").param("taskId", Long.toString(taskId)).param("fileCategories", "PROCESS", "STRUCTURE"))
                .andExpect(status().isOk());
        mvc.perform(post("/tasks/{id}/workflow/transitions", taskId).header("userId", "BMS010")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"actions\":[\"START_PCB_PROCESS_REVIEW\"]}"))
                .andExpect(status().isOk());
        var optionalMail = json.readValue(outbox.findByAggregate("REVIEW_TASK", taskId).stream()
                .filter(event -> event.getPayload().contains("PCB_OPTIONAL_REVIEW")).findFirst().orElseThrow().getPayload(), MailMessage.class);
        assertThat(optionalMail.carbonCopies()).extracting(MailMessage.MailRecipient::email)
                .contains("li.shaocai@bms.example.com", "li.yang@bms.example.com", "guo.zhe@bms.example.com")
                .doesNotContain("reviewer20@bms.example.com");
    }

    @ParameterizedTest
    @ValueSource(strings = {"PCB", "SCHEMATIC"})
    void taskDetailOnlyShowsDesignFilesAndLatestAcceptsEmc(String flow) throws Exception {
        long taskId = save("submit", request(flow));
        for (String category : List.of("PCB", "HARDWARE", "PROCESS", "STRUCTURE", "STRUCTURE_EXPERT")) {
            var file = new ReviewFileRecord();
            file.setId(files.nextId());
            file.setTaskId(taskId);
            file.setFileId(java.util.UUID.randomUUID().toString());
            file.setFileCategory(category);
            file.setFileName(category + ".zip");
            file.setFileFormat("zip");
            file.setFileSize(1L);
            file.setResourcePath("resource/" + category);
            file.setMd5("test");
            file.setLatest(true);
            file.setUploadedByEmployeeNo("BMS010");
            files.insert(file);
        }
        var allowed = flow.equals("PCB") ? List.of("PCB", "HARDWARE", "PCB") : List.of("HARDWARE", "HARDWARE");
        mvc.perform(get("/tasks/{id}", taskId)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.files[*].fileCategory", org.hamcrest.Matchers.containsInAnyOrder(allowed.toArray(String[]::new))));
        String primary = flow.equals("PCB") ? "PCB" : "HARDWARE";
        mvc.perform(get("/files/latest").param("taskId", Long.toString(taskId)).param("fileCategory", "EMC").header("userId", "BMS010"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[*].fileCategory", org.hamcrest.Matchers.everyItem(org.hamcrest.Matchers.is(primary))));
    }

    @Test
    void editsLegacyTaskWithoutCopyRecipients() throws Exception {
        ObjectNode request = request("PCB");
        addRole(request, "PROCESS", "BMS005");
        request.putArray("ccRecipients").addObject().put("reviewRole", "PROCESS").putArray("employeeNos").add("BMS006");
        long taskId = save("submit", request);
        mvc.perform(post("/tasks/{id}/workflow/withdraw", taskId).header("userId", "BMS010")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"重新提交\"}"))
                .andExpect(status().isOk());
        jdbc.update("UPDATE review_task SET cc_employee_nos='' WHERE id=?", taskId);
        ObjectNode update = json.createObjectNode().put("projectName", "编辑旧任务");
        update.set("files", request.get("files"));
        mvc.perform(put("/tasks/{id}", taskId).header("userId", "BMS010").contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsBytes(update))).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.ccRecipients").isEmpty());
    }

    @Test
    void selectedCopiesMustExistAndHaveEmail() throws Exception {
        ObjectNode request = request("PCB");
        addRole(request, "STRUCTURE", "BMS004");
        var employeeNos = request.putArray("ccRecipients").addObject().put("reviewRole", "STRUCTURE")
                .putArray("employeeNos").add("UNKNOWN");
        mvc.perform(post("/tasks/submit").header("userId", "BMS010").header("userName", "设计者")
                        .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsBytes(request)))
                .andExpect(status().is4xxClientError());
        jdbc.update("UPDATE reviewer_whitelist SET email='' WHERE employee_no='BMS007'");
        employeeNos.removeAll().add("BMS007");
        rejected(request);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM review_task", Integer.class)).isZero();
    }

    private ObjectNode request(String flow) {
        var request = json.createObjectNode().put("reviewType", "ECN").put("ecnReviewType", flow).put("changeReason", "测试变更原因")
                .put("taskName", "ECN测试任务").put("projectName", "BMS").put("designName", "设计图")
                .put("pcbType", "BMU").put("expectedCompletedDate", "2026-11-30").put("expertLeaderEmployeeNo", "BMS001");
        request.putArray("reviewRoles"); request.putArray("reviewerAssignments");
        if (flow.equals("PCB")) addRole(request, "PCB", "BMS003");
        else request.withArray("reviewRoles").add("HARDWARE");
        ReviewFileRecord file = new ReviewFileRecord();
        file.setId(files.nextId()); file.setFileId(java.util.UUID.randomUUID().toString()); file.setFileCategory((flow.equals("PCB") ? "PCB" : "HARDWARE"));
        file.setFileName("design.zip"); file.setFileFormat("zip"); file.setLatest(true); file.setFileSize(10L);
        file.setMd5("test"); file.setResourcePath("resource/design.zip"); file.setUploadedByEmployeeNo("BMS010");
        files.insert(file);
        request.putArray("files").add(file.getFileId());
        return request;
    }

    private void addRole(ObjectNode request, String role, String employeeNo) {
        request.withArray("reviewRoles").add(role);
        request.withArray("reviewerAssignments").addObject().put("reviewRole", role).putArray("reviewerEmployeeNos").add(employeeNo);
    }

    private long save(String action, ObjectNode request) throws Exception {
        String response = mvc.perform(post("/tasks/" + action).header("userId", "BMS010").header("userName", "设计者")
                        .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsBytes(request)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return json.readTree(response).path("data").path("id").asLong();
    }

    private void rejected(ObjectNode request) throws Exception {
        mvc.perform(post("/tasks/submit").header("userId", "BMS010").header("userName", "设计者")
                        .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsBytes(request)))
                .andExpect(status().isBadRequest());
    }

    private MailMessage mail(long taskId) throws Exception {
        assertThat(outbox.findByAggregate("REVIEW_TASK", taskId)).hasSize(1);
        return json.readValue(outbox.findByAggregate("REVIEW_TASK", taskId).get(0).getPayload(), MailMessage.class);
    }
}
