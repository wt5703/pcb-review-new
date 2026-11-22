package com.bms.task.application;

import com.bms.file.application.FileApplicationService;
import com.bms.file.infrastructure.ReviewFileMapper;
import com.bms.file.infrastructure.ReviewFileRecord;
import com.bms.identity.domain.SystemRole;
import com.bms.notification.application.ReviewMailNotificationApplicationService;
import com.bms.review.application.ReviewerWhitelistApplicationService;
import com.bms.review.domain.ReviewRole;
import com.bms.review.domain.ReviewerWhitelistRole;
import com.bms.task.domain.ReviewType;
import com.bms.task.domain.TaskReviewerAssignment;
import com.bms.task.domain.TaskStatus;
import com.bms.task.infrastructure.ReviewTaskMapper;
import com.bms.task.infrastructure.ReviewTaskRecord;
import com.bms.workflow.infrastructure.TaskFlowMapper;
import com.bms.workflow.infrastructure.TaskFlowRecord;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * @author 王涛
 * @date 2026-09-14
 * @description 验证任务创建、提交、人员激活、查询与流程记录，不依赖真实数据库或白名单资料。
 */
class TaskApplicationServiceTest {
    private static final String DESIGNER_NO = "BMS010";
    private static final String LEADER_NO = "BMS001";

    private final ReviewTaskMapper taskMapper = mock(ReviewTaskMapper.class);
    private final TaskFlowMapper flowMapper = mock(TaskFlowMapper.class);
    private final ReviewerWhitelistApplicationService reviewerWhitelistApplicationService = mock(ReviewerWhitelistApplicationService.class);
    private final ReviewMailNotificationApplicationService reviewMailNotificationApplicationService = mock(ReviewMailNotificationApplicationService.class);
    private final FileApplicationService fileApplicationService = mock(FileApplicationService.class);
    private final ReviewFileMapper reviewFileMapper = mock(ReviewFileMapper.class);
    private final TaskApplicationService service = new TaskApplicationService(taskMapper, flowMapper, reviewerWhitelistApplicationService,
            reviewMailNotificationApplicationService, fileApplicationService, reviewFileMapper);

    @BeforeEach
    void setUpWhitelistNames() {
        Map<String, String> names = Map.of(
                DESIGNER_NO, "设计者",
                LEADER_NO, "组长",
                "BMS011", "PCB专家",
                "BMS012", "EMC专家",
                "BMS088", "工艺专家");
        when(reviewerWhitelistApplicationService.findDisplayNameOrDefault(anyString(), anyString())).thenAnswer(invocation -> {
            String employeeNo = invocation.getArgument(0);
            String defaultName = invocation.getArgument(1);
            return names.getOrDefault(employeeNo, defaultName);
        });
    }

    private void assignGeneratedTaskId(long id) {
        when(taskMapper.insert(any(ReviewTaskRecord.class))).thenAnswer(invocation -> {
            invocation.<ReviewTaskRecord>getArgument(0).setId(id);
            return 1;
        });
    }

    @Test
    void shouldCreateTaskWithoutProjectNameOrFlowRecord() {
        assignGeneratedTaskId(101L);
        when(reviewerWhitelistApplicationService.listAssignableUsers(List.of(ReviewerWhitelistRole.PCB_EXPERT)))
                .thenReturn(List.of(assignableReviewer(DESIGNER_NO, "设计者", ReviewerWhitelistRole.PCB_EXPERT)));

        TaskApplicationService.TaskView result = service.saveNewTask(new TaskApplicationService.CreateTaskCommand(
                ReviewType.PCB, "BMS PCB评审", "PRJ-001", null, DESIGNER_NO, "设计者", "BMS-P1", "BMU", LocalDate.now(),
                LEADER_NO, "组长", List.of(ReviewRole.PCB_EXPERT),
                List.of(new TaskReviewerAssignment(ReviewRole.PCB_EXPERT, List.of(DESIGNER_NO))), null), List.of(), false, DESIGNER_NO);

        assertThat(result.id()).isEqualTo(101L);
        assertThat(result.projectNo()).isEqualTo("PRJ-001");
        assertThat(result.projectName()).isEmpty();
        ArgumentCaptor<ReviewTaskRecord> recordCaptor = ArgumentCaptor.forClass(ReviewTaskRecord.class);
        verify(taskMapper).insert(recordCaptor.capture());
        assertThat(recordCaptor.getValue().getProjectNo()).isEqualTo("PRJ-001");
        assertThat(recordCaptor.getValue().getProjectName()).isEmpty();
    }

