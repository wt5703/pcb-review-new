package com.bms.workflow.application;

import com.bms.common.BusinessException;
import com.bms.common.ErrorCode;
import com.bms.file.domain.FileCategory;
import com.bms.file.infrastructure.ReviewFileMapper;
import com.bms.file.infrastructure.ReviewFileRecord;
import com.bms.review.application.ReviewerWhitelistApplicationService;
import com.bms.review.domain.*;
import com.bms.review.infrastructure.*;
import com.bms.task.domain.*;
import com.bms.task.infrastructure.*;
import com.bms.workflow.domain.*;
import com.bms.workflow.infrastructure.*;
import io.swagger.v3.oas.annotations.media.Schema;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.util.*;

import static com.bms.workflow.domain.PcbBranchStatus.*;

/** 固定的工艺、结构两条分支。主流程不变，所有修改均在任务行锁下执行。 */
@Service
public class PcbBranchApplicationService {
    private final PcbBranchMapper branches;
    private final ReviewTaskMapper tasks;
    private final ReviewOpinionMapper opinions;
    private final TaskCheckItemMapper checks;
    private final CheckItemTemplateMapper templates;
    private final TaskFlowMapper flows;
    private final ReviewerWhitelistApplicationService whitelist;
    private final ReviewFileMapper files;

    public PcbBranchApplicationService(PcbBranchMapper branches, ReviewTaskMapper tasks, ReviewOpinionMapper opinions,
            TaskCheckItemMapper checks, CheckItemTemplateMapper templates, TaskFlowMapper flows,
            ReviewerWhitelistApplicationService whitelist, ReviewFileMapper files) {
        this.branches=branches; this.tasks=tasks; this.opinions=opinions; this.checks=checks;
        this.templates=templates; this.flows=flows; this.whitelist=whitelist; this.files=files;
    }

    public PcbBranchRecord find(long taskId, String type) {
        return branches.findByTaskId(taskId).stream().filter(b -> type.equals(b.getBranchType())).findFirst().orElse(null);
    }

    public List<String> assigned(ReviewTaskRecord task, ReviewRole role) {
        return TaskReviewerAssignmentCodec.decode(task.getReviewerAssignments()).stream()
                .filter(a -> a.reviewRole()==role).flatMap(a -> a.reviewerEmployeeNos().stream()).distinct().toList();
    }

    public boolean selected(ReviewTaskRecord task, ReviewRole role) {
        return task.getReviewRoles()!=null && Arrays.asList(task.getReviewRoles().split(",")).contains(role.name());
    }

    public void requireStart(ReviewTaskRecord task, WorkflowAction action) {
        if (!task.usesPcbBranches()) return;
        String type=action==WorkflowAction.START_PCB_PROCESS_REVIEW ? "PROCESS" : "STRUCTURE";
        ReviewRole role=type.equals("PROCESS") ? ReviewRole.PROCESS_EXPERT : ReviewRole.STRUCTURE_EXPERT;
        require(selected(task,role), "任务创建时未选择对应的评审角色");
        List<String> people=assigned(task,role);
        require(!people.isEmpty() && (type.equals("PROCESS") || people.size()==1), "结构评审必须且只能分配一名工程师，工艺评审至少一人");
        PcbBranchRecord branch=find(task.getId(),type);
        require(branch==null || branch.getStatus()==NOT_STARTED, "该评审分支已经开启，不能重复开启");
    }

