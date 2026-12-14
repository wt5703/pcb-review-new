package com.bms.workflow.application;

import com.bms.archive.application.TaskArchiveApplicationService;
import com.bms.common.BusinessException;
import com.bms.identity.domain.SystemRole;
import com.bms.file.domain.FileCategory;
import com.bms.file.infrastructure.ReviewFileMapper;
import com.bms.file.infrastructure.ReviewFileRecord;
import com.bms.notification.infrastructure.OutboxEventMapper;
import com.bms.notification.application.ReviewMailNotificationApplicationService;
import com.bms.review.application.TaskCheckItemApplicationService;
import com.bms.review.application.ReviewerWhitelistApplicationService;
import com.bms.review.domain.OpinionType;
import com.bms.review.domain.ReviewRole;
import com.bms.task.domain.TaskStatus;
import com.bms.review.infrastructure.ReviewOpinionMapper;
import com.bms.review.infrastructure.ReviewOpinionRecord;
import com.bms.review.infrastructure.ReviewSubmissionRecord;
import com.bms.task.domain.ReviewType;
import com.bms.task.domain.TaskReviewerAssignment;
import com.bms.task.infrastructure.ReviewTaskMapper;
import com.bms.task.infrastructure.ReviewTaskRecord;
import com.bms.workflow.domain.WorkflowAction;
import com.bms.workflow.infrastructure.TaskFlowMapper;
import com.bms.workflow.infrastructure.TaskFlowRecord;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;
import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * @author 王涛
 * @date 2026-09-18
 * @description 验证流程服务按动作校验意见来源、推进任务阶段及已结束任务不可重新打开的核心约束，并确认流转会写入审计和 Outbox。
 */
class WorkflowApplicationServiceTest {
    private final ReviewTaskMapper taskMapper = mock(ReviewTaskMapper.class);
    private final ReviewOpinionMapper opinionMapper = mock(ReviewOpinionMapper.class);
    private final ReviewFileMapper fileMapper = mock(ReviewFileMapper.class);
    private final TaskCheckItemApplicationService checkItemApplicationService = mock(TaskCheckItemApplicationService.class);
    private final TaskFlowMapper flowMapper = mock(TaskFlowMapper.class);
    private final OutboxEventMapper outboxEventMapper = mock(OutboxEventMapper.class);
    private final TaskArchiveApplicationService taskArchiveApplicationService = mock(TaskArchiveApplicationService.class);
    private final ReviewerWhitelistApplicationService reviewerWhitelistApplicationService = mock(ReviewerWhitelistApplicationService.class);
    private final ReviewMailNotificationApplicationService reviewMailNotificationApplicationService = mock(ReviewMailNotificationApplicationService.class);
    private final WorkflowApplicationService service = new WorkflowApplicationService(taskMapper, opinionMapper,
            fileMapper, checkItemApplicationService, flowMapper, outboxEventMapper, taskArchiveApplicationService,
            reviewerWhitelistApplicationService, reviewMailNotificationApplicationService);

    @BeforeEach
    void allowActiveReviewerPersistence() {
        when(taskMapper.updateAssignedReviewerEmployeeNos(any())).thenReturn(1);
        when(reviewerWhitelistApplicationService.findSystemRoleEmployeeNos(SystemRole.PCB_LEADER)).thenReturn(List.of("BMS001"));
        when(reviewerWhitelistApplicationService.findSystemRoleEmployeeNos(SystemRole.HARDWARE_MANAGER)).thenReturn(List.of("BMS002"));
    }

