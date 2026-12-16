package com.bms.workflow.application;

import com.bms.review.domain.ReviewCompletedEvent;

import com.bms.common.BusinessException;
import com.bms.common.ErrorCode;
import com.bms.file.domain.FileCategory;
import com.bms.file.infrastructure.ReviewFileMapper;
import com.bms.file.infrastructure.ReviewFileRecord;
import com.bms.review.application.ReviewerWhitelistApplicationService;
import com.bms.review.application.CheckItemTemplateApplicationService;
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

/** 结构评审分支流程服务；主流程由 WorkflowApplicationService 负责，所有修改均在任务行锁下执行。 */
@Service
public class StructureWorkflowApplicationService {
    private final PcbBranchMapper branches;
    private final ReviewTaskMapper tasks;
    private final ReviewOpinionMapper opinions;
    private final TaskCheckItemMapper checks;
    private final CheckItemTemplateMapper templates;
    private final TaskFlowMapper flows;
    private final ReviewerWhitelistApplicationService whitelist;
    private final ReviewFileMapper files;

    public StructureWorkflowApplicationService(PcbBranchMapper branches, ReviewTaskMapper tasks, ReviewOpinionMapper opinions,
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

    public ReviewRole restartingRole(ReviewTaskRecord task) {
        if (!task.usesPcbBranches() || !TaskStatus.PCB_EXPERT_REVIEWING.name().equals(task.getStatus())) return null;
        return branches.findByTaskId(task.getId()).stream().filter(b -> b.getStatus() == PENDING_RESTART)
                .map(b -> ReviewRole.valueOf(b.getBranchType())).findFirst().orElse(null);
    }

    /** 开启新轮次，仅清理选中分支的评审进度。 */
    public String prepareSelectiveReturn(ReviewTaskRecord task, ReviewRole role) {
        require(selected(task, role), "当前任务未选择该评审分支");
        var branch = find(task.getId(), role.name());
        require(branch != null, "对应评审分支尚未开启");
        String current = branchNodeName(branch);
        resetRound(branch, PENDING_RESTART);
        opinions.deleteSubmissionsByStage(task.getId(), TaskStatus.PCB_PROCESS_STRUCTURE_REVIEWING, role);
        return current;
    }

    private void resetRound(PcbBranchRecord branch, PcbBranchStatus status) {
        var scenes = "PROCESS".equals(branch.getBranchType()) ? List.of(CheckItemScenario.PROCESS_SELF.name())
                : List.of(CheckItemScenario.STRUCTURE_SELF.name(), CheckItemScenario.STRUCTURE_MUTUAL.name());
        checks.retireCheckItems(branch.getTaskId(), scenes);
        opinions.retireDraftsForArchivedCheckItems(branch.getTaskId());
        branch.setRoundNo(branch.getRoundNo() + 1);
        branch.setInitialFilesUploaded(false);
        branch.setLeaderEmployeeNo(null);
        branch.setReviewerEmployeeNo(null);
        branch.setStatus(status);
        branches.update(branch);
    }

    public boolean hasRestartFile(ReviewTaskRecord task, ReviewRole role) {
        var branch = find(task.getId(), role.name());
        return branch != null && hasCurrentFile(branch, FileCategory.valueOf(role.name()), PENDING_RESTART, task.getDesignerEmployeeNo());
    }

    public void requireStart(ReviewTaskRecord task, ReviewRole restarting) {
        if (!task.usesPcbBranches()) return;
        for (ReviewRole role : List.of(ReviewRole.PROCESS, ReviewRole.STRUCTURE)) {
            if (!selected(task, role) || restarting != null && restarting != role) continue;
            requireReviewerAssignment(task, role);
            PcbBranchRecord branch = find(task.getId(), role.name());
            require(branch == null || branch.getStatus() == NOT_STARTED || branch.getStatus() == PENDING_RESTART,
                    "该评审分支已经开启，不能重复开启");
        }
    }

    public void requireOptionalReviewerAssignments(ReviewTaskRecord task) {
        List.of(ReviewRole.PROCESS, ReviewRole.STRUCTURE).stream().filter(role -> selected(task, role))
                .forEach(role -> requireReviewerAssignment(task, role));
    }

    private void requireReviewerAssignment(ReviewTaskRecord task, ReviewRole role) {
        int count = assigned(task, role).size();
        if (role == ReviewRole.PROCESS) {
            require(count == 1, "工艺自检只允许分配一名专家");
        } else {
            require(count == 1, "结构评审必须且只能分配一名工程师");
        }
    }

    /** 在原主流程写入一次日志之后更新分支，开启两条分支不额外重复写日志。 */
    public void afterTransition(ReviewTaskRecord task, WorkflowAction action, TaskStatus target) {
        if (!task.usesPcbBranches()) return;
        if (action==WorkflowAction.RETURN || action==WorkflowAction.WITHDRAW) {
            if (action == WorkflowAction.RETURN && restartingRole(task) != null) return;
            if (target==TaskStatus.PCB_EXPERT_REVIEWING || target==TaskStatus.PENDING_INITIATION
                    || target==TaskStatus.PCB_PROCESS_STRUCTURE_REVIEWING) {
                var existing = branches.findByTaskId(task.getId());
                for (PcbBranchRecord b : existing) {
                    boolean enabled=selected(task,b.getBranchType().equals("PROCESS") ? ReviewRole.PROCESS : ReviewRole.STRUCTURE);
                    resetRound(b, enabled && target==TaskStatus.PCB_PROCESS_STRUCTURE_REVIEWING
                            ? (b.getBranchType().equals("PROCESS") ? REVIEWING : SELF_CHECK) : NOT_STARTED);
                }
                if (target == TaskStatus.PCB_PROCESS_STRUCTURE_REVIEWING) {
                    for (ReviewRole role : List.of(ReviewRole.PROCESS, ReviewRole.STRUCTURE)) {
                        if (selected(task, role) && existing.stream().noneMatch(branch -> role.name().equals(branch.getBranchType()))) {
                            start(task, role.name());
                        }
                    }
                }
            }
        } else if (action == WorkflowAction.START_PCB_PROCESS_STRUCTURE_REVIEW) {
            var existing = branches.findByTaskId(task.getId());
            boolean restarting = existing.stream().anyMatch(b -> b.getStatus() == PENDING_RESTART);
            for (ReviewRole role : List.of(ReviewRole.PROCESS, ReviewRole.STRUCTURE)) {
                if (selected(task, role) && (!restarting || existing.stream().anyMatch(b -> b.getBranchType().equals(role.name())
                        && (b.getStatus() == PENDING_RESTART || b.getStatus() == NOT_STARTED)))) start(task, role.name());
            }
        }
        if (target==TaskStatus.PCB_PROCESS_STRUCTURE_REVIEWING) refreshActive(task);
    }

    private void start(ReviewTaskRecord task, String type) {
        PcbBranchRecord b=find(task.getId(),type);
        boolean fresh=b==null;
        if (fresh) { b=new PcbBranchRecord(); b.setTaskId(task.getId()); b.setBranchType(type); b.setRoundNo(1); }
        b.setStatus(type.equals("PROCESS") ? REVIEWING : SELF_CHECK);
        b.setEngineerEmployeeNo(type.equals("STRUCTURE") ? assigned(task,ReviewRole.STRUCTURE).get(0) : null);
        if (fresh) branches.insert(b); else branches.update(b);
    }

    /** 评审完成事件同步执行：只更新对应分支，整个主流程仍由设计者显式提交。 */
    @org.springframework.context.event.EventListener
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY)
    public void onReviewCompleted(ReviewCompletedEvent event) {
        ReviewTaskRecord task = tasks.findById(event.taskId());
        if (task == null || !task.usesPcbBranches()
                || !TaskStatus.PCB_PROCESS_STRUCTURE_REVIEWING.name().equals(task.getStatus())) return;
        String operator = event.reviewerEmployeeNo();
        if (event.reviewRole() == ReviewRole.PROCESS) {
            var process = requireBranch(task, "PROCESS");
            require(process.getStatus() == REVIEWING, "当前不处于工艺评审阶段");
            require(assigned(task, ReviewRole.PROCESS).contains(operator), "仅本任务工艺专家可以确认完成");
            requireComplete(task, CheckItemScenario.PROCESS_SELF);
            if (!assigned(task, ReviewRole.PROCESS).stream().allMatch(person -> hasCompleted(task, ReviewRole.PROCESS, person))) {
                refreshActive(task);
                log(task, "REVIEW_COMPLETED", event.comment(), operator, process);
                return;
            }
            requireOpinionsPassed(task, ReviewRole.PROCESS);
            process.setStatus(FINISHED);
            branches.update(process);
            refreshActive(task);
            log(task, "REVIEW_COMPLETED", event.comment(), operator, process);
        } else if (event.reviewRole() == ReviewRole.STRUCTURE) {
            var structure = requireBranch(task, "STRUCTURE");
            // 结构自检完成后仍需通过结构流程接口提交自检并选择组长。
            if (structure.getStatus() != MUTUAL_REVIEWING) return;
            completeStructureMutual(task, structure, operator, event.comment());
        }
    }

