package com.bms.task.application;

import com.bms.review.domain.ReviewRole;
import com.bms.review.infrastructure.ReviewOpinionMapper;
import com.bms.task.domain.*;
import com.bms.task.infrastructure.*;
import com.bms.workflow.domain.PcbBranchStatus;
import com.bms.workflow.infrastructure.PcbBranchMapper;
import org.springframework.stereotype.Service;
import java.util.*;

/** 复用完成记录和现有分支表推导显示状态，避免重复存储专家分支状态。 */
@Service
public class TaskStatusViewService {
    private final ReviewTaskMapper tasks;
    private final ReviewOpinionMapper opinions;
    private final PcbBranchMapper branches;
    public TaskStatusViewService(ReviewTaskMapper tasks, ReviewOpinionMapper opinions, PcbBranchMapper branches) {
        this.tasks=tasks; this.opinions=opinions; this.branches=branches;
    }
    public List<TaskStatusView> forTask(long taskId) { return forTask(tasks.findById(taskId)); }
    public List<TaskStatusView> forTask(ReviewTaskRecord task) {
        if (task==null) return List.of();
        TaskStatus stage=TaskStatus.valueOf(task.getStatus());
        List<ReviewRole> selected=task.getReviewRoles()==null || task.getReviewRoles().isBlank() ? List.of()
                : Arrays.stream(task.getReviewRoles().split(",")).map(ReviewRole::valueOf).toList();
        if (stage==TaskStatus.PCB_EXPERT_REVIEWING || stage==TaskStatus.SCHEMATIC_REVIEWING) {
            var submissions=opinions.findSubmissionsByTaskId(task.getId());
            var assignments=TaskReviewerAssignmentCodec.decode(task.getReviewerAssignments());
            return selected.stream().filter(r->r==ReviewRole.HARDWARE || r==ReviewRole.EMC || r==ReviewRole.PCB).map(role->{
                var reviewers=assignments.stream().filter(a->a.reviewRole()==role).flatMap(a->a.reviewerEmployeeNos().stream()).distinct().toList();
                boolean finished=!reviewers.isEmpty() && reviewers.stream().allMatch(p->submissions.stream().anyMatch(s->s.matches(stage,role,p)));
                return new TaskStatusView(role,role.displayName(),finished ? "FINISHED" : "REVIEWING",finished ? "评审完成" : "评审中");
            }).toList();
        }
        if (stage==TaskStatus.PCB_PROCESS_STRUCTURE_REVIEWING && task.usesPcbBranches()) {
            var records=branches.findByTaskId(task.getId());
            return selected.stream().filter(r->r==ReviewRole.PROCESS || r==ReviewRole.STRUCTURE).map(role->{
                var status=records.stream().filter(b->b.getBranchType().equals(role.name())).map(b->b.getStatus()).findFirst().orElse(PcbBranchStatus.NOT_STARTED);
                String name=switch(status) {
                    case NOT_STARTED -> "未开启";
                    case SELF_CHECK, REVIEWING -> "评审中";
                    case PENDING_ASSIGNMENT -> "待分配互检单";
                    case MUTUAL_REVIEWING -> "互检中";
                    case PENDING_DESIGNER_FILE -> "待上传结构文件";
                    case PENDING_ENGINEER_FILE -> "待装配结构文件";
                    case FINISHED -> "评审完成";
                };
                return new TaskStatusView(role,role.displayName(),status==PcbBranchStatus.SELF_CHECK ? "REVIEWING" : status.name(),name);
            }).toList();
        }
        String name=switch(stage) {
            case MUTUAL_CHECK_PENDING_ASSIGNMENT -> task.workflowReviewType()==ReviewType.PCB ? "待分配PCB互检单" : "待分配互检单";
            case MUTUAL_CHECK_REVIEWING -> task.workflowReviewType()==ReviewType.PCB ? "PCB互检" : "待互检";
            case SCHEMATIC_EXPERT_PENDING_ASSIGNMENT -> "待分配硬件专家";
            case PENDING_FINISH -> "待审核";
            default -> stage.displayName();
        };
        return List.of(new TaskStatusView(null,null,stage.name(),name));
    }
}