    @Test
    void shouldStartCombinedPcbReviewWithDesignerFilesAndOneMail() {
        var task = task(TaskStatus.PCB_EXPERT_REVIEWING);
        task.setReviewRoles("PCB,PROCESS,STRUCTURE");
        when(taskMapper.findById(1001L)).thenReturn(task);
        when(opinionMapper.findSubmissionsByTaskId(1001L)).thenReturn(List.of(new ReviewSubmissionRecord(TaskStatus.PCB_EXPERT_REVIEWING, ReviewRole.PCB, "BMS010")));
        ReviewOpinionRecord submitted = new ReviewOpinionRecord();
        submitted.setReviewRole(ReviewRole.PCB); submitted.setOpinionType(OpinionType.REVIEW); submitted.setRaisedByEmployeeNo("BMS010"); submitted.setStatus("CONFIRMED_PASS");
        when(opinionMapper.findByTaskId(1001L)).thenReturn(List.of(submitted));
        when(taskMapper.update(any())).thenReturn(1);
        when(flowMapper.nextId()).thenReturn(1L);

        when(fileMapper.findLatestByTaskIdAndCategory(1001L, "PROCESS")).thenReturn(List.of(designerFile()));
        when(fileMapper.findLatestByTaskIdAndCategory(1001L, "STRUCTURE")).thenReturn(List.of(designerFile()));
        WorkflowApplicationService.WorkflowView view = service.transition(1001L,
                new WorkflowApplicationService.TransitionBatchCommand(List.of(
                        WorkflowAction.START_PCB_PROCESS_STRUCTURE_REVIEW, WorkflowAction.START_PCB_PROCESS_STRUCTURE_REVIEW), null, List.of()),
                "BMS010");

        assertThat(view.toStatus()).isEqualTo(TaskStatus.PCB_PROCESS_STRUCTURE_REVIEWING);

        verify(outboxEventMapper).insert(any());
        ArgumentCaptor<TaskFlowRecord> history = ArgumentCaptor.forClass(TaskFlowRecord.class);
        verify(flowMapper).insert(history.capture());
        assertThat(history.getValue().getActionName()).isEqualTo("开启工艺结构评审");
        assertThat(history.getValue().getComment()).isEqualTo("开启工艺结构评审");
        assertThat(history.getValue().getFromStatus()).isEqualTo("PCB_EXPERT_REVIEWING");
        assertThat(history.getValue().getToStatus()).isEqualTo("PCB_PROCESS_STRUCTURE_REVIEWING");
        verify(reviewMailNotificationApplicationService).enqueuePcbStageReview(task, List.of(com.bms.file.domain.FileCategory.PROCESS, com.bms.file.domain.FileCategory.STRUCTURE));
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.EnumSource(value = WorkflowAction.class, names = {"START_PCB_PROCESS_STRUCTURE_REVIEW"})
    void shouldRejectEachOptionalReviewWithoutDesignerFiles(WorkflowAction action) {
        var task = task(TaskStatus.PCB_EXPERT_REVIEWING);
        task.setReviewRoles("PCB,PROCESS");
        when(taskMapper.findById(1001L)).thenReturn(task);
        when(opinionMapper.findSubmissionsByTaskId(1001L)).thenReturn(List.of(new ReviewSubmissionRecord(TaskStatus.PCB_EXPERT_REVIEWING, ReviewRole.PCB, "BMS010")));
        ReviewOpinionRecord submitted = new ReviewOpinionRecord();
        submitted.setReviewRole(ReviewRole.PCB); submitted.setOpinionType(OpinionType.REVIEW); submitted.setRaisedByEmployeeNo("BMS010"); submitted.setStatus("CONFIRMED_PASS");
        when(opinionMapper.findByTaskId(1001L)).thenReturn(List.of(submitted));
        when(taskMapper.update(any())).thenReturn(1);
        when(flowMapper.nextId()).thenReturn(2L);

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.transition(1001L,
                new WorkflowApplicationService.TransitionBatchCommand(List.of(action), null, List.of()), "BMS010"))
                .hasMessage("请先上传工艺图文件");
        org.mockito.Mockito.verifyNoInteractions(reviewMailNotificationApplicationService);
        org.mockito.Mockito.verify(flowMapper, org.mockito.Mockito.never()).insert(any());
    }

    @Test
    void shouldKeepOptionalReviewersActiveWhenNextStageIsBlocked() {
        ReviewTaskRecord task = task(TaskStatus.PCB_EXPERT_REVIEWING);
        task.setReviewRoles("PCB,STRUCTURE,PROCESS");
        task.setReviewerAssignments("PCB:A,B;STRUCTURE:A,B;PROCESS:B");
        task.setAssignedReviewerEmployeeNos("A,B");
        when(taskMapper.findById(1001L)).thenReturn(task);
        ReviewOpinionRecord submitted = new ReviewOpinionRecord();
        submitted.setReviewRole(ReviewRole.PCB); submitted.setOpinionType(OpinionType.REVIEW);
        submitted.setRaisedByEmployeeNo("A");
        submitted.setStatus("CONFIRMED_PASS");
        ReviewOpinionRecord submittedByB = new ReviewOpinionRecord();
        submittedByB.setReviewRole(ReviewRole.PCB); submittedByB.setOpinionType(OpinionType.REVIEW);
        submittedByB.setRaisedByEmployeeNo("B");
        submittedByB.setStatus("CONFIRMED_PASS");
        when(opinionMapper.findByTaskId(1001L)).thenReturn(List.of(submitted, submittedByB));
        when(opinionMapper.findSubmissionsByTaskId(1001L)).thenReturn(List.of(
                new ReviewSubmissionRecord(TaskStatus.PCB_EXPERT_REVIEWING, ReviewRole.PCB, "A"), new ReviewSubmissionRecord(TaskStatus.PCB_EXPERT_REVIEWING, ReviewRole.PCB, "B")));
        when(fileMapper.findLatestByTaskIdAndCategory(1001L, "STRUCTURE"))
                .thenReturn(List.of(designerFile()));
        when(fileMapper.findLatestByTaskIdAndCategory(1001L, "PROCESS"))
                .thenReturn(List.of(designerFile()));
        when(taskMapper.update(any())).thenReturn(1);

        service.transition(1001L, new WorkflowApplicationService.TransitionBatchCommand(List.of(WorkflowAction.START_PCB_PROCESS_STRUCTURE_REVIEW), null, List.of()), "BMS010");
        assertThatThrownBy(() -> service.transition(1001L,
                new WorkflowApplicationService.TransitionBatchCommand(List.of(), null, List.of()), "BMS010"))
                .hasMessageContaining("工艺或结构评审意见尚未全部确认通过");
        assertThat(task.getAssignedReviewerEmployeeNos()).isEqualTo("A,B");
        assertThat(task.getStatus()).isEqualTo("PCB_PROCESS_STRUCTURE_REVIEWING");
    }