    private void completeStructureMutual(ReviewTaskRecord task, PcbBranchRecord structure, String operator, String comment) {
        require(structure.getStatus() == MUTUAL_REVIEWING, "当前不处于结构互检阶段");
        actor(operator, structure.getReviewerEmployeeNo());
        requireComplete(task, CheckItemScenario.STRUCTURE_MUTUAL);
        requireOpinionsPassed(task, ReviewRole.STRUCTURE);
        structure.setStatus(PENDING_DESIGNER_FILE);
        branches.update(structure);
        refreshActive(task);
        log(task, "REVIEW_COMPLETED", comment, operator, structure);
    }

    /** 结构内部推进独立于任务主流程，每次只执行一个动作。 */
    @Transactional
    public void transitionStructure(long taskId, List<String> employeeNos, String operator) {
        transitionStructure(taskId, employeeNos, operator, null);
    }

    @Transactional
    public void transitionStructure(long taskId, List<String> employeeNos, String operator, String comment) {
        tasks.lockById(taskId);
        ReviewTaskRecord task = requireActive(taskId);
        PcbBranchRecord branch = requireBranch(task, "STRUCTURE");
        StructureWorkflowAction action = switch (branch.getStatus()) {
            case SELF_CHECK -> StructureWorkflowAction.SUBMIT_STRUCTURE_SELF_CHECK;
            case PENDING_ASSIGNMENT -> StructureWorkflowAction.ASSIGN_STRUCTURE_MUTUAL_REVIEWER;
            case MUTUAL_REVIEWING -> StructureWorkflowAction.SUBMIT_STRUCTURE_MUTUAL_REVIEW;
            case PENDING_DESIGNER_FILE -> StructureWorkflowAction.UPLOAD_STRUCTURE_DESIGNER_FILE;
            case PENDING_ENGINEER_FILE -> StructureWorkflowAction.SUBMIT_STRUCTURE_ENGINEER_FILE;
            default -> throw new BusinessException(ErrorCode.TASK_STATUS_CONFLICT, "当前结构分支状态不允许推进");
        };
        transitionStructure(task, branch, action, employeeNos, operator, comment);
    }