    /** 在原主流程写入一次日志之后更新分支，开启两条分支不额外重复写日志。 */
    public void afterTransition(ReviewTaskRecord task, WorkflowAction action, TaskStatus target) {
        if (!task.usesPcbBranches()) return;
        if (action==WorkflowAction.RETURN || action==WorkflowAction.WITHDRAW) {
            if (target==TaskStatus.PCB_EXPERT_REVIEWING || target==TaskStatus.PENDING_INITIATION
                    || target==TaskStatus.PCB_PROCESS_STRUCTURE_REVIEWING) {
                for (PcbBranchRecord b:branches.findByTaskId(task.getId())) {
                    b.setRoundNo(b.getRoundNo()+1); b.setInitialFilesUploaded(false);
                    b.setLeaderEmployeeNo(null); b.setReviewerEmployeeNo(null);
                    boolean enabled=selected(task,b.getBranchType().equals("PROCESS") ? ReviewRole.PROCESS_EXPERT : ReviewRole.STRUCTURE_EXPERT);
                    b.setStatus(enabled && target==TaskStatus.PCB_PROCESS_STRUCTURE_REVIEWING
                            ? (b.getBranchType().equals("PROCESS") ? REVIEWING : SELF_CHECK) : NOT_STARTED);
                    branches.update(b);
                }
            }
        } else {
            if (action==WorkflowAction.START_PCB_PROCESS_REVIEW || action==WorkflowAction.START_PCB_PROCESS_STRUCTURE_REVIEW) start(task,"PROCESS");
            if (action==WorkflowAction.START_PCB_STRUCTURE_REVIEW || action==WorkflowAction.START_PCB_PROCESS_STRUCTURE_REVIEW) start(task,"STRUCTURE");
        }
        if (target==TaskStatus.PCB_PROCESS_STRUCTURE_REVIEWING) refreshActive(task);
    }

    private void start(ReviewTaskRecord task, String type) {
        PcbBranchRecord b=find(task.getId(),type);
        boolean fresh=b==null;
        if (fresh) { b=new PcbBranchRecord(); b.setTaskId(task.getId()); b.setBranchType(type); b.setRoundNo(1); }
        b.setStatus(type.equals("PROCESS") ? REVIEWING : SELF_CHECK);
        b.setEngineerEmployeeNo(type.equals("STRUCTURE") ? assigned(task,ReviewRole.STRUCTURE_EXPERT).get(0) : null);
        if (fresh) branches.insert(b); else branches.update(b);
    }

    public boolean isBranchAction(WorkflowAction action) {
        return action==WorkflowAction.SUBMIT_STRUCTURE_SELF_CHECK || action==WorkflowAction.ASSIGN_STRUCTURE_MUTUAL_REVIEWER;
    }

    @Transactional
    public void transition(long taskId, WorkflowAction action, List<String> employeeNos, String operator) {
        tasks.lockById(taskId);
        ReviewTaskRecord task=requireActive(taskId);
        PcbBranchRecord b=requireBranch(task,"STRUCTURE");
        require(employeeNos!=null && employeeNos.size()==1 && employeeNos.get(0)!=null && !employeeNos.get(0).isBlank(), "请选择一名结构评审白名单人员");
        String selected=employeeNos.get(0).trim();
        require(whitelist.listAssignableUsers(List.of(ReviewerWhitelistRole.STRUCTURE_EXPERT)).stream().anyMatch(p->selected.equals(p.employeeNo())), "所选人员必须属于 STRUCTURE_EXPERT 白名单");
        if (action==WorkflowAction.SUBMIT_STRUCTURE_SELF_CHECK) {
            require(b.getStatus()==SELF_CHECK,"当前不处于结构自检阶段");
            actor(operator,b.getEngineerEmployeeNo());
            requireComplete(task,CheckScene.STRUCTURE_SELF,operator,b.getRoundNo(),true);
            require(b.isInitialFilesUploaded() && hasCurrentFile(b,FileCategory.PCB_STRUCTURE_REVIEW,SELF_CHECK,b.getEngineerEmployeeNo()),
                    "请结构工程师上传本轮装配/结构文件后再提交自检");
            b.setLeaderEmployeeNo(selected); b.setStatus(PENDING_ASSIGNMENT);
        } else if (action==WorkflowAction.ASSIGN_STRUCTURE_MUTUAL_REVIEWER) {
            require(b.getStatus()==PENDING_ASSIGNMENT,"当前不处于结构互检人员分配阶段");
            actor(operator,b.getLeaderEmployeeNo());
            require(!selected.equals(b.getEngineerEmployeeNo()),"结构互检人员必须与自检工程师不同");
            b.setReviewerEmployeeNo(selected); b.setStatus(MUTUAL_REVIEWING);
            opinions.deleteSubmissionsByStage(taskId,TaskStatus.PCB_PROCESS_STRUCTURE_REVIEWING,ReviewRole.STRUCTURE_EXPERT);
        } else { throw new BusinessException(ErrorCode.VALIDATION_ERROR,"不支持的分支动作"); }
        branches.update(b); refreshActive(task); log(task,action,operator,b);
    }

