package com.bms.review.application;

import com.bms.identity.infrastructure.UserCenterUserProfileClient;
import com.bms.task.domain.TaskStatus;
import com.bms.task.application.TaskProcessorAuthorizationService;
import com.bms.review.domain.CheckResult;
import com.bms.review.infrastructure.CheckItemTemplateMapper;
import com.bms.review.infrastructure.CheckItemTemplateRecord;
import com.bms.review.infrastructure.TaskCheckItemMapper;
import com.bms.review.infrastructure.TaskCheckItemRecord;
import com.bms.review.infrastructure.ReviewOpinionMapper;
import com.bms.review.infrastructure.ReviewOpinionRecord;
import com.bms.task.domain.ReviewType;
import com.bms.task.infrastructure.ReviewTaskMapper;
import com.bms.task.infrastructure.ReviewTaskRecord;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.never;
import org.mockito.ArgumentCaptor;

/**
 * @author 王涛
 * @date 2026-09-15
 * @description 验证任务检查项模板同步、结果保存及不合格意见联动；填写内容的非空校验由前端负责。
 */
class TaskCheckItemApplicationServiceTest {
    private final ReviewTaskMapper taskMapper = mock(ReviewTaskMapper.class);
    private final CheckItemTemplateMapper templateMapper = mock(CheckItemTemplateMapper.class);
    private final TaskCheckItemMapper taskCheckItemMapper = mock(TaskCheckItemMapper.class);
    private final TaskProcessorAuthorizationService taskProcessorAuthorizationService = mock(TaskProcessorAuthorizationService.class);
    private final ReviewOpinionMapper opinionMapper = mock(ReviewOpinionMapper.class);
    private final UserCenterUserProfileClient userProfileClient = mock(UserCenterUserProfileClient.class);
    private final TaskCheckItemApplicationService service = new TaskCheckItemApplicationService(taskMapper, templateMapper,
            taskCheckItemMapper, taskProcessorAuthorizationService, opinionMapper, userProfileClient);

    @Test
    void shouldMaterializeCurrentTemplateForActiveTask() {
        ReviewTaskRecord task = task(TaskStatus.MUTUAL_CHECK_REVIEWING);
        CheckItemTemplateRecord sheet = template(29L, "工作表");
        CheckItemTemplateRecord category = template(30L, "分类");
        category.setParentId(29L);
        CheckItemTemplateRecord emptyCategory = template(32L, "空分类");
        emptyCategory.setParentId(29L);
        CheckItemTemplateRecord template = template(31L, "线距检查");
        template.setParentId(30L);
        TaskCheckItemRecord materialized = item(51L, 31L);
        materialized.setParentId(null);
        when(taskMapper.findById(1001L)).thenReturn(task);
        when(templateMapper.findEnabledByReviewType(ReviewType.PCB.name())).thenReturn(List.of(sheet, category, template, emptyCategory));
        when(taskCheckItemMapper.findByTaskId(1001L)).thenReturn(List.of(), List.of(materialized));
        when(taskCheckItemMapper.nextId()).thenReturn(51L);

        List<TaskCheckItemApplicationService.CheckItemCategoryView> items = service.list(1001L, com.bms.review.domain.CheckItemScenario.MAIN, null, null);

        assertThat(items).extracting(item -> item.category().itemName()).containsExactly("工作表");
        assertThat(items.get(0).items().get(0).items().get(0).id()).isEqualTo(51L);
        verify(taskCheckItemMapper).insert(argThat(item -> Long.valueOf(31L).equals(item.getItemId()) && item.getParentId() == null));
        verify(taskCheckItemMapper, times(1)).insert(any(TaskCheckItemRecord.class));
    }

