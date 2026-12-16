package com.bms.workflow.application;

import com.bms.common.BusinessException;
import com.bms.file.application.FileApplicationService;
import com.bms.file.domain.FileCategory;
import com.bms.review.application.OpinionApplicationService;
import com.bms.review.domain.*;
import com.bms.review.infrastructure.ReviewOpinionMapper;
import com.bms.task.domain.*;
import com.bms.task.infrastructure.*;
import com.bms.workflow.domain.WorkflowAction;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import java.time.LocalDate;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@com.bms.TestDatabase
class ParallelWorkflowIntegrationTest {
    static final long ID=9701;
    static final String DESIGNER="BMS010", LEADER="BMS001", MANAGER="BMS002";
    @Autowired ReviewTaskMapper tasks;
    @Autowired ReviewOpinionMapper opinionMapper;
    @Autowired WorkflowApplicationService workflow;
    @Autowired OpinionApplicationService opinions;
    @Autowired FileApplicationService files;
    @Autowired WorkflowStateViewService statuses;
    @Autowired JdbcTemplate jdbc;
    @Autowired MockMvc mvc;

    private void task(ReviewType type,TaskStatus status,String roles,String assignments,String active) {
        var task=new ReviewTaskRecord(); task.setId(ID); task.setReviewType(type.name());
        task.setTaskName("并行评审验证"); task.setProjectName("测试项目"); task.setDesignerEmployeeNo(DESIGNER); task.setDesignerName("设计者");
        task.setDesignName("设计图"); task.setPcbType("BMU"); task.setExpectedCompletedDate(LocalDate.now().plusDays(2));
        task.setExpertLeaderEmployeeNo(LEADER); task.setExpertLeaderName("组长"); task.setStatus(status.name()); task.setVersion(0L);
        task.setInitialFileIds(""); task.setReviewRoles(roles); task.setReviewerAssignments(assignments); task.setAssignedReviewerEmployeeNos(active);
        tasks.insert(task);
        jdbc.update("UPDATE reviewer_whitelist SET roles='PCB-LEADER,SCHEMATIC-LEADER' WHERE employee_no=?",LEADER);
        jdbc.update("UPDATE reviewer_whitelist SET roles='HARDWARE-MANAGER' WHERE employee_no=?",MANAGER);
    }
    private void complete(ReviewRole role,String user) { opinions.submitNoOpinion(ID,role,OpinionType.REVIEW,user,"专家"); }
    private void step(WorkflowAction action,String user) { workflow.transition(ID, new WorkflowApplicationService.TransitionBatchCommand(List.of(action), "推进", List.of()), user); }
    private void upload(FileCategory category) {
        files.uploadGrouped(ID,Map.of(category,List.of(new MockMultipartFile("file","design.pdf","application/pdf",new byte[]{1,2}))),DESIGNER);
    }
    private void assertBranches(String... expected) {
        assertThat(statuses.forTask(ID)).extracting(s->s.reviewRole()+":"+s.status()).containsExactly(expected);
    }

    @Test void pcbParallelBranchesWaitForEveryExpertAndAllViewsReturnTheSameArray() throws Exception {
        task(ReviewType.PCB,TaskStatus.PCB_EXPERT_REVIEWING,"EMC,PCB,HARDWARE","EMC:BMS009;PCB:BMS003,BMS007;HARDWARE:BMS008","BMS009,BMS003,BMS007,BMS008");
        assertBranches("EMC:REVIEWING","PCB:REVIEWING","HARDWARE:REVIEWING");
        complete(ReviewRole.EMC,"BMS009"); complete(ReviewRole.HARDWARE,"BMS008"); complete(ReviewRole.PCB,"BMS003");
        assertBranches("EMC:FINISHED","PCB:REVIEWING","HARDWARE:FINISHED");
        assertThatThrownBy(()->step(WorkflowAction.START_PCB_PROCESS_STRUCTURE_REVIEW,DESIGNER)).isInstanceOf(BusinessException.class);
        for (String url:List.of("/tasks/"+ID,"/tasks?taskId="+ID,"/tasks/my?taskId="+ID)) {
            String root=url.startsWith("/tasks/"+ID) ? "$.data" : "$.data.items[0]";
            mvc.perform(get(url).header("userId",DESIGNER)).andExpect(status().isOk())
                    .andExpect(jsonPath(root+".statuses.length()").value(3))
                    .andExpect(jsonPath(root+".statuses[0].statusName").value("评审完成"))
                    .andExpect(jsonPath(root+".statuses[1].statusName").value("评审中"));
        }
        complete(ReviewRole.PCB,"BMS007");
        mvc.perform(get("/tasks/{id}/flow-records",ID)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].toStatuses[0].name").value("开启PCB互检单分配"))
                .andExpect(jsonPath("$.data[0].toStatuses[0].employeeNos[0]").value(DESIGNER))
                .andExpect(jsonPath("$.data[1].toStatuses[0].employeeNos", org.hamcrest.Matchers.contains("BMS007")))
                .andExpect(jsonPath("$.data[3].fromStatusName").value("EMC评审"))
                .andExpect(jsonPath("$.data[3].toStatuses[*].name", org.hamcrest.Matchers.containsInAnyOrder("硬件评审","PCB评审")));
        assertBranches("EMC:FINISHED","PCB:FINISHED","HARDWARE:FINISHED");
        step(WorkflowAction.START_PCB_PROCESS_STRUCTURE_REVIEW,DESIGNER);
        assertThat(tasks.findById(ID).getStatus()).isEqualTo("MUTUAL_CHECK_PENDING_ASSIGNMENT");
        assertThat(statuses.forTask(ID)).singleElement().satisfies(s->assertThat(s.statusName()).isEqualTo("待分配PCB互检单"));
        assertThatThrownBy(()->workflow.transition(ID, new WorkflowApplicationService.TransitionBatchCommand(List.of(WorkflowAction.START_PCB_MATUAL_REVIEW), "分配", List.of("BMS006","BMS007")), LEADER)).hasMessageContaining("一名");
    }