    public PcbBranchRecord requireScene(ReviewTaskRecord task, CheckScene scene, String owner, boolean writing) {
        require(task.usesPcbBranches(),"当前任务不支持工艺/结构检查单");
        PcbBranchRecord b=requireBranch(task,scene==CheckScene.PROCESS_SELF ? "PROCESS" : "STRUCTURE");
        boolean validOwner=switch(scene) {
            case PROCESS_SELF -> assigned(task,ReviewRole.PROCESS_EXPERT).contains(owner);
            case STRUCTURE_SELF -> Objects.equals(owner,b.getEngineerEmployeeNo());
            case STRUCTURE_MUTUAL -> owner!=null && owner.equals(b.getReviewerEmployeeNo());
            default -> false;
        };
        require(validOwner,"检查单填写人未被分配到此检查场景");
        if (writing) {
            requireActive(task.getId());
            require(switch(scene) {
                case PROCESS_SELF -> b.getStatus()==REVIEWING;
                case STRUCTURE_SELF -> b.getStatus()==SELF_CHECK;
                case STRUCTURE_MUTUAL -> b.getStatus()==MUTUAL_REVIEWING;
                default -> false;
            },"当前分支阶段不允许修改此检查单");
            if (scene!=CheckScene.STRUCTURE_SELF) requireNotSubmitted(task.getId(),source(b),owner);
        }
        return b;
    }

    public void requireCheckWriter(ReviewTaskRecord task, TaskCheckItemRecord item, String operator) {
        actor(operator,item.getCheckerEmployeeNo());
        var b=requireScene(task,CheckScene.valueOf(item.getCheckScene()),operator,true);
        require(b.getRoundNo()==item.getBranchRound(),"不能修改历史轮次的检查结果，请刷新当前检查单");
    }

    public void requireReviewActor(ReviewTaskRecord task, ReviewRole source, String operator, boolean completion) {
        requireActive(task.getId());
        PcbBranchRecord b=requireBranch(task,source==ReviewRole.PROCESS_EXPERT ? "PROCESS" : "STRUCTURE");
        require(source==source(b),"当前阶段不支持该意见来源");
        CheckScene scene=source==ReviewRole.PROCESS_EXPERT ? CheckScene.PROCESS_SELF : CheckScene.STRUCTURE_MUTUAL;
        requireScene(task,scene,operator,true);
        if (completion) requireComplete(task,scene,operator,b.getRoundNo(),false);
    }

    private void requireNotSubmitted(long taskId, ReviewRole source, String operator) {
        require(opinions.findSubmissionsByTaskId(taskId).stream().noneMatch(s->s.matches(TaskStatus.PCB_PROCESS_STRUCTURE_REVIEWING,source,operator)),"该人员已经完成本阶段评审，不能重复提交或修改");
    }

    /** 最新模板中所有叶子项均须填写，同时保留并校验以前已保存的旧项。 */
    private void requireComplete(ReviewTaskRecord task, CheckScene scene, String owner, int round, boolean allPass) {
        String templateType=scene==CheckScene.PROCESS_SELF ? "PROCESS" : "STRUCTURE";
        var template=templates.findEnabledByReviewType(templateType);
        Set<Long> templateParents=new HashSet<>(); template.forEach(t->templateParents.add(t.getParentId()));
        var expected=template.stream().filter(t->!templateParents.contains(t.getId())).toList();
        require(!expected.isEmpty(),"请先维护对应的检查单模板");
        var items=checks.findByScene(task.getId(),scene.name(),owner,round);
        Set<Long> parents=new HashSet<>(); items.forEach(i->parents.add(i.getParentId()));
        var leaves=items.stream().filter(i->!parents.contains(i.getId())).toList();
        require(expected.stream().allMatch(t->leaves.stream().anyMatch(i->i.getItemId().equals(t.getId()))),"检查单模板已更新，请刷新并完成新增检查项");
        require(!leaves.isEmpty() && leaves.stream().allMatch(i->"COMPLETED".equals(i.getStatus()) && i.getCheckResult()!=null
                && (!allPass || "PASS".equals(i.getCheckResult()) || "NC".equals(i.getCheckResult()))),
                allPass ? "结构自检所有检查项须提交且合格或不适用" : "请提交全部检查项后再点击评审完成");
    }