    @Test
    void shouldSubmitFailedCheckItemWithoutComment() {
        ReviewTaskRecord task = task(TaskStatus.MUTUAL_CHECK_REVIEWING);
        when(taskMapper.findById(1001L)).thenReturn(task);
        when(taskCheckItemMapper.findByTaskIdAndId(1001L, 51L)).thenReturn(item(51L, 31L));
        when(templateMapper.findSnapshotById(31L)).thenReturn(template(31L, "线距检查"));
        when(taskCheckItemMapper.submit(any(TaskCheckItemRecord.class))).thenReturn(1);
        when(userProfileClient.getByEmployeeNo("BMS001"))
                .thenReturn(new UserCenterUserProfileClient.UserProfile("BMS001", "王工", null, null, null));

        var result = service.submit(1001L, 51L,
                new TaskCheckItemApplicationService.SubmitCheckItemCommand(CheckResult.FAIL, null, null), "BMS001", "王工");
        assertThat(result.result()).isEqualTo(CheckResult.FAIL);
        assertThat(result.opinion().comment()).isEmpty();
        verify(opinionMapper).insert(argThat(opinion -> !opinion.isDraft() && "PENDING_REPLY".equals(opinion.getStatus())));
        verify(templateMapper, never()).findEnabledByReviewType(ReviewType.PCB.name());
    }

    @Test
    void shouldAllowNcCheckItemWithoutCommentOrRichText() {
        ReviewTaskRecord task = task(TaskStatus.MUTUAL_CHECK_REVIEWING);
        TaskCheckItemRecord checkItem = item(51L, 31L);
        when(taskMapper.findById(1001L)).thenReturn(task);
        when(taskCheckItemMapper.findByTaskIdAndId(1001L, 51L)).thenReturn(checkItem);
        when(templateMapper.findSnapshotById(31L)).thenReturn(template(31L, "线距检查"));
        when(taskCheckItemMapper.submit(any(TaskCheckItemRecord.class))).thenReturn(1);

        service.submit(1001L, 51L,
                new TaskCheckItemApplicationService.SubmitCheckItemCommand(CheckResult.NC, null, null), "BMS001", "BMS001");

        assertThat(checkItem.getCheckResult()).isEqualTo(CheckResult.NC.name());
        assertThat(checkItem.getComment()).isNull();
        assertThat(checkItem.getRichText()).isNull();
        verify(opinionMapper, never()).insert(any(ReviewOpinionRecord.class));
    }

    @Test
    void shouldKeepPlainCommentSeparateFromRichTextWhenSubmittingFailedCheckItem() {
        ReviewTaskRecord task = task(TaskStatus.MUTUAL_CHECK_REVIEWING);
        TaskCheckItemRecord checkItem = item(51L, 31L);
        when(taskMapper.findById(1001L)).thenReturn(task);
        when(taskCheckItemMapper.findByTaskIdAndId(1001L, 51L)).thenReturn(checkItem);
        when(templateMapper.findSnapshotById(31L)).thenReturn(template(31L, "线距检查"));
        when(taskCheckItemMapper.submit(any(TaskCheckItemRecord.class))).thenReturn(1);
        when(opinionMapper.nextOpinionId()).thenReturn(71L);
        when(userProfileClient.getByEmployeeNo("BMS001"))
                .thenReturn(new UserCenterUserProfileClient.UserProfile("BMS001", "王工", null, null, null));

        TaskCheckItemApplicationService.CheckItemView result = service.submit(1001L, 51L,
                new TaskCheckItemApplicationService.SubmitCheckItemCommand(CheckResult.FAIL, "线距不足", "<p>线距不足，需整改</p>"),
                "BMS001", "王工");

        ArgumentCaptor<ReviewOpinionRecord> captor = ArgumentCaptor.forClass(ReviewOpinionRecord.class);
        verify(opinionMapper).insert(captor.capture());
        assertThat(captor.getValue().getComment()).isEqualTo("线距不足");
        assertThat(captor.getValue().getRichText()).isEqualTo("<p>线距不足，需整改</p>");
        assertThat(result.comment()).isEqualTo("线距不足");
        assertThat(result.richText()).isEqualTo("<p>线距不足，需整改</p>");
        assertThat(result.opinion().comment()).isEqualTo("线距不足");
        assertThat(result.opinion().richText()).isEqualTo("<p>线距不足，需整改</p>");
    }

