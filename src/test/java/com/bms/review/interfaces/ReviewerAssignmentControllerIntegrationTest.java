package com.bms.review.interfaces;

import com.bms.task.domain.ReviewType;
import com.bms.task.domain.TaskStatus;
import com.bms.task.infrastructure.ReviewTaskMapper;
import com.bms.task.infrastructure.ReviewTaskRecord;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * @author 王涛
 * @date 2026-09-15
 * @description 通过统一流程 REST 验证 PCB 互检单人分配和当前节点可分配人员查询授权。
 */
@SpringBootTest
@com.bms.TestDatabase
@AutoConfigureMockMvc
class ReviewerAssignmentControllerIntegrationTest {
    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private ReviewTaskMapper taskMapper;

    @Test
    void shouldAssignPcbExpertThroughUnifiedMutualWorkflowTransition() throws Exception {
        long taskId = 8401L;
        taskMapper.insert(task(taskId));

        mockMvc.perform(get("/workflow/mutual-check-reviewers")
                        .param("reviewRole", "PCB")
                        .param("taskStatus", "MUTUAL_CHECK_PENDING_ASSIGNMENT")
                        .header("userId", "BMS001")
                        .header("userName", "测试用户"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].whitelistRoles[0]").value("PCB"));

        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/tasks/{taskId}/workflow/transitions", taskId).header("userId", "BMS001").header("userName", "测试用户")
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                        .content(new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(java.util.Map.of("actions", java.util.Arrays.asList("START_PCB_MATUAL_REVIEW"), "reviewerEmployeeNos", java.util.Arrays.asList("BMS006")))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.toStatus").value("MUTUAL_CHECK_REVIEWING"))
                .andExpect(jsonPath("$.data.assignedReviewerEmployeeNos.length()").value(1));

    }

    @Test
    void shouldReturnCandidatesForRequestHeaderUser() throws Exception {
        long taskId = 8402L;
        taskMapper.insert(task(taskId));

        mockMvc.perform(get("/workflow/mutual-check-reviewers")
                        .param("reviewRole", "PCB")
                        .param("taskStatus", "MUTUAL_CHECK_PENDING_ASSIGNMENT")
                        .header("userId", "BMS001")
                        .header("userName", "测试用户"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].whitelistRoles[0]").value("PCB"));
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({"EMC,3", "HARDWARE,2", "STRUCTURE,1", "PROCESS,1", "PCB,2"})
    void shouldReturnOnlyExpertsOfRequestedProfession(String role, int count) throws Exception {
        mockMvc.perform(get("/workflow/mutual-check-reviewers").param("reviewRole",role))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.length()").value(count))
                .andExpect(jsonPath("$.data[*].whitelistRoles[0]", org.hamcrest.Matchers.everyItem(org.hamcrest.Matchers.is(role))));
    }

    @Test void shouldRejectMissingProfessionAndRemovedWhitelistRoles() throws Exception {
        mockMvc.perform(get("/workflow/mutual-check-reviewers").param("reviewType","PCB")).andExpect(status().isBadRequest());
        mockMvc.perform(get("/workflow/mutual-check-reviewers").param("reviewRole","PCB_MUTUAL_CHECK")).andExpect(status().isBadRequest());
        mockMvc.perform(get("/workflow/mutual-check-reviewers").param("reviewRole","SCRAP_PROCESS")).andExpect(status().isBadRequest());
        mockMvc.perform(get("/dictionaries/task-options")).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.reviewerWhitelistRoles[*].code",
                        org.hamcrest.Matchers.containsInAnyOrder("HARDWARE", "EMC", "PCB", "PROCESS", "STRUCTURE",
                                "PLANNING", "RND", "SCRAP_PROCESS", "QUALITY", "WAREHOUSE")));
    }

    @Test void shouldAssignHardwareExpertForSchematicMutualReview() throws Exception {
        var task=task(8405L); task.setReviewType("SCHEMATIC"); task.setExpertLeaderEmployeeNo("BMS001"); taskMapper.insert(task);
        mockMvc.perform(post("/tasks/8405/workflow/transitions").header("userId","BMS001")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"actions\":[\"START_SCHEMATIC_MATUAL_REVIEW\"],\"reviewerEmployeeNos\":[\"BMS002\"]}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.assignedReviewerEmployeeNos[0]").value("BMS002"));
    }

    @Autowired private org.springframework.jdbc.core.JdbcTemplate jdbc;

    @Test void shouldExcludeDeletedPeopleAndDeletedRolesFromCandidates() throws Exception {
        jdbc.update("UPDATE reviewer_whitelist SET delete_status=1 WHERE employee_no='BMS003'");
        jdbc.update("UPDATE reviewer_whitelist_role SET delete_status=1 WHERE employee_no='BMS006' AND review_role='PCB'");
        mockMvc.perform(get("/workflow/mutual-check-reviewers").param("reviewRole","PCB"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.length()").value(0));
    }

    private ReviewTaskRecord task(long taskId) {
        return task(taskId, TaskStatus.MUTUAL_CHECK_PENDING_ASSIGNMENT);
    }

    private ReviewTaskRecord task(long taskId, TaskStatus status) {
        ReviewTaskRecord task = new ReviewTaskRecord();
        task.setId(taskId);
        task.setReviewType(ReviewType.PCB.name());
        task.setTaskName("人员分配接口测试");
        task.setProjectName("BMS");
        task.setDesignerEmployeeNo("BMS010");
        task.setDesignName("BMS-P1");
        task.setPcbType("BMU");
        task.setStatus(status.name());
        task.setInitialFileIds("8403");
        task.setVersion(0L);
        return task;
    }
}
