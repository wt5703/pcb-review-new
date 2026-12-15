package com.bms.review.application;

import com.bms.identity.infrastructure.UserCenterUserProfileClient;
import com.bms.task.application.TaskProcessorAuthorizationService;
import com.bms.review.domain.OpinionSeverity;
import com.bms.review.domain.OpinionType;
import com.bms.review.domain.ReviewRole;
import com.bms.task.domain.TaskStatus;
import com.bms.review.domain.OpinionStatus;
import com.bms.review.domain.ReplyType;
import com.bms.review.infrastructure.OpinionReplyRecord;
import com.bms.review.infrastructure.OpinionConfirmationRecord;
import com.bms.review.infrastructure.ReviewOpinionMapper;
import com.bms.review.infrastructure.ReviewOpinionRecord;
import com.bms.review.infrastructure.ReviewSubmissionRecord;
import com.bms.review.infrastructure.TaskCheckItemMapper;
import com.bms.task.domain.ReviewType;
import com.bms.task.infrastructure.ReviewTaskMapper;
import com.bms.task.infrastructure.ReviewTaskRecord;
import com.bms.workflow.application.StructureWorkflowApplicationService;
import com.bms.workflow.infrastructure.PcbBranchRecord;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.BeforeEach;
import org.mockito.ArgumentCaptor;

import java.util.List;
import java.util.ArrayList;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * @author 王涛
 * @date 2026-09-15
 * @description 验证互检额外意见可进入统一闭环，以及设计者答复后由原提出人确认通过的主状态和历史记录写入行为。
 */
class OpinionApplicationServiceTest {
    private final ReviewOpinionMapper opinionMapper = mock(ReviewOpinionMapper.class);
    private final ReviewTaskMapper taskMapper = mock(ReviewTaskMapper.class);
    private final TaskCheckItemMapper taskCheckItemMapper = mock(TaskCheckItemMapper.class);
    private final TaskProcessorAuthorizationService taskProcessorAuthorizationService = mock(TaskProcessorAuthorizationService.class);
    private final UserCenterUserProfileClient userProfileClient = mock(UserCenterUserProfileClient.class);
    private final StructureWorkflowApplicationService branches = mock(StructureWorkflowApplicationService.class);
    private final OpinionApplicationService service = new OpinionApplicationService(opinionMapper, taskMapper, taskCheckItemMapper,
            taskProcessorAuthorizationService, userProfileClient, mock(org.springframework.context.ApplicationEventPublisher.class), branches);
    private final List<ReviewSubmissionRecord> submissions = new ArrayList<>();