    @Test
    void shouldRejectPcbStageReviewWhenAssignedExpertHasNotSubmitted() {
        ReviewTaskRecord task = task(TaskStatus.PCB_EXPERT_REVIEWING);
        task.setReviewRoles("PCB,PROCESS");
        task.setReviewerAssignments("PCB:BMS020");
        when(taskMapper.findById(1001L)).thenReturn(task);
        when(opinionMapper.findByTaskId(1001L)).thenReturn(List.of());
        when(fileMapper.findLatestByTaskIdAndCategory(1001L, "STRUCTURE")).thenReturn(List.of(designerFile()));
        when(fileMapper.findLatestByTaskIdAndCategory(1001L, "PROCESS")).thenReturn(List.of(designerFile()));
        assertThatThrownBy(() -> service.transition(1001L,
                new WorkflowApplicationService.TransitionBatchCommand(List.of(
                        WorkflowAction.START_PCB_PROCESS_STRUCTURE_REVIEW, WorkflowAction.START_PCB_PROCESS_STRUCTURE_REVIEW), null, List.of()),
                "BMS010"))
                .isInstanceOf(BusinessException.class)
                .hasMessage("专家评审意见尚未全部确认通过，不能开启工艺或结构评审；以下评审人尚未确认提交：姓名未维护");
    }

    @Test
    void shouldRejectPcbStageReviewWhenSavedOpinionDraftExists() {
        ReviewTaskRecord task = task(TaskStatus.PCB_EXPERT_REVIEWING);
        task.setReviewRoles("PCB,PROCESS");
        task.setReviewerAssignments("PCB:BMS020");
        ReviewOpinionRecord savedDraft = new ReviewOpinionRecord();
        savedDraft.setReviewRole(ReviewRole.PCB); savedDraft.setOpinionType(OpinionType.REVIEW);
        savedDraft.setRaisedByEmployeeNo("BMS020");
        savedDraft.setStatus("PENDING_REPLY");
        savedDraft.setDraft(true);
        when(taskMapper.findById(1001L)).thenReturn(task);
        when(opinionMapper.findByTaskId(1001L)).thenReturn(List.of(savedDraft));

        assertThatThrownBy(() -> service.transition(1001L, new WorkflowApplicationService.TransitionBatchCommand(List.of(WorkflowAction.START_PCB_PROCESS_STRUCTURE_REVIEW), null, List.of()), "BMS010"))
                .isInstanceOf(BusinessException.class)
                .hasMessage("专家评审意见尚未全部确认通过，不能开启工艺或结构评审");
    }

    @Test
    void shouldRejectPcbStageReviewWhenPcbReviewOpinionIsNotPassed() {
        var task = task(TaskStatus.PCB_EXPERT_REVIEWING);
        task.setReviewRoles("PCB,PROCESS");
        when(taskMapper.findById(1001L)).thenReturn(task);
        ReviewOpinionRecord opinion = new ReviewOpinionRecord();
        opinion.setReviewRole(ReviewRole.PCB); opinion.setOpinionType(OpinionType.REVIEW);
        opinion.setStatus("PENDING_CONFIRMATION");
        when(opinionMapper.findByTaskId(1001L)).thenReturn(List.of(opinion));

        assertThatThrownBy(() -> service.transition(1001L, new WorkflowApplicationService.TransitionBatchCommand(List.of(WorkflowAction.START_PCB_PROCESS_STRUCTURE_REVIEW), null, List.of()), "BMS010"))
                .isInstanceOf(BusinessException.class)
                .hasMessage("专家评审意见尚未全部确认通过，不能开启工艺或结构评审");
    }

    @Test
    void shouldFinishWhenAllOpinionsHaveBeenConfirmed() {
        when(taskMapper.findById(1001L)).thenReturn(task(TaskStatus.PENDING_FINISH));
        when(opinionMapper.findByTaskId(1001L)).thenReturn(List.of());
        when(taskMapper.update(any())).thenReturn(1);
        when(flowMapper.nextId()).thenReturn(2L);

        TaskFlowRecord confirmation = new TaskFlowRecord();
        confirmation.setAction(WorkflowAction.FINISH.name());
        confirmation.setToStatus(TaskStatus.PENDING_FINISH.name());
        confirmation.setApprovalRole(SystemRole.HARDWARE_MANAGER.code());
        confirmation.setOperateEmployeeNo("BMS002");
        when(flowMapper.findByTaskId(1001L)).thenReturn(List.of(confirmation));

        WorkflowApplicationService.WorkflowView view = service.transition(1001L, new WorkflowApplicationService.TransitionBatchCommand(List.of(WorkflowAction.FINISH), "评审结束", List.of()), "BMS001");

        assertThat(view.toStatus()).isEqualTo(TaskStatus.FINISHED);
        verify(checkItemApplicationService).materializeActiveTaskItems(1001L);
        verify(taskArchiveApplicationService).archive(any(ReviewTaskRecord.class));
    }