    public List<String> requiredReviewers(ReviewTaskRecord task, ReviewRole source) {
        if (source==ReviewRole.PROCESS_EXPERT) return assigned(task,ReviewRole.PROCESS_EXPERT);
        PcbBranchRecord b=find(task.getId(),"STRUCTURE");
        return b==null || b.getReviewerEmployeeNo()==null ? List.of() : List.of(b.getReviewerEmployeeNo());
    }

    public void afterReviewCompleted(ReviewTaskRecord task, ReviewRole source, String operator) {
        PcbBranchRecord b=requireBranch(task,source==ReviewRole.PROCESS_EXPERT ? "PROCESS" : "STRUCTURE");
        var submissions=opinions.findSubmissionsByTaskId(task.getId());
        boolean completed=requiredReviewers(task,source).stream().allMatch(p->submissions.stream().anyMatch(s->s.matches(TaskStatus.PCB_PROCESS_STRUCTURE_REVIEWING,source,p)));
        if (completed) {
            requireOpinionsPassed(task,source);
            b.setStatus(source==ReviewRole.PROCESS_EXPERT ? FINISHED : PENDING_DESIGNER_FILE);
            branches.update(b);
        }
        refreshActive(task);
        if (completed) log(task,source==ReviewRole.PROCESS_EXPERT ? WorkflowAction.COMPLETE_PROCESS_REVIEW
                : WorkflowAction.COMPLETE_STRUCTURE_MUTUAL_REVIEW,operator,b);
    }

    private void requireOpinionsPassed(ReviewTaskRecord task, ReviewRole source) {
        require(opinions.findByTaskId(task.getId()).stream().filter(o->o.getReviewRole()==source && o.getReviewStage()==TaskStatus.PCB_PROCESS_STRUCTURE_REVIEWING && !o.isNoOpinion())
                .allMatch(o->!o.isDraft() && ("CONFIRMED_PASS".equals(o.getStatus()) || "WITHDRAWN".equals(o.getStatus()))),
                "该分支仍有未确认通过的意见或未提交的草稿");
    }

    public void requireBranchesFinished(ReviewTaskRecord task) {
        for (ReviewRole role:List.of(ReviewRole.PROCESS_EXPERT,ReviewRole.STRUCTURE_EXPERT)) {
            if (!selected(task,role)) continue;
            var b=find(task.getId(),role==ReviewRole.PROCESS_EXPERT ? "PROCESS" : "STRUCTURE");
            require(b!=null && b.getStatus()==FINISHED,"所选工艺/结构分支尚未完成，不能开启 PCB 互检分配");
            requireOpinionsPassed(task,source(b));
            if (role==ReviewRole.STRUCTURE_EXPERT) {
                require(hasCurrentFile(b,FileCategory.PCB_STRUCTURE_DESIGNER_REVIEW,PENDING_DESIGNER_FILE,task.getDesignerEmployeeNo())
                        && hasCurrentFile(b,FileCategory.PCB_STRUCTURE_REVIEW,PENDING_ENGINEER_FILE,b.getEngineerEmployeeNo()),
                        "本轮两位上传者的结构终版文件不完整");
            }
        }
    }

    public boolean canReply(ReviewTaskRecord task, ReviewOpinionRecord opinion, String operator) {
        if (!task.usesPcbBranches() || (opinion.getReviewRole()!=ReviewRole.STRUCTURE_EXPERT || opinion.getReviewStage()!=TaskStatus.PCB_PROCESS_STRUCTURE_REVIEWING)
                || !TaskStatus.PCB_PROCESS_STRUCTURE_REVIEWING.name().equals(task.getStatus())) return false;
        PcbBranchRecord b=find(task.getId(),"STRUCTURE");
        return b!=null && b.getStatus()==MUTUAL_REVIEWING && Objects.equals(b.getEngineerEmployeeNo(),operator);
    }

