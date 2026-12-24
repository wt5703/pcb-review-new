package com.bms.file.interfaces;

import com.bms.file.infrastructure.ReviewFileMapper;
import com.bms.task.infrastructure.ReviewTaskMapper;
import com.bms.task.infrastructure.ReviewTaskRecord;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@com.bms.TestDatabase
@AutoConfigureMockMvc
class GroupedFileUploadIntegrationTest {
    @Autowired MockMvc mvc;
    @Autowired ReviewTaskMapper tasks;
    @Autowired ReviewFileMapper files;
    @Autowired com.bms.notification.infrastructure.OutboxEventMapper outbox;
    @Autowired com.fasterxml.jackson.databind.ObjectMapper json;
    @Autowired com.bms.review.infrastructure.ReviewOpinionMapper opinions;

    @BeforeEach
    void task() {
        ReviewTaskRecord task = new ReviewTaskRecord();
        task.setId(9901L); task.setReviewType("PCB"); task.setTaskName("分类上传测试"); task.setProjectName("BMS");
        task.setDesignName("测试PCB"); task.setPcbType("BMU");
        task.setDesignerEmployeeNo("BMS010"); task.setStatus("PCB_EXPERT_REVIEWING"); task.setInitialFileIds(""); task.setVersion(0L);
        tasks.insert(task);
    }

    @Test
    void uploaderCanDownloadPendingFileBeforeTaskCreation() throws Exception {
        var uploaded = mvc.perform(multipart("/files/upload").file(file("file", "initial.pcb"))
                        .param("fileCategory", "PCB").header("userId", "BMS010"))
                .andExpect(status().isOk()).andReturn();
        String id = json.readTree(uploaded.getResponse().getContentAsByteArray()).at("/data/fileId").asText();
        assertThat(files.findByFileId(id).getTaskId()).isNull();
        mvc.perform(post("/files/download").param("fileId", id).header("userId", "BMS010"))
                .andExpect(status().isOk()).andExpect(header().string("Content-Disposition",
                        org.hamcrest.Matchers.containsString("initial.pcb")));
        mvc.perform(get("/files/download").param("fileId", id).header("userId", "BMS010"))
                .andExpect(status().isOk()).andExpect(header().string("Content-Disposition",
                        org.hamcrest.Matchers.containsString("initial.pcb")));
        mvc.perform(get("/files/download").param("fileId", id))
                .andExpect(status().isForbidden());
        mvc.perform(get("/files/download").param("fileId", id).header("userId", "BMS003"))
                .andExpect(status().isForbidden());
    }

