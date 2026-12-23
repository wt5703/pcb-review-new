package com.bms.workflow.application;

import com.bms.common.BusinessException;
import com.bms.file.application.FileApplicationService;
import com.bms.file.domain.FileCategory;
import com.bms.file.infrastructure.ReviewFileMapper;
import com.bms.review.application.*;
import com.bms.review.domain.*;
import com.bms.review.infrastructure.*;
import com.bms.task.application.MyTaskApplicationService;
import com.bms.task.domain.*;
import com.bms.task.infrastructure.*;
import com.bms.workflow.domain.*;
import com.bms.workflow.infrastructure.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@com.bms.TestDatabase
class StructureWorkflowIntegrationTest {
    @Autowired ReviewTaskMapper tasks;
    @Autowired ReviewOpinionMapper opinionMapper;
    @Autowired TaskCheckItemMapper items;
    @Autowired TaskCheckItemApplicationService checks;
    @Autowired OpinionApplicationService opinions;
    @Autowired StructureWorkflowApplicationService branches;
    @Autowired WorkflowApplicationService workflow;
    @Autowired FileApplicationService files;
    @Autowired ReviewFileMapper fileMapper;
    @Autowired MyTaskApplicationService todos;
    @Autowired TaskFlowMapper flows;
    @Autowired JdbcTemplate jdbc;
    @Autowired MockMvc mvc;
    @Autowired CheckItemTemplateApplicationService templateService;
    @Autowired WorkflowStateViewService statusViews;
    static final long TASK=9601;
    static final String DESIGNER="BMS010", ENGINEER="BMS004", LEADER="BMS002", CHECKER="BMS006", PROCESS="BMS005";

    @BeforeEach void templatesAndPeople() {
        jdbc.update("UPDATE reviewer_whitelist SET roles='STRUCTURE_EXPERT' WHERE employee_no IN (?,?)",LEADER,CHECKER);
        for (String p:List.of(LEADER,CHECKER)) jdbc.update("INSERT INTO reviewer_whitelist_role(employee_no,review_role,created_by_employee_no) VALUES(?,'STRUCTURE','BMS001')",p);
        template(9610,"PROCESS"); template(9620,"STRUCTURE");
    }
    private void template(long id,String type) {
        jdbc.update("INSERT INTO check_item_template(id,review_type,item_name) VALUES(?,?,?)",id,type,type+"检查单");
        jdbc.update("INSERT INTO check_item_template(id,review_type,parent_id,item_name) VALUES(?,?,?,?)",id+1,type,id,"大类");
        jdbc.update("INSERT INTO check_item_template(id,review_type,parent_id,item_name) VALUES(?,?,?,?)",id+2,type,id+1,"检查项");
    }
    private void create(boolean process,boolean structure) {
        var task=new ReviewTaskRecord(); task.setId(TASK); task.setReviewType("PCB");
        task.setTaskName("工艺结构分支测试"); task.setProjectName("项目"); task.setDesignerEmployeeNo(DESIGNER);
        task.setExpertLeaderEmployeeNo("BMS001"); task.setDesignName("设计名称"); task.setPcbType("BMU");
        task.setExpectedCompletedDate(java.time.LocalDate.now().plusDays(3));
        task.setStatus("PCB_EXPERT_REVIEWING"); task.setVersion(0L); task.setInitialFileIds("");
        var assigned=new ArrayList<TaskReviewerAssignment>(); assigned.add(new TaskReviewerAssignment(ReviewRole.PCB,List.of("BMS003")));
        if(process) assigned.add(new TaskReviewerAssignment(ReviewRole.PROCESS,List.of(PROCESS)));
        if(structure) assigned.add(new TaskReviewerAssignment(ReviewRole.STRUCTURE,List.of(ENGINEER)));
        task.setReviewRoles(String.join(",",assigned.stream().map(a->a.reviewRole().name()).toList()));
        task.setReviewerAssignments(TaskReviewerAssignmentCodec.encode(assigned)); tasks.insert(task);
        opinionMapper.insertSubmission(TASK, TaskStatus.PCB_EXPERT_REVIEWING, ReviewRole.PCB,"BMS003");
        if (process) upload(FileCategory.PROCESS, DESIGNER);
        if (structure) upload(FileCategory.STRUCTURE, DESIGNER);
    }
    private void start(boolean process,boolean structure) {
        create(process,structure);
        List<WorkflowAction> actions=new ArrayList<>();
        if(process) actions.add(WorkflowAction.START_PCB_PROCESS_STRUCTURE_REVIEW);
        if(structure) actions.add(WorkflowAction.START_PCB_PROCESS_STRUCTURE_REVIEW);
        workflow.transition(TASK,new WorkflowApplicationService.TransitionBatchCommand(actions,"开启",List.of(),List.of()),DESIGNER);
    }
    private long leaf(CheckScene scene,String actor) {
        checks.list(TASK, scene);
        return items.findByScene(TASK,scene.name()).stream().filter(i->!items.hasChildren(TASK,i.getId())).findFirst().orElseThrow().getId();
    }
    private void result(CheckScene scene,String actor,CheckResult result) {
        checks.submit(TASK,leaf(scene,actor),new TaskCheckItemApplicationService.SubmitCheckItemCommand(result,result==CheckResult.FAIL?"请修正":"",null),actor,"测试人");
    }
    private void upload(FileCategory category,String actor) {
        files.uploadBatch(TASK,category,List.of(new MockMultipartFile("file","结构.pdf","application/pdf",new byte[]{1,2,3})),actor);
        if (category==FileCategory.STRUCTURE && branches.find(TASK,"STRUCTURE")!=null && branches.find(TASK,"STRUCTURE").getStatus()==PcbBranchStatus.PENDING_DESIGNER_FILE) {
            assertStatus("STRUCTURE",PcbBranchStatus.PENDING_DESIGNER_FILE);
            branches.transitionStructure(TASK, StructureWorkflowAction.UPLOAD_STRUCTURE_DESIGNER_FILE, List.of(), actor);
        }
    }
    private void step(StructureWorkflowAction action,String operator,String selected) {
        branches.transitionStructure(TASK, action, List.of(selected), operator);
    }
    private void structureMutual() {
        result(CheckScene.STRUCTURE_SELF,ENGINEER,CheckResult.PASS);
        upload(FileCategory.STRUCTURE_EXPERT,ENGINEER);
        completeStructureInitial();
        step(StructureWorkflowAction.ASSIGN_STRUCTURE_MUTUAL_REVIEWER,LEADER,CHECKER);
    }
    private void completeStructureInitial() {
        assertStatus("STRUCTURE",PcbBranchStatus.SELF_CHECK);
        step(StructureWorkflowAction.SUBMIT_STRUCTURE_SELF_CHECK,ENGINEER,LEADER);
    }
    private void completeStructureFinal() {
        branches.transitionStructure(TASK, StructureWorkflowAction.SUBMIT_STRUCTURE_ENGINEER_FILE, List.of(), ENGINEER);
    }
    private void complete(String operator,ReviewRole source) {
        opinions.submitNoOpinion(TASK, source, OpinionType.REVIEW, operator, "评审人");
    }
    private void toMainMutual() { workflow.transition(TASK, new WorkflowApplicationService.TransitionBatchCommand(List.of(WorkflowAction.START_PCB_MATUAL_ASSIGNMENT), "继续", List.of(), List.of()), DESIGNER); }
    private void assertWaitingForDesigner() {
        assertThat(tasks.findById(TASK).getStatus()).isEqualTo("PCB_PROCESS_STRUCTURE_REVIEWING");
        assertThat(todos.list(DESIGNER)).anySatisfy(t->{
            assertThat(t.id()).isEqualTo(TASK); assertThat(t.actions()).contains(MyTaskAction.SUBMIT_WORKFLOW);
        });
        assertThat(flows.findByTaskId(TASK)).noneMatch(f->"START_PCB_MATUAL_ASSIGNMENT".equals(f.getAction()));
        assertThat(statusViews.forTask(TASK)).allSatisfy(v->assertThat(v.status()).isEqualTo("FINISHED"));
        assertThat(todos.list("BMS001")).noneSatisfy(t->{ assertThat(t.id()).isEqualTo(TASK); assertThat(t.actions()).contains(MyTaskAction.ASSIGN_REVIEWERS); });
    }
    private void assertStatus(String branch,PcbBranchStatus status) { assertThat(branches.find(TASK,branch).getStatus()).isEqualTo(status); }