    @Test
    void shouldAssignSchematicEmcReviewerAtCreationAndDeferHardwareReviewerUntilManagerAssignment() {
        assignGeneratedTaskId(102L);
        when(reviewerWhitelistApplicationService.listAssignableUsers(List.of(ReviewerWhitelistRole.EMC_EXPERT)))
                .thenReturn(List.of(assignableReviewer("BMS012", "EMC专家", ReviewerWhitelistRole.EMC_EXPERT)));
        when(reviewerWhitelistApplicationService.hasSystemRole(LEADER_NO, SystemRole.SCHEMATIC_LEADER)).thenReturn(true);

        service.saveNewTask(new TaskApplicationService.CreateTaskCommand(
                ReviewType.SCHEMATIC, "VCU 原理图评审", "PRJ-VCU", "VCU", DESIGNER_NO, "设计者", "VCU-SCH", null,
                LocalDate.now(), LEADER_NO, "硬件部开发经理", List.of(ReviewRole.HARDWARE_EXPERT, ReviewRole.EMC_EXPERT),
                List.of(new TaskReviewerAssignment(ReviewRole.EMC_EXPERT, List.of("BMS012"))), null), List.of(), false, DESIGNER_NO);

        ArgumentCaptor<ReviewTaskRecord> recordCaptor = ArgumentCaptor.forClass(ReviewTaskRecord.class);
        verify(taskMapper).insert(recordCaptor.capture());
        assertThat(recordCaptor.getValue().getReviewerAssignments()).isEqualTo("EMC_EXPERT:BMS012");
    }

    @Test
    void shouldAppendOutboxEventWhenTaskSubmitted() {
        when(taskMapper.findById(101L)).thenReturn(record(101L, "BMS PCB评审", TaskStatus.DRAFT, 0L));
        when(taskMapper.update(any())).thenReturn(1);
        when(taskMapper.updateAssignedReviewerEmployeeNos(any())).thenReturn(1);
        when(flowMapper.nextId()).thenReturn(1L);

        TaskApplicationService.TaskView result = service.submitTask(101L, List.of(3001L), DESIGNER_NO);

        assertThat(result.status()).isEqualTo(TaskStatus.PCB_EXPERT_REVIEWING.name());
        verify(flowMapper).insert(any(TaskFlowRecord.class));
        verify(reviewMailNotificationApplicationService).enqueueTaskCreated(org.mockito.ArgumentMatchers.<ReviewTaskRecord>any());
    }

    @Test
    void shouldOnlyActivatePcbAndEmcReviewersWhenPcbTaskIsSubmitted() {
        ReviewTaskRecord task = record(101L, "BMS PCB评审", TaskStatus.DRAFT, 0L);
        task.setReviewRoles("PCB_EXPERT,EMC_EXPERT,PROCESS_EXPERT,STRUCTURE_EXPERT");
        task.setProcessCcEmployeeNos("CC1"); task.setStructureCcEmployeeNos("CC1");
        when(reviewerWhitelistApplicationService.findByEmployeeNo("CC1")).thenReturn(
                new ReviewerWhitelistApplicationService.WhitelistPersonView("CC1", "抄送人", "cc@example.com", null, null));
        task.setReviewerAssignments("PCB_EXPERT:BMS011;EMC_EXPERT:BMS012;PROCESS_EXPERT:BMS013;STRUCTURE_EXPERT:BMS014");
        when(taskMapper.findById(101L)).thenReturn(task);
        when(taskMapper.update(any())).thenReturn(1);
        when(taskMapper.updateAssignedReviewerEmployeeNos(any())).thenReturn(1);
        when(flowMapper.nextId()).thenReturn(1L);

        service.submitTask(101L, List.of(3001L), DESIGNER_NO);

        ArgumentCaptor<ReviewTaskRecord> captor = ArgumentCaptor.forClass(ReviewTaskRecord.class);
        verify(taskMapper).updateAssignedReviewerEmployeeNos(captor.capture());
        assertThat(captor.getValue().getAssignedReviewerEmployeeNos()).isEqualTo("BMS011,BMS012");
        ArgumentCaptor<ReviewTaskRecord> taskCaptor = ArgumentCaptor.forClass(ReviewTaskRecord.class);
        verify(taskMapper).update(taskCaptor.capture());
        assertThat(taskCaptor.getValue().getReviewerAssignments())
                .isEqualTo("PCB_EXPERT:BMS011;EMC_EXPERT:BMS012;PROCESS_EXPERT:BMS013;STRUCTURE_EXPERT:BMS014");
    }