    @Test
    void shouldConfirmOpinionWhenFailedItemIsChangedToPass() {
        ReviewTaskRecord task = task(TaskStatus.MUTUAL_CHECK_REVIEWING);
        TaskCheckItemRecord checkItem = item(51L, 31L);
        ReviewOpinionRecord opinion = new ReviewOpinionRecord();
        opinion.setId(71L);
        opinion.setStatus("PENDING_CONFIRMATION");
        when(taskMapper.findById(1001L)).thenReturn(task);
        when(taskCheckItemMapper.findByTaskIdAndId(1001L, 51L)).thenReturn(checkItem);
        when(templateMapper.findSnapshotById(31L)).thenReturn(template(31L, "线距检查"));
        when(taskCheckItemMapper.submit(any(TaskCheckItemRecord.class))).thenReturn(1);
        when(opinionMapper.findActiveMutualCheckItemOpinion(1001L, 51L)).thenReturn(opinion);
        when(opinionMapper.updateStatus(any(ReviewOpinionRecord.class))).thenReturn(1);

        service.submit(1001L, 51L,
                new TaskCheckItemApplicationService.SubmitCheckItemCommand(CheckResult.PASS, null, null), "BMS001", "BMS001");

        assertThat(checkItem.getCheckResult()).isEqualTo(CheckResult.PASS.name());
        verify(opinionMapper).updateStatus(argThat(value -> "CONFIRMED_PASS".equals(value.getStatus())));
        verify(templateMapper, never()).findEnabledByReviewType(ReviewType.PCB.name());
    }

    @Test
    void shouldReopenConfirmedOpinionWhenCheckItemIsChangedBackToFail() {
        ReviewTaskRecord task = task(TaskStatus.MUTUAL_CHECK_REVIEWING);
        TaskCheckItemRecord checkItem = item(51L, 31L);
        ReviewOpinionRecord opinion = new ReviewOpinionRecord();
        opinion.setId(71L);
        opinion.setStatus("CONFIRMED_PASS");
        opinion.setRaisedByEmployeeNo("BMS001");
        when(taskMapper.findById(1001L)).thenReturn(task);
        when(taskCheckItemMapper.findByTaskIdAndId(1001L, 51L)).thenReturn(checkItem);
        when(templateMapper.findSnapshotById(31L)).thenReturn(template(31L, "线距检查"));
        when(taskCheckItemMapper.submit(any(TaskCheckItemRecord.class))).thenReturn(1);
        when(opinionMapper.findActiveMutualCheckItemOpinion(1001L, 51L)).thenReturn(opinion);
        when(opinionMapper.updateOpinion(any(ReviewOpinionRecord.class))).thenReturn(1);
        when(opinionMapper.updateStatus(any(ReviewOpinionRecord.class))).thenReturn(1);
        when(userProfileClient.getByEmployeeNo("BMS001"))
                .thenReturn(new UserCenterUserProfileClient.UserProfile("BMS001", "王工", null, null, null));

        service.submit(1001L, 51L,
                new TaskCheckItemApplicationService.SubmitCheckItemCommand(CheckResult.FAIL, "线距不足", "<p>线距不足</p>"), "BMS001", "王工");

        assertThat(checkItem.getCheckResult()).isEqualTo(CheckResult.FAIL.name());
        verify(opinionMapper).updateStatus(argThat(value -> "PENDING_REPLY".equals(value.getStatus())));
    }

