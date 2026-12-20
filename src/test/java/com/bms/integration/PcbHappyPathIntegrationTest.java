package com.bms.integration;

import com.jayway.jsonpath.JsonPath;
import com.bms.file.infrastructure.ReviewFileMapper;
import com.bms.file.infrastructure.ReviewFileRecord;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.mock.web.MockMultipartFile;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * @author 王涛
 * @date 2026-09-18
 * @description 以真实 REST 接口验证 PCB 任务从创建、设计文件登记、专家与互检多人处理，到申请结束、归档和不可重新打开的核心成功路径。
 */
@SpringBootTest
@com.bms.TestDatabase
@org.springframework.boot.test.mock.mockito.MockBean(com.bms.notification.application.ReviewMailNotificationApplicationService.class)
@AutoConfigureMockMvc
class PcbHappyPathIntegrationTest {
    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private ReviewFileMapper reviewFileMapper;
    @Autowired
    private org.springframework.jdbc.core.JdbcTemplate jdbcTemplate;

    @Test
    void shouldCompletePcbTaskFromCreationToImmutableArchive() throws Exception {
        long taskId = createAndSubmitTask();
        submitNoOpinion(taskId, "PCB", "BMS003");
        registerLatestPcbFile(taskId);

        transition(taskId, "START_PCB_MATUAL_ASSIGNMENT", "BMS010", "DESIGNER");
        assignAndTransition(taskId, "START_PCB_MATUAL_REVIEW", "BMS006", "BMS001", "PCB_LEADER");
        submitNoOpinion(taskId, "MUTUAL_CHECK_ITEM", "BMS006");

        // 互检结束后由设计者重新上传终版，才能进入待结束。
        mockMvc.perform(multipart("/files/upload")
                        .file(new MockMultipartFile("file", "BMS-final.pcb", "application/octet-stream", new byte[]{1, 2, 3}))
                        .param("taskId", Long.toString(taskId))
                        .param("fileCategory", "PCB")
                        .header("userId", "BMS010").header("userName", "测试用户"))
                .andExpect(status().isOk());
        transition(taskId, "PENDING_FINISH", "BMS010", "DESIGNER");
        jdbcTemplate.update("UPDATE reviewer_whitelist SET roles=? WHERE employee_no=?", "PCB-LEADER", "BMS001");
        jdbcTemplate.update("UPDATE reviewer_whitelist SET roles=? WHERE employee_no=?", "HARDWARE-MANAGER", "BMS002");
        transition(taskId, "FINISH", "BMS001", "PCB_LEADER");
        transition(taskId, "FINISH", "BMS002", "HARDWARE_MANAGER");

        mockMvc.perform(get("/tasks/{taskId}/archive", taskId)
                        .header("userId", "BMS010")
                        .header("userName", "测试用户"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.flowNodes").isArray())
                .andExpect(jsonPath("$.data.flowNodes.length()").value(8));

        mockMvc.perform(get("/tasks/{taskId}/flow-records", taskId)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].toStatuses[0].name").value("结束"))
                .andExpect(jsonPath("$.data[0].fromStatusName").value("经理审核"))
                .andExpect(jsonPath("$.data[0].actionName").value("审核通过"))
                .andExpect(jsonPath("$.data[0].nextOperators").isEmpty())
                .andExpect(jsonPath("$.data[2].fromStatusName").value("经理与组长审核"))
                .andExpect(jsonPath("$.data[1].fromStatusName").value("组长审核"))
                .andExpect(jsonPath("$.data[1].toStatuses[0].name").value("经理审核"))
                .andExpect(jsonPath("$.data[?(@.action == 'CREATE')].toStatuses[0].code", org.hamcrest.Matchers.contains("PCB")));

        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/tasks/{taskId}/workflow/transitions", taskId).header("userId", "BMS001").header("userName", "测试用户")
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                        .content(new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(java.util.Map.of("actions", java.util.Arrays.asList("FINISH")))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("TASK_STATUS_CONFLICT"));
    }

    private long createAndSubmitTask() throws Exception {
        String fileId = "c778c14e-6f1a-4f4f-9f11-100000000004";
        ReviewFileRecord pending = new ReviewFileRecord();
        pending.setId(reviewFileMapper.nextId()); pending.setFileId(fileId); pending.setTaskId(null); pending.setFileCategory("PCB");
        pending.setFileName("BMS-P1.pcb"); pending.setFileFormat("pcb"); pending.setLatest(true);
        pending.setFileSize(8L); pending.setMd5("happy-path-md5"); pending.setResourcePath("company-pcb-p1"); pending.setUploadedByEmployeeNo("BMS010");
        reviewFileMapper.insert(pending);
        String taskRequest = """
                {"reviewType":"PCB","taskName":"PCB 全链路验收","projectName":"BMS","designerId":10,"designName":"BMS-P1","pcbType":"BMU","reviewRoles":["PCB"],"reviewerAssignments":[{"reviewRole":"PCB","reviewerEmployeeNos":["BMS003"]}],"files":[%d]}
                """.formatted(pending.getId());
        MvcResult result = mockMvc.perform(post("/tasks/submit").contentType(MediaType.APPLICATION_JSON).content(taskRequest)
                        .header("userId", "BMS010")
                        .header("userName", "测试用户"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("PCB_EXPERT_REVIEWING"))
                .andReturn();
        return ((Number) JsonPath.read(result.getResponse().getContentAsString(), "$.data.id")).longValue();
    }

    private void assignAndTransition(long taskId, String action, String reviewerEmployeeNo, String operatorEmployeeNo, String operatorRole) throws Exception {
        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/tasks/{taskId}/workflow/transitions", taskId).header("userId", operatorEmployeeNo).header("userName", "测试用户")
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                        .content(new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(java.util.Map.of("actions", java.util.Arrays.asList(action), "reviewerEmployeeNos", java.util.Arrays.asList(reviewerEmployeeNo)))))
                .andExpect(status().isOk());
    }

    private void transition(long taskId, String action, String employeeNo, String role) throws Exception {
        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/tasks/{taskId}/workflow/transitions", taskId).header("userId", employeeNo).header("userName", "测试用户")
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                        .content(new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(java.util.Map.of("actions", java.util.Arrays.asList(action)))))
                .andExpect(status().isOk());
    }

    private void submitNoOpinion(long taskId, String sourceType, String employeeNo) throws Exception {
        mockMvc.perform(post("/tasks/{taskId}/opinions/no-opinion", taskId).contentType(MediaType.APPLICATION_JSON).content("{\"reviewRole\":\"PCB\",\"opinionType\":\"REVIEW\"}")
                        .header("userId", employeeNo)
                        .header("userName", "测试用户"))
                .andExpect(status().isOk());
    }

    private void registerLatestPcbFile(long taskId) {
        registerLatestFile(taskId, "PCB", "BMS-P1-最新版本.pcb", "pcb-file-latest");
        registerLatestFile(taskId, "PROCESS", "BMS-P1-工艺图.zip", "process-file-latest");
        registerLatestFile(taskId, "STRUCTURE_EXPERT", "BMS-P1-结构图.zip", "structure-file-latest");
    }

    private void registerLatestFile(long taskId, String fileCategory, String fileName, String fileId) {
        ReviewFileRecord file = new ReviewFileRecord();
        file.setId(reviewFileMapper.nextId()); file.setTaskId(taskId); file.setFileCategory(fileCategory);
        file.setFileName(fileName); file.setFileFormat(fileName.substring(fileName.lastIndexOf('.') + 1));
        file.setFileSize(12L); file.setMd5("latest-pcb-md5"); file.setFileId(fileId); file.setResourcePath("company-" + fileId);
        file.setLatest(true); file.setUploadedByEmployeeNo("BMS010"); file.setUploadedStage("PCB_EXPERT_REVIEWING");
        reviewFileMapper.insert(file);
    }
}