    @Test
    void shouldRejectAnotherDesignerSubmittingTask() {
        when(taskMapper.findById(101L)).thenReturn(record(101L, "BMS PCB评审", TaskStatus.DRAFT, 0L));

        assertThatThrownBy(() -> service.submitTask(101L, List.of(3001L), "BMS099"))
                .isInstanceOf(com.bms.common.BusinessException.class)
                .hasMessage("仅任务设计者可以提交该任务");
    }

    @Test
    void shouldFilterAndPageVisibleTasks() {
        ReviewTaskRecord task = record(1L, "BMS PCB评审", TaskStatus.DRAFT, 0L);
        task.setReviewerAssignments("");
        mockTaskPage(2, List.of(task));

        TaskApplicationService.TaskPage page = service.listTasks(new TaskApplicationService.TaskQuery(
                "BMS", null, null, null, null, 1, 1, null));

        assertThat(page.total()).isEqualTo(2);
        assertThat(page.items()).extracting(TaskApplicationService.TaskView::id).containsExactly(1L);
        verifyNoInteractions(reviewerWhitelistApplicationService);
    }

    @Test
    void shouldFilterByProjectNameAndDesignerEmployeeNo() {
        when(taskMapper.countPage(any(), any(), any(), any(), any(), any(), any())).thenReturn(1L, 2L);
        when(taskMapper.findPage(any(), any(), any(), any(), any(), any(), any(), anyLong(), anyInt()))
                .thenReturn(List.of(record(2L, "原理图任务", TaskStatus.DRAFT, 0L)), List.of(
                        record(1L, "PCB任务", TaskStatus.DRAFT, 0L),
                        record(2L, "原理图任务", TaskStatus.DRAFT, 0L)));

        TaskApplicationService.TaskPage projectPage = service.listTasks(new TaskApplicationService.TaskQuery(
                null, "VCU", null, null, null, 1, 20, null));
        TaskApplicationService.TaskPage designerPage = service.listTasks(new TaskApplicationService.TaskQuery(
                null, null, DESIGNER_NO, null, null, 1, 20, null));

        assertThat(projectPage.items()).extracting(TaskApplicationService.TaskView::id).containsExactly(2L);
        assertThat(designerPage.items()).extracting(TaskApplicationService.TaskView::id).containsExactly(1L, 2L);
    }

    @Test
    void shouldFilterByMultipleStatuses() {
        mockTaskPage(2, List.of(
                record(1L, "BMS PCB评审", TaskStatus.DRAFT, 0L),
                record(3L, "BMS第二轮评审", TaskStatus.PCB_EXPERT_REVIEWING, 0L)));

        TaskApplicationService.TaskPage page = service.listTasks(new TaskApplicationService.TaskQuery(
                null, null, null, null, List.of(TaskStatus.DRAFT, TaskStatus.PCB_EXPERT_REVIEWING), 1, 20, null));

        assertThat(page.total()).isEqualTo(2);
        assertThat(page.items()).extracting(TaskApplicationService.TaskView::id).containsExactly(1L, 3L);
    }

    @Test
    void shouldFilterByProjectNo() {
        ReviewTaskRecord task = record(1L, "BMS PCB评审", TaskStatus.DRAFT, 0L);
        task.setProjectNo("PRJ-2026-22");
        mockTaskPage(1, List.of(task));

        TaskApplicationService.TaskPage page = service.listTasks(new TaskApplicationService.TaskQuery(
                null, "2026-22", null, null, null, null, 1, 20, null));

        assertThat(page.items()).singleElement().satisfies(item ->
                assertThat(item.projectNo()).isEqualTo("PRJ-2026-22"));
    }