    @Test
    void shouldNeverReopenFinishedTask() {
        when(taskMapper.findById(1001L)).thenReturn(task(TaskStatus.FINISHED));

        assertThatThrownBy(() -> service.transition(1001L, new WorkflowApplicationService.TransitionBatchCommand(List.of(WorkflowAction.FINISH), null, List.of()), "BMS001"))
                .isInstanceOf(BusinessException.class)
                .hasMessage("当前任务状态没有可推导的流程推进动作");
    }

    @Test
    void shouldPreparePcbFinishAfterMutualReviewAndFinalFile() {
        assertPrepareFinish(ReviewType.PCB, TaskStatus.MUTUAL_CHECK_REVIEWING, FileCategory.PCB);
    }

    @Test
    void shouldPrepareSchematicFinishAfterSchematicReviewAndFinalFile() {
        assertPrepareFinish(ReviewType.SCHEMATIC, TaskStatus.SCHEMATIC_REVIEWING, FileCategory.HARDWARE);
    }

    private void assertPrepareFinish(ReviewType type, TaskStatus status, FileCategory category) {
        ReviewTaskRecord task = task(type, status);
        when(taskMapper.findById(1001L)).thenReturn(task);
        when(opinionMapper.findByTaskId(1001L)).thenReturn(List.of());
        ReviewFileRecord file = new ReviewFileRecord();
        file.setUploadedStage(status.name());
        file.setUploadedByEmployeeNo("BMS010");
        file.setUploadedAt(LocalDateTime.now());
        when(fileMapper.findLatestByTaskIdAndCategory(1001L, category.name())).thenReturn(List.of(file));
        when(taskMapper.update(any())).thenReturn(1);

        var result = service.transition(1001L, new WorkflowApplicationService.TransitionBatchCommand(List.of(WorkflowAction.PENDING_FINISH), null, List.of()), "BMS010");
        assertThat(result.fromStatus()).isEqualTo(status);
        assertThat(result.toStatus()).isEqualTo(TaskStatus.PENDING_FINISH);
        assertThat(task.getStatus()).isEqualTo(TaskStatus.PENDING_FINISH.name());
        ArgumentCaptor<TaskFlowRecord> record = ArgumentCaptor.forClass(TaskFlowRecord.class);
        verify(flowMapper).insert(record.capture());
        assertThat(record.getValue().getAction()).isEqualTo("PENDING_FINISH");
        assertThat(record.getValue().getActionName()).isEqualTo("提交审核");
        assertThat(record.getValue().getComment()).isEqualTo("提交审核");
    }

    @Test
    void shouldAcceptCurrentStageFinalFileWithoutUnusedOpinionTimestampCheck() {
        when(taskMapper.findById(1001L)).thenReturn(task(TaskStatus.MUTUAL_CHECK_REVIEWING));
        ReviewOpinionRecord opinion = new ReviewOpinionRecord();
        opinion.setReviewRole(ReviewRole.PCB); opinion.setOpinionType(OpinionType.REVIEW);
        opinion.setStatus("CONFIRMED_PASS");
        opinion.setUpdatedAt(LocalDateTime.of(2026, 10, 19, 10, 1));
        when(opinionMapper.findByTaskId(1001L)).thenReturn(List.of(opinion));
        ReviewFileRecord file = new ReviewFileRecord();
        file.setUploadedStage(TaskStatus.MUTUAL_CHECK_REVIEWING.name());
        file.setUploadedByEmployeeNo("BMS010");
        file.setUploadedAt(LocalDateTime.of(2026, 10, 19, 10, 0));
        when(fileMapper.findLatestByTaskIdAndCategory(1001L, FileCategory.PCB.name())).thenReturn(List.of(file));
        when(taskMapper.update(any())).thenReturn(1);
        assertThat(service.transition(1001L, new WorkflowApplicationService.TransitionBatchCommand(List.of(WorkflowAction.PENDING_FINISH), null, List.of()), "BMS010").toStatus())
                .isEqualTo(TaskStatus.PENDING_FINISH);
    }

    @Test
    void shouldRejectPrepareFinishWhenMutualOpinionIsNotPassed() {
        when(taskMapper.findById(1001L)).thenReturn(task(TaskStatus.MUTUAL_CHECK_REVIEWING));
        ReviewOpinionRecord opinion = new ReviewOpinionRecord();
        opinion.setReviewRole(ReviewRole.PCB); opinion.setOpinionType(OpinionType.MUTUAL_CHECK_ITEM);
        opinion.setStatus("PENDING_CONFIRMATION");
        when(opinionMapper.findByTaskId(1001L)).thenReturn(List.of(opinion));
        assertThatThrownBy(() -> service.transition(1001L, new WorkflowApplicationService.TransitionBatchCommand(List.of(WorkflowAction.PENDING_FINISH), null, List.of()), "BMS010"))
                .isInstanceOf(BusinessException.class)
                .hasMessage("互检单意见尚未全部确认通过，不能提交审核");
    }