    @Transactional
    public void transitionStructure(long taskId, StructureWorkflowAction structureAction, List<String> employeeNos, String operator) {
        tasks.lockById(taskId);
        ReviewTaskRecord task = requireActive(taskId);
        transitionStructure(task, requireBranch(task, "STRUCTURE"), structureAction, employeeNos, operator, null);
    }

    private void transitionStructure(ReviewTaskRecord task, PcbBranchRecord b, StructureWorkflowAction structureAction,
                                     List<String> employeeNos, String operator, String comment) {
        require(structureAction != null, "结构流程动作不能为空");
        if (structureAction == StructureWorkflowAction.SUBMIT_STRUCTURE_MUTUAL_REVIEW) {
            require(employeeNos == null || employeeNos.isEmpty(), "结构互检提交不接受人员分配");
            completeStructureMutual(task, b, operator, comment);
            opinions.insertSubmission(task.getId(), TaskStatus.PCB_PROCESS_STRUCTURE_REVIEWING, ReviewRole.STRUCTURE, operator);
            return;
        }
        if (structureAction == StructureWorkflowAction.UPLOAD_STRUCTURE_DESIGNER_FILE) {
            require(employeeNos==null || employeeNos.isEmpty(),"设计者结构终版提交不接受人员分配");
            require(b.getStatus()==PENDING_DESIGNER_FILE,"当前不处于待上传结构文件阶段"); actor(operator,task.getDesignerEmployeeNo());
            requireOpinionsPassed(task,ReviewRole.STRUCTURE);
            require(hasCurrentFile(b,FileCategory.STRUCTURE,PENDING_DESIGNER_FILE,operator),"请设计者先上传本轮结构终版文件");
            b.setStatus(PENDING_ENGINEER_FILE); branches.update(b); refreshActive(task); log(task,structureAction.name(),comment,operator,b); return;
        }
        if (structureAction == StructureWorkflowAction.SUBMIT_STRUCTURE_ENGINEER_FILE) {
            require(b.getStatus()==PENDING_ENGINEER_FILE,"当前不处于待装配结构文件阶段");
            actor(operator,b.getEngineerEmployeeNo());
            require(employeeNos==null || employeeNos.isEmpty(),"结构终版提交不接受人员分配");
            requireOpinionsPassed(task,ReviewRole.STRUCTURE);
            require(hasCurrentFile(b,FileCategory.STRUCTURE,PENDING_DESIGNER_FILE,task.getDesignerEmployeeNo())
                    && hasCurrentFile(b,FileCategory.STRUCTURE_EXPERT,PENDING_ENGINEER_FILE,operator),"请按顺序上传本轮设计者及结构工程师终版文件");
            b.setStatus(FINISHED); branches.update(b); refreshActive(task); log(task,structureAction.name(),comment,operator,b);
            return;
        }
        require(employeeNos!=null && employeeNos.size()==1 && employeeNos.get(0)!=null && !employeeNos.get(0).isBlank(), "请选择一名结构评审白名单人员");
        String selected=employeeNos.get(0).trim();
        require(whitelist.listAssignableUsers(List.of(ReviewRole.STRUCTURE)).stream().anyMatch(p->selected.equals(p.employeeNo())), "所选人员必须属于 STRUCTURE 白名单");
        if (structureAction == StructureWorkflowAction.SUBMIT_STRUCTURE_SELF_CHECK) {
            require(b.getStatus()==SELF_CHECK,"当前不处于结构自检阶段");
            actor(operator,b.getEngineerEmployeeNo());
            requireComplete(task, CheckItemScenario.STRUCTURE_SELF);
            require(b.isInitialFilesUploaded() && hasCurrentFile(b,FileCategory.STRUCTURE_EXPERT,SELF_CHECK,b.getEngineerEmployeeNo()),
                    "请结构工程师上传本轮装配/结构文件后再提交自检");
            require(opinions.findByTaskId(task.getId()).stream()
                    .filter(o -> o.getReviewRole() == ReviewRole.STRUCTURE && operator.equals(o.getRaisedByEmployeeNo()) && !o.isNoOpinion())
                    .allMatch(o -> !o.isDraft() && Set.of("PENDING_CONFIRMATION", "CONFIRMED_PASS", "WITHDRAWN").contains(o.getStatus())),
                    "请提交自检意见并由设计者答复后再提交流程");
            b.setLeaderEmployeeNo(selected); b.setStatus(PENDING_ASSIGNMENT);
        } else if (structureAction == StructureWorkflowAction.ASSIGN_STRUCTURE_MUTUAL_REVIEWER) {
            require(b.getStatus()==PENDING_ASSIGNMENT,"当前不处于结构互检人员分配阶段");
            actor(operator,b.getLeaderEmployeeNo());
            require(!selected.equals(b.getEngineerEmployeeNo()),"结构互检人员必须与自检工程师不同");
            b.setReviewerEmployeeNo(selected); b.setStatus(MUTUAL_REVIEWING);

        } else { throw new BusinessException(ErrorCode.VALIDATION_ERROR,"不支持的分支动作"); }
        branches.update(b); refreshActive(task); log(task,structureAction.name(),comment,operator,b);
    }