    public boolean handlesFile(ReviewTaskRecord task, FileCategory category) {
        return task.usesPcbBranches() && (category==FileCategory.PCB_STRUCTURE_REVIEW || category==FileCategory.PCB_STRUCTURE_DESIGNER_REVIEW);
    }

    public void requireFileUpload(ReviewTaskRecord task, FileCategory category, String operator) {
        requireActive(task.getId());
        PcbBranchRecord b=requireBranch(task,"STRUCTURE");
        if (category==FileCategory.PCB_STRUCTURE_DESIGNER_REVIEW) {
            actor(operator,task.getDesignerEmployeeNo());
            require(b.getStatus()==PENDING_DESIGNER_FILE,"结构互检完成后，才允许 PCB 设计者上传本轮结构终版");
        } else {
            actor(operator,b.getEngineerEmployeeNo());
            require(b.getStatus()==SELF_CHECK || b.getStatus()==PENDING_ENGINEER_FILE,"当前不能上传结构工程师文件，请先完成前序步骤");
        }
        if (b.getStatus()!=SELF_CHECK) requireOpinionsPassed(task,ReviewRole.STRUCTURE_EXPERT);
    }

    public void beforeFileUnbound(ReviewTaskRecord task, ReviewFileRecord file, String operator) {
        requireActive(task.getId());
        var b=requireBranch(task,"STRUCTURE");
        actor(operator,b.getEngineerEmployeeNo());
        require(b.getStatus()==SELF_CHECK,"已提交流程的结构文件不能取消关联");
        require(file.getBranchRound()==b.getRoundNo() && SELF_CHECK.name().equals(file.getBranchStep())
                && operator.equals(file.getUploadedByEmployeeNo()),"历史轮次或他人已提交的结构文件不能取消关联");
    }

    public void afterFileUnbound(ReviewTaskRecord task) {
        var b=requireBranch(task,"STRUCTURE");
        b.setInitialFilesUploaded(hasCurrentFile(b,FileCategory.PCB_STRUCTURE_REVIEW,SELF_CHECK,b.getEngineerEmployeeNo()));
        branches.update(b);
    }

    public void describeUpload(ReviewTaskRecord task, FileCategory category, ReviewFileRecord file) {
        if (!handlesFile(task,category)) return;
        var b=requireBranch(task,"STRUCTURE");
        file.setBranchRound(b.getRoundNo()); file.setBranchStep(b.getStatus().name());
    }

    private boolean hasCurrentFile(PcbBranchRecord b, FileCategory category, PcbBranchStatus step, String owner) {
        return files.findLatestByTaskIdAndCategory(b.getTaskId(),category.name()).stream().anyMatch(f ->
                f.getBranchRound()==b.getRoundNo() && step.name().equals(f.getBranchStep()) && owner.equals(f.getUploadedByEmployeeNo()));
    }

    public void afterFileUploaded(ReviewTaskRecord task, FileCategory category, String operator) {
        if (!handlesFile(task,category)) return;
        PcbBranchRecord b=requireBranch(task,"STRUCTURE");
        WorkflowAction action=null;
        if (b.getStatus()==SELF_CHECK) b.setInitialFilesUploaded(true);
        else if (category==FileCategory.PCB_STRUCTURE_DESIGNER_REVIEW) {
            b.setStatus(PENDING_ENGINEER_FILE); action=WorkflowAction.UPLOAD_STRUCTURE_DESIGNER_FILE;
        } else {
            b.setStatus(FINISHED); action=WorkflowAction.COMPLETE_STRUCTURE_REVIEW;
        }
        branches.update(b); refreshActive(task);
        if (action!=null) log(task,action,operator,b);
    }