    @Test void bothBranchesFollowFullFlowAndRequireBothSequentialStructureFiles() throws Exception {
        start(true,true);
        assertThat(flows.findByTaskId(TASK)).singleElement().satisfies(f->{
            assertThat(f.getActionName()).isEqualTo("开启工艺结构评审");
            assertThat(f.getFromStatusName()).isEqualTo("上传工艺、结构文件");
            assertThat(WorkflowRecordTargets.forRecord(tasks.findById(TASK), f, null))
                    .containsExactlyInAnyOrder(new WorkflowRecordTargets.Node("REVIEWING", "工艺评审", List.of(PROCESS)),
                            new WorkflowRecordTargets.Node("SELF_CHECK", "结构自检", List.of(ENGINEER)));
            assertThat(f.getComment()).isEqualTo("开启");
            assertThat(f.getFromStatus()).isEqualTo("PCB_EXPERT_REVIEWING");
            assertThat(f.getToStatus()).isEqualTo("PCB_PROCESS_STRUCTURE_REVIEWING");
        });
        assertThatThrownBy(()->complete(PROCESS,ReviewRole.PROCESS)).isInstanceOf(BusinessException.class);
        result(CheckScene.PROCESS,PROCESS,CheckResult.FAIL);
        var processOpinion=opinionMapper.findByTaskId(TASK).stream().filter(o->!o.isNoOpinion()).findFirst().orElseThrow();
        assertThat(processOpinion.getReviewRole()).isEqualTo(ReviewRole.PROCESS);
        assertThatThrownBy(()->complete(PROCESS,ReviewRole.PROCESS)).isInstanceOf(BusinessException.class);
        opinions.reply(processOpinion.getId(),new OpinionApplicationService.ReplyOpinionCommand(ReplyType.ACCEPT,"已修改"),DESIGNER);
        opinions.confirm(processOpinion.getId(),new OpinionApplicationService.ConfirmOpinionCommand(true,"通过"),PROCESS);
        complete(PROCESS,ReviewRole.PROCESS);
        assertStatus("PROCESS",PcbBranchStatus.FINISHED);
        assertThatThrownBy(this::toMainMutual).hasMessage("结构子流程未完成，当前步骤：自检中");

        structureMutual();
        // 尚未产生意见时两位答复人即有待办。
        assertThat(todos.list(ENGINEER)).anySatisfy(t->assertThat(t.actions()).contains(MyTaskAction.REPLY_OPINION));
        assertThat(todos.list(DESIGNER)).anySatisfy(t->assertThat(t.actions()).contains(MyTaskAction.REPLY_OPINION));
        result(CheckScene.STRUCTURE,CHECKER,CheckResult.FAIL);
        var structural=opinionMapper.findByTaskId(TASK).stream().filter(o->o.getReviewRole()==ReviewRole.STRUCTURE && !o.isNoOpinion()).findFirst().orElseThrow();
        opinions.reply(structural.getId(),new OpinionApplicationService.ReplyOpinionCommand(ReplyType.ACCEPT,"工程师修正"),ENGINEER);
        assertThatThrownBy(()->opinions.reply(structural.getId(),new OpinionApplicationService.ReplyOpinionCommand(ReplyType.ACCEPT,"重复答复"),DESIGNER)).isInstanceOf(BusinessException.class);
        opinions.confirm(structural.getId(),new OpinionApplicationService.ConfirmOpinionCommand(false,"继续修改"),CHECKER);
        opinions.reply(structural.getId(),new OpinionApplicationService.ReplyOpinionCommand(ReplyType.ACCEPT,"设计者修正"),DESIGNER);
        opinions.confirm(structural.getId(),new OpinionApplicationService.ConfirmOpinionCommand(true,"通过"),CHECKER);
        assertThat(items.findByTaskIdAndId(TASK,structural.getSourceItemId()).getCheckResult()).isEqualTo("PASS");
        assertStatus("STRUCTURE",PcbBranchStatus.MUTUAL_REVIEWING);
        assertThatThrownBy(()->upload(FileCategory.STRUCTURE,DESIGNER)).isInstanceOf(BusinessException.class);
        complete(CHECKER,ReviewRole.STRUCTURE);
        assertStatus("STRUCTURE",PcbBranchStatus.PENDING_DESIGNER_FILE);
        assertThatThrownBy(this::toMainMutual).hasMessage("结构子流程未完成，当前步骤：待上传结构文件");
        assertThatThrownBy(()->upload(FileCategory.STRUCTURE_EXPERT,ENGINEER)).isInstanceOf(BusinessException.class);
        assertThatThrownBy(()->upload(FileCategory.STRUCTURE,ENGINEER)).isInstanceOf(BusinessException.class);
        upload(FileCategory.STRUCTURE,DESIGNER);
        assertStatus("STRUCTURE",PcbBranchStatus.PENDING_ENGINEER_FILE);
        assertThat(todos.list(DESIGNER)).noneMatch(task -> task.id().equals(TASK));
        assertThat(todos.list(ENGINEER)).anySatisfy(task -> {
            assertThat(task.id()).isEqualTo(TASK);
            assertThat(task.actions()).contains(MyTaskAction.UPLOAD_FILE, MyTaskAction.SUBMIT_WORKFLOW);
        });
        assertThatThrownBy(this::toMainMutual).isInstanceOf(BusinessException.class);
        upload(FileCategory.STRUCTURE_EXPERT,ENGINEER);
        assertStatus("STRUCTURE",PcbBranchStatus.PENDING_ENGINEER_FILE);
        assertThat(todos.list(ENGINEER)).anySatisfy(t->assertThat(t.actions()).contains(MyTaskAction.SUBMIT_WORKFLOW));
        completeStructureFinal();
        assertStatus("STRUCTURE",PcbBranchStatus.FINISHED);
        assertThat(fileMapper.findLatestByTaskIdAndCategory(TASK,"STRUCTURE_EXPERT")).singleElement();
        assertThat(fileMapper.findLatestByTaskIdAndCategory(TASK,"STRUCTURE")).singleElement();
        assertThat(todos.list(ENGINEER)).isEmpty();
        assertWaitingForDesigner();
        assertThatThrownBy(this::toMainMutual).hasMessageContaining("最新的 PCB 文件");
        upload(FileCategory.PCB, DESIGNER);
        toMainMutual();
        assertThat(tasks.findById(TASK).getStatus()).isEqualTo("MUTUAL_CHECK_PENDING_ASSIGNMENT");
    }

