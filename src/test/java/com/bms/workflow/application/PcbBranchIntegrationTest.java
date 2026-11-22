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
class PcbBranchIntegrationTest {
    @Autowired ReviewTaskMapper tasks;
    @Autowired ReviewOpinionMapper opinionMapper;
    @Autowired TaskCheckItemMapper items;
    @Autowired TaskCheckItemApplicationService checks;
    @Autowired OpinionApplicationService opinions;
    @Autowired PcbBranchApplicationService branches;
    @Autowired WorkflowApplicationService workflow;
    @Autowired FileApplicationService files;
    @Autowired ReviewFileMapper fileMapper;
    @Autowired MyTaskApplicationService todos;
    @Autowired TaskFlowMapper flows;
    @Autowired JdbcTemplate jdbc;
    @Autowired MockMvc mvc;
    @Autowired CheckItemTemplateApplicationService templateService;
    static final long TASK=9601;
    static final String DESIGNER="BMS010", ENGINEER="BMS004", LEADER="BMS002", CHECKER="BMS006", PROCESS="BMS005";

    @BeforeEach void templatesAndPeople() {
        jdbc.update("UPDATE reviewer_whitelist SET roles='STRUCTURE_EXPERT' WHERE employee_no IN (?,?)",LEADER,CHECKER);
        for (String p:List.of(LEADER,CHECKER)) jdbc.update("INSERT INTO reviewer_whitelist_role(employee_no,review_role,created_by_employee_no) VALUES(?,'STRUCTURE_EXPERT','BMS001')",p);
        template(9610,"PROCESS"); template(9620,"STRUCTURE");
    }
    private void template(long id,String type) {
        jdbc.update("INSERT INTO check_item_template(id,review_type,item_name) VALUES(?,?,?)",id,type,type+"检查单");
        jdbc.update("INSERT INTO check_item_template(id,review_type,parent_id,item_name) VALUES(?,?,?,?)",id+1,type,id,"大类");
        jdbc.update("INSERT INTO check_item_template(id,review_type,parent_id,item_name) VALUES(?,?,?,?)",id+2,type,id+1,"检查项");
    }
    private void create(boolean process,boolean structure) {
        var task=new ReviewTaskRecord(); task.setId(TASK); task.setOptionalWorkflowVersion(2); task.setReviewType("PCB");
        task.setTaskName("工艺结构分支测试"); task.setProjectName("项目"); task.setDesignerEmployeeNo(DESIGNER);
        task.setExpertLeaderEmployeeNo("BMS001"); task.setDesignName("设计名称"); task.setPcbType("BMU");
        task.setStatus("PCB_EXPERT_REVIEWING"); task.setVersion(0L); task.setInitialFileIds("");
        var assigned=new ArrayList<TaskReviewerAssignment>(); assigned.add(new TaskReviewerAssignment(ReviewRole.PCB_EXPERT,List.of("BMS003")));
        if(process) assigned.add(new TaskReviewerAssignment(ReviewRole.PROCESS_EXPERT,List.of(PROCESS)));
        if(structure) assigned.add(new TaskReviewerAssignment(ReviewRole.STRUCTURE_EXPERT,List.of(ENGINEER)));
        task.setReviewRoles(String.join(",",assigned.stream().map(a->a.reviewRole().name()).toList()));
        task.setReviewerAssignments(TaskReviewerAssignmentCodec.encode(assigned)); tasks.insert(task);
        opinionMapper.insertSubmission(TASK,OpinionSourceType.PCB_REVIEW,"BMS003");
    }
    private void start(boolean process,boolean structure) {
        create(process,structure);
        List<WorkflowAction> actions=new ArrayList<>();
        if(process) actions.add(WorkflowAction.START_PCB_PROCESS_REVIEW);
        if(structure) actions.add(WorkflowAction.START_PCB_STRUCTURE_REVIEW);
        workflow.transition(TASK,new WorkflowApplicationService.TransitionBatchCommand(actions,"开启",List.of(),List.of()),List.of(),DESIGNER);
    }
    private long leaf(CheckScene scene,String actor) {
        checks.list(TASK,scene,actor,null);
        int round=branches.find(TASK,scene==CheckScene.PROCESS_SELF?"PROCESS":"STRUCTURE").getRoundNo();
        return items.findByScene(TASK,scene.name(),actor,round).stream().filter(i->!items.hasChildren(TASK,i.getId())).findFirst().orElseThrow().getId();
    }
    private void result(CheckScene scene,String actor,CheckResult result) {
        checks.submit(TASK,leaf(scene,actor),new TaskCheckItemApplicationService.SubmitCheckItemCommand(result,result==CheckResult.FAIL?"请修正":"",null),actor,"测试人");
    }
    private void upload(FileCategory category,String actor) {
        files.uploadGrouped(TASK,Map.of(category,List.of(new MockMultipartFile("file","结构.pdf","application/pdf",new byte[]{1,2,3}))),actor,false);
    }
    private void step(WorkflowAction action,String operator,String selected) {
        workflow.transition(TASK,new WorkflowApplicationService.TransitionCommand(action,"操作",List.of(selected),List.of()),operator);
    }
    private void structureMutual() {
        result(CheckScene.STRUCTURE_SELF,ENGINEER,CheckResult.PASS);
        upload(FileCategory.PCB_STRUCTURE_REVIEW,ENGINEER);
        step(WorkflowAction.SUBMIT_STRUCTURE_SELF_CHECK,ENGINEER,LEADER);
        step(WorkflowAction.ASSIGN_STRUCTURE_MUTUAL_REVIEWER,LEADER,CHECKER);
    }
    private void complete(String operator,OpinionSourceType source) { opinions.submitNoOpinion(TASK,source,operator,"评审人"); }
    private void toMainMutual() { workflow.transition(TASK,new WorkflowApplicationService.TransitionCommand(WorkflowAction.START_PCB_MATUAL_ASSIGNMENT,"继续",List.of(),List.of()),DESIGNER); }
    private void assertStatus(String branch,PcbBranchStatus status) { assertThat(branches.find(TASK,branch).getStatus()).isEqualTo(status); }