    @Test
    void shouldRejectPcbPrepareFinishWhenMutualReviewerHasNotSubmitted() {
        ReviewTaskRecord task = task(TaskStatus.MUTUAL_CHECK_REVIEWING);
        task.setMutualCheckReviewerEmployeeNos("BMS020");
        when(taskMapper.findById(1001L)).thenReturn(task);
        when(opinionMapper.findByTaskId(1001L)).thenReturn(List.of());

        assertThatThrownBy(() -> service.transition(1001L, new WorkflowApplicationService.TransitionBatchCommand(List.of(WorkflowAction.PENDING_FINISH), null, List.of()), "BMS010"))
                .isInstanceOf(BusinessException.class)
                .hasMessage("互检单意见尚未全部确认通过，不能提交审核；以下评审人尚未确认提交：姓名未维护");
    }

    @Test
    void shouldRejectOriginalFileFromEarlierStage() {
        when(taskMapper.findById(1001L)).thenReturn(task(ReviewType.SCHEMATIC, TaskStatus.SCHEMATIC_REVIEWING));
        when(opinionMapper.findByTaskId(1001L)).thenReturn(List.of());
        ReviewFileRecord file = new ReviewFileRecord();
        file.setUploadedStage(TaskStatus.DRAFT.name());
        file.setUploadedByEmployeeNo("BMS010");
        when(fileMapper.findLatestByTaskIdAndCategory(1001L, FileCategory.HARDWARE.name())).thenReturn(List.of(file));
        assertThatThrownBy(() -> service.transition(1001L, new WorkflowApplicationService.TransitionBatchCommand(List.of(WorkflowAction.PENDING_FINISH), null, List.of()), "BMS010"))
                .isInstanceOf(BusinessException.class)
                .hasMessage("请设计者上传最终版-F原理图");
    }

    @Test
    void shouldRejectDirectFinishFromReviewStage() {
        when(taskMapper.findById(1001L)).thenReturn(task(TaskStatus.MUTUAL_CHECK_REVIEWING));
        when(opinionMapper.findByTaskId(1001L)).thenReturn(List.of());
        assertThatThrownBy(() -> service.transition(1001L, new WorkflowApplicationService.TransitionBatchCommand(List.of(WorkflowAction.FINISH), null, List.of()), "BMS001"))
                .isInstanceOf(BusinessException.class)
                .hasMessage("仅任务设计者可以执行当前流程动作");
    }

    @Test
    void shouldStartSchematicReviewAfterHardwareManagerAssignsHardwareExpert() {
        ReviewTaskRecord task = task(ReviewType.SCHEMATIC, TaskStatus.MUTUAL_CHECK_REVIEWING);
        task.setReviewRoles("HARDWARE,EMC");
        task.setReviewerAssignments("EMC:BMS021");
        when(taskMapper.findById(1001L)).thenReturn(task);
        when(opinionMapper.findByTaskId(1001L)).thenReturn(List.of());
        when(fileMapper.findLatestByTaskIdAndCategory(1001L, "HARDWARE")).thenReturn(List.of(designerFile()));
        when(taskMapper.update(any())).thenReturn(1);
        when(taskMapper.updateAssignedReviewerEmployeeNos(any())).thenReturn(1);
        when(reviewerWhitelistApplicationService.findSystemRoleEmployeeNos(SystemRole.PCB_LEADER)).thenReturn(List.of("BMS001"));
        when(reviewerWhitelistApplicationService.findSystemRoleEmployeeNos(SystemRole.HARDWARE_MANAGER)).thenReturn(List.of("BMS002"));
        when(flowMapper.nextId()).thenReturn(3L);
        when(reviewerWhitelistApplicationService.hasSystemRole("BMS010", SystemRole.HARDWARE_MANAGER)).thenReturn(true);

        WorkflowApplicationService.WorkflowView assignmentView = service.transition(1001L, new WorkflowApplicationService.TransitionBatchCommand(List.of(WorkflowAction.START_SCHEMATIC_EXPERT_ASSIGNMENT), null, List.of()), "BMS010");

        assertThat(assignmentView.toStatus()).isEqualTo(TaskStatus.SCHEMATIC_EXPERT_PENDING_ASSIGNMENT);
        assertThat(assignmentView.assignedReviewerEmployeeNos()).isEmpty();

        WorkflowApplicationService.WorkflowView view = service.transition(1001L, new WorkflowApplicationService.TransitionBatchCommand(List.of(WorkflowAction.START_SCHEMATIC_EXPERT_REVIEW), null, List.of(), List.of(
                        new TaskReviewerAssignment(ReviewRole.HARDWARE, List.of("BMS020")))), "BMS010");

        assertThat(view.toStatus()).isEqualTo(TaskStatus.SCHEMATIC_REVIEWING);
        assertThat(view.assignedReviewerEmployeeNos()).containsExactlyInAnyOrder("BMS020", "BMS021");
        ArgumentCaptor<ReviewTaskRecord> taskCaptor = ArgumentCaptor.forClass(ReviewTaskRecord.class);
        verify(taskMapper, times(2)).update(taskCaptor.capture());
        assertThat(taskCaptor.getAllValues().get(1).getReviewerAssignments())
                .isEqualTo("EMC:BMS021;HARDWARE:BMS020");
        verify(reviewMailNotificationApplicationService).enqueueSchematicReviewStarted(any());
    }

