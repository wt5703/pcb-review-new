package com.bms.workflow.interfaces;

import com.bms.common.GlobalExceptionHandler;
import com.bms.common.TraceIdFilter;
import com.bms.file.domain.FileCategory;
import com.bms.review.application.ReviewerWhitelistApplicationService;
import com.bms.review.domain.ReviewRole;
import com.bms.review.domain.ReviewerWhitelistRole;
import com.bms.task.domain.TaskStatus;
import com.bms.workflow.application.WorkflowApplicationService;
import com.bms.workflow.domain.WorkflowAction;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class WorkflowActionRequestTest {
    private final WorkflowApplicationService service = mock(WorkflowApplicationService.class);
    private final ReviewerWhitelistApplicationService whitelist = mock(ReviewerWhitelistApplicationService.class);
    private final MockMvc mvc = MockMvcBuilders.standaloneSetup(new WorkflowController(service, new WorkflowTransitionRequestMapper(whitelist)))
            .setControllerAdvice(new GlobalExceptionHandler()).addFilters(new TraceIdFilter()).build();

    @BeforeEach
    void stubTransitionResponse() {
        when(service.transition(eq(1L), any(WorkflowApplicationService.TransitionBatchCommand.class), eq("BMS010")))
                .thenReturn(new WorkflowApplicationService.WorkflowView(1L, TaskStatus.MUTUAL_CHECK_REVIEWING,
                        TaskStatus.PENDING_FINISH, List.of()));
    }

    @Test
    void bindsPendingFinishActionFromJsonRequest() throws Exception {
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/tasks/{taskId}/workflow/transitions", 1L).header("userId", "BMS010")
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                        .content(new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(java.util.Map.of("actions", java.util.Arrays.asList("PENDING_FINISH")))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.toStatus").value("PENDING_FINISH"));

        ArgumentCaptor<WorkflowApplicationService.TransitionBatchCommand> command =
                ArgumentCaptor.forClass(WorkflowApplicationService.TransitionBatchCommand.class);
        verify(service).transition(eq(1L), command.capture(), eq("BMS010"));
        assertThat(command.getValue().actions()).containsExactly(WorkflowAction.PENDING_FINISH);
    }

    @Test
    void rejectsMultipartWorkflowUploads() throws Exception {
        mvc.perform(multipart("/tasks/{taskId}/workflow/transitions", 1L)
                        .file(new MockMultipartFile("file", "process.zip", "application/zip", new byte[]{1}))
                        .header("userId", "BMS010").param("actions", "START_PCB_PROCESS_REVIEW"))
                .andExpect(status().isUnsupportedMediaType());
        org.mockito.Mockito.verifyNoInteractions(service);
    }

    @Test
    void bindsIndexedSchematicReviewerAssignments() throws Exception {
        when(whitelist.findByRoleAndEmployeeNos(ReviewerWhitelistRole.HARDWARE_EXPERT, List.of("BMS002", "BMS003")))
                .thenReturn(List.of(
                        new ReviewerWhitelistApplicationService.WhitelistPersonView("BMS002", "甲", null, null, null),
                        new ReviewerWhitelistApplicationService.WhitelistPersonView("BMS003", "乙", null, null, null)));

        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/tasks/{taskId}/workflow/transitions", 1L).header("userId", "BMS010")
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                        .content(new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(java.util.Map.of("actions", java.util.Arrays.asList("START_SCHEMATIC_EXPERT_REVIEW"), "reviewerAssignments", java.util.List.of(java.util.Map.of("reviewRole", "HARDWARE", "reviewerEmployeeNos", java.util.Arrays.asList("BMS002", "BMS003")))))))
                .andExpect(status().isOk());

        ArgumentCaptor<WorkflowApplicationService.TransitionBatchCommand> command =
                ArgumentCaptor.forClass(WorkflowApplicationService.TransitionBatchCommand.class);
        verify(service).transition(eq(1L), command.capture(), eq("BMS010"));
        assertThat(command.getValue().reviewerAssignments()).singleElement().satisfies(assignment -> {
            assertThat(assignment.reviewRole()).isEqualTo(ReviewRole.HARDWARE);
            assertThat(assignment.reviewerEmployeeNos()).containsExactly("BMS002", "BMS003");
        });
    }
}