    public PcbBranchRecord requireScene(ReviewTaskRecord task, CheckItemScenario scene, String owner, boolean writing) {
        require(task.usesPcbBranches(),"当前任务不支持工艺/结构检查单");
        PcbBranchRecord b=requireBranch(task,scene==CheckItemScenario.PROCESS_SELF ? "PROCESS" : "STRUCTURE");
        boolean validOwner=switch(scene) {
            case PROCESS_SELF -> assigned(task,ReviewRole.PROCESS).contains(owner);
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

        }
        return b;
    }

    public void requireCheckWriter(ReviewTaskRecord task, TaskCheckItemRecord item, String operator) {
        var scene = CheckItemScenario.valueOf(item.getCheckScene());
        requireScene(task, scene, operator, true);
        if (scene == CheckItemScenario.PROCESS_SELF) {
            require(assigned(task, ReviewRole.PROCESS).equals(List.of(operator)), "工艺自检须分配唯一填写人");
        }
    }

    /** 意见写入只校验当前评审人及完成标记，不承担流程准入校验。 */
    public void requireReviewActor(ReviewTaskRecord task, ReviewRole source, String operator) {
        requireActive(task.getId());
        PcbBranchRecord b=requireBranch(task,source==ReviewRole.PROCESS ? "PROCESS" : "STRUCTURE");
        require(source==source(b),"当前阶段不支持该意见来源");
        CheckItemScenario scene=source==ReviewRole.PROCESS ? CheckItemScenario.PROCESS_SELF
                : b.getStatus()==SELF_CHECK ? CheckItemScenario.STRUCTURE_SELF : CheckItemScenario.STRUCTURE_MUTUAL;
        requireScene(task,scene,operator,true);
        requireNotSubmitted(task.getId(),source,operator);
    }