    @Test
    void shouldRejectPcbMutualCheckAssignmentForUserWithoutPcbLeaderRole() {
        ReviewTaskRecord task = task(TaskStatus.MUTUAL_CHECK_PENDING_ASSIGNMENT);
        when(taskMapper.findById(1001L)).thenReturn(task);
        when(reviewerWhitelistApplicationService.findPeopleByEmployeeNos(List.of("BMS020")))
                .thenReturn(List.of(new ReviewerWhitelistApplicationService.WhitelistPersonView("BMS020", null, null, null, null)));
        when(reviewerWhitelistApplicationService.hasSystemRole("BMS001", SystemRole.PCB_LEADER)).thenReturn(false);

        assertThatThrownBy(() -> service.transition(1001L, new WorkflowApplicationService.TransitionBatchCommand(List.of(WorkflowAction.START_PCB_MATUAL_REVIEW), null, List.of("BMS020")), "BMS001"))
                .isInstanceOf(BusinessException.class)
                .hasMessage("仅具备 PCB-LEADER 角色的用户可以分配 PCB 互检单评审人员");
    }

    @Test
    void shouldRejectSchematicMutualCheckAssignmentForUnspecifiedSchematicLeader() {
        ReviewTaskRecord task = task(ReviewType.SCHEMATIC, TaskStatus.MUTUAL_CHECK_PENDING_ASSIGNMENT);
        task.setExpertLeaderEmployeeNo("BMS001");
        when(taskMapper.findById(1001L)).thenReturn(task);
        when(reviewerWhitelistApplicationService.findPeopleByEmployeeNos(List.of("BMS020")))
                .thenReturn(List.of(new ReviewerWhitelistApplicationService.WhitelistPersonView("BMS020", null, null, null, null)));
        when(reviewerWhitelistApplicationService.hasSystemRole("BMS002", SystemRole.SCHEMATIC_LEADER)).thenReturn(true);

        assertThatThrownBy(() -> service.transition(1001L, new WorkflowApplicationService.TransitionBatchCommand(List.of(WorkflowAction.START_SCHEMATIC_MATUAL_REVIEW), null, List.of("BMS020")), "BMS002"))
                .isInstanceOf(BusinessException.class)
                .hasMessage("仅任务指定且具备 SCHEMATIC-LEADER 角色的原理图组长可以分配互检单评审人员");
    }

    @Test
    void shouldRejectSchematicReviewWhenMutualReviewerHasNotSubmitted() {
        ReviewTaskRecord task = task(ReviewType.SCHEMATIC, TaskStatus.MUTUAL_CHECK_REVIEWING);
        task.setReviewRoles("HARDWARE");
        task.setMutualCheckReviewerEmployeeNos("BMS020");
        when(taskMapper.findById(1001L)).thenReturn(task);
        when(opinionMapper.findByTaskId(1001L)).thenReturn(List.of());

        assertThatThrownBy(() -> service.transition(1001L, new WorkflowApplicationService.TransitionBatchCommand(List.of(WorkflowAction.START_SCHEMATIC_EXPERT_ASSIGNMENT), null, List.of()), "BMS010"))
                .isInstanceOf(BusinessException.class)
                .hasMessage("互检单意见尚未全部确认通过，不能开启硬件专家分配；以下评审人尚未确认提交：姓名未维护");
    }

    @Test
    void shouldRejectPcbMutualAssignmentWhenAProcessOpinionIsNotConfirmed() {
        when(taskMapper.findById(1001L)).thenReturn(task(TaskStatus.PCB_PROCESS_STRUCTURE_REVIEWING));
        ReviewOpinionRecord opinion = new ReviewOpinionRecord();
        opinion.setReviewRole(ReviewRole.PROCESS); opinion.setOpinionType(OpinionType.REVIEW);
        opinion.setStatus("PENDING_CONFIRMATION");
        when(opinionMapper.findByTaskId(1001L)).thenReturn(List.of(opinion));

        assertThatThrownBy(() -> service.transition(1001L, new WorkflowApplicationService.TransitionBatchCommand(List.of(WorkflowAction.START_PCB_MATUAL_ASSIGNMENT), null, List.of()), "BMS010"))
                .isInstanceOf(BusinessException.class)
                .hasMessage("工艺或结构评审意见尚未全部确认通过，不能开启互检单分配");
    }

    @Test
    void shouldRejectPcbMutualAssignmentWhenOptionalReviewerHasNotSubmitted() {
        ReviewTaskRecord task = task(TaskStatus.PCB_PROCESS_STRUCTURE_REVIEWING);
        task.setReviewerAssignments("PROCESS:BMS020");
        when(taskMapper.findById(1001L)).thenReturn(task);
        when(opinionMapper.findByTaskId(1001L)).thenReturn(List.of());
        when(fileMapper.findLatestByTaskIdAndCategory(1001L, "PROCESS")).thenReturn(List.of(designerFile()));
        when(fileMapper.findLatestByTaskIdAndCategory(1001L, "STRUCTURE")).thenReturn(List.of(designerFile()));
        assertThatThrownBy(() -> service.transition(1001L, new WorkflowApplicationService.TransitionBatchCommand(List.of(WorkflowAction.START_PCB_MATUAL_ASSIGNMENT), null, List.of()), "BMS010"))
                .isInstanceOf(BusinessException.class)
                .hasMessage("工艺或结构评审意见尚未全部确认通过，不能开启互检单分配；以下评审人尚未确认提交：姓名未维护");
    }