    @Test void schematicRetainsCreationEmcAssignmentsAndRequiresFreshFilesAndBothApprovals() {
        task(ReviewType.SCHEMATIC,TaskStatus.MUTUAL_CHECK_PENDING_ASSIGNMENT,"HARDWARE,EMC","EMC:BMS009","");
        upload(FileCategory.HARDWARE); // 分配前的初始文件不能代替互检阶段新版。
        workflow.transition(ID, new WorkflowApplicationService.TransitionBatchCommand(List.of(WorkflowAction.START_SCHEMATIC_MATUAL_REVIEW), "分配", List.of("BMS006")), LEADER);
        assertThatThrownBy(()->step(WorkflowAction.START_SCHEMATIC_EXPERT_ASSIGNMENT,DESIGNER)).isInstanceOf(BusinessException.class);
        complete(ReviewRole.HARDWARE,"BMS006");
        assertThatThrownBy(()->step(WorkflowAction.START_SCHEMATIC_EXPERT_ASSIGNMENT,DESIGNER)).hasMessageContaining("请设计者上传最终版-F原理图");
        upload(FileCategory.HARDWARE); step(WorkflowAction.START_SCHEMATIC_EXPERT_ASSIGNMENT,DESIGNER);
        assertThatThrownBy(() -> workflow.transition(ID, new WorkflowApplicationService.TransitionBatchCommand(List.of(WorkflowAction.START_SCHEMATIC_EXPERT_REVIEW), "分配硬件", List.of(), List.of(new TaskReviewerAssignment(ReviewRole.HARDWARE,List.of("BMS003","BMS007")))), MANAGER))
                .hasMessageContaining("原理图硬件专家检查单只允许分配一名专家");
        workflow.transition(ID, new WorkflowApplicationService.TransitionBatchCommand(List.of(WorkflowAction.START_SCHEMATIC_EXPERT_REVIEW), "分配硬件", List.of(), List.of(new TaskReviewerAssignment(ReviewRole.HARDWARE,List.of("BMS003")))), MANAGER);
        assertThat(tasks.findById(ID).getReviewerAssignments()).contains("EMC:BMS009");
        assertBranches("HARDWARE:REVIEWING","EMC:REVIEWING");
        // EXTRA 同样阻塞评审完成；撤回后不再阻塞。
        var extra=opinions.raise(new OpinionApplicationService.RaiseOpinionCommand(ID,ReviewRole.EMC,OpinionType.EXTRA,null,
                "EMC额外意见","EMC额外意见",OpinionSeverity.GENERAL, null),"BMS009","EMC专家");
        assertThatThrownBy(()->complete(ReviewRole.EMC,"BMS009")).isInstanceOf(BusinessException.class);
        opinions.withdraw(extra.id(),new OpinionApplicationService.WithdrawOpinionCommand("撤回重复问题"),"BMS009");
        complete(ReviewRole.EMC,"BMS009");
        assertThatThrownBy(()->step(WorkflowAction.PENDING_FINISH,DESIGNER)).isInstanceOf(BusinessException.class);
        complete(ReviewRole.HARDWARE,"BMS003"); assertBranches("HARDWARE:FINISHED","EMC:FINISHED");
        assertThatThrownBy(()->step(WorkflowAction.PENDING_FINISH,DESIGNER)).hasMessageContaining("请设计者上传最终版-F原理图");
        upload(FileCategory.HARDWARE); step(WorkflowAction.PENDING_FINISH,DESIGNER);
        assertThat(statuses.forTask(ID)).singleElement().satisfies(s->assertThat(s.statusName()).isEqualTo("待审核"));
        step(WorkflowAction.FINISH,LEADER);
        assertThat(tasks.findById(ID).getStatus()).isEqualTo("PENDING_FINISH");
        step(WorkflowAction.FINISH,MANAGER);
        assertThat(tasks.findById(ID).getStatus()).isEqualTo("FINISHED");
    }