    private void requireNotSubmitted(long taskId, ReviewRole source, String operator) {
        require(opinions.findSubmissionsByTaskId(taskId).stream().noneMatch(s->s.matches(TaskStatus.PCB_PROCESS_STRUCTURE_REVIEWING,source,operator)),"该人员已经完成本阶段评审，不能重复提交或修改");
    }

    /** 自检未配置独立模板时，继续使用已有结构模板。 */
    public String branchTemplateType(CheckItemScenario scene) {
        return switch (scene) {
            case PROCESS_SELF -> "PROCESS";
            case STRUCTURE_MUTUAL -> "STRUCTURE";
            case STRUCTURE_SELF -> templates.findEnabledByReviewType("STRUCTURE_SELF").isEmpty() ? "STRUCTURE" : "STRUCTURE_SELF";
            default -> throw new IllegalArgumentException("当前场景没有工艺或结构分支模板");
        };
    }

    /** 最新模板中所有叶子项均须填写，同时保留并校验以前已保存的旧项。 */
    private void requireComplete(ReviewTaskRecord task, CheckItemScenario scene) {
        var template=templates.findEnabledByReviewType(branchTemplateType(scene));
        var expected=CheckItemTemplateApplicationService.leafTemplateIds(template);
        require(!expected.isEmpty(),"请先维护对应的检查单模板");
        var items=checks.findByScene(task.getId(),scene.name());
        Set<Long> parents=new HashSet<>(); items.forEach(i->parents.add(i.getParentId()));
        var leaves=items.stream().filter(i->!parents.contains(i.getId()))
                .filter(i->expected.contains(i.getItemId()) || i.getCheckResult()!=null || !"PENDING".equals(i.getStatus())).toList();
        require(expected.stream().allMatch(id->leaves.stream().anyMatch(i->i.getItemId().equals(id))),"检查单模板已更新，请刷新并完成新增检查项");
        boolean selfCheck = scene == CheckItemScenario.STRUCTURE_SELF;
        require(!leaves.isEmpty() && leaves.stream().allMatch(i->"COMPLETED".equals(i.getStatus()) && i.getCheckResult()!=null
                        && (!selfCheck || "PASS".equals(i.getCheckResult()) || "NC".equals(i.getCheckResult()))),
                selfCheck ? "结构自检所有检查项须提交且合格或不适用" : "请先提交全部检查项");
    }

    public List<String> requiredReviewers(ReviewTaskRecord task, ReviewRole source) {
        if (source==ReviewRole.PROCESS) return assigned(task,ReviewRole.PROCESS);
        PcbBranchRecord b=find(task.getId(),"STRUCTURE");
        if (b == null) return List.of();
        String reviewer = switch (b.getStatus()) {
            case SELF_CHECK -> b.getEngineerEmployeeNo();
            case MUTUAL_REVIEWING -> b.getReviewerEmployeeNo();
            default -> null;
        };
        return reviewer==null ? List.of() : List.of(reviewer);
    }

    private void requireOpinionsPassed(ReviewTaskRecord task, ReviewRole source) {
        require(opinions.findByTaskId(task.getId()).stream().filter(o->o.getReviewRole()==source && !o.isNoOpinion())
                .allMatch(o->!o.isDraft() && ("CONFIRMED_PASS".equals(o.getStatus()) || "WITHDRAWN".equals(o.getStatus()))),
                source.displayName() + "仍有未确认通过的意见或未提交的草稿");
    }

    public void requireBranchesFinished(ReviewTaskRecord task) {
        if (selected(task, ReviewRole.STRUCTURE)) {
            var branch = find(task.getId(), ReviewRole.STRUCTURE.name());
            var status = branch == null ? NOT_STARTED : branch.getStatus();
            require(status == FINISHED, "结构子流程未完成，当前步骤：" + status.structureStatusName());
            requireOpinionsPassed(task, ReviewRole.STRUCTURE);
            require(hasCurrentFile(branch, FileCategory.STRUCTURE, PENDING_DESIGNER_FILE, task.getDesignerEmployeeNo())
                    && hasCurrentFile(branch, FileCategory.STRUCTURE_EXPERT, PENDING_ENGINEER_FILE, branch.getEngineerEmployeeNo()),
                    "本轮两位上传者的结构终版文件不完整");
        }
        if (selected(task, ReviewRole.PROCESS)) {
            requireOpinionsPassed(task, ReviewRole.PROCESS);
            var branch = find(task.getId(), ReviewRole.PROCESS.name());
            require(branch != null && branch.getStatus() == FINISHED, "工艺评审尚未完成，不能开启 PCB 互检分配");
        }
    }