    @Test
    void shouldIncludeReviewerAssignmentsInTaskListItems() {
        ReviewTaskRecord task = record(1L, "BMS PCB评审", TaskStatus.DRAFT, 0L);
        task.setReviewRoles("HARDWARE_EXPERT,EMC_EXPERT");
        task.setReviewerAssignments("HARDWARE_EXPERT:BMS101,BMS102;EMC_EXPERT:BMS103");
        mockTaskPage(1, List.of(task));
        when(reviewerWhitelistApplicationService.findReviewerProfilesByEmployeeNos(List.of("BMS101", "BMS102", "BMS103")))
                .thenReturn(Map.of("BMS101", new ReviewerWhitelistApplicationService.ReviewerProfile("硬件甲", "硬件部"),
                        "BMS102", new ReviewerWhitelistApplicationService.ReviewerProfile("硬件乙", "硬件部"),
                        "BMS103", new ReviewerWhitelistApplicationService.ReviewerProfile("EMC甲", "EMC部")));

        TaskApplicationService.TaskPage page = service.listTasks(null);

        assertThat(page.items()).singleElement().satisfies(item -> assertThat(item.reviewerAssignments()).containsExactly(
                new TaskApplicationService.ReviewerAssignmentView(ReviewRole.HARDWARE_EXPERT, "硬件评审", List.of("BMS101", "BMS102"),
                        List.of(new TaskApplicationService.ReviewerView("BMS101", "硬件甲", "硬件部"),
                                new TaskApplicationService.ReviewerView("BMS102", "硬件乙", "硬件部"))),
                new TaskApplicationService.ReviewerAssignmentView(ReviewRole.EMC_EXPERT, "EMC评审", List.of("BMS103"),
                        List.of(new TaskApplicationService.ReviewerView("BMS103", "EMC甲", "EMC部")))));
    }

    @Test
    void shouldIncludeMutualCheckReviewersWithEmployeeNoAndNameInTaskListItems() {
        ReviewTaskRecord task = record(1L, "BMS PCB评审", TaskStatus.MUTUAL_CHECK_REVIEWING, 0L);
        task.setMutualCheckReviewerEmployeeNos("BMS201,BMS202");
        mockTaskPage(1, List.of(task));
        when(reviewerWhitelistApplicationService.findReviewerProfilesByEmployeeNos(List.of("BMS011", "BMS201", "BMS202")))
                .thenReturn(Map.of("BMS011", new ReviewerWhitelistApplicationService.ReviewerProfile("PCB专家", "硬件部"),
                        "BMS201", new ReviewerWhitelistApplicationService.ReviewerProfile("互检员甲", "电子部"),
                        "BMS202", new ReviewerWhitelistApplicationService.ReviewerProfile("互检员乙", "电子部")));

        TaskApplicationService.TaskPage page = service.listTasks(null);

        assertThat(page.items()).singleElement().satisfies(item ->
                assertThat(item.mutualCheckReviewers()).containsExactly(
                        new TaskApplicationService.ReviewerView("BMS201", "互检员甲", "电子部"),
                        new TaskApplicationService.ReviewerView("BMS202", "互检员乙", "电子部")));
    }

    @Test
    void shouldIncludeRoleNamesInTaskDetailAssignments() throws Exception {
        ReviewTaskRecord task = record(101L, "BMS PCB评审", TaskStatus.DRAFT, 0L);
        task.setReviewRoles("HARDWARE_EXPERT,EMC_EXPERT,PCB_EXPERT,PROCESS_EXPERT,STRUCTURE_EXPERT");
        task.setReviewerAssignments("HARDWARE_EXPERT:BMS101;EMC_EXPERT:BMS102;PCB_EXPERT:BMS103;PROCESS_EXPERT:BMS104;STRUCTURE_EXPERT:BMS105");
        when(taskMapper.findById(101L)).thenReturn(task);
        when(reviewerWhitelistApplicationService.findReviewerProfilesByEmployeeNos(List.of("BMS101", "BMS102", "BMS103", "BMS104", "BMS105")))
                .thenReturn(Map.of("BMS101", new ReviewerWhitelistApplicationService.ReviewerProfile("硬件专家", "硬件部"),
                        "BMS102", new ReviewerWhitelistApplicationService.ReviewerProfile("EMC专家", "硬件部"),
                        "BMS103", new ReviewerWhitelistApplicationService.ReviewerProfile("PCB专家", "硬件部"),
                        "BMS104", new ReviewerWhitelistApplicationService.ReviewerProfile("工艺专家", "制造部"),
                        "BMS105", new ReviewerWhitelistApplicationService.ReviewerProfile("结构专家", "结构部")));

        TaskApplicationService.TaskView detail = service.getTaskDetail(101L);

        assertThat(detail.reviewerAssignments()).extracting(TaskApplicationService.ReviewerAssignmentView::reviewRoleName)
                .containsExactly("硬件评审", "EMC评审", "PCB评审", "工艺评审", "结构评审");
        var json = new ObjectMapper().registerModule(new JavaTimeModule()).valueToTree(detail);
        assertThat(json.path("reviewerAssignments").get(0).path("reviewRole").asText()).isEqualTo("HARDWARE_EXPERT");
        assertThat(json.path("reviewerAssignments").get(0).path("reviewRoleName").asText()).isEqualTo("硬件评审");
        assertThat(json.path("reviewerAssignments").get(0).path("reviewerEmployeeNos").get(0).asText()).isEqualTo("BMS101");
        assertThat(json.path("reviewerAssignments").get(0).path("reviewers").get(0).path("employeeNo").asText()).isEqualTo("BMS101");
        assertThat(json.path("reviewerAssignments").get(0).path("reviewers").get(0).path("reviewerName").asText()).isEqualTo("硬件专家");
        assertThat(json.path("reviewerAssignments").get(0).path("reviewers").get(0).path("deptName").asText()).isEqualTo("硬件部");
    }