    @BeforeEach
    void mockUserProfiles() {
        when(opinionMapper.findByIdForUpdate(org.mockito.ArgumentMatchers.anyLong()))
                .thenAnswer(invocation -> opinionMapper.findById(invocation.getArgument(0)));
        when(opinionMapper.findSubmissionsByTaskId(1001L)).thenAnswer(invocation -> List.copyOf(submissions));
        when(opinionMapper.insertSubmission(org.mockito.ArgumentMatchers.eq(1001L), any(), any(), any())).thenAnswer(invocation -> {
            submissions.add(new ReviewSubmissionRecord(invocation.getArgument(1), invocation.getArgument(2), invocation.getArgument(3)));
            return 1;
        });
        when(userProfileClient.getByEmployeeNo(any())).thenAnswer(invocation -> {
            String employeeNo = invocation.getArgument(0);
            return new UserCenterUserProfileClient.UserProfile(employeeNo, employeeNo, null, null, null);
        });
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"PCB", "EMC", "HARDWARE"})
    void shouldRecordEveryInitialExpertCompletionWithoutChangingWorkflowAssignments(String role) {
        var task = task("BMS009");
        task.setStatus(TaskStatus.PCB_EXPERT_REVIEWING.name());
        task.setReviewerAssignments(role + ":BMS020");
        task.setAssignedReviewerEmployeeNos("BMS020");
        when(taskMapper.findById(1001L)).thenReturn(task);
        when(taskMapper.updateAssignedReviewerEmployeeNos(any())).thenReturn(1);
        var passed = opinion(31L, 1001L, "BMS020", OpinionStatus.CONFIRMED_PASS);
        passed.setReviewRole(ReviewRole.valueOf(role)); passed.setOpinionType(OpinionType.REVIEW);
        passed.setDraft(true);
        when(opinionMapper.findByTaskId(1001L)).thenReturn(List.of(passed));
        assertThat(service.summaryFiltered(1001L, List.of(ReviewRole.valueOf(role)), null).unsubmittedReviewers()).hasSize(1);
        passed.setDraft(false);
        assertThat(service.summaryFiltered(1001L, List.of(ReviewRole.valueOf(role)), null).unsubmittedReviewers()).isEmpty();
        service.submitNoOpinion(1001L, ReviewRole.valueOf(role), OpinionType.REVIEW, "BMS020", "张工");
        assertThat(submissions).hasSize(1);

        assertThat(task.getAssignedReviewerEmployeeNos()).isEqualTo("BMS020");
        assertThat(service.summaryFiltered(1001L, List.of(ReviewRole.valueOf(role)), null).unsubmittedReviewers()).isEmpty();
    }

    @Test
    void shouldRequireEveryReviewerToCompleteEvenWhenAllOpinionsPassed() {
        var task = task("BMS009");
        task.setStatus(TaskStatus.PCB_PROCESS_STRUCTURE_REVIEWING.name());
        task.setReviewerAssignments("PROCESS:BMS020;STRUCTURE:BMS021");
        task.setAssignedReviewerEmployeeNos("BMS020,BMS021");
        var process = opinion(31L, 1001L, "BMS020", OpinionStatus.CONFIRMED_PASS);
        process.setReviewRole(ReviewRole.PROCESS); process.setOpinionType(OpinionType.REVIEW);
        var structure = opinion(32L, 1001L, "BMS021", OpinionStatus.CONFIRMED_PASS);
        structure.setReviewRole(ReviewRole.STRUCTURE); structure.setOpinionType(OpinionType.REVIEW);
        when(taskMapper.findById(1001L)).thenReturn(task);
        when(branches.find(1001L, "PROCESS")).thenReturn(new PcbBranchRecord());
        when(branches.find(1001L, "STRUCTURE")).thenReturn(new PcbBranchRecord());
        when(opinionMapper.findByTaskId(1001L)).thenReturn(List.of(process, structure));
        when(taskMapper.updateAssignedReviewerEmployeeNos(any())).thenReturn(1);

        service.submitNoOpinion(1001L, ReviewRole.PROCESS, OpinionType.REVIEW, "BMS020", "张工");
        assertThat(task.getAssignedReviewerEmployeeNos()).isEqualTo("BMS020,BMS021");
        assertThat(service.summaryFiltered(1001L, null, null).unsubmittedReviewers()).isEmpty();
        assertThat(submissions).extracting(ReviewSubmissionRecord::reviewRole).containsExactly(ReviewRole.PROCESS);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.submitNoOpinion(1001L, ReviewRole.PROCESS, OpinionType.REVIEW, "BMS020", "张工")).hasMessage("当前评审阶段已确认提交");

        service.submitNoOpinion(1001L, ReviewRole.STRUCTURE, OpinionType.REVIEW, "BMS021", "李工");
        assertThat(task.getAssignedReviewerEmployeeNos()).isEqualTo("BMS020,BMS021");
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {true, false})
    void shouldOnlyMarkMutualItemPassedWhenConfirmationPasses(boolean passed) {
        var opinion = opinion(31L, 1001L, "BMS020", OpinionStatus.PENDING_CONFIRMATION);
        opinion.setReviewRole(ReviewRole.PCB); opinion.setOpinionType(OpinionType.MUTUAL_CHECK_ITEM);
        opinion.setSourceItemId(71L);
        when(opinionMapper.findById(31L)).thenReturn(opinion);
        when(taskMapper.findById(1001L)).thenReturn(task("BMS009"));
        OpinionReplyRecord reply = new OpinionReplyRecord(); reply.setId(41L);
        when(opinionMapper.findLatestReply(31L)).thenReturn(reply);
        when(opinionMapper.updateStatus(any())).thenReturn(1);
        when(taskCheckItemMapper.markConfirmedPass(1001L, 71L)).thenReturn(1);
        service.confirm(31L, new OpinionApplicationService.ConfirmOpinionCommand(passed, "确认"), "BMS020");
        verify(taskCheckItemMapper, org.mockito.Mockito.times(passed ? 1 : 0)).markConfirmedPass(1001L, 71L);
    }

    @Test
    void shouldRecordCompletionSeparatelyFromExistingOpinions() {
        ReviewTaskRecord task = task("BMS009");
        task.setStatus("PCB_EXPERT_REVIEWING"); task.setReviewerAssignments("PCB:BMS020");
        task.setAssignedReviewerEmployeeNos("BMS020");
        var old = opinion(31L, 1001L, "BMS020", OpinionStatus.CONFIRMED_PASS);
        old.setReviewRole(ReviewRole.PCB); old.setOpinionType(OpinionType.REVIEW);
        when(taskMapper.findById(1001L)).thenReturn(task);
        when(opinionMapper.findByTaskId(1001L)).thenReturn(List.of(old));
        when(taskMapper.updateAssignedReviewerEmployeeNos(any())).thenReturn(1);
        assertThat(service.summaryFiltered(1001L, List.of(ReviewRole.PCB), null).unsubmittedReviewers()).isEmpty();
        assertThat(submissions).isEmpty();
        service.submitNoOpinion(1001L, ReviewRole.PCB, OpinionType.REVIEW, "BMS020", "专家");
        assertThat(submissions).hasSize(1);
        assertThat(service.summaryFiltered(1001L, List.of(ReviewRole.PCB), null).unsubmittedReviewers()).isEmpty();
        assertThat(old.getStatus()).isEqualTo("CONFIRMED_PASS");
    }

    @Test
    void shouldRaiseMutualExtraOpinion() {
        when(taskMapper.findById(1001L)).thenReturn(task("BMS009"));
        when(opinionMapper.nextOpinionId()).thenReturn(31L);

        OpinionApplicationService.OpinionView view = service.raise(new OpinionApplicationService.RaiseOpinionCommand(1001L,
                ReviewRole.PCB, OpinionType.REVIEW, null, "补充检查发现的问题", "<p>补充检查发现的问题</p>", OpinionSeverity.GENERAL, null), "BMS020", "BMS020");

        assertThat(view.id()).isEqualTo(31L);
        assertThat(view.status()).isEqualTo(OpinionStatus.PENDING_REPLY);
        assertThat(view.raisedByName()).isEqualTo("BMS020");
        ArgumentCaptor<ReviewOpinionRecord> recordCaptor = ArgumentCaptor.forClass(ReviewOpinionRecord.class);
        verify(opinionMapper).insert(recordCaptor.capture());
        assertThat(recordCaptor.getValue().getComment()).isEqualTo("补充检查发现的问题");
        assertThat(recordCaptor.getValue().getRichText()).isEqualTo("<p>补充检查发现的问题</p>");
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.NullAndEmptySource
    @org.junit.jupiter.params.provider.ValueSource(strings = {"  "})
    void shouldRaiseOpinionWithoutRichText(String richText) {
        when(taskMapper.findById(1001L)).thenReturn(task("BMS009"));
        when(opinionMapper.nextOpinionId()).thenReturn(31L);

        var opinion = service.raise(new OpinionApplicationService.RaiseOpinionCommand(1001L,
                ReviewRole.PCB, OpinionType.REVIEW, null, "检查说明", richText, OpinionSeverity.GENERAL, null), "BMS020", "BMS020");

        assertThat(opinion.richText()).isEqualTo("检查说明");
    }

    @Test
    void shouldReplyAndConfirmWithoutRestartingReview() {
        ReviewOpinionRecord opinion = opinion(31L, 1001L, "BMS020", OpinionStatus.PENDING_REPLY);
        when(opinionMapper.findById(31L)).thenReturn(opinion);
        when(taskMapper.findById(1001L)).thenReturn(task("BMS009"));
        when(opinionMapper.nextReplyId()).thenReturn(41L);
        when(opinionMapper.findLatestReply(31L)).thenReturn(null);
        when(opinionMapper.updateStatus(any(ReviewOpinionRecord.class))).thenReturn(1, 1);

        OpinionApplicationService.OpinionView replied = service.reply(31L,
                new OpinionApplicationService.ReplyOpinionCommand(ReplyType.ACCEPT, "已上传新设计文件"),
                "BMS009");

        OpinionReplyRecord persistedReply = new OpinionReplyRecord();
        persistedReply.setId(41L);
        persistedReply.setReplyNo(1);
        when(opinionMapper.findLatestReply(31L)).thenReturn(persistedReply);
        when(opinionMapper.nextConfirmationId()).thenReturn(51L);
        OpinionApplicationService.OpinionView confirmed = service.confirm(31L,
                new OpinionApplicationService.ConfirmOpinionCommand(true, "确认通过"),
                "BMS020");

        assertThat(replied.status()).isEqualTo(OpinionStatus.PENDING_CONFIRMATION);
        assertThat(confirmed.status()).isEqualTo(OpinionStatus.CONFIRMED_PASS);
        verify(opinionMapper).insertReply(any(OpinionReplyRecord.class));
        verify(opinionMapper).insertConfirmation(any());
    }

    @Test
    void shouldRecordCompletionWithoutChangingWorkflowAssignments() {
        ReviewTaskRecord activeTask = task("BMS009");
        activeTask.setStatus(TaskStatus.PCB_EXPERT_REVIEWING.name());
        activeTask.setReviewerAssignments("PCB:BMS020");
        activeTask.setAssignedReviewerEmployeeNos("BMS020");
        ReviewOpinionRecord opinion = opinion(31L, 1001L, "BMS020", OpinionStatus.PENDING_CONFIRMATION);
        opinion.setReviewRole(ReviewRole.PCB); opinion.setOpinionType(OpinionType.REVIEW);
        OpinionReplyRecord reply = new OpinionReplyRecord();
        reply.setId(41L);
        when(taskMapper.findById(1001L)).thenReturn(activeTask);
        when(opinionMapper.findById(31L)).thenReturn(opinion);
        when(opinionMapper.findLatestReply(31L)).thenReturn(reply);
        when(opinionMapper.nextConfirmationId()).thenReturn(51L);
        when(opinionMapper.findByTaskId(1001L)).thenReturn(List.of(opinion));
        when(opinionMapper.updateStatus(any())).thenReturn(1);
        when(taskMapper.updateAssignedReviewerEmployeeNos(any())).thenReturn(1);

        service.confirm(31L, new OpinionApplicationService.ConfirmOpinionCommand(true, "确认通过"),
                "BMS020");

        assertThat(activeTask.getAssignedReviewerEmployeeNos()).isEqualTo("BMS020");

        service.submitNoOpinion(1001L, ReviewRole.PCB, OpinionType.REVIEW, "BMS020", "BMS020");

        assertThat(activeTask.getAssignedReviewerEmployeeNos()).isEqualTo("BMS020");
        verify(taskMapper, org.mockito.Mockito.never()).updateAssignedReviewerEmployeeNos(any());
    }

    @Test
    void shouldRejectSubmissionWhenReviewerHasUnconfirmedOpinion() {
        ReviewTaskRecord activeTask = task("BMS009");
        activeTask.setStatus(TaskStatus.PCB_EXPERT_REVIEWING.name());
        activeTask.setReviewerAssignments("PCB:BMS020");
        activeTask.setAssignedReviewerEmployeeNos("BMS020");
        ReviewOpinionRecord opinion = opinion(31L, 1001L, "BMS020", OpinionStatus.PENDING_CONFIRMATION);
        opinion.setReviewRole(ReviewRole.PCB); opinion.setOpinionType(OpinionType.REVIEW);
        when(taskMapper.findById(1001L)).thenReturn(activeTask);
        when(opinionMapper.findByTaskId(1001L)).thenReturn(List.of(opinion));

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.submitNoOpinion(1001L, ReviewRole.PCB, OpinionType.REVIEW, "BMS020", "BMS020"))
                .isInstanceOf(com.bms.common.BusinessException.class)
                .hasMessage("仍存在未答复、未确认或未确认通过的评审意见，不能确认提交");
    }

    @Test
    void shouldRejectMutualCheckSubmissionWhenExtraOpinionIsNotConfirmedPass() {
        ReviewTaskRecord activeTask = task("BMS009");
        activeTask.setAssignedReviewerEmployeeNos("BMS020");
        ReviewOpinionRecord checkItemOpinion = opinion(31L, 1001L, "BMS020", OpinionStatus.CONFIRMED_PASS);
        checkItemOpinion.setReviewRole(ReviewRole.PCB); checkItemOpinion.setOpinionType(OpinionType.MUTUAL_CHECK_ITEM);
        ReviewOpinionRecord extraOpinion = opinion(32L, 1001L, "BMS020", OpinionStatus.PENDING_CONFIRMATION);
        extraOpinion.setReviewRole(ReviewRole.PCB); extraOpinion.setOpinionType(OpinionType.REVIEW);
        when(taskMapper.findById(1001L)).thenReturn(activeTask);
        when(opinionMapper.findByTaskId(1001L)).thenReturn(List.of(checkItemOpinion, extraOpinion));

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.submitNoOpinion(1001L, ReviewRole.PCB, OpinionType.REVIEW, "BMS020", "BMS020"))
                .isInstanceOf(com.bms.common.BusinessException.class)
                .hasMessage("仍存在未答复、未确认或未确认通过的评审意见，不能确认提交");
    }

    @Test
    void shouldAllowMutualCheckSubmissionWhenCheckItemAndExtraOpinionsAreConfirmedPass() {
        ReviewTaskRecord activeTask = task("BMS009");
        activeTask.setAssignedReviewerEmployeeNos("BMS020");
        ReviewOpinionRecord checkItemOpinion = opinion(31L, 1001L, "BMS020", OpinionStatus.CONFIRMED_PASS);
        checkItemOpinion.setReviewRole(ReviewRole.PCB); checkItemOpinion.setOpinionType(OpinionType.MUTUAL_CHECK_ITEM);
        ReviewOpinionRecord extraOpinion = opinion(32L, 1001L, "BMS020", OpinionStatus.CONFIRMED_PASS);
        extraOpinion.setReviewRole(ReviewRole.PCB); extraOpinion.setOpinionType(OpinionType.REVIEW);
        when(taskMapper.findById(1001L)).thenReturn(activeTask);
        when(opinionMapper.findByTaskId(1001L)).thenReturn(List.of(checkItemOpinion, extraOpinion));
        when(taskMapper.updateAssignedReviewerEmployeeNos(any())).thenReturn(1);

        OpinionApplicationService.OpinionView view = service.submitNoOpinion(1001L, ReviewRole.PCB, OpinionType.REVIEW, "BMS020", "BMS020");

        assertThat(view.opinionType()).isEqualTo(OpinionType.REVIEW);
        assertThat(activeTask.getAssignedReviewerEmployeeNos()).isEqualTo("BMS020");
        verify(taskMapper, org.mockito.Mockito.never()).updateAssignedReviewerEmployeeNos(any());
    }

    @Test
    void shouldAllowSchematicReviewerToSubmitNoOpinionDuringMutualCheck() {
        ReviewTaskRecord activeTask = task("BMS009");
        activeTask.setReviewType(ReviewType.SCHEMATIC.name());
        activeTask.setStatus(TaskStatus.MUTUAL_CHECK_REVIEWING.name());
        activeTask.setAssignedReviewerEmployeeNos("BMS020");
        List<ReviewOpinionRecord> persistedOpinions = new ArrayList<>();
        when(taskMapper.findById(1001L)).thenReturn(activeTask);
        when(opinionMapper.findByTaskId(1001L)).thenAnswer(invocation -> persistedOpinions);
        when(opinionMapper.nextOpinionId()).thenReturn(31L);
        when(opinionMapper.insert(any())).thenAnswer(invocation -> {
            persistedOpinions.add(invocation.getArgument(0));
            return 1;
        });
        when(taskMapper.updateAssignedReviewerEmployeeNos(any())).thenReturn(1);

        OpinionApplicationService.OpinionView view = service.submitNoOpinion(1001L, ReviewRole.HARDWARE, OpinionType.REVIEW, "BMS020", "张工");

        assertThat(view.opinionType()).isEqualTo(OpinionType.REVIEW);
        assertThat(view.status()).isEqualTo(OpinionStatus.CONFIRMED_PASS);
        assertThat(activeTask.getAssignedReviewerEmployeeNos()).isEqualTo("BMS020");
        verify(taskMapper, org.mockito.Mockito.never()).updateAssignedReviewerEmployeeNos(any());
    }

    @Test
    void shouldRecordLegacyReviewerCompletionWithoutChangingWorkflowAssignments() {
        ReviewTaskRecord activeTask = task("BMS009");
        activeTask.setStatus(TaskStatus.PCB_EXPERT_REVIEWING.name());
        // 历史任务可能没有 reviewerAssignments 快照，但当前执行人快照仍表明该专家需要处理此节点。
        activeTask.setReviewerAssignments("");
        activeTask.setAssignedReviewerEmployeeNos("BMS020");
        List<ReviewOpinionRecord> persistedOpinions = new ArrayList<>();
        when(taskMapper.findById(1001L)).thenReturn(activeTask);
        when(opinionMapper.findByTaskId(1001L)).thenAnswer(invocation -> persistedOpinions);
        when(opinionMapper.nextOpinionId()).thenReturn(31L);
        when(opinionMapper.insert(any())).thenAnswer(invocation -> {
            persistedOpinions.add(invocation.getArgument(0));
            return 1;
        });
        when(taskMapper.updateAssignedReviewerEmployeeNos(any())).thenReturn(1);

        service.submitNoOpinion(1001L, ReviewRole.PCB, OpinionType.REVIEW, "BMS020", "张工");

        assertThat(activeTask.getAssignedReviewerEmployeeNos()).isEqualTo("BMS020");
        verify(taskMapper, org.mockito.Mockito.never()).updateAssignedReviewerEmployeeNos(any());
    }

    @Test
    void shouldSummarizeOpinionsByLifecycleStatus() {
        when(taskMapper.findById(1001L)).thenReturn(task("BMS009"));
        when(opinionMapper.findByTaskId(1001L)).thenReturn(List.of(
                opinion(31L, 1001L, "BMS020", OpinionStatus.PENDING_REPLY),
                opinion(32L, 1001L, "BMS020", OpinionStatus.CONFIRMED_PASS),
                opinion(33L, 1001L, "BMS020", OpinionStatus.CONFIRMED_PASS)));

        OpinionApplicationService.OpinionSummary summary = service.summaryFiltered(1001L, null, null);

        assertThat(summary.total()).isEqualTo(3);
        assertThat(summary.pendingReply()).isEqualTo(1);
        assertThat(summary.confirmedPass()).isEqualTo(2);
    }

    @Test
    void shouldExcludeSavedMutualCheckDraftFromDesignerReplySummary() {
        when(taskMapper.findById(1001L)).thenReturn(task("BMS009"));
        ReviewOpinionRecord savedDraft = opinion(31L, 1001L, "BMS020", OpinionStatus.PENDING_REPLY);
        savedDraft.setDraft(true);
        ReviewOpinionRecord publishedOpinion = opinion(32L, 1001L, "BMS020", OpinionStatus.PENDING_REPLY);
        when(opinionMapper.findByTaskId(1001L)).thenReturn(List.of(savedDraft, publishedOpinion));

        var summary = service.summaryFiltered(1001L, null, null);
        assertThat(summary.total()).isEqualTo(1);
        assertThat(summary.pendingReply()).isEqualTo(1);
    }

    @Test
    void shouldExposeEveryDesignerReplyWithItsPairedConfirmationWhenListingOpinions() {
        ReviewOpinionRecord opinion = opinion(31L, 1001L, "BMS020", OpinionStatus.PENDING_CONFIRMATION);
        OpinionReplyRecord reply = new OpinionReplyRecord();
        reply.setId(41L);
        reply.setOpinionId(31L);
        reply.setReplyNo(1);
        reply.setReplyType(ReplyType.ACCEPT.name());
        reply.setReason("已优化布局并更新文件");
        reply.setRepliedByEmployeeNo("BMS009");
        OpinionConfirmationRecord confirmation = new OpinionConfirmationRecord();
        confirmation.setId(51L);
        confirmation.setOpinionId(31L);
        confirmation.setReplyId(41L);
        confirmation.setPassed(true);
        confirmation.setConfirmedByEmployeeNo("BMS020");
        OpinionReplyRecord secondReply = new OpinionReplyRecord();
        secondReply.setId(42L);
        secondReply.setOpinionId(31L);
        secondReply.setReplyNo(2);
        secondReply.setReplyType(ReplyType.ACCEPT.name());
        secondReply.setReason("根据退回意见再次调整");
        secondReply.setRepliedByEmployeeNo("BMS009");
        OpinionConfirmationRecord secondConfirmation = new OpinionConfirmationRecord();
        secondConfirmation.setId(52L);
        secondConfirmation.setOpinionId(31L);
        secondConfirmation.setReplyId(42L);
        secondConfirmation.setPassed(false);
        secondConfirmation.setComment("仍需补充说明");
        secondConfirmation.setConfirmedByEmployeeNo("BMS020");
        when(taskMapper.findById(1001L)).thenReturn(task("BMS009"));
        when(opinionMapper.countPage(1001L, null, null, null, null, null)).thenReturn(1L);
        when(opinionMapper.findPage(1001L, null, null, null, null, null, 0L, 100)).thenReturn(List.of(opinion));
        when(opinionMapper.findRepliesByOpinionIds(List.of(31L))).thenReturn(List.of(reply, secondReply));
        when(opinionMapper.findConfirmationsByOpinionIds(List.of(31L))).thenReturn(List.of(confirmation, secondConfirmation));

        OpinionApplicationService.OpinionView view = service.listPage(1001L, null, null, null, null, "DESIGNER_REPLY", 1, 100, "BMS020").items().get(0);

        assertThat(view.replies()).hasSize(2);
        assertThat(view.replies().get(0).reason()).isEqualTo("已优化布局并更新文件");
        assertThat(view.replies().get(0).confirmation().passed()).isTrue();
        assertThat(view.replies().get(1).reason()).isEqualTo("根据退回意见再次调整");
        assertThat(view.replies().get(1).confirmation().comment()).isEqualTo("仍需补充说明");
    }

    private ReviewTaskRecord task(String designerEmployeeNo) {
        ReviewTaskRecord task = new ReviewTaskRecord();
        task.setId(1001L);
        task.setReviewType(ReviewType.PCB.name());
        task.setDesignerEmployeeNo(designerEmployeeNo);
        task.setStatus(TaskStatus.MUTUAL_CHECK_REVIEWING.name());
        task.setAssignedReviewerEmployeeNos("BMS020");
        return task;
    }

    private ReviewOpinionRecord opinion(long id, long taskId, String raisedByEmployeeNo, OpinionStatus status) {
        ReviewOpinionRecord opinion = new ReviewOpinionRecord();
        opinion.setId(id);
        opinion.setTaskId(taskId);
        opinion.setReviewRole(ReviewRole.PCB); opinion.setOpinionType(OpinionType.REVIEW);
        opinion.setComment("问题");
        opinion.setRaisedByEmployeeNo(raisedByEmployeeNo);
        opinion.setStatus(status.name());
        return opinion;
    }
}