    @Test
    void shouldIgnorePcbReviewOpinionWhenStartingPcbMutualAssignment() {
        ReviewTaskRecord task = task(TaskStatus.PCB_PROCESS_STRUCTURE_REVIEWING);
        task.setReviewerAssignments("PROCESS:BMS020");
        ReviewOpinionRecord noOpinion = new ReviewOpinionRecord();
        noOpinion.setReviewRole(ReviewRole.PROCESS); noOpinion.setOpinionType(OpinionType.REVIEW);
        noOpinion.setRaisedByEmployeeNo("BMS020");
        noOpinion.setNoOpinion(true);
        noOpinion.setStatus("CONFIRMED_PASS");
        ReviewOpinionRecord pendingPcbOpinion = new ReviewOpinionRecord();
        pendingPcbOpinion.setReviewRole(ReviewRole.PCB); pendingPcbOpinion.setOpinionType(OpinionType.REVIEW);
        pendingPcbOpinion.setStatus("PENDING_CONFIRMATION");
        when(taskMapper.findById(1001L)).thenReturn(task);
        when(opinionMapper.findByTaskId(1001L)).thenReturn(List.of(noOpinion, pendingPcbOpinion));
        when(opinionMapper.findSubmissionsByTaskId(1001L)).thenReturn(List.of(new ReviewSubmissionRecord(TaskStatus.PCB_PROCESS_STRUCTURE_REVIEWING, ReviewRole.PROCESS, "BMS020")));
        when(fileMapper.findLatestByTaskIdAndCategory(1001L, "PROCESS")).thenReturn(List.of(designerFile()));
        when(fileMapper.findLatestByTaskIdAndCategory(1001L, "STRUCTURE")).thenReturn(List.of(designerFile()));
        ReviewFileRecord pcb = designerFile();
        pcb.setUploadedStage(TaskStatus.PCB_PROCESS_STRUCTURE_REVIEWING.name());
        when(fileMapper.findLatestByTaskIdAndCategory(1001L, "PCB")).thenReturn(List.of(pcb));
        when(taskMapper.update(any())).thenReturn(1);
        when(flowMapper.nextId()).thenReturn(4L);

        WorkflowApplicationService.WorkflowView view = service.transition(1001L, new WorkflowApplicationService.TransitionBatchCommand(List.of(WorkflowAction.START_PCB_MATUAL_ASSIGNMENT), null, List.of()), "BMS010");

        assertThat(view.toStatus()).isEqualTo(TaskStatus.MUTUAL_CHECK_PENDING_ASSIGNMENT);
    }

    @Test
    void shouldPrepareSchematicFinishAfterAssignedExpertSubmitted() {
        ReviewTaskRecord task = task(ReviewType.SCHEMATIC, TaskStatus.SCHEMATIC_REVIEWING);
        task.setReviewerAssignments("HARDWARE:BMS020");
        ReviewOpinionRecord schematicOpinion = new ReviewOpinionRecord();
        schematicOpinion.setReviewRole(ReviewRole.HARDWARE); schematicOpinion.setOpinionType(OpinionType.REVIEW);
        schematicOpinion.setRaisedByEmployeeNo("BMS020");
        schematicOpinion.setStatus("CONFIRMED_PASS");
        ReviewOpinionRecord pendingMutualOpinion = new ReviewOpinionRecord();
        pendingMutualOpinion.setReviewRole(ReviewRole.PCB); pendingMutualOpinion.setOpinionType(OpinionType.REVIEW);
        pendingMutualOpinion.setStatus("PENDING_CONFIRMATION");
        when(taskMapper.findById(1001L)).thenReturn(task);
        when(opinionMapper.findByTaskId(1001L)).thenReturn(List.of(schematicOpinion, pendingMutualOpinion));
        when(opinionMapper.findSubmissionsByTaskId(1001L)).thenReturn(List.of(new ReviewSubmissionRecord(TaskStatus.SCHEMATIC_REVIEWING, ReviewRole.HARDWARE, "BMS020")));
        ReviewFileRecord file = new ReviewFileRecord();
        file.setUploadedStage(TaskStatus.SCHEMATIC_REVIEWING.name());
        file.setUploadedByEmployeeNo("BMS010");
        file.setUploadedAt(LocalDateTime.now());
        when(fileMapper.findLatestByTaskIdAndCategory(1001L, FileCategory.HARDWARE.name())).thenReturn(List.of(file));
        when(taskMapper.update(any())).thenReturn(1);

        WorkflowApplicationService.WorkflowView view = service.transition(1001L, new WorkflowApplicationService.TransitionBatchCommand(List.of(WorkflowAction.PENDING_FINISH), null, List.of()), "BMS010");

        assertThat(view.toStatus()).isEqualTo(TaskStatus.PENDING_FINISH);
    }