    @Test
    void shouldIncludeCreationDateInTaskListItems() throws Exception {
        ReviewTaskRecord task = record(1L, "BMS PCB评审", TaskStatus.DRAFT, 0L);
        task.setCreatedAt(LocalDateTime.of(2026, 10, 19, 15, 30));
        mockTaskPage(1, List.of(task));

        TaskApplicationService.TaskPage page = service.listTasks(null);

        assertThat(page.items()).singleElement().satisfies(item ->
                assertThat(item.createdDate()).isEqualTo(LocalDate.of(2026, 10, 19)));
        assertThat(page.items()).singleElement().satisfies(item ->
                assertThat(item.createdTime()).isEqualTo(LocalDateTime.of(2026, 10, 19, 15, 30)));
        String json = new ObjectMapper().registerModule(new JavaTimeModule()).writeValueAsString(page);
        assertThat(json).contains("\"createdDate\":\"2026-10-19\"", "\"createdTime\":\"2026-10-19 15:30:00\"");
    }

    @Test
    void shouldReturnTaskListWithoutDataIsolation() {
        // 任务列表不按设计者、组长或当前待办人员限制数据范围。
        mockTaskPage(1, List.of(record(2L, "VCU原理图评审", TaskStatus.MUTUAL_CHECK_PENDING_ASSIGNMENT, 0L)));

        TaskApplicationService.TaskPage page = service.listTasks(null);

        assertThat(page.items()).extracting(TaskApplicationService.TaskView::id).containsExactly(2L);
    }

    @Test
    void shouldIncludeTaskFlowRecordsWhenLoadingTaskDetail() throws Exception {
        ReviewTaskRecord task = record(101L, "BMS PCB评审", TaskStatus.PCB_EXPERT_REVIEWING, 0L);
        task.setCreatedAt(LocalDateTime.of(2026, 10, 19, 15, 30));
        when(taskMapper.findById(101L)).thenReturn(task);
        TaskFlowRecord flow = new TaskFlowRecord();
        flow.setId(201L);
        flow.setTaskId(101L);
        flow.setAction("CREATE");
        flow.setActionName("创建任务");
        flow.setOperateEmployeeNo(DESIGNER_NO);
        flow.setCreatedAt(LocalDateTime.of(2026, 9, 25, 10, 0));
        when(flowMapper.findByTaskId(101L)).thenReturn(List.of(flow));
        ReviewFileRecord file = new ReviewFileRecord();
        file.setFileId("file-uuid-101");
        file.setFileName("BMS-P1.pcb");
        file.setFileCategory("PCB_REVIEW");
        file.setUploadedAt(LocalDateTime.of(2026, 10, 19, 16, 0));
        when(reviewFileMapper.findByTaskId(101L)).thenReturn(List.of(file));

        TaskApplicationService.TaskView result = service.getTaskDetail(101L);

        assertThat(result.flowRecords()).singleElement().satisfies(record -> {
            assertThat(record.action()).isEqualTo("CREATE");
            assertThat(record.actionName()).isEqualTo("创建任务");
            assertThat(record.operatorEmployeeNo()).isEqualTo(DESIGNER_NO);
            assertThat(record.operatorName()).isEqualTo("设计者");
        });
        assertThat(result.createdDate()).isEqualTo(LocalDate.of(2026, 10, 19));
        assertThat(result.createdTime()).isEqualTo(LocalDateTime.of(2026, 10, 19, 15, 30));
        assertThat(result.files()).containsExactly(new TaskApplicationService.TaskFileView(
                "file-uuid-101", "BMS-P1.pcb", "PCB_REVIEW", LocalDateTime.of(2026, 10, 19, 16, 0)));
        String json = new ObjectMapper().registerModule(new JavaTimeModule()).writeValueAsString(result);
        assertThat(json).contains("\"createdTime\":\"2026-10-19 15:30:00\"", "\"fileId\":\"file-uuid-101\"");
    }