    @Test
    void uploadsMultipleTypesAndExposesLatestFilesToUnassignedUsers() throws Exception {
        mvc.perform(multipart("/files/upload/grouped")
                        .file(file("PROCESS", "a.pcb")).file(file("PROCESS", "b.pdf"))
                        .file(file("STRUCTURE", "c.zip")).header("userId", "BMS010")
                        .param("taskId", "9901").param("fileCategories", "PROCESS", "STRUCTURE"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].fileCategory").value("PROCESS"))
                .andExpect(jsonPath("$.data[0].files.length()").value(2))
                .andExpect(jsonPath("$.data[1].fileCategory").value("STRUCTURE"))
                .andExpect(jsonPath("$.data[1].files.length()").value(1));
        mvc.perform(get("/tasks/9901/files/latest").header("userId", "UNASSIGNED"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data").isMap())
                .andExpect(jsonPath("$.data.length()").value(5))
                .andExpect(jsonPath("$.data.PROCESS[*].fileName").value(org.hamcrest.Matchers.containsInAnyOrder("a.pcb", "b.pdf")))
                .andExpect(jsonPath("$.data.PROCESS[*].fileCategory").value(org.hamcrest.Matchers.everyItem(org.hamcrest.Matchers.is("PROCESS"))))
                .andExpect(jsonPath("$.data.STRUCTURE.length()").value(1))
                .andExpect(jsonPath("$.data.STRUCTURE[0].fileName").value("c.zip"))
                .andExpect(jsonPath("$.data.PCB").isEmpty())
                .andExpect(jsonPath("$.data.HARDWARE").isEmpty())
                .andExpect(jsonPath("$.data.STRUCTURE_EXPERT").isEmpty());
        long id = files.findLatestByTaskId(9901L).get(0).getId();
        mvc.perform(post("/files/download").param("fileId", Long.toString(id)).header("userId", "UNASSIGNED"))
                .andExpect(status().isOk());
        mvc.perform(multipart("/files/upload/grouped").file(file("PROCESS", "new.pcb")).header("userId", "BMS010")
                        .param("taskId", "9901").param("fileCategories", "PROCESS"))
                .andExpect(status().isOk());
        assertThat(files.findLatestByTaskId(9901L)).extracting(record -> record.getFileName()).containsExactlyInAnyOrder("new.pcb", "c.zip");
        mvc.perform(get("/tasks/9901/files/latest").header("userId", "UNASSIGNED"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.PROCESS.length()").value(1))
                .andExpect(jsonPath("$.data.PROCESS[0].fileName").value("new.pcb"))
                .andExpect(jsonPath("$.data.STRUCTURE.length()").value(1))
                .andExpect(jsonPath("$.data.STRUCTURE[0].fileName").value("c.zip"));
    }

    @Test
    void returnsAllCategoryKeysWithEmptyArraysBeforeAnyFilesAreUploaded() throws Exception {
        mvc.perform(get("/tasks/9901/files/latest").header("userId", "UNASSIGNED"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data").isMap())
                .andExpect(jsonPath("$.data.length()").value(5))
                .andExpect(jsonPath("$.data.PCB").isArray())
                .andExpect(jsonPath("$.data.PCB").isEmpty())
                .andExpect(jsonPath("$.data.PROCESS").isArray())
                .andExpect(jsonPath("$.data.PROCESS").isEmpty())
                .andExpect(jsonPath("$.data.STRUCTURE_EXPERT").isArray())
                .andExpect(jsonPath("$.data.STRUCTURE_EXPERT").isEmpty())
                .andExpect(jsonPath("$.data.HARDWARE").isArray())
                .andExpect(jsonPath("$.data.HARDWARE").isEmpty())
                .andExpect(jsonPath("$.data.STRUCTURE").isEmpty());
    }

    @Test
    void selectedReviewsAcceptRetainedIdsAndEmptyMultipartGroups() throws Exception {
        var task = tasks.findById(9901L);
        task.setReviewRoles("PROCESS,STRUCTURE");
        tasks.update(task);
        mvc.perform(multipart("/files/upload/grouped").file(file("PROCESS", "p.zip"))
                        .param("taskId","9901").param("fileCategories","PROCESS","STRUCTURE").header("userId","BMS010"))
                .andExpect(status().isBadRequest());
        assertThat(files.findByTaskId(9901L)).isEmpty();
        mvc.perform(multipart("/files/upload/grouped").file(file("PROCESS","p.zip")).file(file("STRUCTURE","s.zip"))
                        .param("taskId","9901").param("fileCategories","PROCESS","STRUCTURE").header("userId","BMS010"))
                .andExpect(status().isOk());
        var originals = files.findLatestByTaskId(9901L);
        String[] ids = originals.stream().map(f -> f.getId().toString()).toArray(String[]::new);
        mvc.perform(multipart("/files/upload/grouped").param("taskId","9901").param("fileCategories","PROCESS","STRUCTURE").param("fileIds",ids).header("userId","BMS010"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.length()").value(2));
        mvc.perform(multipart("/files/upload/grouped").file(file("STRUCTURE","s2.zip"))
                        .param("taskId","9901").param("fileCategories","PROCESS","STRUCTURE").param("fileIds",ids)
                        .header("userId","BMS010")).andExpect(status().isOk());
        assertThat(files.findLatestByTaskId(9901L)).extracting(f -> f.getFileName())
                .containsExactlyInAnyOrder("p.zip","s.zip","s2.zip");
    }

    @Test
    void rejectsNonDesignerUploads() throws Exception {
        mvc.perform(multipart("/files/upload/grouped").file(file("PCB", "a.pcb")).header("userId", "UNASSIGNED")
                        .param("taskId", "9901").param("fileCategories", "PCB"))
                .andExpect(status().isForbidden());
        assertThat(files.findByTaskId(9901L)).isEmpty();
    }

    @Test
    void groupedUploadNeverSendsMailAndReportsDesignerFiles() throws Exception {
        mvc.perform(get("/tasks/9901/files/designer-upload-status"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.STRUCTURE").value(false))
                .andExpect(jsonPath("$.data.PROCESS").value(false));
        mvc.perform(multipart("/files/upload/grouped").file(file("PROCESS", "process.zip"))
                        .file(file("STRUCTURE", "structure.zip")).header("userId", "BMS010")
                        .param("taskId", "9901").param("fileCategories", "PROCESS", "STRUCTURE").param("sendMail", "true"))
                .andExpect(status().isOk());
        assertThat(outbox.findByAggregate("REVIEW_TASK", 9901L)).isEmpty();
        mvc.perform(get("/tasks/9901/files/designer-upload-status"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.STRUCTURE").value(true))
                .andExpect(jsonPath("$.data.PROCESS").value(true));
        var structural = files.findLatestByTaskIdAndCategory(9901L, "STRUCTURE").get(0);
        mvc.perform(delete("/files").param("taskId", "9901").param("fileId", structural.getFileId()).header("userId", "BMS010"))
                .andExpect(status().isOk());
        mvc.perform(get("/tasks/9901/files/designer-upload-status"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.STRUCTURE").value(false));
    }

    @Test
    void sendsOneMailOnlyAfterJsonTransitionAndUsesLatestDesignerFiles() throws Exception {
        var task = tasks.findById(9901L);
        task.setReviewRoles("PCB,PROCESS,STRUCTURE");
        task.setReviewerAssignments("PCB:BMS003;PROCESS:BMS005;STRUCTURE:BMS004"); tasks.update(task);
        var body = "{}";
        mvc.perform(post("/tasks/9901/workflow/transitions").header("userId", "BMS010")
                        .contentType("application/json").content(body)).andExpect(status().isConflict());
        assertThat(outbox.findByAggregate("REVIEW_TASK", 9901L)).isEmpty();
        mvc.perform(multipart("/files/upload/grouped").file(file("PROCESS", "old.zip")).file(file("STRUCTURE", "old-structure.zip"))
                        .header("userId", "BMS010").param("taskId", "9901").param("fileCategories", "PROCESS", "STRUCTURE"))
                .andExpect(status().isOk());
        mvc.perform(multipart("/files/upload/grouped").file(file("PROCESS", "process.zip"))
                        .file(file("PROCESS", "process.pdf")).file(file("STRUCTURE", "structure.zip"))
                        .header("userId", "BMS010").param("taskId", "9901")
                        .param("fileCategories", "PROCESS", "STRUCTURE"))
                .andExpect(status().isOk());
        assertThat(outbox.findByAggregate("REVIEW_TASK", 9901L)).isEmpty();
        // 未完成专家评审时，流程接口仍拒绝推进；uploadGrouped 本身不发送邮件。
        mvc.perform(post("/tasks/9901/workflow/transitions").header("userId", "BMS010")
                        .contentType("application/json").content(body)).andExpect(status().isConflict());
        assertThat(outbox.findByAggregate("REVIEW_TASK", 9901L)).isEmpty();
        opinions.insertSubmission(9901L, com.bms.task.domain.TaskStatus.PCB_EXPERT_REVIEWING, com.bms.review.domain.ReviewRole.PCB, "BMS003");
        mvc.perform(post("/tasks/9901/workflow/transitions").header("userId", "BMS010")
                        .contentType("application/json").content(body)).andExpect(status().isOk());
        var mailEvents = outbox.findByAggregate("REVIEW_TASK", 9901L).stream()
                .filter(event -> "REVIEW_MAIL".equals(event.getEventType())).toList();
        assertThat(mailEvents).hasSize(1);
        var message = json.readValue(mailEvents.get(0).getPayload(), com.bms.notification.domain.MailMessage.class);
        assertThat(message.attachments()).extracting(com.bms.notification.domain.MailMessage.MailAttachment::fileName)
                .containsExactlyInAnyOrder("process.zip", "process.pdf", "structure.zip");
    }

    @Test
    void batchUploadKeepsItsOriginalBehaviorAndDoesNotSendMail() throws Exception {
        mvc.perform(multipart("/files/upload/batch").file(file("files", "a.zip")).file(file("files", "b.pdf"))
                        .header("userId", "BMS010").param("taskId", "9901").param("fileCategory", "PROCESS")
                        .param("sendMail", "true"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.length()").value(2));
        assertThat(outbox.findByAggregate("REVIEW_TASK", 9901L)).isEmpty();
    }

    private MockMultipartFile file(String category, String name) {
        return new MockMultipartFile(category, name, "application/octet-stream", new byte[]{1, 2, 3});
    }
}