    @Test
    void shouldAllowNcWithoutCommentOrRichTextWhenSubmittingBatch() {
        ReviewTaskRecord task = task(TaskStatus.MUTUAL_CHECK_REVIEWING);
        TaskCheckItemRecord checkItem = item(51L, 31L);
        when(taskMapper.findById(1001L)).thenReturn(task);
        when(taskCheckItemMapper.findByTaskIdAndId(1001L, 51L)).thenReturn(checkItem);
        when(templateMapper.findSnapshotById(31L)).thenReturn(template(31L, "线距检查"));
        when(taskCheckItemMapper.submit(any(TaskCheckItemRecord.class))).thenReturn(1);

        List<TaskCheckItemApplicationService.CheckItemView> result = service.submitBatch(1001L,
                List.of(new TaskCheckItemApplicationService.SubmitBatchItemCommand(51L, CheckResult.NC, null, null)), "BMS001", "BMS001");

        assertThat(result).hasSize(1);
        assertThat(checkItem.getCheckResult()).isEqualTo(CheckResult.NC.name());
        assertThat(checkItem.getComment()).isNull();
        assertThat(checkItem.getRichText()).isNull();
        verify(opinionMapper, never()).insert(any(ReviewOpinionRecord.class));
        verify(templateMapper, never()).findEnabledByReviewType(ReviewType.PCB.name());
    }

    @Test
    void shouldSaveFailedCheckItemAsDraftWithoutCommentOrRichText() {
        ReviewTaskRecord task = task(TaskStatus.MUTUAL_CHECK_REVIEWING);
        TaskCheckItemRecord checkItem = item(51L, 31L);
        when(taskMapper.findById(1001L)).thenReturn(task);
        when(taskCheckItemMapper.findByTaskIdAndId(1001L, 51L)).thenReturn(checkItem);
        when(taskCheckItemMapper.submit(any(TaskCheckItemRecord.class))).thenReturn(1);
        when(templateMapper.findSnapshotById(31L)).thenReturn(template(31L, "线距检查"));
        when(opinionMapper.nextOpinionId()).thenReturn(71L);
        when(userProfileClient.getByEmployeeNo("BMS001"))
                .thenReturn(new UserCenterUserProfileClient.UserProfile("BMS001", "王工", null, null, null));

        List<TaskCheckItemApplicationService.CheckItemView> result = service.saveBatch(1001L,
                List.of(new TaskCheckItemApplicationService.SubmitBatchItemCommand(51L, CheckResult.FAIL, null, null)),
                "BMS001", "王工", true);

        ArgumentCaptor<ReviewOpinionRecord> captor = ArgumentCaptor.forClass(ReviewOpinionRecord.class);
        verify(opinionMapper).insert(captor.capture());
        assertThat(captor.getValue().isDraft()).isTrue();
        assertThat(captor.getValue().getStatus()).isEqualTo("PENDING_REPLY");
        assertThat(captor.getValue().getComment()).isEmpty();
        assertThat(captor.getValue().getRichText()).isEmpty();
        assertThat(checkItem.getStatus()).isEqualTo("SAVED");
        assertThat(result.get(0).opinion().status()).isEqualTo(com.bms.review.domain.OpinionStatus.PENDING_REPLY);
    }

    @Test
    void shouldPublishSavedDraftWhenSubmittingBatch() {
        ReviewTaskRecord task = task(TaskStatus.MUTUAL_CHECK_REVIEWING);
        TaskCheckItemRecord checkItem = item(51L, 31L);
        ReviewOpinionRecord draftOpinion = new ReviewOpinionRecord();
        draftOpinion.setId(71L);
        draftOpinion.setStatus("PENDING_REPLY");
        draftOpinion.setDraft(true);
        draftOpinion.setRaisedByEmployeeNo("BMS001");
        when(taskMapper.findById(1001L)).thenReturn(task);
        when(taskCheckItemMapper.findByTaskIdAndId(1001L, 51L)).thenReturn(checkItem);
        when(taskCheckItemMapper.submit(any(TaskCheckItemRecord.class))).thenReturn(1);
        when(templateMapper.findSnapshotById(31L)).thenReturn(template(31L, "线距检查"));
        when(opinionMapper.findActiveMutualCheckItemOpinion(1001L, 51L)).thenReturn(draftOpinion);
        when(opinionMapper.updateOpinion(any(ReviewOpinionRecord.class))).thenReturn(1);
        when(userProfileClient.getByEmployeeNo("BMS001"))
                .thenReturn(new UserCenterUserProfileClient.UserProfile("BMS001", "王工", null, null, null));

        service.submitBatch(1001L,
                List.of(new TaskCheckItemApplicationService.SubmitBatchItemCommand(51L, CheckResult.FAIL, "线距不足", "<p>线距不足</p>")),
                "BMS001", "王工");

        assertThat(draftOpinion.isDraft()).isFalse();
        assertThat(checkItem.getStatus()).isEqualTo("COMPLETED");
        verify(opinionMapper).updateOpinion(draftOpinion);
    }