    @Test
    void shouldRequireWithdrawalBeforeUpdatingAnActiveTask() {
        ReviewTaskRecord task = record(101L, "BMS PCB评审", TaskStatus.PCB_EXPERT_REVIEWING, 0L);
        when(taskMapper.findById(101L)).thenReturn(task);
        when(taskMapper.updateBasicInfo(any())).thenReturn(1);

        assertThatThrownBy(() -> service.updateTaskBasicInfo(101L,
                new TaskApplicationService.UpdateTaskCommand("PRJ-NEW", "新项目", List.of("file-uuid-new")), DESIGNER_NO))
                .hasMessageContaining("进行中的任务请先撤回");
        verifyNoInteractions(fileApplicationService, reviewMailNotificationApplicationService);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void shouldRestartWithdrawnTaskAndOnlyMailWhenExpertsChange(boolean changed) {
        ReviewTaskRecord task = record(101L, "PCB任务", TaskStatus.PENDING_INITIATION, 0L);
        task.setInitialFileIds("301");
        when(taskMapper.findById(101L)).thenReturn(task);
        when(taskMapper.updateDraft(any())).thenReturn(1);
        when(taskMapper.update(any())).thenReturn(1);
        when(taskMapper.updateAssignedReviewerEmployeeNos(any())).thenReturn(1);
        when(reviewerWhitelistApplicationService.listAssignableUsers(List.of(ReviewerWhitelistRole.PCB_EXPERT)))
                .thenReturn(List.of(assignableReviewer("BMS011", "原专家", ReviewerWhitelistRole.PCB_EXPERT),
                        assignableReviewer("BMS012", "新专家", ReviewerWhitelistRole.PCB_EXPERT)));
        var result = service.updateTaskBasicInfo(101L, new TaskApplicationService.UpdateTaskCommand("NEW", "新项目", List.of(),
                null, List.of(new TaskReviewerAssignment(ReviewRole.PCB_EXPERT, List.of(changed ? "BMS012" : "BMS011"))), null), DESIGNER_NO);
        assertThat(result.status()).isEqualTo("PCB_EXPERT_REVIEWING");
        verify(flowMapper).insert(any());
        if (changed) verify(reviewMailNotificationApplicationService).enqueueTaskResubmitted(any());
        else verifyNoInteractions(reviewMailNotificationApplicationService);
    }

    private void mockTaskPage(long total, List<ReviewTaskRecord> records) {
        when(taskMapper.countPage(any(), any(), any(), any(), any(), any(), any())).thenReturn(total);
        when(taskMapper.findPage(any(), any(), any(), any(), any(), any(), any(), anyLong(), anyInt()))
                .thenReturn(records);
    }

    private ReviewerWhitelistApplicationService.AssignableReviewerView assignableReviewer(
            String employeeNo, String displayName, ReviewerWhitelistRole role) {
        return new ReviewerWhitelistApplicationService.AssignableReviewerView(
                employeeNo, displayName, null, null, "研发", List.of(role), null);
    }

    private ReviewTaskRecord record(long id, String name, TaskStatus status, long version) {
        ReviewTaskRecord record = new ReviewTaskRecord();
        record.setId(id);
        record.setReviewType(id == 2L ? ReviewType.SCHEMATIC.name() : ReviewType.PCB.name());
        record.setTaskName(name);
        record.setProjectNo(id == 2L ? "PRJ-VCU" : "PRJ-BMS");
        record.setProjectName(id == 2L ? "VCU" : "BMS");
        record.setDesignerEmployeeNo(DESIGNER_NO);
        record.setDesignerName("设计者");
        record.setDesignName("设计名称");
        record.setPcbType(id == 2L ? null : "BMU");
        record.setExpectedCompletedDate(LocalDate.of(2026, 10, 1));
        record.setExpertLeaderEmployeeNo(LEADER_NO);
        record.setExpertLeaderName("组长");
        record.setReviewRoles("PCB_EXPERT");
        record.setReviewerAssignments("PCB_EXPERT:BMS011");
        record.setAssignedReviewerEmployeeNos("");
        record.setStatus(status.name());
        record.setInitialFileIds("");
        record.setVersion(version);
        return record;
    }
}