    public boolean canReply(ReviewTaskRecord task, ReviewOpinionRecord opinion, String operator) {
        if (!task.usesPcbBranches() || opinion.getReviewRole()!=ReviewRole.STRUCTURE
                || !TaskStatus.PCB_PROCESS_STRUCTURE_REVIEWING.name().equals(task.getStatus())) return false;
        PcbBranchRecord b=find(task.getId(),"STRUCTURE");
        return b!=null && b.getStatus()==MUTUAL_REVIEWING && Objects.equals(b.getEngineerEmployeeNo(),operator);
    }

    public boolean handlesFile(ReviewTaskRecord task, FileCategory category) {
        if (!task.usesPcbBranches()) return false;
        if (category == FileCategory.STRUCTURE) {
            var b = find(task.getId(), "STRUCTURE");
            if (b == null || b.getStatus() == NOT_STARTED || b.getStatus() == PENDING_RESTART) return false;
        }
        return category == FileCategory.STRUCTURE_EXPERT || category == FileCategory.STRUCTURE;
    }

    public void requireFileUpload(ReviewTaskRecord task, FileCategory category, String operator) {
        requireActive(task.getId());
        PcbBranchRecord b=requireBranch(task,"STRUCTURE");
        if (category==FileCategory.STRUCTURE) {
            actor(operator,task.getDesignerEmployeeNo());
            require(b.getStatus()==PENDING_DESIGNER_FILE,"结构互检完成后，才允许 PCB 设计者上传本轮结构终版");
        } else {
            actor(operator,b.getEngineerEmployeeNo());
            require(b.getStatus()==SELF_CHECK || b.getStatus()==PENDING_ENGINEER_FILE,"当前不能上传结构工程师文件，请先完成前序步骤");
        }
        if (b.getStatus()!=SELF_CHECK) requireOpinionsPassed(task,ReviewRole.STRUCTURE);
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
        b.setInitialFilesUploaded(hasCurrentFile(b,FileCategory.STRUCTURE_EXPERT,SELF_CHECK,b.getEngineerEmployeeNo()));
        branches.update(b);
    }

    public void describeUpload(ReviewTaskRecord task, FileCategory category, ReviewFileRecord file) {
        if (category == FileCategory.PROCESS || category == FileCategory.STRUCTURE) {
            ReviewRole restarting = restartingRole(task);
            if (restarting != null && category.name().equals(restarting.name())) {
                file.setBranchRound(find(task.getId(), restarting.name()).getRoundNo());
                file.setBranchStep(PENDING_RESTART.name());
                return;
            }
        }
        if (!handlesFile(task,category)) return;
        var b=requireBranch(task,"STRUCTURE");
        file.setBranchRound(b.getRoundNo()); file.setBranchStep(b.getStatus().name());
    }

    private boolean hasCurrentFile(PcbBranchRecord b, FileCategory category, PcbBranchStatus step, String owner) {
        return files.findLatestByTaskIdAndCategory(b.getTaskId(),category.name()).stream().anyMatch(f ->
                f.getBranchRound()==b.getRoundNo() && step.name().equals(f.getBranchStep()) && owner.equals(f.getUploadedByEmployeeNo()));
    }

    /** 上传只维护文件事实，不推进节点、不更新处理人、不写流转日志。 */
    public void afterFileUploaded(ReviewTaskRecord task, FileCategory category, String operator) {
        if (!handlesFile(task,category)) return;
        var b=requireBranch(task,"STRUCTURE");
        if (b.getStatus()==SELF_CHECK && !b.isInitialFilesUploaded()) {
            b.setInitialFilesUploaded(true); branches.update(b);
        }
    }