    @Test
    void shouldKeepExistingSnapshotWhenTaskIsFinished() {
        ReviewTaskRecord task = task(TaskStatus.FINISHED);
        TaskCheckItemRecord category = item(41L, 30L);
        category.setParentId(null);
        TaskCheckItemRecord snapshot = item(51L, 31L);
        when(taskMapper.findById(1001L)).thenReturn(task);
        when(taskCheckItemMapper.findByTaskId(1001L)).thenReturn(List.of(category, snapshot));
        when(templateMapper.findSnapshotByIds(List.of(30L, 31L))).thenReturn(List.of(template(30L, "结束时的类别"),
                template(31L, "结束时的线距检查")));

        List<TaskCheckItemApplicationService.CheckItemCategoryView> items = service.list(1001L, com.bms.review.domain.CheckItemScenario.MAIN, null, null);

        assertThat(items).extracting(item -> item.category().itemName()).containsExactly("结束时的类别");
        assertThat(items.get(0).items()).extracting(TaskCheckItemApplicationService.CheckItemListItemView::itemName).containsExactly("结束时的线距检查");
        verify(taskCheckItemMapper, never()).insert(any());
    }

    @Test
    void shouldWrapLegacySnapshotWithFallbackRoot() {
        when(taskMapper.findById(1001L)).thenReturn(task(TaskStatus.FINISHED));
        TaskCheckItemRecord category = item(41L, 30L);
        category.setParentId(null);
        TaskCheckItemRecord child = item(51L, 31L);
        when(taskCheckItemMapper.findByTaskId(1001L)).thenReturn(List.of(category, child));
        when(templateMapper.findSnapshotByIds(List.of(30L, 31L))).thenReturn(List.of(template(30L, "历史大类"), template(31L, "历史小类")));
        CheckItemTemplateRecord root = template(100L, "通用");
        root.setParentId(null);
        when(templateMapper.findAll(null)).thenReturn(List.of(root));
        var result = service.list(1001L, com.bms.review.domain.CheckItemScenario.MAIN, null, null);
        assertThat(result.get(0).category().id()).isEqualTo(100L);
        assertThat(result.get(0).items().get(0).id()).isEqualTo(41L);
        assertThat(result.get(0).items().get(0).items().get(0).id()).isEqualTo(51L);
        verify(taskCheckItemMapper, never()).insert(any());
    }

    @Test
    void shouldPreferMatchingTypeAndKeepThreeLevelSnapshots() {
        when(taskMapper.findById(1001L)).thenReturn(task(TaskStatus.FINISHED));
        TaskCheckItemRecord category = item(41L, 30L);
        category.setParentId(null);
        TaskCheckItemRecord child = item(51L, 31L);
        when(taskCheckItemMapper.findByTaskId(1001L)).thenReturn(List.of(category, child));
        when(templateMapper.findSnapshotByIds(List.of(30L, 31L))).thenReturn(List.of(template(30L, "大类"), template(31L, "小类")));
        CheckItemTemplateRecord root = template(100L, "通用");
        root.setParentId(null);
        when(templateMapper.findEnabledByReviewType("PCB")).thenReturn(List.of(root));
        assertThat(service.list(1001L, com.bms.review.domain.CheckItemScenario.MAIN, null, null).get(0).category().id()).isEqualTo(100L);
        verify(templateMapper, never()).findAll(null);

        TaskCheckItemRecord leaf = item(61L, 32L);
        leaf.setParentId(51L);
        when(taskCheckItemMapper.findByTaskId(1001L)).thenReturn(List.of(category, child, leaf));
        when(templateMapper.findSnapshotByIds(List.of(30L, 31L, 32L))).thenReturn(List.of(template(30L, "Sheet"), template(31L, "大类"), template(32L, "小类")));
        var result = service.list(1001L, com.bms.review.domain.CheckItemScenario.MAIN, null, null);
        assertThat(result.get(0).category().id()).isEqualTo(41L);
        assertThat(result.get(0).items().get(0).items().get(0).id()).isEqualTo(61L);
        verify(taskCheckItemMapper, never()).insert(any());
    }