    @Test void selfCheckNeedsPassingResultsInitialFilesAndValidDifferentWhitelistReviewer() {
        start(false,true);
        long itemId = leaf(CheckScene.STRUCTURE_SELF, ENGINEER);
        assertThat(items.findByScene(TASK, "STRUCTURE_SELF")).extracting(i -> i.getId()).containsExactly(itemId);
        checks.saveBatch(TASK, List.of(new TaskCheckItemApplicationService.SubmitBatchItemCommand(
                itemId, CheckResult.FAIL, "请修正", null)), ENGINEER, "结构工程师", true);
        var draft = opinionMapper.findActiveMutualCheckItemOpinion(TASK, itemId);
        assertThat(draft.isDraft()).isTrue();
        result(CheckScene.STRUCTURE_SELF,ENGINEER,CheckResult.FAIL);
        var opinion = opinionMapper.findActiveMutualCheckItemOpinion(TASK, itemId);
        assertThat(opinion.getId()).isEqualTo(draft.getId());
        assertThat(opinion.isDraft()).isFalse();
        assertThat(opinion.getReviewRole()).isEqualTo(ReviewRole.STRUCTURE);
        assertThat(opinion.getOpinionType()).isEqualTo(OpinionType.MUTUAL_CHECK_ITEM);
        upload(FileCategory.STRUCTURE_EXPERT,ENGINEER);
        assertThatThrownBy(()->step(StructureWorkflowAction.SUBMIT_STRUCTURE_SELF_CHECK,ENGINEER,LEADER)).isInstanceOf(BusinessException.class);
        opinions.reply(opinion.getId(), new OpinionApplicationService.ReplyOpinionCommand(ReplyType.ACCEPT, "已修正"), DESIGNER);
        opinions.confirm(opinion.getId(), new OpinionApplicationService.ConfirmOpinionCommand(true, "通过"), ENGINEER);
        assertThat(items.findByTaskIdAndId(TASK, itemId).getCheckResult()).isEqualTo("PASS");
        assertThatThrownBy(()->step(StructureWorkflowAction.SUBMIT_STRUCTURE_SELF_CHECK,DESIGNER,LEADER)).isInstanceOf(BusinessException.class);
        assertThatThrownBy(()->step(StructureWorkflowAction.SUBMIT_STRUCTURE_SELF_CHECK,ENGINEER,"UNKNOWN")).isInstanceOf(BusinessException.class);
        completeStructureInitial();
        assertThat(todos.list(LEADER)).anySatisfy(t->assertThat(t.actions()).contains(MyTaskAction.ASSIGN_REVIEWERS).doesNotContain(MyTaskAction.REVIEW));
        assertThatThrownBy(()->step(StructureWorkflowAction.ASSIGN_STRUCTURE_MUTUAL_REVIEWER,LEADER,ENGINEER)).isInstanceOf(BusinessException.class);
        step(StructureWorkflowAction.ASSIGN_STRUCTURE_MUTUAL_REVIEWER,LEADER,CHECKER);
        assertThatThrownBy(()->complete(ENGINEER,ReviewRole.STRUCTURE)).isInstanceOf(BusinessException.class);
    }

    @Test void independentlyPreservesSelfAndMutualResultsWhenTemplateChanges() {
        start(false,true); structureMutual();
        long self=leaf(CheckScene.STRUCTURE_SELF,ENGINEER), mutual=leaf(CheckScene.STRUCTURE,CHECKER);
        assertThat(self).isNotEqualTo(mutual);
        checks.saveBatch(TASK,List.of(new TaskCheckItemApplicationService.SubmitBatchItemCommand(mutual,CheckResult.FAIL,"保留的草稿",null)),CHECKER,"互检人", true);
        jdbc.update("UPDATE check_item_template SET enabled=false WHERE review_type='STRUCTURE'");
        template(9630,"STRUCTURE");
        checks.list(TASK, CheckScene.STRUCTURE);
        assertThat(items.findByTaskIdAndId(TASK,self).getCheckResult()).isEqualTo("PASS");
        assertThat(items.findByTaskIdAndId(TASK,mutual).getComment()).isEqualTo("保留的草稿");
        assertThat(items.findByScene(TASK,"STRUCTURE")).extracting(i -> i.getItemId()).containsExactly(9622L);
        assertThatThrownBy(()->checks.submit(TASK,self,new TaskCheckItemApplicationService.SubmitCheckItemCommand(CheckResult.FAIL,"越权",null),CHECKER,"互检人")).isInstanceOf(BusinessException.class);
        assertThatThrownBy(()->complete(CHECKER,ReviewRole.STRUCTURE)).isInstanceOf(BusinessException.class);
    }

    @Test void returnStartsNewRoundAndCannotReuseOldFilesOrOverwritePreviousChecks() {
        start(false,true); structureMutual(); result(CheckScene.STRUCTURE,CHECKER,CheckResult.PASS);
        complete(CHECKER,ReviewRole.STRUCTURE);
        upload(FileCategory.STRUCTURE,DESIGNER); upload(FileCategory.STRUCTURE_EXPERT,ENGINEER); completeStructureFinal();
        assertWaitingForDesigner();
        long oldSelf=items.findByScene(TASK,"STRUCTURE_SELF").stream().filter(i->i.getCheckResult()!=null).findFirst().orElseThrow().getId();
        workflow.returnTo(TASK,TaskStatus.PCB_EXPERT_REVIEWING,"重新检查",CHECKER);
        upload(FileCategory.STRUCTURE, DESIGNER);
        workflow.transition(TASK,new WorkflowApplicationService.TransitionBatchCommand(List.of(),null,List.of()),DESIGNER);
        assertThat(branches.find(TASK,"STRUCTURE").getRoundNo()).isEqualTo(2);
        result(CheckScene.STRUCTURE_SELF,ENGINEER,CheckResult.PASS);
        assertThatThrownBy(()->step(StructureWorkflowAction.SUBMIT_STRUCTURE_SELF_CHECK,ENGINEER,LEADER)).isInstanceOf(BusinessException.class).hasMessageContaining("本轮");
        assertThatThrownBy(()->checks.submit(TASK,oldSelf,new TaskCheckItemApplicationService.SubmitCheckItemCommand(CheckResult.PASS,"旧项",null),ENGINEER,"工程师")).isInstanceOf(BusinessException.class);
        assertThat(items.findSnapshot(TASK, oldSelf).getCheckResult()).isEqualTo("PASS");
        assertThat(items.findByTaskIdAndId(TASK, oldSelf)).isNull();
    }

    @Test void processOnlyCompletesWithoutAnyStructureFileAndCannotStartUnselectedBranch() throws Exception {
        start(true,false);
        mvc.perform(get("/tasks/{id}/check-items", TASK).param("reviewRole", "PROCESS").header("userId", PROCESS))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data[0].category.itemName").value("PROCESS检查单"));
        assertThatThrownBy(()->workflow.transition(TASK, new WorkflowApplicationService.TransitionBatchCommand(List.of(WorkflowAction.START_PCB_PROCESS_STRUCTURE_REVIEW), "开启", List.of(LEADER)), DESIGNER)).isInstanceOf(BusinessException.class);
        result(CheckScene.PROCESS,PROCESS,CheckResult.PASS); complete(PROCESS,ReviewRole.PROCESS);
        assertWaitingForDesigner(); upload(FileCategory.PCB, DESIGNER); toMainMutual();
        assertThat(tasks.findById(TASK).getStatus()).isEqualTo("MUTUAL_CHECK_PENDING_ASSIGNMENT");
    }

    @Test void rejectsPendingProcessOpinionEvenWhenTheProcessBranchIsFinished() {
        start(true, false);
        result(CheckScene.PROCESS, PROCESS, CheckResult.PASS);
        complete(PROCESS, ReviewRole.PROCESS);
        upload(FileCategory.PCB, DESIGNER);
        jdbc.update("""
                INSERT INTO review_opinion (id,task_id,review_role,opinion_type,severity,
                    raised_by_employee_no,raised_by_name,opinion_status)
                VALUES (?,?, 'PROCESS','REVIEW','GENERAL',?,?,'PENDING_REPLY')
                """, opinionMapper.nextOpinionId(), TASK, PROCESS, "工艺专家");

        assertThatThrownBy(this::toMainMutual).hasMessageContaining("工艺评审仍有未确认通过的意见");
        assertThat(tasks.findById(TASK).getStatus()).isEqualTo("PCB_PROCESS_STRUCTURE_REVIEWING");
    }

    @Test void noOptionalBranchesCanContinueAfterExpertsExplicitlyComplete() {
        create(false,false); toMainMutual();
        assertThat(tasks.findById(TASK).getStatus()).isEqualTo("MUTUAL_CHECK_PENDING_ASSIGNMENT");
    }