    public void refreshActive(ReviewTaskRecord task) {
        Set<String> active=new LinkedHashSet<>();
        var submissions=opinions.findSubmissionsByTaskId(task.getId());
        for (PcbBranchRecord b:branches.findByTaskId(task.getId())) {
            if (b.getBranchType().equals("PROCESS") && b.getStatus()==REVIEWING)
                assigned(task,ReviewRole.PROCESS_EXPERT).stream().filter(p->submissions.stream().noneMatch(s->s.matches(TaskStatus.PCB_PROCESS_STRUCTURE_REVIEWING,ReviewRole.PROCESS_EXPERT,p))).forEach(active::add);
            if (b.getBranchType().equals("STRUCTURE")) {
                switch(b.getStatus()) {
                    case SELF_CHECK, PENDING_ENGINEER_FILE -> active.add(b.getEngineerEmployeeNo());
                    case PENDING_ASSIGNMENT -> active.add(b.getLeaderEmployeeNo());
                    case MUTUAL_REVIEWING -> active.add(b.getReviewerEmployeeNo());
                    default -> { }
                }
            }
        }
        task.setAssignedReviewerEmployeeNos(TaskReviewerAssignmentCodec.encodeReviewerEmployeeNos(active));
        tasks.updateAssignedReviewerEmployeeNos(task);
    }

    public Set<MyTaskAction> actions(ReviewTaskRecord task, String operator) {
        Set<MyTaskAction> result=EnumSet.noneOf(MyTaskAction.class);
        if (!task.usesPcbBranches() || !TaskStatus.PCB_PROCESS_STRUCTURE_REVIEWING.name().equals(task.getStatus())) return result;
        for (var b:branches.findByTaskId(task.getId())) {
            if (b.getBranchType().equals("PROCESS")) {
                if (b.getStatus()==REVIEWING && assigned(task,ReviewRole.PROCESS_EXPERT).contains(operator)
                        && opinions.findSubmissionsByTaskId(task.getId()).stream().noneMatch(s->s.matches(TaskStatus.PCB_PROCESS_STRUCTURE_REVIEWING,ReviewRole.PROCESS_EXPERT,operator))) result.add(MyTaskAction.REVIEW);
                continue;
            }
            switch(b.getStatus()) {
                case SELF_CHECK -> { if (Objects.equals(operator,b.getEngineerEmployeeNo())) result.add(MyTaskAction.REVIEW); }
                case PENDING_ASSIGNMENT -> { if (Objects.equals(operator,b.getLeaderEmployeeNo())) result.add(MyTaskAction.ASSIGN_REVIEWERS); }
                case MUTUAL_REVIEWING -> {
                    if (Objects.equals(operator,b.getReviewerEmployeeNo())) result.add(MyTaskAction.REVIEW);
                    if (Objects.equals(operator,b.getEngineerEmployeeNo()) || Objects.equals(operator,task.getDesignerEmployeeNo())) result.add(MyTaskAction.REPLY_OPINION);
                }
                case PENDING_DESIGNER_FILE, PENDING_ENGINEER_FILE -> {
                    if (Objects.equals(operator,b.getEngineerEmployeeNo()) || Objects.equals(operator,task.getDesignerEmployeeNo())) {
                        boolean upload=b.getStatus()==PENDING_DESIGNER_FILE ? operator.equals(task.getDesignerEmployeeNo()) : operator.equals(b.getEngineerEmployeeNo());
                        result.add(upload ? MyTaskAction.UPLOAD_FILE : MyTaskAction.WAIT_BRANCH);
                    }
                }
                default -> { }
            }
        }
        return result;
    }

    public int version(long taskId) {
        var task=tasks.findById(taskId);
        if (task==null) throw new BusinessException(ErrorCode.RESOURCE_NOT_FOUND,"任务不存在");
        return task.getOptionalWorkflowVersion();
    }

    public boolean isParticipant(long taskId, String employeeNo) {
        return branches.findByTaskId(taskId).stream().anyMatch(b -> employeeNo.equals(b.getEngineerEmployeeNo())
                || employeeNo.equals(b.getLeaderEmployeeNo()) || employeeNo.equals(b.getReviewerEmployeeNo()));
    }