    public void refreshActive(ReviewTaskRecord task) {
        Set<String> active=new LinkedHashSet<>();
        var submissions=opinions.findSubmissionsByTaskId(task.getId());
        for (PcbBranchRecord b:branches.findByTaskId(task.getId())) {
            if (b.getBranchType().equals("PROCESS") && b.getStatus()==REVIEWING)
                assigned(task,ReviewRole.PROCESS).stream().filter(p->submissions.stream().noneMatch(s->s.matches(TaskStatus.PCB_PROCESS_STRUCTURE_REVIEWING,ReviewRole.PROCESS,p))).forEach(active::add);
            if (b.getBranchType().equals("STRUCTURE")) {
                switch(b.getStatus()) {
                    case SELF_CHECK -> {
                        active.add(b.getEngineerEmployeeNo());
                        active.add(task.getDesignerEmployeeNo());
                    }
                    case PENDING_ENGINEER_FILE -> active.add(b.getEngineerEmployeeNo());
                    case PENDING_ASSIGNMENT -> active.add(b.getLeaderEmployeeNo());
                    case MUTUAL_REVIEWING -> {
                        active.add(b.getReviewerEmployeeNo());
                        active.add(b.getEngineerEmployeeNo());
                        active.add(task.getDesignerEmployeeNo());
                    }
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
                if (b.getStatus()==REVIEWING && assigned(task,ReviewRole.PROCESS).contains(operator) && !hasCompleted(task,ReviewRole.PROCESS,operator)) result.add(MyTaskAction.REVIEW);
                continue;
            }
            switch(b.getStatus()) {
                case SELF_CHECK -> {
                    if (Objects.equals(operator,b.getEngineerEmployeeNo())) {
                        result.addAll(EnumSet.of(MyTaskAction.REVIEW, MyTaskAction.UPLOAD_FILE, MyTaskAction.SUBMIT_WORKFLOW));
                    }
                    if (Objects.equals(operator,task.getDesignerEmployeeNo())) result.add(MyTaskAction.REPLY_OPINION);
                }
                case PENDING_ASSIGNMENT -> { if (Objects.equals(operator,b.getLeaderEmployeeNo())) result.add(MyTaskAction.ASSIGN_REVIEWERS); }
                case MUTUAL_REVIEWING -> {
                    if (Objects.equals(operator, b.getReviewerEmployeeNo()) && !hasCompleted(task, ReviewRole.STRUCTURE, operator)) {
                        result.addAll(EnumSet.of(MyTaskAction.REVIEW, MyTaskAction.SUBMIT_WORKFLOW));
                    }
                    if (Objects.equals(operator,b.getEngineerEmployeeNo()) || Objects.equals(operator,task.getDesignerEmployeeNo())) result.add(MyTaskAction.REPLY_OPINION);
                }
                case PENDING_DESIGNER_FILE -> {
                    if (Objects.equals(operator, task.getDesignerEmployeeNo())) {
                        result.addAll(EnumSet.of(MyTaskAction.UPLOAD_FILE, MyTaskAction.SUBMIT_WORKFLOW));
                    } else if (Objects.equals(operator, b.getEngineerEmployeeNo())) {
                        result.add(MyTaskAction.WAIT_BRANCH);
                    }
                }
                case PENDING_ENGINEER_FILE -> {
                    if (Objects.equals(operator, b.getEngineerEmployeeNo())) {
                        result.addAll(EnumSet.of(MyTaskAction.UPLOAD_FILE, MyTaskAction.SUBMIT_WORKFLOW));
                    }
                }
                default -> { }
            }
        }
        if (Objects.equals(operator,task.getDesignerEmployeeNo()) && selectedBranchesFinished(task))
            result.add(MyTaskAction.SUBMIT_WORKFLOW);
        return result;
    }

    /** 分支完成后只交给设计者提交主流程，不自动进入 PCB 互检分配。 */
    private boolean selectedBranchesFinished(ReviewTaskRecord task) {
        var roles=List.of(ReviewRole.PROCESS,ReviewRole.STRUCTURE).stream().filter(r->selected(task,r)).toList();
        return !roles.isEmpty() && roles.stream().allMatch(role->{
            var branch=find(task.getId(),role.name());
            return branch!=null && branch.getStatus()==FINISHED;
        });
    }

    private boolean hasCompleted(ReviewTaskRecord task, ReviewRole role, String operator) {
        return opinions.findSubmissionsByTaskId(task.getId()).stream().anyMatch(s->s.matches(TaskStatus.PCB_PROCESS_STRUCTURE_REVIEWING,role,operator));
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
        require(task!=null && task.usesPcbBranches() && TaskStatus.PCB_PROCESS_STRUCTURE_REVIEWING.name().equals(task.getStatus()),"当前任务不处于工艺结构评审阶段");
        return task;
    }
    private PcbBranchRecord requireBranch(ReviewTaskRecord task, String type) {
        var b=find(task.getId(),type); require(b!=null && b.getStatus()!=NOT_STARTED,"对应评审分支尚未开启"); return b;
    }
    private ReviewRole source(PcbBranchRecord b) { return b.getBranchType().equals("PROCESS") ? ReviewRole.PROCESS : ReviewRole.STRUCTURE; }
    private void actor(String actual, String expected) { if (!Objects.equals(actual,expected)) throw new BusinessException(ErrorCode.FORBIDDEN,"当前用户不是此步骤的指定处理人"); }
    private void require(boolean valid, String message) { if (!valid) throw new BusinessException(ErrorCode.TASK_STATUS_CONFLICT,message); }
    private String branchNodeName(PcbBranchRecord branch) {
        return switch (branch.getStatus()) {
            case SELF_CHECK -> "结构自检";
            case PENDING_ASSIGNMENT -> "结构互检单分配";
            case MUTUAL_REVIEWING -> "结构互检";
            case PENDING_DESIGNER_FILE -> "设计者上传结构文件";
            case PENDING_ENGINEER_FILE -> "结构工程师装配文件";
            default -> source(branch).displayName();
        };
    }

    List<WorkflowRecordTargets.Node> pendingNodes(ReviewTaskRecord task) {
        var nodes = new java.util.ArrayList<WorkflowRecordTargets.Node>();
        for (var branch : branches.findByTaskId(task.getId())) {
            String name = branchNodeName(branch);
            List<String> people = switch (branch.getStatus()) {
                case REVIEWING -> assigned(task, ReviewRole.PROCESS).stream()
                        .filter(person -> !hasCompleted(task, ReviewRole.PROCESS, person)).toList();
                case SELF_CHECK, PENDING_ENGINEER_FILE -> List.of(branch.getEngineerEmployeeNo());
                case PENDING_ASSIGNMENT -> List.of(branch.getLeaderEmployeeNo());
                case MUTUAL_REVIEWING -> List.of(branch.getReviewerEmployeeNo());
                case PENDING_DESIGNER_FILE -> List.of(task.getDesignerEmployeeNo());
                default -> null;
            };
            if (people != null) nodes.add(new WorkflowRecordTargets.Node(branch.getStatus().name(), name, people));
        }
        return nodes.isEmpty() ? List.of(new WorkflowRecordTargets.Node("UPLOAD_PCB_FILE", "设计者上传PCB文件",
                List.of(task.getDesignerEmployeeNo()))) : nodes;
    }

    private void log(ReviewTaskRecord task, String actionCode, String comment, String operator, PcbBranchRecord b) {
        TaskFlowRecord record = new TaskFlowRecord();
        record.setId(flows.nextId());
        record.setTaskId(task.getId());
        record.setAction(actionCode);
        record.setOperateEmployeeNo(operator);
        record.setComment(comment);
        record.setFromStatus(task.getStatus());
        record.setToStatus(task.getStatus());
        String current = switch (actionCode) {
            case "SUBMIT_STRUCTURE_SELF_CHECK" -> "结构自检";
            case "ASSIGN_STRUCTURE_MUTUAL_REVIEWER" -> "结构互检单分配";
            case "UPLOAD_STRUCTURE_DESIGNER_FILE" -> "设计者上传结构文件";
            case "SUBMIT_STRUCTURE_ENGINEER_FILE" -> "结构工程师装配文件";
            default -> "PROCESS".equals(b.getBranchType()) ? "工艺评审" : "结构互检";
        };
        String result = switch (actionCode) {
            case "ASSIGN_STRUCTURE_MUTUAL_REVIEWER" -> "分配" + name(b.getReviewerEmployeeNo()) + "进行结构互检";
            case "UPLOAD_STRUCTURE_DESIGNER_FILE" -> "结构文件上传完成";
            case "SUBMIT_STRUCTURE_ENGINEER_FILE" -> "结构文件装配完成";
            default -> "评审通过";
        };
        WorkflowRecordTargets.snapshot(record, current, result, pendingNodes(task));
        flows.insert(record);
    }

    @Schema(description="工艺/结构分支当前进度。主任务状态仍为 PCB_PROCESS_STRUCTURE_REVIEWING；两条已选分支均结束后方可进入 PCB 互检分配。")
    public record BranchView(@Schema(description="PROCESS 工艺，STRUCTURE 结构") String branchType,
        @Schema(description="SELF_CHECK 结构评审中，REVIEWING 工艺评审中，PENDING_RESTART 退回后待设计者上传并提交，PENDING_ASSIGNMENT 待组长分配，MUTUAL_REVIEWING 结构互检及答复，PENDING_DESIGNER_FILE 待设计者结构终版，PENDING_ENGINEER_FILE 待结构工程师终版，FINISHED 分支结束，NOT_STARTED 未开启") PcbBranchStatus status,
        @Schema(description="当前评审轮次，退回后递增，历史检查结果保留") int roundNo,
        @Schema(description="结构自检工程师工号") String engineerEmployeeNo, @Schema(description="结构自检工程师姓名") String engineerName,
        @Schema(description="选定的结构小组长工号") String leaderEmployeeNo, @Schema(description="结构小组长姓名") String leaderName,
        @Schema(description="结构互检人员工号") String reviewerEmployeeNo, @Schema(description="结构互检人员姓名") String reviewerName,
        @Schema(description="本轮是否已由结构工程师上传初始装配/结构文件，不表示终版已上传") boolean initialFilesUploaded) { }
}