    @Test void schematicEmcOnlySkipsHardwareAssignmentAfterMutualReview() {
        task(ReviewType.SCHEMATIC,TaskStatus.MUTUAL_CHECK_PENDING_ASSIGNMENT,"EMC","EMC:BMS009","");
        workflow.transition(ID, new WorkflowApplicationService.TransitionBatchCommand(List.of(), null, List.of("BMS006")), LEADER);
        complete(ReviewRole.HARDWARE,"BMS006");
        upload(FileCategory.HARDWARE);
        var review = workflow.transition(ID, new WorkflowApplicationService.TransitionBatchCommand(List.of(), null, List.of()), DESIGNER);
        assertThat(review.toStatus()).isEqualTo(TaskStatus.SCHEMATIC_REVIEWING);
        assertThat(review.assignedReviewerEmployeeNos()).containsExactly("BMS009");
        assertThat(jdbc.queryForObject("SELECT target_nodes FROM task_flow_record WHERE task_id=? AND action_code='START_SCHEMATIC_EMC_REVIEW'",String.class,ID))
                .contains("EMC评审","BMS009").doesNotContain("硬件");
    }

    @Test void schematicOnlyEmcDoesNotForceHardwareAssignments() {
        task(ReviewType.SCHEMATIC,TaskStatus.SCHEMATIC_EXPERT_PENDING_ASSIGNMENT,"EMC","EMC:BMS009","");
        upload(FileCategory.HARDWARE);
        step(WorkflowAction.START_SCHEMATIC_EXPERT_REVIEW,MANAGER);
        assertBranches("EMC:REVIEWING");
        complete(ReviewRole.EMC,"BMS009"); assertBranches("EMC:FINISHED");
        upload(FileCategory.HARDWARE); step(WorkflowAction.PENDING_FINISH,DESIGNER);
        assertThat(tasks.findById(ID).getStatus()).isEqualTo("PENDING_FINISH");
    }

    @Test void pcbRejectionCancelsOtherApproverAndStartsFreshApprovalRound() {
        task(ReviewType.PCB,TaskStatus.PENDING_FINISH,"PCB","PCB:BMS003",LEADER + "," + MANAGER);
        jdbc.update("UPDATE review_task SET mutual_check_reviewer_employee_nos=? WHERE id=?", "BMS006", ID);
        step(WorkflowAction.FINISH,LEADER);
        var returned = workflow.returnTo(ID,TaskStatus.MUTUAL_CHECK_REVIEWING,"重新互检",MANAGER);
        assertThat(returned.assignedReviewerEmployeeNos()).containsExactly("BMS006");
        opinions.submitNoOpinion(ID,ReviewRole.PCB,OpinionType.MUTUAL_CHECK_ITEM,"BMS006","互检人","重新核对通过");
        upload(FileCategory.PCB);
        step(WorkflowAction.PENDING_FINISH,DESIGNER);
        step(WorkflowAction.FINISH,MANAGER);
        assertThat(tasks.findById(ID).getAssignedReviewerEmployeeNos()).isEqualTo(LEADER);
        step(WorkflowAction.FINISH,LEADER);
        assertThat(tasks.findById(ID).getStatus()).isEqualTo("FINISHED");
        assertThat(jdbc.queryForList("SELECT flow_comment FROM task_flow_record WHERE task_id=? ORDER BY id",String.class,ID))
                .containsSubsequence("重新互检","重新核对通过");
    }

    @Test void returningForReReviewInvalidatesCompletionsAndPreviousRoundFinalFilesAndApprovals() {
        task(ReviewType.SCHEMATIC,TaskStatus.SCHEMATIC_REVIEWING,"HARDWARE,EMC","HARDWARE:BMS003;EMC:BMS009","BMS003,BMS009");
        complete(ReviewRole.HARDWARE,"BMS003"); complete(ReviewRole.EMC,"BMS009"); upload(FileCategory.HARDWARE); step(WorkflowAction.PENDING_FINISH,DESIGNER);
        step(WorkflowAction.FINISH,LEADER);
        var returned = workflow.returnTo(ID,TaskStatus.SCHEMATIC_REVIEWING,"审核退回",MANAGER);
        assertThat(returned.assignedReviewerEmployeeNos()).containsExactlyInAnyOrder("BMS003", "BMS009", DESIGNER);
        assertBranches("HARDWARE:REVIEWING", "EMC:REVIEWING");
        assertThatThrownBy(()->step(WorkflowAction.PENDING_FINISH,DESIGNER)).isInstanceOf(BusinessException.class);
        complete(ReviewRole.HARDWARE,"BMS003");
        assertBranches("HARDWARE:FINISHED", "EMC:REVIEWING");
        complete(ReviewRole.EMC,"BMS009");
        jdbc.update("UPDATE review_file SET uploaded_at='2020-01-01 00:00:00' WHERE task_id=?",ID);
        assertThatThrownBy(()->step(WorkflowAction.PENDING_FINISH,DESIGNER)).hasMessageContaining("请设计者上传最终版-F原理图");
        upload(FileCategory.HARDWARE); step(WorkflowAction.PENDING_FINISH,DESIGNER);
        step(WorkflowAction.FINISH,MANAGER);
        assertThat(tasks.findById(ID).getStatus()).isEqualTo("PENDING_FINISH");
        step(WorkflowAction.FINISH,LEADER); assertThat(tasks.findById(ID).getStatus()).isEqualTo("FINISHED");
    }
}