    @Test
    void shouldRequireLatestProcessAndStructureFilesBeforePcbMutualAssignment() {
        when(taskMapper.findById(1001L)).thenReturn(task(TaskStatus.PCB_PROCESS_STRUCTURE_REVIEWING));
        when(opinionMapper.findByTaskId(1001L)).thenReturn(List.of());
        when(fileMapper.findLatestByTaskIdAndCategory(1001L, "PROCESS")).thenReturn(List.of(designerFile()));
        when(fileMapper.findLatestByTaskIdAndCategory(1001L, "STRUCTURE")).thenReturn(List.of());

        assertThatThrownBy(() -> service.transition(1001L, new WorkflowApplicationService.TransitionBatchCommand(List.of(WorkflowAction.START_PCB_MATUAL_ASSIGNMENT), null, List.of()), "BMS010"))
                .isInstanceOf(BusinessException.class)
                .hasMessage("请先上传结构图文件");
    }

    @Test
    void shouldReportMissingTaskWhenStatusUpdateDoesNotPersist() {
        when(taskMapper.findById(1001L)).thenReturn(task(TaskStatus.PENDING_FINISH));
        when(opinionMapper.findByTaskId(1001L)).thenReturn(List.of());
        when(taskMapper.update(any())).thenReturn(0);

        assertThatThrownBy(() -> service.transition(1001L, new WorkflowApplicationService.TransitionBatchCommand(List.of(WorkflowAction.FINISH), null, List.of()), "BMS001"))
                .isInstanceOf(BusinessException.class)
                .hasMessage("任务不存在");
    }

    @Test
    void shouldRequireLatestSchematicFileBeforeExpertAssignment() {
        when(taskMapper.findById(1001L)).thenReturn(task(ReviewType.SCHEMATIC, TaskStatus.MUTUAL_CHECK_REVIEWING));
        assertThatThrownBy(() -> service.transition(1001L, new WorkflowApplicationService.TransitionBatchCommand(List.of(WorkflowAction.START_SCHEMATIC_EXPERT_ASSIGNMENT), null, List.of()), "BMS010"))
                .hasMessage("请设计者上传最终版-F原理图");
        when(fileMapper.findLatestByTaskIdAndCategory(1001L, "HARDWARE")).thenReturn(List.of(designerFile()));
        when(taskMapper.update(any())).thenReturn(1);
        assertThat(service.transition(1001L, new WorkflowApplicationService.TransitionBatchCommand(List.of(WorkflowAction.START_SCHEMATIC_EXPERT_ASSIGNMENT), null, List.of()), "BMS010").toStatus())
                .isEqualTo(TaskStatus.SCHEMATIC_EXPERT_PENDING_ASSIGNMENT);
    }

    @Test
    void shouldBlockReturnedExpertsUntilResubmissionAndReportTheirNames() {
        ReviewTaskRecord task = task(TaskStatus.PCB_EXPERT_REVIEWING);
        task.setReviewRoles("PCB,PROCESS");
        task.setReviewerAssignments("PCB:BMS020"); task.setAssignedReviewerEmployeeNos("BMS020");
        when(taskMapper.findById(1001L)).thenReturn(task);
        var old = new ReviewOpinionRecord(); old.setReviewRole(ReviewRole.PCB); old.setOpinionType(OpinionType.REVIEW);
        old.setRaisedByEmployeeNo("BMS020"); old.setStatus("CONFIRMED_PASS");
        when(opinionMapper.findByTaskId(1001L)).thenReturn(List.of(old));
        var returned = new TaskFlowRecord(); returned.setAction("RETURN"); returned.setToStatus("PCB_EXPERT_REVIEWING");
        when(flowMapper.findByTaskId(1001L)).thenReturn(List.of(returned));
        when(reviewerWhitelistApplicationService.findReviewerProfilesByEmployeeNos(List.of("BMS020"))).thenReturn(java.util.Map.of(
                "BMS020", new ReviewerWhitelistApplicationService.ReviewerProfile("张工", "BMS硬件开发部")));
        assertThatThrownBy(() -> service.transition(1001L, new WorkflowApplicationService.TransitionBatchCommand(List.of(WorkflowAction.START_PCB_PROCESS_STRUCTURE_REVIEW), null, List.of()), "BMS010"))
                .hasMessageContaining("以下评审人尚未确认提交：张工");
    }

    private ReviewFileRecord designerFile() {
        var file = new ReviewFileRecord(); file.setUploadedByEmployeeNo("BMS010"); file.setUploadedStage("MUTUAL_CHECK_REVIEWING"); return file;
    }

    private ReviewTaskRecord task(TaskStatus status) {
        return task(ReviewType.PCB, status);
    }

    private ReviewTaskRecord task(ReviewType reviewType, TaskStatus status) {
        ReviewTaskRecord task = new ReviewTaskRecord();
        task.setId(1001L);
        task.setReviewType(reviewType.name());
        task.setTaskName("BMS PCB评审");
        task.setProjectName("BMS");
        task.setDesignerEmployeeNo("BMS010");
        task.setExpertLeaderEmployeeNo("BMS010");
        task.setDesignName("BMS-P1");
        task.setStatus(status.name());
        task.setInitialFileIds("");
        task.setVersion(0L);
        return task;
    }
}