    @Test void processFailureAppearsInDesignerOpinionListAfterSubmission() throws Exception {
        start(true, false);
        long item = leaf(CheckScene.PROCESS, PROCESS);
        String payload = """
                {"items":[{"itemId":%d,"result":"FAIL","comment":"请修正焊盘间距","richText":"<p>请修正焊盘间距</p>"}]}
                """.formatted(item);
        mvc.perform(put("/tasks/{id}/check-items/batch/save", TASK).header("userId", PROCESS).header("userName","工艺专家")
                        .contentType("application/json").content(payload)).andExpect(status().isOk());
        var draft = opinionMapper.findActiveMutualCheckItemOpinion(TASK, item);
        assertThat(draft.isDraft()).isTrue();
        mvc.perform(get("/tasks/{id}/opinions", TASK).header("userId", DESIGNER))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.total").value(0));
        mvc.perform(put("/tasks/{id}/check-items/batch", TASK).header("userId", PROCESS).header("userName","工艺专家")
                        .contentType("application/json").content(payload)).andExpect(status().isOk());
        mvc.perform(get("/tasks/{id}/opinions", TASK).header("userId", DESIGNER)
                        .param("reviewRole","PROCESS").param("opinionType","MUTUAL_CHECK_ITEM"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.items[0].id").value(draft.getId()))
                .andExpect(jsonPath("$.data.items[0].sourceItemId").value(item))
                .andExpect(jsonPath("$.data.items[0].comment").value("请修正焊盘间距"))
                .andExpect(jsonPath("$.data.items[0].status").value("PENDING_REPLY"));
    }

    @Test void processSelfCheckSharesResultsAndWaitsForBothReviewers() {
        create(true,false);
        var task=tasks.findById(TASK);
        task.setReviewerAssignments(TaskReviewerAssignmentCodec.encode(List.of(
                new TaskReviewerAssignment(ReviewRole.PCB,List.of("BMS003")),
                new TaskReviewerAssignment(ReviewRole.PROCESS,List.of(PROCESS,ENGINEER)))));
        jdbc.update("UPDATE review_task SET reviewer_assignments=? WHERE id=?",task.getReviewerAssignments(),TASK);
        workflow.transition(TASK, new WorkflowApplicationService.TransitionBatchCommand(List.of(), null, List.of()), DESIGNER);
        result(CheckScene.PROCESS, PROCESS, CheckResult.PASS);
        assertThat(leaf(CheckScene.PROCESS, ENGINEER)).isEqualTo(leaf(CheckScene.PROCESS, PROCESS));
        complete(PROCESS, ReviewRole.PROCESS);
        assertStatus("PROCESS", PcbBranchStatus.REVIEWING);
        complete(ENGINEER, ReviewRole.PROCESS);
        assertStatus("PROCESS", PcbBranchStatus.FINISHED);
    }

    @Test void branchActionsAndChecklistSceneAreAvailableThroughExistingHttpApis() throws Exception {
        start(false,true);
        template(9630, "STRUCTURE_SELF");
        mvc.perform(get("/dictionaries/pcb-branch-options")).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.templateTypes[2].code").value("PROCESS"))
                .andExpect(jsonPath("$.data.templateTypes[*].code", org.hamcrest.Matchers.hasItem("STRUCTURE_SELF")));
        mvc.perform(get("/tasks/{id}/check-items",TASK).param("reviewRole","STRUCTURE_SELF").header("userId",ENGINEER))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data[0].category.itemName").value("STRUCTURE_SELF检查单"));
        long item=leaf(CheckScene.STRUCTURE_SELF,ENGINEER);
        assertThat(items.findByTaskIdAndId(TASK, item).getItemId()).isEqualTo(9632L);
        mvc.perform(put("/tasks/{id}/check-items/batch",TASK).header("userId",ENGINEER).header("userName","工程师")
                        .contentType("application/json").content("{\"items\":[{\"itemId\":"+item+",\"result\":\"PASS\"}]}"))
                .andExpect(status().isOk());
        upload(FileCategory.STRUCTURE_EXPERT,ENGINEER);
        mvc.perform(post("/tasks/{id}/opinions/no-opinion",TASK).header("userId",ENGINEER).header("userName","工程师")
                        .contentType("application/json")
                        .content("{\"reviewRole\":\"STRUCTURE\",\"opinionType\":\"REVIEW\"}"))
                .andExpect(status().isOk());
        assertStatus("STRUCTURE",PcbBranchStatus.SELF_CHECK);
        mvc.perform(post("/tasks/{id}/workflow/structure/transitions",TASK).header("userId",ENGINEER)
                        .contentType("application/json").content("{\"action\":\"SUBMIT_STRUCTURE_SELF_CHECK\",\"reviewerEmployeeNos\":[\""+LEADER+"\"]}"))
                .andExpect(status().isOk());
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/tasks/{id}/workflow/structure/transitions",TASK).header("userId",LEADER)
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                        .content(new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(java.util.Map.of("action", "ASSIGN_STRUCTURE_MUTUAL_REVIEWER", "reviewerEmployeeNos", java.util.Arrays.asList(CHECKER)))))
                .andExpect(status().isOk());
        mvc.perform(get("/tasks/{id}/check-items",TASK).param("reviewRole","STRUCTURE").header("userId",CHECKER))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data[0].category.itemName").value("STRUCTURE检查单"));
        mvc.perform(get("/tasks/my").header("userId",ENGINEER)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[0].actions").value(org.hamcrest.Matchers.hasItem("REPLY_OPINION")));
    }

    @Test void separateProcessAndSharedStructureTemplatesCanBeImportedWithoutReplacingMainTemplates() throws Exception {
        byte[] workbook;
        try (var book=new org.apache.poi.xssf.usermodel.XSSFWorkbook(); var output=new java.io.ByteArrayOutputStream()) {
            var sheet=book.createSheet("通用"); var header=sheet.createRow(0);
            header.createCell(0).setCellValue("类别"); header.createCell(1).setCellValue("检查项");
            var row=sheet.createRow(1); row.createCell(0).setCellValue("大类"); row.createCell(1).setCellValue("检查内容");
            book.write(output); workbook=output.toByteArray();
        }
        templateService.importWorkbook(workbook, CheckScene.PROCESS, true);
        assertThat(templateService.get(CheckScene.STRUCTURE).categories()).singleElement()
                .satisfies(c->assertThat(c.category().itemName()).isEqualTo("STRUCTURE检查单"));
        templateService.importWorkbook(workbook, CheckScene.STRUCTURE, true);
        assertThat(templateService.get(CheckScene.PROCESS).categories()).singleElement()
                .satisfies(c->assertThat(c.category().itemName()).isEqualTo("通用"));
        mvc.perform(get("/check-item-templates").param("reviewType","STRUCTURE")).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.categories[0].category.itemName").value("通用"));
    }

    @Test void simultaneousRepliesCreateOnlyOneReplyAndKeepPendingConfirmation() throws Exception {
        start(false,true); structureMutual(); result(CheckScene.STRUCTURE,CHECKER,CheckResult.FAIL);
        long opinion=opinionMapper.findByTaskId(TASK).stream().filter(o->!o.isNoOpinion()).findFirst().orElseThrow().getId();
        var pool=java.util.concurrent.Executors.newFixedThreadPool(2);
        var start=new java.util.concurrent.CountDownLatch(1);
        try {
            List<java.util.concurrent.Future<Boolean>> results=new ArrayList<>();
            for (String actor:List.of(ENGINEER,DESIGNER)) results.add(pool.submit(()->{
                start.await();
                try { opinions.reply(opinion,new OpinionApplicationService.ReplyOpinionCommand(ReplyType.ACCEPT,"并发答复"),actor); return true; }
                catch (BusinessException ex) { return false; }
            }));
            start.countDown();
            int successes=0;
            for (var result:results) if(result.get(10,java.util.concurrent.TimeUnit.SECONDS)) successes++;
            assertThat(successes).isEqualTo(1);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM opinion_reply WHERE opinion_id=?",Integer.class,opinion)).isEqualTo(1);
            assertThat(opinionMapper.findById(opinion).getStatus()).isEqualTo("PENDING_CONFIRMATION");
        } finally { pool.shutdownNow(); }
    }

    @Test void cancellingAllInitialFilesRequiresNewUploadAndCannotCancelSubmittedOrHistoricalFiles() {
        start(false,true); result(CheckScene.STRUCTURE_SELF,ENGINEER,CheckResult.PASS);
        upload(FileCategory.STRUCTURE_EXPERT,ENGINEER);
        var initial=fileMapper.findLatestByTaskIdAndCategory(TASK,"STRUCTURE_EXPERT").get(0);
        assertThat(initial.getBranchRound()).isEqualTo(1);
        assertThat(initial.getBranchStep()).isEqualTo("SELF_CHECK");
        files.unbindFile(TASK,initial.getFileId(),ENGINEER);
        assertThat(branches.find(TASK,"STRUCTURE").isInitialFilesUploaded()).isFalse();
        assertThatThrownBy(()->step(StructureWorkflowAction.SUBMIT_STRUCTURE_SELF_CHECK,ENGINEER,LEADER)).isInstanceOf(BusinessException.class);
        upload(FileCategory.STRUCTURE_EXPERT,ENGINEER);
        var submitted=fileMapper.findLatestByTaskIdAndCategory(TASK,"STRUCTURE_EXPERT").get(0);
        completeStructureInitial();
        assertThatThrownBy(()->files.unbindFile(TASK,submitted.getFileId(),ENGINEER)).isInstanceOf(BusinessException.class);
        workflow.returnTo(TASK,TaskStatus.PCB_EXPERT_REVIEWING,"重新评审",LEADER);
        upload(FileCategory.STRUCTURE, DESIGNER);
        workflow.transition(TASK, new WorkflowApplicationService.TransitionBatchCommand(List.of(WorkflowAction.START_PCB_PROCESS_STRUCTURE_REVIEW), "开启", List.of(), List.of()), DESIGNER);
        assertThatThrownBy(()->files.unbindFile(TASK,submitted.getFileId(),ENGINEER)).isInstanceOf(BusinessException.class);
    }

    @Test void ecnPcbReusesOptionalBranchRules() {
        create(false,true);
        jdbc.update("UPDATE review_task SET review_type='ECN', ecn_review_type='PCB', change_reason='结构变更' WHERE id=?",TASK);
        workflow.transition(TASK, new WorkflowApplicationService.TransitionBatchCommand(List.of(WorkflowAction.START_PCB_PROCESS_STRUCTURE_REVIEW), "开启", List.of(), List.of()), DESIGNER);
        structureMutual(); result(CheckScene.STRUCTURE,CHECKER,CheckResult.PASS);
        complete(CHECKER,ReviewRole.STRUCTURE);
        upload(FileCategory.STRUCTURE,DESIGNER); upload(FileCategory.STRUCTURE_EXPERT,ENGINEER);
        completeStructureFinal(); assertStatus("STRUCTURE",PcbBranchStatus.FINISHED);
        assertThat(tasks.findById(TASK).getReviewType()).isEqualTo("ECN");
        assertWaitingForDesigner(); upload(FileCategory.PCB, DESIGNER); toMainMutual();
        assertThat(tasks.findById(TASK).getStatus()).isEqualTo("MUTUAL_CHECK_PENDING_ASSIGNMENT");
    }

    @Test void initialStructureOpinionsMustBeAnsweredBeforeLeaderSelection() {
        start(false,true);
        assertThat(tasks.findById(TASK).getAssignedReviewerEmployeeNos()).isEqualTo(ENGINEER + "," + DESIGNER);
        assertThat(todos.list(DESIGNER)).anySatisfy(task -> assertThat(task.actions()).contains(MyTaskAction.REPLY_OPINION));
        result(CheckScene.STRUCTURE_SELF,ENGINEER,CheckResult.PASS);
        upload(FileCategory.STRUCTURE_EXPERT,ENGINEER);
        var opinion=opinions.raise(new OpinionApplicationService.RaiseOpinionCommand(TASK,ReviewRole.STRUCTURE,
                OpinionType.REVIEW,null,"装配间隙不足","装配间隙不足",OpinionSeverity.GENERAL, null),ENGINEER,"工程师");
        assertThatThrownBy(this::completeStructureInitial).isInstanceOf(BusinessException.class);
        assertThat(branches.find(TASK,"STRUCTURE").getLeaderEmployeeNo()).isNull();
        opinions.reply(opinion.id(),new OpinionApplicationService.ReplyOpinionCommand(ReplyType.ACCEPT,"已修正"),DESIGNER);
        assertStatus("STRUCTURE",PcbBranchStatus.SELF_CHECK);
        assertThat(branches.find(TASK,"STRUCTURE").getLeaderEmployeeNo()).isNull();
        step(StructureWorkflowAction.SUBMIT_STRUCTURE_SELF_CHECK,ENGINEER,LEADER);
        assertStatus("STRUCTURE",PcbBranchStatus.PENDING_ASSIGNMENT);
        assertThatThrownBy(() -> step(StructureWorkflowAction.SUBMIT_STRUCTURE_SELF_CHECK,ENGINEER,LEADER)).isInstanceOf(BusinessException.class);
    }

    @Test void canonicalPcbSubmissionStartsAllSelectedBranchesAtomicallyAfterBothFiles() {
        create(true,true);
        fileMapper.markLatestAsHistorical(TASK,"STRUCTURE");
        assertThatThrownBy(()->workflow.transition(TASK, new WorkflowApplicationService.TransitionBatchCommand(List.of(WorkflowAction.START_PCB_PROCESS_STRUCTURE_REVIEW), "提交", List.of()), DESIGNER)).isInstanceOf(BusinessException.class);
        assertThat(tasks.findById(TASK).getStatus()).isEqualTo("PCB_EXPERT_REVIEWING");
        assertThat(branches.views(TASK)).isEmpty();
        upload(FileCategory.STRUCTURE,DESIGNER);
        // 旧单动作也不能只开启两个已选分支中的一条。
        workflow.transition(TASK, new WorkflowApplicationService.TransitionBatchCommand(List.of(WorkflowAction.START_PCB_PROCESS_STRUCTURE_REVIEW), "提交", List.of()), DESIGNER);
        assertStatus("PROCESS",PcbBranchStatus.REVIEWING); assertStatus("STRUCTURE",PcbBranchStatus.SELF_CHECK);
        assertThat(flows.findByTaskId(TASK)).singleElement();
        result(CheckScene.PROCESS,PROCESS,CheckResult.PASS); complete(PROCESS,ReviewRole.PROCESS);
        assertThat(statusViews.forTask(TASK)).extracting(v->v.reviewRole().name()+":"+v.status())
                .containsExactly("PROCESS:FINISHED","STRUCTURE:SELF_CHECK");
        assertThat(todos.list(DESIGNER)).noneSatisfy(t->assertThat(t.actions()).contains(MyTaskAction.SUBMIT_WORKFLOW));
    }

    @Test void opinionCompletionOnlyRecordsResultAndWorkflowOwnsStructureLeaderAndProgress() throws Exception {
        start(false,true);
        int logs=flows.findByTaskId(TASK).size();
        String processors=tasks.findById(TASK).getAssignedReviewerEmployeeNos();
        // 无文件、无组长、未完成自检也允许记录意见完成；流程准入统一由 workflow 校验。
        mvc.perform(post("/tasks/{id}/opinions/no-opinion",TASK).header("userId",ENGINEER).header("userName","工程师")
                        .contentType("application/json").content("{\"reviewRole\":\"STRUCTURE\",\"opinionType\":\"REVIEW\"}"))
                .andExpect(status().isOk());
        assertStatus("STRUCTURE",PcbBranchStatus.SELF_CHECK);
        assertThat(branches.find(TASK,"STRUCTURE").getLeaderEmployeeNo()).isNull();
        assertThat(flows.findByTaskId(TASK)).hasSize(logs);
        assertThat(tasks.findById(TASK).getAssignedReviewerEmployeeNos()).isEqualTo(processors);
        assertThat(todos.list(ENGINEER)).anySatisfy(t->assertThat(t.actions()).contains(MyTaskAction.SUBMIT_WORKFLOW, MyTaskAction.REVIEW));
        assertThatThrownBy(()->step(StructureWorkflowAction.SUBMIT_STRUCTURE_SELF_CHECK,ENGINEER,LEADER)).isInstanceOf(BusinessException.class);
        // 修改检查结果会使此前完成标记失效，避免流程校验失败后无法补填。
        result(CheckScene.STRUCTURE_SELF,ENGINEER,CheckResult.PASS);
        assertThat(opinionMapper.findSubmissionsByTaskId(TASK)).noneMatch(r->r.matches(TaskStatus.PCB_PROCESS_STRUCTURE_REVIEWING,ReviewRole.STRUCTURE,ENGINEER));
        upload(FileCategory.STRUCTURE_EXPERT,ENGINEER);
        opinions.submitNoOpinion(TASK,ReviewRole.STRUCTURE,OpinionType.REVIEW,ENGINEER,"工程师");
        assertThatThrownBy(()->step(StructureWorkflowAction.SUBMIT_STRUCTURE_SELF_CHECK,ENGINEER,"UNKNOWN")).isInstanceOf(BusinessException.class);
        assertStatus("STRUCTURE",PcbBranchStatus.SELF_CHECK);
        step(StructureWorkflowAction.SUBMIT_STRUCTURE_SELF_CHECK,ENGINEER,LEADER);
        assertStatus("STRUCTURE",PcbBranchStatus.PENDING_ASSIGNMENT);
        assertThat(branches.find(TASK,"STRUCTURE").getLeaderEmployeeNo()).isEqualTo(LEADER);
        mvc.perform(get("/openapi.json")).andExpect(status().isOk())
                .andExpect(jsonPath("$.components.schemas.SubmitNoOpinionRequest.properties.structureLeaderEmployeeNo").doesNotExist());
    }

    @Test void mutualCompletionAdvancesBranchButDesignerFileStillRequiresWorkflowSubmission() throws Exception {
        start(false,true); structureMutual(); result(CheckScene.STRUCTURE,CHECKER,CheckResult.PASS);
        int logs=flows.findByTaskId(TASK).size();
        opinions.submitNoOpinion(TASK,ReviewRole.STRUCTURE,OpinionType.MUTUAL_CHECK_ITEM,CHECKER,"互检人");
        assertThat(flows.findByTaskId(TASK)).hasSize(logs + 1);
        assertThat(todos.list(CHECKER)).noneSatisfy(t->assertThat(t.id()).isEqualTo(TASK));
        assertStatus("STRUCTURE",PcbBranchStatus.PENDING_DESIGNER_FILE);
        assertThat(todos.list(DESIGNER)).filteredOn(task -> task.id() == TASK).singleElement()
                .satisfies(task -> assertThat(task.actions()).containsExactlyInAnyOrder(MyTaskAction.UPLOAD_FILE, MyTaskAction.SUBMIT_WORKFLOW));
        assertThat(todos.list(ENGINEER)).noneMatch(task -> task.id() == TASK);
        assertThat(tasks.findById(TASK).getAssignedReviewerEmployeeNos()).isEqualTo(DESIGNER);
        assertThatThrownBy(()->branches.transitionStructure(TASK, StructureWorkflowAction.UPLOAD_STRUCTURE_DESIGNER_FILE, List.of(), DESIGNER)).hasMessageContaining("本轮");
        logs=flows.findByTaskId(TASK).size();
        files.uploadBatch(TASK,FileCategory.STRUCTURE,List.of(new MockMultipartFile("file","final.pdf","application/pdf",new byte[]{1})),DESIGNER);
        assertStatus("STRUCTURE",PcbBranchStatus.PENDING_DESIGNER_FILE);
        assertThat(flows.findByTaskId(TASK)).hasSize(logs);
        assertThatThrownBy(()->upload(FileCategory.STRUCTURE_EXPERT,ENGINEER)).isInstanceOf(BusinessException.class);
        branches.transitionStructure(TASK, StructureWorkflowAction.UPLOAD_STRUCTURE_DESIGNER_FILE, List.of(), DESIGNER);
        assertStatus("STRUCTURE",PcbBranchStatus.PENDING_ENGINEER_FILE);
        assertThat(todos.list(ENGINEER)).filteredOn(task -> task.id() == TASK).singleElement()
                .satisfies(task -> assertThat(task.actions()).containsExactlyInAnyOrder(MyTaskAction.UPLOAD_FILE, MyTaskAction.SUBMIT_WORKFLOW));
        upload(FileCategory.STRUCTURE_EXPERT,ENGINEER);
        assertStatus("STRUCTURE",PcbBranchStatus.PENDING_ENGINEER_FILE);
        completeStructureFinal(); assertStatus("STRUCTURE",PcbBranchStatus.FINISHED);
    }

    @Test void processBranchFinishesThroughOpinionCompletionWithoutAnotherWorkflowRequest() throws Exception {
        start(true,false); result(CheckScene.PROCESS,PROCESS,CheckResult.PASS);
        int logs=flows.findByTaskId(TASK).size();
        mvc.perform(post("/tasks/{id}/opinions/no-opinion",TASK).header("userId",DESIGNER).header("userName","设计者")
                        .contentType("application/json").content("{\"reviewRole\":\"PROCESS\",\"opinionType\":\"REVIEW\"}"))
                .andExpect(status().isForbidden());
        mvc.perform(post("/tasks/{id}/opinions/no-opinion",TASK).header("userId",PROCESS).header("userName","工艺专家")
                        .contentType("application/json").content("{\"reviewRole\":\"PROCESS\",\"opinionType\":\"REVIEW\"}"))
                .andExpect(status().isOk());
        assertStatus("PROCESS",PcbBranchStatus.FINISHED);
        assertThat(flows.findByTaskId(TASK)).hasSize(logs + 1);
        assertThat(todos.list(PROCESS)).noneSatisfy(t->assertThat(t.id()).isEqualTo(TASK));
        assertWaitingForDesigner();
    }

    @Test void pcbLeaderCannotAssignUntilDesignerExplicitlySubmitsFinishedBranches() throws Exception {
        start(true,false); result(CheckScene.PROCESS,PROCESS,CheckResult.PASS); complete(PROCESS,ReviewRole.PROCESS);
        assertWaitingForDesigner();
        mvc.perform(post("/tasks/{id}/workflow/transitions",TASK).header("userId","BMS001")
                        .contentType("application/json").content("{\"actions\":[\"START_PCB_MATUAL_REVIEW\"],\"reviewerEmployeeNos\":[\"BMS006\"]}"))
                .andExpect(status().isForbidden());
        mvc.perform(post("/tasks/{id}/workflow/transitions",TASK).header("userId",PROCESS)
                        .contentType("application/json").content("{\"actions\":[\"START_PCB_MATUAL_ASSIGNMENT\"]}"))
                .andExpect(status().isForbidden());
        assertWaitingForDesigner();
        upload(FileCategory.PCB, DESIGNER);
        mvc.perform(post("/tasks/{id}/workflow/transitions",TASK).header("userId",DESIGNER)
                        .contentType("application/json").content("{\"actions\":[\"START_PCB_MATUAL_ASSIGNMENT\"]}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.toStatus").value("MUTUAL_CHECK_PENDING_ASSIGNMENT"));
        assertThat(todos.list("BMS001")).anySatisfy(t->{ assertThat(t.id()).isEqualTo(TASK); assertThat(t.actions()).contains(MyTaskAction.ASSIGN_REVIEWERS); });
        assertThat(flows.findByTaskId(TASK).stream().filter(f->"START_PCB_MATUAL_ASSIGNMENT".equals(f.getAction())).toList()).singleElement()
                .satisfies(f->assertThat(f.getOperateEmployeeNo()).isEqualTo(DESIGNER));
    }
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.EnumSource(com.bms.workflow.domain.StructureWorkflowAction.class)
    void mainWorkflowRejectsEveryInternalStructureAction(com.bms.workflow.domain.StructureWorkflowAction action) throws Exception {
        start(false,true);
        int logs=flows.findByTaskId(TASK).size();
        mvc.perform(post("/tasks/{id}/workflow/transitions", TASK).header("userId", ENGINEER)
                        .contentType("application/json").content("{\"actions\":[\""+action.name()+"\"]}"))
                .andExpect(status().isForbidden());
        assertStatus("STRUCTURE", PcbBranchStatus.SELF_CHECK);
        assertThat(flows.findByTaskId(TASK)).hasSize(logs);
    }

    @Test void structureEndpointRejectsMainActionAndRequiresSingleAction() throws Exception {
        start(false,true);
        for (String json : List.of("{\"action\":\"START_PCB_MATUAL_ASSIGNMENT\"}",
                "{\"actions\":[\"SUBMIT_STRUCTURE_SELF_CHECK\"]}")) {
            mvc.perform(post("/tasks/{id}/workflow/structure/transitions",TASK).header("userId",ENGINEER)
                            .contentType("application/json").content(json))
                    .andExpect(status().isConflict());
        }
        assertStatus("STRUCTURE", PcbBranchStatus.SELF_CHECK);
    }

    @Test void structureEndpointEnforcesOrderedFinalUploadsAndLeavesMainFlowForDesigner() throws Exception {
        start(false, true);
        structureMutual();
        var mutualSubmission = post("/tasks/{id}/workflow/structure/transitions", TASK)
                .header("userId", CHECKER).contentType("application/json").content("{}");
        assertThat(todos.list(CHECKER)).anySatisfy(task -> {
            assertThat(task.id()).isEqualTo(TASK);
            assertThat(task.actions()).contains(MyTaskAction.SUBMIT_WORKFLOW);
        });
        mvc.perform(mutualSubmission).andExpect(status().isConflict());
        result(CheckScene.STRUCTURE, CHECKER, CheckResult.FAIL);
        mvc.perform(mutualSubmission).andExpect(status().isConflict());
        assertStatus("STRUCTURE", PcbBranchStatus.MUTUAL_REVIEWING);
        var opinion = opinionMapper.findByTaskId(TASK).stream().filter(o -> !o.isNoOpinion()).findFirst().orElseThrow();
        opinions.reply(opinion.getId(), new OpinionApplicationService.ReplyOpinionCommand(ReplyType.ACCEPT, "已修改"), DESIGNER);
        opinions.confirm(opinion.getId(), new OpinionApplicationService.ConfirmOpinionCommand(true, "通过"), CHECKER);
        mvc.perform(post("/tasks/{id}/workflow/structure/transitions", TASK).header("userId", ENGINEER)
                        .contentType("application/json").content("{}"))
                .andExpect(status().isForbidden());
        mvc.perform(mutualSubmission).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.branches[0].status").value("PENDING_DESIGNER_FILE"));
        assertStatus("STRUCTURE",PcbBranchStatus.PENDING_DESIGNER_FILE);
        assertThat(opinionMapper.findSubmissionsByTaskId(TASK))
                .filteredOn(s -> s.matches(TaskStatus.PCB_PROCESS_STRUCTURE_REVIEWING, ReviewRole.STRUCTURE, CHECKER))
                .hasSize(1);
        assertThat(todos.list(DESIGNER)).anySatisfy(task -> {
            assertThat(task.id()).isEqualTo(TASK);
            assertThat(task.actions()).contains(MyTaskAction.UPLOAD_FILE, MyTaskAction.SUBMIT_WORKFLOW);
        });
        mvc.perform(post("/tasks/{id}/workflow/structure/transitions",TASK).header("userId",ENGINEER)
                        .contentType("application/json").content("{\"action\":\"SUBMIT_STRUCTURE_ENGINEER_FILE\"}"))
                .andExpect(status().isForbidden());
        files.uploadBatch(TASK,FileCategory.STRUCTURE,List.of(new MockMultipartFile("file","designer.pdf","application/pdf",new byte[]{1})),DESIGNER);
        mvc.perform(post("/tasks/{id}/workflow/structure/transitions",TASK).header("userId",DESIGNER)
                        .contentType("application/json").content("{\"action\":\"UPLOAD_STRUCTURE_DESIGNER_FILE\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.branches[0].status").value("PENDING_ENGINEER_FILE"));
        upload(FileCategory.STRUCTURE_EXPERT,ENGINEER);
        mvc.perform(post("/tasks/{id}/workflow/structure/transitions",TASK).header("userId",ENGINEER)
                        .contentType("application/json").content("{\"action\":\"SUBMIT_STRUCTURE_ENGINEER_FILE\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.branches[0].status").value("FINISHED"));
        assertWaitingForDesigner();
    }

    @Test void taskListsExposeTheActualStructureMutualReviewerAndClearItOnReturn() throws Exception {
        start(false,true);
        mvc.perform(get("/tasks").param("taskId",String.valueOf(TASK))).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[0].mutualCheckReviewers").isEmpty());
        structureMutual();
        jdbc.update("UPDATE reviewer_whitelist SET display_name=?, department_name=? WHERE employee_no=?", "结构互检专家", "结构开发部", CHECKER);
        jdbc.update("UPDATE review_task SET mutual_check_reviewer_employee_nos=? WHERE id=?", "BMS003", TASK);
        mvc.perform(get("/tasks").param("taskId",String.valueOf(TASK))).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[0].mutualCheckReviewers.PCB[0].employeeNo").value("BMS003"))
                .andExpect(jsonPath("$.data.items[0].leaders.PCB.employeeNo").value("BMS001"))
                .andExpect(jsonPath("$.data.items[0].leaders.STRUCTURE.employeeNo").value(LEADER))
                .andExpect(jsonPath("$.data.items[0].expertLeaderEmployeeNo").doesNotExist())
                .andExpect(jsonPath("$.data.items[0].mutualCheckReviewers.STRUCTURE[0].employeeNo").value(CHECKER))
                .andExpect(jsonPath("$.data.items[0].mutualCheckReviewers.STRUCTURE[0].reviewerName").value("结构互检专家"))
                .andExpect(jsonPath("$.data.items[0].mutualCheckReviewers.STRUCTURE[0].deptName").value("结构开发部"));
        mvc.perform(get("/tasks/{id}",TASK)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.mutualCheckReviewers.STRUCTURE[0].employeeNo").value(CHECKER));
        mvc.perform(get("/tasks/my").header("userId",DESIGNER)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[0].mutualCheckReviewers.STRUCTURE[0].employeeNo").value(CHECKER));
        workflow.returnTo(TASK,TaskStatus.PCB_EXPERT_REVIEWING,"重新评审",ENGINEER);
        mvc.perform(get("/tasks").param("taskId",String.valueOf(TASK))).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[0].mutualCheckReviewers.length()").value(1)).andExpect(jsonPath("$.data.items[0].mutualCheckReviewers.PCB[0].employeeNo").value("BMS003"));
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {true, false})
    void restartsBothBranchesAfterReturn(boolean restartStructure) throws Exception {
        start(true, true);
        result(CheckScene.PROCESS, PROCESS, CheckResult.PASS);
        complete(PROCESS, ReviewRole.PROCESS);
        structureMutual();
        result(CheckScene.STRUCTURE, CHECKER, CheckResult.PASS);
        complete(CHECKER, ReviewRole.STRUCTURE);
        upload(FileCategory.STRUCTURE, DESIGNER);
        upload(FileCategory.STRUCTURE_EXPERT, ENGINEER);
        completeStructureFinal();

        ReviewRole restarted = restartStructure ? ReviewRole.STRUCTURE : ReviewRole.PROCESS;
        ReviewRole retained = restartStructure ? ReviewRole.PROCESS : ReviewRole.STRUCTURE;
        var before = opinionMapper.findSubmissionsByTaskId(TASK);
        mvc.perform(post("/tasks/{taskId}/workflow/return", TASK).header("userId", restartStructure ? ENGINEER : PROCESS)
                        .contentType("application/json").content("""
                                {"targetStatus":"PCB_EXPERT_REVIEWING","reason":"重新评审"}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.assignedReviewerEmployeeNos").value(org.hamcrest.Matchers.containsInAnyOrder(DESIGNER, ENGINEER, PROCESS)));
        assertStatus(restarted.name(), PcbBranchStatus.PENDING_RESTART);
        assertStatus(retained.name(), PcbBranchStatus.PENDING_RESTART);
        mvc.perform(get("/tasks/{taskId}", TASK)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("PCB_EXPERT_REVIEWING"))
                .andExpect(jsonPath("$.data.statuses[*].reviewRole", org.hamcrest.Matchers.contains("PCB")))
                .andExpect(jsonPath("$.data.statuses[*].status", org.hamcrest.Matchers.contains("FINISHED")));
        assertThat(todos.list(DESIGNER)).anySatisfy(task -> {
            assertThat(task.id()).isEqualTo(TASK);
            assertThat(task.actions()).containsExactlyInAnyOrder(MyTaskAction.UPLOAD_FILE, MyTaskAction.SUBMIT_WORKFLOW);
        });
        for (String expert : List.of(ENGINEER, PROCESS)) {
            assertThat(todos.list(expert)).filteredOn(task -> task.id() == TASK)
                    .singleElement().satisfies(task -> assertThat(task.actions()).containsExactly(MyTaskAction.WAIT_BRANCH));
        }
        var advance = new WorkflowApplicationService.TransitionBatchCommand(List.of(), null, List.of());
        assertThatThrownBy(() -> workflow.transition(TASK, advance, DESIGNER)).isInstanceOf(BusinessException.class);
        var skipReview = new WorkflowApplicationService.TransitionBatchCommand(
                List.of(WorkflowAction.START_PCB_MATUAL_ASSIGNMENT), null, List.of(), List.of());
        assertThatThrownBy(() -> workflow.transition(TASK, skipReview, DESIGNER))
                .isInstanceOf(BusinessException.class);
        upload(FileCategory.valueOf(restarted.name()), DESIGNER);
        assertThatThrownBy(() -> workflow.transition(TASK, advance, DESIGNER)).isInstanceOf(BusinessException.class);
        upload(FileCategory.valueOf(retained.name()), DESIGNER);
        var view = workflow.transition(TASK, advance, DESIGNER);
        assertThat(view.assignedReviewerEmployeeNos()).containsExactlyInAnyOrder(ENGINEER, DESIGNER, PROCESS);
        assertStatus("PROCESS", PcbBranchStatus.REVIEWING);
        assertStatus("STRUCTURE", PcbBranchStatus.SELF_CHECK);
        assertThat(branches.find(TASK, retained.name()).getRoundNo()).isEqualTo(2);
        assertThat(branches.find(TASK, restarted.name()).getRoundNo()).isEqualTo(2);
        assertThat(opinionMapper.findSubmissionsByTaskId(TASK)).containsExactlyInAnyOrderElementsOf(before.stream()
                .filter(submission -> submission.reviewRole() == ReviewRole.PCB).toList());
        result(CheckScene.PROCESS, PROCESS, CheckResult.PASS);
        complete(PROCESS, ReviewRole.PROCESS);
        structureMutual();
        result(CheckScene.STRUCTURE, CHECKER, CheckResult.PASS);
        complete(CHECKER, ReviewRole.STRUCTURE);
        upload(FileCategory.STRUCTURE, DESIGNER);
        upload(FileCategory.STRUCTURE_EXPERT, ENGINEER);
        completeStructureFinal();
        assertWaitingForDesigner();
        upload(FileCategory.PCB, DESIGNER);
        toMainMutual();
        assertThat(tasks.findById(TASK).getStatus()).isEqualTo("MUTUAL_CHECK_PENDING_ASSIGNMENT");
    }

    @Test
    void readsFinishedTaskWithoutBranches() throws Exception {
        create(true, true);
        jdbc.update("UPDATE review_task SET task_status='FINISHED' WHERE id=?", TASK);
        jdbc.update("""
                INSERT INTO task_flow_record (id,task_id,action_code,action_name,operate_employee_no,from_status,to_status)
                VALUES (?,?,'FINISH','结束任务','BMS001','PENDING_FINISH','FINISHED')
                """, flows.nextId(), TASK);
        jdbc.update("INSERT INTO task_archive_snapshot (task_id,file_snapshot,flow_snapshot,notification_snapshot) VALUES (?,'[]','[]','[]')", TASK);
        opinionMapper.insertSubmission(TASK, TaskStatus.PCB_PROCESS_STRUCTURE_REVIEWING, ReviewRole.PROCESS, PROCESS);
        assertThat(branches.find(TASK, "STRUCTURE")).isNull();
        mvc.perform(get("/tasks/{id}", TASK)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("FINISHED"))
                .andExpect(jsonPath("$.data.flowRecords[0].actionName").value("结束任务"));
        mvc.perform(get("/tasks/{id}/archive", TASK)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.flowNodes").isArray());
    }

    @Test void finishedTasksKeepStructureReviewerEvenWhenWhitelistProfileIsRemoved() throws Exception {
        start(false,true); structureMutual();
        jdbc.update("UPDATE review_task SET task_status='FINISHED' WHERE id=?",TASK);
        jdbc.update("UPDATE reviewer_whitelist SET delete_status=1 WHERE employee_no=?",CHECKER);
        mvc.perform(get("/tasks").param("taskId",String.valueOf(TASK))).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[0].mutualCheckReviewers.STRUCTURE[0].employeeNo").value(CHECKER))
                .andExpect(jsonPath("$.data.items[0].mutualCheckReviewers.STRUCTURE[0].reviewerName").value(CHECKER));
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans={true,false})
    void taskListDoesNotExposeDeletedOrUnselectedStructureAssignments(boolean deleted) throws Exception {
        start(false,true); structureMutual();
        if (deleted) jdbc.update("UPDATE pcb_review_branch SET delete_status=1 WHERE task_id=?",TASK);
        else jdbc.update("UPDATE review_task SET review_roles='PCB' WHERE id=?",TASK);
        mvc.perform(get("/tasks").param("taskId",String.valueOf(TASK))).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[0].mutualCheckReviewers").isEmpty());
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans={true,false})
    void branchValidationFailureRollsBackOpinionCompletionAndCanBeRetried(boolean process) {
        start(process,!process);
        if (!process) structureMutual();
        ReviewRole role=process?ReviewRole.PROCESS:ReviewRole.STRUCTURE;
        CheckScene scene=process?CheckScene.PROCESS:CheckScene.STRUCTURE;
        String actor=process?PROCESS:CHECKER;
        leaf(scene,actor);
        int opinionCount=opinionMapper.findByTaskId(TASK).size();
        int logCount=flows.findByTaskId(TASK).size();
        assertThatThrownBy(()->opinions.submitNoOpinion(TASK,role,OpinionType.REVIEW,actor,"专家"))
                .isInstanceOf(BusinessException.class).hasMessageContaining("检查项");
        assertThat(opinionMapper.findSubmissionsByTaskId(TASK)).noneMatch(r->r.matches(TaskStatus.PCB_PROCESS_STRUCTURE_REVIEWING,role,actor));
        assertThat(opinionMapper.findByTaskId(TASK)).hasSize(opinionCount);
        assertThat(flows.findByTaskId(TASK)).hasSize(logCount);
        assertStatus(role.name(),process?PcbBranchStatus.REVIEWING:PcbBranchStatus.MUTUAL_REVIEWING);
        result(scene,actor,CheckResult.PASS);
        opinions.submitNoOpinion(TASK,role,OpinionType.REVIEW,actor,"专家");
        assertStatus(role.name(),process?PcbBranchStatus.FINISHED:PcbBranchStatus.PENDING_DESIGNER_FILE);
        assertThat(flows.findByTaskId(TASK)).hasSize(logCount+1);
    }

}