    @Test
    void shouldSyncNewTemplateWithoutLosingSavedResultsOrMatchingNames() {
        when(taskMapper.findById(1001L)).thenReturn(task(TaskStatus.MUTUAL_CHECK_REVIEWING));
        TaskCheckItemRecord category = item(41L, 30L);
        category.setParentId(null);
        category.setStatus("PENDING");
        TaskCheckItemRecord saved = item(51L, 31L);
        saved.setStatus("SAVED");
        saved.setCheckResult("FAIL");
        saved.setComment("原有意见");
        TaskCheckItemRecord obsolete = item(52L, 32L);
        obsolete.setStatus("PENDING");
        when(taskCheckItemMapper.findByTaskId(1001L)).thenReturn(List.of(category, saved, obsolete));
        when(templateMapper.findSnapshotByIds(List.of(30L, 31L, 32L))).thenReturn(List.of(template(30L, "旧类"), template(31L, "同名检查"), template(32L, "过期项")));
        CheckItemTemplateRecord newRoot = template(100L, "新模板");
        newRoot.setParentId(null);
        CheckItemTemplateRecord newCategory = template(102L, "分类");
        newCategory.setParentId(100L);
        CheckItemTemplateRecord newItem = template(101L, "同名检查");
        newItem.setParentId(102L);
        when(templateMapper.findEnabledByReviewType("PCB")).thenReturn(List.of(newItem, newCategory, newRoot));
        when(taskCheckItemMapper.nextId()).thenReturn(200L, 201L);
        service.list(1001L, com.bms.review.domain.CheckItemScenario.MAIN, null, null);
        verify(taskCheckItemMapper).deleteUnfilledSnapshot(1001L, 52L);
        verify(taskCheckItemMapper, never()).deleteUnfilledSnapshot(1001L, 51L);
        verify(taskCheckItemMapper, never()).deleteUnfilledSnapshot(1001L, 41L);
        verify(taskCheckItemMapper).insert(argThat(record -> Long.valueOf(200L).equals(record.getId())
                && Long.valueOf(101L).equals(record.getItemId()) && record.getParentId() == null && record.getCheckResult() == null));
        verify(taskCheckItemMapper, times(1)).insert(any(TaskCheckItemRecord.class));
        assertThat(saved.getComment()).isEqualTo("原有意见");
        assertThat(saved.getCheckResult()).isEqualTo("FAIL");
    }

    private ReviewTaskRecord task(TaskStatus status) {
        ReviewTaskRecord task = new ReviewTaskRecord();
        task.setId(1001L);
        task.setReviewType(ReviewType.PCB.name());
        task.setStatus(status.name());
        return task;
    }

    private CheckItemTemplateRecord template(long id, String name) {
        CheckItemTemplateRecord record = new CheckItemTemplateRecord();
        record.setId(id);
        record.setItemName(name);
        record.setSortNo(1);
        return record;
    }

    private TaskCheckItemRecord item(long id, long itemId) {
        TaskCheckItemRecord record = new TaskCheckItemRecord();
        record.setId(id);
        record.setItemId(itemId);
        record.setTaskId(1001L);
        record.setParentId(41L);
        record.setSortNo(1);
        record.setStatus("PENDING");
        return record;
    }
}
