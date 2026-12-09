package com.bms.workflow.application;

import com.bms.review.domain.ReviewRole;
import com.bms.review.infrastructure.ReviewOpinionMapper;
import com.bms.task.application.TaskStatusView;
import com.bms.task.domain.ReviewType;
import com.bms.task.domain.TaskReviewerAssignmentCodec;
import com.bms.task.domain.TaskStatus;
import com.bms.task.infrastructure.ReviewTaskMapper;
import com.bms.task.infrastructure.ReviewTaskRecord;
import com.bms.workflow.domain.PcbBranchStatus;
import com.bms.workflow.infrastructure.PcbBranchMapper;
import com.bms.workflow.infrastructure.PcbBranchRecord;
import org.springframework.stereotype.Service;

import java.util.Arrays;
import java.util.List;

/**
 * 工作流状态的唯一查询投影。
 * <p>任务主状态和并行分支状态仍按现有表读取，但状态展示只在此处组装，避免任务列表、我的任务和详情分别推导出不同结果。</p>
 */
@Service
public class WorkflowStateViewService {
    private final ReviewTaskMapper tasks;
    private final ReviewOpinionMapper opinions;
    private final PcbBranchMapper branches;

    public WorkflowStateViewService(ReviewTaskMapper tasks, ReviewOpinionMapper opinions, PcbBranchMapper branches) {
        this.tasks = tasks;
        this.opinions = opinions;
        this.branches = branches;
    }

    public List<TaskStatusView> forTask(long taskId) {
        return forTask(tasks.findById(taskId));
    }

    public List<TaskStatusView> forTask(ReviewTaskRecord task) {
        if (task == null) return List.of();
        TaskStatus stage = TaskStatus.valueOf(task.getStatus());
        List<ReviewRole> selected = task.getReviewRoles() == null || task.getReviewRoles().isBlank()
                ? List.of() : Arrays.stream(task.getReviewRoles().split(","))
                .map(String::trim).map(this::parseRole).filter(java.util.Objects::nonNull).toList();
        if (task.usesPcbBranches() && (stage == TaskStatus.PCB_PROCESS_STRUCTURE_REVIEWING || stage == TaskStatus.PCB_EXPERT_REVIEWING)) {
            var records = branches.findByTaskId(task.getId());
            if (stage == TaskStatus.PCB_PROCESS_STRUCTURE_REVIEWING || records.stream().anyMatch(b -> b.getStatus() == PcbBranchStatus.PENDING_RESTART)) {
                return branchStatuses(selected, records);
            }
        }
        if (stage == TaskStatus.PCB_EXPERT_REVIEWING || stage == TaskStatus.SCHEMATIC_REVIEWING) {
            var submissions = opinions.findSubmissionsByTaskId(task.getId());
            var assignments = TaskReviewerAssignmentCodec.decode(task.getReviewerAssignments());
            return selected.stream().filter(role -> role == ReviewRole.HARDWARE || role == ReviewRole.EMC || role == ReviewRole.PCB)
                    .map(role -> {
                        var reviewers = assignments.stream().filter(a -> a.reviewRole() == role)
                                .flatMap(a -> a.reviewerEmployeeNos().stream()).distinct().toList();
                        boolean finished = !reviewers.isEmpty() && reviewers.stream()
                                .allMatch(person -> submissions.stream().anyMatch(s -> s.matches(stage, role, person)));
                        return new TaskStatusView(role, role.displayName(), finished ? "FINISHED" : "REVIEWING",
                                finished ? "评审完成" : "评审中");
                    }).toList();
        }
        String name = switch (stage) {
            case MUTUAL_CHECK_PENDING_ASSIGNMENT -> task.workflowReviewType() == ReviewType.PCB ? "待分配PCB互检单" : "待分配互检单";
            case MUTUAL_CHECK_REVIEWING -> task.workflowReviewType() == ReviewType.PCB ? "PCB互检" : "待互检";
            case SCHEMATIC_EXPERT_PENDING_ASSIGNMENT -> "待分配硬件专家";
            case PENDING_FINISH -> "待审核";
            default -> stage.displayName();
        };
        return List.of(new TaskStatusView(null, null, stage.name(), name));
    }

    private List<TaskStatusView> branchStatuses(List<ReviewRole> selected, List<PcbBranchRecord> records) {
        return selected.stream().filter(role -> role == ReviewRole.PROCESS || role == ReviewRole.STRUCTURE).map(role -> {
            var status = records.stream().filter(b -> b.getBranchType().equals(role.name()))
                    .map(PcbBranchRecord::getStatus).findFirst().orElse(PcbBranchStatus.NOT_STARTED);
            if (role == ReviewRole.STRUCTURE) {
                String name = switch (status) {
                    case SELF_CHECK, REVIEWING -> "自检中";
                    case PENDING_ASSIGNMENT -> "待分配互检单";
                    case MUTUAL_REVIEWING -> "互检中";
                    case PENDING_DESIGNER_FILE -> "待上传结构文件";
                    case PENDING_ENGINEER_FILE -> "待装配结构文件";
                    case FINISHED -> "评审完成";
                    case NOT_STARTED -> "未开启";
                    case PENDING_RESTART -> "待重新上传结构文件";
                };
                return new TaskStatusView(role, role.displayName(), status.name(), name, status.name());
            }
            boolean finished = status == PcbBranchStatus.FINISHED;
            return new TaskStatusView(role, role.displayName(), finished ? "FINISHED" : "REVIEWING",
                    finished ? "评审完成" : "评审中", status.name());
        }).toList();
    }

    private ReviewRole parseRole(String value) {
        try {
            return ReviewRole.valueOf(value);
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }
}