    public List<BranchView> views(long taskId) {
        var task=tasks.findById(taskId);
        if (task==null) throw new BusinessException(ErrorCode.RESOURCE_NOT_FOUND,"任务不存在");
        if (!task.usesPcbBranches()) return List.of();
        return branches.findByTaskId(taskId).stream().map(b->new BranchView(b.getBranchType(),b.getStatus(),b.getRoundNo(),
                b.getEngineerEmployeeNo(),name(b.getEngineerEmployeeNo()),b.getLeaderEmployeeNo(),name(b.getLeaderEmployeeNo()),
                b.getReviewerEmployeeNo(),name(b.getReviewerEmployeeNo()),b.isInitialFilesUploaded())).toList();
    }
    private String name(String employeeNo) { return employeeNo==null ? null : whitelist.findDisplayNameOrDefault(employeeNo,employeeNo); }

    private ReviewTaskRecord requireActive(long id) {
        var task=tasks.findById(id);
        require(task!=null && task.usesPcbBranches() && TaskStatus.PCB_PROCESS_STRUCTURE_REVIEWING.name().equals(task.getStatus()),"当前任务不处于新版工艺结构评审阶段");
        return task;
    }
    private PcbBranchRecord requireBranch(ReviewTaskRecord task, String type) {
        var b=find(task.getId(),type); require(b!=null && b.getStatus()!=NOT_STARTED,"对应评审分支尚未开启"); return b;
    }
    private ReviewRole source(PcbBranchRecord b) { return b.getBranchType().equals("PROCESS") ? ReviewRole.PROCESS_EXPERT : ReviewRole.STRUCTURE_EXPERT; }
    private void actor(String actual, String expected) { if (!Objects.equals(actual,expected)) throw new BusinessException(ErrorCode.FORBIDDEN,"当前用户不是此步骤的指定处理人"); }
    private void require(boolean valid, String message) { if (!valid) throw new BusinessException(ErrorCode.TASK_STATUS_CONFLICT,message); }
    private void log(ReviewTaskRecord task, WorkflowAction action, String operator, PcbBranchRecord b) {
        TaskFlowRecord record=new TaskFlowRecord(); record.setId(flows.nextId()); record.setTaskId(task.getId());
        record.setAction(action.name()); record.setActionName(action.actionName()); record.setOperateEmployeeNo(operator);
        record.setComment(action.actionName()+"（"+b.getBranchType()+"第"+b.getRoundNo()+"轮，"+b.getStatus()+"）");
        record.setFromStatus(task.getStatus()); record.setToStatus(task.getStatus()); record.setNextOperatorEmployeeNos(task.getAssignedReviewerEmployeeNos()); flows.insert(record);
    }

    @Schema(description="工艺/结构分支当前进度。主任务状态仍为 PCB_PROCESS_STRUCTURE_REVIEWING；两条已选分支均结束后方可进入 PCB 互检分配。")
    public record BranchView(@Schema(description="PROCESS 工艺，STRUCTURE 结构") String branchType,
        @Schema(description="SELF_CHECK 自检，REVIEWING 工艺评审，PENDING_ASSIGNMENT 待组长分配，MUTUAL_REVIEWING 结构互检及答复，PENDING_DESIGNER_FILE 待PCB设计者结构终版，PENDING_ENGINEER_FILE 待结构工程师终版，FINISHED 分支结束，NOT_STARTED 未开启") PcbBranchStatus status,
        @Schema(description="当前评审轮次，退回后递增，历史检查结果保留") int roundNo,
        @Schema(description="结构自检工程师工号") String engineerEmployeeNo, @Schema(description="结构自检工程师姓名") String engineerName,
        @Schema(description="选定的结构小组长工号") String leaderEmployeeNo, @Schema(description="结构小组长姓名") String leaderName,
        @Schema(description="结构互检人员工号") String reviewerEmployeeNo, @Schema(description="结构互检人员姓名") String reviewerName,
        @Schema(description="本轮是否已由结构工程师上传初始装配/结构文件，不表示终版已上传") boolean initialFilesUploaded) { }
}