    @Test void bothBranchesFollowFullFlowAndRequireBothSequentialStructureFiles() throws Exception {
        start(true,true);
        assertThat(flows.findByTaskId(TASK)).singleElement().satisfies(f->{
            assertThat(f.getActionName()).isEqualTo("开启工艺结构评审");
            assertThat(f.getComment()).isEqualTo("开启工艺结构评审");
            assertThat(f.getFromStatus()).isEqualTo("PCB_EXPERT_REVIEWING");
            assertThat(f.getToStatus()).isEqualTo("PCB_PROCESS_STRUCTURE_REVIEWING");
        });
        assertThatThrownBy(()->complete(PROCESS,OpinionSourceType.PCB_PROCESS_REVIEW)).isInstanceOf(BusinessException.class);
        result(CheckScene.PROCESS_SELF,PROCESS,CheckResult.FAIL);
        var processOpinion=opinionMapper.findByTaskId(TASK).get(0);
        assertThat(processOpinion.getSourceType()).isEqualTo(OpinionSourceType.PCB_PROCESS_REVIEW);
        assertThatThrownBy(()->complete(PROCESS,OpinionSourceType.PCB_PROCESS_REVIEW)).isInstanceOf(BusinessException.class);
        opinions.reply(processOpinion.getId(),new OpinionApplicationService.ReplyOpinionCommand(ReplyType.ACCEPT,"已修改"),DESIGNER);
        opinions.confirm(processOpinion.getId(),new OpinionApplicationService.ConfirmOpinionCommand(true,"通过"),PROCESS);
        complete(PROCESS,OpinionSourceType.PCB_PROCESS_REVIEW);
        assertStatus("PROCESS",PcbBranchStatus.FINISHED);
        assertThatThrownBy(this::toMainMutual).isInstanceOf(BusinessException.class);

        structureMutual();
        // 尚未产生意见时两位答复人即有待办。
        assertThat(todos.list(ENGINEER)).anySatisfy(t->assertThat(t.actions()).contains(MyTaskAction.REPLY_OPINION));
        assertThat(todos.list(DESIGNER)).anySatisfy(t->assertThat(t.actions()).contains(MyTaskAction.REPLY_OPINION));
        result(CheckScene.STRUCTURE_MUTUAL,CHECKER,CheckResult.FAIL);
        var structural=opinionMapper.findByTaskId(TASK).stream().filter(o->o.getSourceType()==OpinionSourceType.PCB_STRUCTURE_REVIEW).findFirst().orElseThrow();
        opinions.reply(structural.getId(),new OpinionApplicationService.ReplyOpinionCommand(ReplyType.ACCEPT,"工程师修正"),ENGINEER);
        assertThatThrownBy(()->opinions.reply(structural.getId(),new OpinionApplicationService.ReplyOpinionCommand(ReplyType.ACCEPT,"重复答复"),DESIGNER)).isInstanceOf(BusinessException.class);
        opinions.confirm(structural.getId(),new OpinionApplicationService.ConfirmOpinionCommand(false,"继续修改"),CHECKER);
        opinions.reply(structural.getId(),new OpinionApplicationService.ReplyOpinionCommand(ReplyType.ACCEPT,"设计者修正"),DESIGNER);
        opinions.confirm(structural.getId(),new OpinionApplicationService.ConfirmOpinionCommand(true,"通过"),CHECKER);
        assertThat(items.findByTaskIdAndId(TASK,structural.getSourceItemId()).getCheckResult()).isEqualTo("PASS");
        assertStatus("STRUCTURE",PcbBranchStatus.MUTUAL_REVIEWING);
        assertThatThrownBy(()->upload(FileCategory.PCB_STRUCTURE_DESIGNER_REVIEW,DESIGNER)).isInstanceOf(BusinessException.class);
        complete(CHECKER,OpinionSourceType.PCB_STRUCTURE_REVIEW);
        assertStatus("STRUCTURE",PcbBranchStatus.PENDING_DESIGNER_FILE);
        assertThatThrownBy(()->upload(FileCategory.PCB_STRUCTURE_REVIEW,ENGINEER)).isInstanceOf(BusinessException.class);
        assertThatThrownBy(()->upload(FileCategory.PCB_STRUCTURE_DESIGNER_REVIEW,ENGINEER)).isInstanceOf(BusinessException.class);
        upload(FileCategory.PCB_STRUCTURE_DESIGNER_REVIEW,DESIGNER);
        assertStatus("STRUCTURE",PcbBranchStatus.PENDING_ENGINEER_FILE);
        assertThatThrownBy(this::toMainMutual).isInstanceOf(BusinessException.class);
        upload(FileCategory.PCB_STRUCTURE_REVIEW,ENGINEER);
        assertStatus("STRUCTURE",PcbBranchStatus.FINISHED);
        assertThat(fileMapper.findLatestByTaskIdAndCategory(TASK,"PCB_STRUCTURE_REVIEW")).singleElement();
        assertThat(fileMapper.findLatestByTaskIdAndCategory(TASK,"PCB_STRUCTURE_DESIGNER_REVIEW")).singleElement();
        assertThat(todos.list(ENGINEER)).isEmpty();
        mvc.perform(get("/tasks/{id}/workflow/branches",TASK)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.version").value(2)).andExpect(jsonPath("$.data.branches[1].status").value("FINISHED"));
        toMainMutual();
        assertThat(tasks.findById(TASK).getStatus()).isEqualTo("MUTUAL_CHECK_PENDING_ASSIGNMENT");
    }

    @Test void selfCheckNeedsPassingResultsInitialFilesAndValidDifferentWhitelistReviewer() {
        start(false,true);
        result(CheckScene.STRUCTURE_SELF,ENGINEER,CheckResult.FAIL);
        assertThat(opinionMapper.findByTaskId(TASK)).isEmpty();
        upload(FileCategory.PCB_STRUCTURE_REVIEW,ENGINEER);
        assertThatThrownBy(()->step(WorkflowAction.SUBMIT_STRUCTURE_SELF_CHECK,ENGINEER,LEADER)).isInstanceOf(BusinessException.class);
        result(CheckScene.STRUCTURE_SELF,ENGINEER,CheckResult.NC);
        assertThatThrownBy(()->step(WorkflowAction.SUBMIT_STRUCTURE_SELF_CHECK,DESIGNER,LEADER)).isInstanceOf(BusinessException.class);
        assertThatThrownBy(()->step(WorkflowAction.SUBMIT_STRUCTURE_SELF_CHECK,ENGINEER,"UNKNOWN")).isInstanceOf(BusinessException.class);
        step(WorkflowAction.SUBMIT_STRUCTURE_SELF_CHECK,ENGINEER,LEADER);
        assertThat(todos.list(LEADER)).anySatisfy(t->assertThat(t.actions()).contains(MyTaskAction.ASSIGN_REVIEWERS).doesNotContain(MyTaskAction.REVIEW));
        assertThatThrownBy(()->step(WorkflowAction.ASSIGN_STRUCTURE_MUTUAL_REVIEWER,LEADER,ENGINEER)).isInstanceOf(BusinessException.class);
        step(WorkflowAction.ASSIGN_STRUCTURE_MUTUAL_REVIEWER,LEADER,CHECKER);
        assertThatThrownBy(()->complete(ENGINEER,OpinionSourceType.PCB_STRUCTURE_REVIEW)).isInstanceOf(BusinessException.class);
    }

    @Test void independentlyPreservesSelfAndMutualResultsWhenTemplateChanges() {
        start(false,true); structureMutual();
        long self=leaf(CheckScene.STRUCTURE_SELF,ENGINEER), mutual=leaf(CheckScene.STRUCTURE_MUTUAL,CHECKER);
        assertThat(self).isNotEqualTo(mutual);
        checks.saveBatch(TASK,List.of(new TaskCheckItemApplicationService.SubmitBatchItemCommand(mutual,CheckResult.FAIL,"保留的草稿",null)),CHECKER,"互检人");
        jdbc.update("UPDATE check_item_template SET enabled=false WHERE review_type='STRUCTURE'");
        template(9630,"STRUCTURE");
        checks.list(TASK,CheckScene.STRUCTURE_MUTUAL,CHECKER,null);
        assertThat(items.findByTaskIdAndId(TASK,self).getCheckResult()).isEqualTo("PASS");
        assertThat(items.findByTaskIdAndId(TASK,mutual).getComment()).isEqualTo("保留的草稿");
        assertThat(items.findByScene(TASK,"STRUCTURE_MUTUAL",CHECKER,1)).hasSize(6);
        assertThatThrownBy(()->checks.submit(TASK,self,new TaskCheckItemApplicationService.SubmitCheckItemCommand(CheckResult.FAIL,"越权",null),CHECKER,"互检人")).isInstanceOf(BusinessException.class);
        assertThatThrownBy(()->complete(CHECKER,OpinionSourceType.PCB_STRUCTURE_REVIEW)).isInstanceOf(BusinessException.class);
    }

    @Test void returnStartsNewRoundAndCannotReuseOldFilesOrOverwritePreviousChecks() {
        start(false,true); structureMutual(); result(CheckScene.STRUCTURE_MUTUAL,CHECKER,CheckResult.PASS);
        complete(CHECKER,OpinionSourceType.PCB_STRUCTURE_REVIEW);
        upload(FileCategory.PCB_STRUCTURE_DESIGNER_REVIEW,DESIGNER); upload(FileCategory.PCB_STRUCTURE_REVIEW,ENGINEER); toMainMutual();
        long oldSelf=items.findByScene(TASK,"STRUCTURE_SELF",ENGINEER,1).stream().filter(i->i.getCheckResult()!=null).findFirst().orElseThrow().getId();
        workflow.returnTo(TASK,TaskStatus.PCB_PROCESS_STRUCTURE_REVIEWING,"重新检查",CHECKER);
        assertThat(branches.find(TASK,"STRUCTURE").getRoundNo()).isEqualTo(2);
        result(CheckScene.STRUCTURE_SELF,ENGINEER,CheckResult.PASS);
        assertThatThrownBy(()->step(WorkflowAction.SUBMIT_STRUCTURE_SELF_CHECK,ENGINEER,LEADER)).isInstanceOf(BusinessException.class).hasMessageContaining("本轮");
        assertThatThrownBy(()->checks.submit(TASK,oldSelf,new TaskCheckItemApplicationService.SubmitCheckItemCommand(CheckResult.PASS,"旧项",null),ENGINEER,"工程师")).isInstanceOf(BusinessException.class);
        assertThat(checks.list(TASK,CheckScene.STRUCTURE_SELF,ENGINEER,1)).isNotEmpty();
        assertThat(items.findByTaskIdAndId(TASK,oldSelf).getCheckResult()).isEqualTo("PASS");
    }

    @Test void processOnlyCompletesWithoutAnyStructureFileAndCannotStartUnselectedBranch() {
        start(true,false);
        assertThatThrownBy(()->step(WorkflowAction.START_PCB_STRUCTURE_REVIEW,DESIGNER,LEADER)).isInstanceOf(BusinessException.class);
        result(CheckScene.PROCESS_SELF,PROCESS,CheckResult.PASS); complete(PROCESS,OpinionSourceType.PCB_PROCESS_REVIEW);
        toMainMutual();
        assertThat(tasks.findById(TASK).getStatus()).isEqualTo("MUTUAL_CHECK_PENDING_ASSIGNMENT");
    }

    @Test void noOptionalBranchesCanContinueAfterExpertsExplicitlyComplete() {
        create(false,false); toMainMutual();
        assertThat(tasks.findById(TASK).getStatus()).isEqualTo("MUTUAL_CHECK_PENDING_ASSIGNMENT");
    }

    @Test void multipleProcessExpertsHaveIndependentResultsAndMustEachFinish() {
        create(true,false);
        var task=tasks.findById(TASK);
        task.setReviewerAssignments(TaskReviewerAssignmentCodec.encode(List.of(
                new TaskReviewerAssignment(ReviewRole.PCB_EXPERT,List.of("BMS003")),
                new TaskReviewerAssignment(ReviewRole.PROCESS_EXPERT,List.of(PROCESS,ENGINEER)))));
        jdbc.update("UPDATE review_task SET reviewer_assignments=? WHERE id=?",task.getReviewerAssignments(),TASK);
        workflow.transition(TASK,new WorkflowApplicationService.TransitionCommand(WorkflowAction.START_PCB_PROCESS_REVIEW,"开启",List.of(),List.of()),DESIGNER);
        long first=leaf(CheckScene.PROCESS_SELF,PROCESS), second=leaf(CheckScene.PROCESS_SELF,ENGINEER);
        assertThat(first).isNotEqualTo(second);
        result(CheckScene.PROCESS_SELF,PROCESS,CheckResult.PASS); complete(PROCESS,OpinionSourceType.PCB_PROCESS_REVIEW);
        assertStatus("PROCESS",PcbBranchStatus.REVIEWING);
        assertThatThrownBy(this::toMainMutual).isInstanceOf(BusinessException.class);
        assertThat(items.findByTaskIdAndId(TASK,second).getCheckResult()).isNull();
        result(CheckScene.PROCESS_SELF,ENGINEER,CheckResult.NC); complete(ENGINEER,OpinionSourceType.PCB_PROCESS_REVIEW);
        assertStatus("PROCESS",PcbBranchStatus.FINISHED);
        toMainMutual();
    }

    @Test void branchActionsAndChecklistSceneAreAvailableThroughExistingHttpApis() throws Exception {
        start(false,true);
        mvc.perform(get("/dictionaries/pcb-branch-options")).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.templateTypes[2].code").value("PROCESS"));
        mvc.perform(get("/tasks/{id}/check-items",TASK).param("checkScene","STRUCTURE_SELF").param("checkerEmployeeNo",ENGINEER))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data[0].category.itemName").value("STRUCTURE检查单"));
        long item=leaf(CheckScene.STRUCTURE_SELF,ENGINEER);
        mvc.perform(put("/tasks/{id}/check-items/batch",TASK).header("userId",ENGINEER).header("userName","工程师")
                        .contentType("application/json").content("{\"items\":[{\"itemId\":"+item+",\"result\":\"PASS\"}]}"))
                .andExpect(status().isOk());
        upload(FileCategory.PCB_STRUCTURE_REVIEW,ENGINEER);
        mvc.perform(multipart("/tasks/{id}/workflow/transitions",TASK).header("userId",ENGINEER)
                        .param("actions","SUBMIT_STRUCTURE_SELF_CHECK").param("reviewerEmployeeNos",LEADER))
                .andExpect(status().isOk());
        mvc.perform(multipart("/tasks/{id}/workflow/transitions",TASK).header("userId",LEADER)
                        .param("actions","ASSIGN_STRUCTURE_MUTUAL_REVIEWER").param("reviewerEmployeeNos",CHECKER))
                .andExpect(status().isOk());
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
        templateService.importWorkbook(workbook,CheckTemplateType.PROCESS,true);
        assertThat(templateService.get(CheckTemplateType.STRUCTURE).categories()).singleElement()
                .satisfies(c->assertThat(c.category().itemName()).isEqualTo("STRUCTURE检查单"));
        templateService.importWorkbook(workbook,CheckTemplateType.STRUCTURE,true);
        assertThat(templateService.get(CheckTemplateType.PROCESS).categories()).singleElement()
                .satisfies(c->assertThat(c.category().itemName()).isEqualTo("通用"));
        mvc.perform(get("/check-item-templates").param("reviewType","STRUCTURE")).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.categories[0].category.itemName").value("通用"));
    }

    @Test void simultaneousRepliesCreateOnlyOneReplyAndKeepPendingConfirmation() throws Exception {
        start(false,true); structureMutual(); result(CheckScene.STRUCTURE_MUTUAL,CHECKER,CheckResult.FAIL);
        long opinion=opinionMapper.findByTaskId(TASK).get(0).getId();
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
        upload(FileCategory.PCB_STRUCTURE_REVIEW,ENGINEER);
        var initial=fileMapper.findLatestByTaskIdAndCategory(TASK,"PCB_STRUCTURE_REVIEW").get(0);
        assertThat(initial.getBranchRound()).isEqualTo(1);
        assertThat(initial.getBranchStep()).isEqualTo("SELF_CHECK");
        files.unbindFile(TASK,initial.getFileId(),ENGINEER);
        assertThat(branches.find(TASK,"STRUCTURE").isInitialFilesUploaded()).isFalse();
        assertThatThrownBy(()->step(WorkflowAction.SUBMIT_STRUCTURE_SELF_CHECK,ENGINEER,LEADER)).isInstanceOf(BusinessException.class);
        upload(FileCategory.PCB_STRUCTURE_REVIEW,ENGINEER);
        var submitted=fileMapper.findLatestByTaskIdAndCategory(TASK,"PCB_STRUCTURE_REVIEW").get(0);
        step(WorkflowAction.SUBMIT_STRUCTURE_SELF_CHECK,ENGINEER,LEADER);
        assertThatThrownBy(()->files.unbindFile(TASK,submitted.getFileId(),ENGINEER)).isInstanceOf(BusinessException.class);
        workflow.returnTo(TASK,TaskStatus.PCB_EXPERT_REVIEWING,"重新评审",LEADER);
        complete("BMS003",OpinionSourceType.PCB_REVIEW);
        workflow.transition(TASK,new WorkflowApplicationService.TransitionCommand(WorkflowAction.START_PCB_STRUCTURE_REVIEW,"开启",List.of(),List.of()),DESIGNER);
        assertThatThrownBy(()->files.unbindFile(TASK,submitted.getFileId(),ENGINEER)).isInstanceOf(BusinessException.class);
    }

    @Test void ecnPcbReusesOptionalBranchRules() {
        create(false,true);
        jdbc.update("UPDATE review_task SET review_type='ECN', ecn_review_type='PCB', change_reason='结构变更' WHERE id=?",TASK);
        workflow.transition(TASK,new WorkflowApplicationService.TransitionCommand(WorkflowAction.START_PCB_STRUCTURE_REVIEW,"开启",List.of(),List.of()),DESIGNER);
        structureMutual(); result(CheckScene.STRUCTURE_MUTUAL,CHECKER,CheckResult.PASS);
        complete(CHECKER,OpinionSourceType.PCB_STRUCTURE_REVIEW);
        upload(FileCategory.PCB_STRUCTURE_DESIGNER_REVIEW,DESIGNER); upload(FileCategory.PCB_STRUCTURE_REVIEW,ENGINEER);
        assertStatus("STRUCTURE",PcbBranchStatus.FINISHED); toMainMutual();
        assertThat(tasks.findById(TASK).getReviewType()).isEqualTo("ECN");
        assertThat(tasks.findById(TASK).getStatus()).isEqualTo("MUTUAL_CHECK_PENDING_ASSIGNMENT");
    }
}
