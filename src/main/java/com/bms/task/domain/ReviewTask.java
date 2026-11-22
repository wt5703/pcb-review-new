package com.bms.task.domain;

import java.util.ArrayList;
import java.time.LocalDate;
import java.util.List;
import java.util.Objects;
import com.bms.review.domain.ReviewRole;

/**
 * @author 王涛
 * @date 2026-09-11
 * @description 评审任务聚合根，维护任务基础信息、初始文件关联、版本号和状态，并保证草稿提交等核心状态变更符合任务类型校验规则。
 */


public final class ReviewTask {
    private final Long id;
    private final ReviewType reviewType;
    private final String taskName;
    private final String projectNo;
    private final String projectName;
    private final String designerEmployeeNo;
    private final String designerName;
    private final String designName;
    private String pcbType;
    private final LocalDate expectedCompletedDate;
    private final String expertLeaderEmployeeNo;
    private final String expertLeaderName;
    private final List<ReviewRole> reviewRoles;
    private final List<TaskReviewerAssignment> reviewerAssignments;
    private final String reviewDescription;
    private final TaskReviewOptions reviewOptions;
    private final List<Long> initialFileIds = new ArrayList<>();
    private TaskStatus status = TaskStatus.DRAFT;

    private ReviewTask(Long id, ReviewType reviewType, String taskName, String projectNo, String projectName, String designerEmployeeNo,
                       String designerName, String designName, String pcbType, LocalDate expectedCompletedDate,
                       String expertLeaderEmployeeNo, String expertLeaderName, List<ReviewRole> reviewRoles,
                       List<TaskReviewerAssignment> reviewerAssignments, String reviewDescription) {
        this(id, reviewType, taskName, projectNo, projectName, designerEmployeeNo, designerName, designName, pcbType,
                expectedCompletedDate, expertLeaderEmployeeNo, expertLeaderName, reviewRoles, reviewerAssignments, reviewDescription, TaskReviewOptions.EMPTY);
    }

    private ReviewTask(Long id, ReviewType reviewType, String taskName, String projectNo, String projectName, String designerEmployeeNo,
                       String designerName, String designName, String pcbType, LocalDate expectedCompletedDate,
                       String expertLeaderEmployeeNo, String expertLeaderName, List<ReviewRole> reviewRoles,
                       List<TaskReviewerAssignment> reviewerAssignments, String reviewDescription, TaskReviewOptions reviewOptions) {
        this.id = id;
        this.reviewType = Objects.requireNonNull(reviewType);
        this.taskName = requireText(taskName, "任务名称不能为空");
        this.projectNo = projectNo == null ? "" : projectNo.trim();
        this.projectName = projectName == null ? "" : projectName.trim();
        this.designerEmployeeNo = requireText(designerEmployeeNo, "设计者工号不能为空");
        this.designerName = requireText(designerName, "设计者姓名不能为空");
        this.designName = requireText(designName, "设计名称不能为空");
        this.pcbType = pcbType;
        this.expectedCompletedDate = Objects.requireNonNull(expectedCompletedDate, "期望完成日期不能为空");
        this.expertLeaderEmployeeNo = requireText(expertLeaderEmployeeNo, "组长工号不能为空");
        this.expertLeaderName = expertLeaderName;
        this.reviewRoles = List.copyOf(Objects.requireNonNull(reviewRoles));
        if (this.reviewRoles.isEmpty()) { throw new IllegalArgumentException("评审角色不能为空"); }
        this.reviewerAssignments = List.copyOf(reviewerAssignments == null ? List.of() : reviewerAssignments);
        this.reviewDescription = reviewDescription;
        this.reviewOptions = Objects.requireNonNull(reviewOptions);
    }

    public static ReviewTask draft(Long id, ReviewType reviewType, String taskName, String projectName,
                                   String designerEmployeeNo, String designerName, String designName, String pcbType, LocalDate expectedCompletedDate,
                                   String expertLeaderEmployeeNo, String expertLeaderName, List<ReviewRole> reviewRoles, String reviewDescription) {
        return draft(id, reviewType, taskName, "", projectName, designerEmployeeNo, designerName, designName, pcbType,
                expectedCompletedDate, expertLeaderEmployeeNo, expertLeaderName, reviewRoles, List.of(), reviewDescription);
    }

    public static ReviewTask draft(Long id, ReviewType reviewType, String taskName, String projectName,
                                   String designerEmployeeNo, String designerName, String designName, String pcbType, LocalDate expectedCompletedDate,
                                   String expertLeaderEmployeeNo, String expertLeaderName, List<ReviewRole> reviewRoles,
                                   List<TaskReviewerAssignment> reviewerAssignments, String reviewDescription) {
        return draft(id, reviewType, taskName, "", projectName, designerEmployeeNo, designerName, designName, pcbType,
                expectedCompletedDate, expertLeaderEmployeeNo, expertLeaderName, reviewRoles, reviewerAssignments, reviewDescription);
    }

    public static ReviewTask draft(Long id, ReviewType reviewType, String taskName, String projectNo, String projectName,
                                   String designerEmployeeNo, String designerName, String designName, String pcbType, LocalDate expectedCompletedDate,
                                   String expertLeaderEmployeeNo, String expertLeaderName, List<ReviewRole> reviewRoles,
                                   List<TaskReviewerAssignment> reviewerAssignments, String reviewDescription) {
        return new ReviewTask(id, reviewType, taskName, projectNo, projectName, designerEmployeeNo, designerName, designName, pcbType,
                expectedCompletedDate, expertLeaderEmployeeNo, expertLeaderName, reviewRoles, reviewerAssignments, reviewDescription);
    }

    public static ReviewTask draft(Long id, ReviewType reviewType, String taskName, String projectNo, String projectName,
                                   String designerEmployeeNo, String designerName, String designName, String pcbType, LocalDate expectedCompletedDate,
                                   String expertLeaderEmployeeNo, String expertLeaderName, List<ReviewRole> reviewRoles,
                                   List<TaskReviewerAssignment> reviewerAssignments, String reviewDescription, TaskReviewOptions reviewOptions) {
        return new ReviewTask(id, reviewType, taskName, projectNo, projectName, designerEmployeeNo, designerName, designName, pcbType,
                expectedCompletedDate, expertLeaderEmployeeNo, expertLeaderName, reviewRoles, reviewerAssignments, reviewDescription, reviewOptions);
    }

    /**
     * @author 王涛
     * @date 2026-09-18
     * @description 兼容既有领域测试和旧调用方的草稿构造入口；生产接口必须使用包含设计者姓名、日期、专家和评审角色的完整参数版本。
     */
    public static ReviewTask draft(Long id, ReviewType reviewType, String taskName, String projectName,
                                   String designerEmployeeNo, String designName, String pcbType) {
        return draft(id, reviewType, taskName, projectName, designerEmployeeNo, designerEmployeeNo, designName, pcbType,
                LocalDate.now(), designerEmployeeNo, designerEmployeeNo, List.of(ReviewRole.PCB_EXPERT), null);
    }

    public static ReviewTask restore(Long id, ReviewType reviewType, String taskName, String projectName, String designerEmployeeNo,
                                     String designerName, String designName, String pcbType, LocalDate expectedCompletedDate,
                                     String expertLeaderEmployeeNo, String expertLeaderName, List<ReviewRole> reviewRoles, String reviewDescription,
                                     TaskStatus status, List<Long> initialFileIds) {
        return restore(id, reviewType, taskName, "", projectName, designerEmployeeNo, designerName, designName, pcbType,
                expectedCompletedDate, expertLeaderEmployeeNo, expertLeaderName, reviewRoles, List.of(), reviewDescription, status, initialFileIds);
    }

    public static ReviewTask restore(Long id, ReviewType reviewType, String taskName, String projectName, String designerEmployeeNo,
                                     String designerName, String designName, String pcbType, LocalDate expectedCompletedDate,
                                     String expertLeaderEmployeeNo, String expertLeaderName, List<ReviewRole> reviewRoles,
                                     List<TaskReviewerAssignment> reviewerAssignments, String reviewDescription,
                                     TaskStatus status, List<Long> initialFileIds) {
        return restore(id, reviewType, taskName, "", projectName, designerEmployeeNo, designerName, designName, pcbType,
                expectedCompletedDate, expertLeaderEmployeeNo, expertLeaderName, reviewRoles, reviewerAssignments, reviewDescription, status, initialFileIds);
    }

    public static ReviewTask restore(Long id, ReviewType reviewType, String taskName, String projectNo, String projectName, String designerEmployeeNo,
                                     String designerName, String designName, String pcbType, LocalDate expectedCompletedDate,
                                     String expertLeaderEmployeeNo, String expertLeaderName, List<ReviewRole> reviewRoles,
                                     List<TaskReviewerAssignment> reviewerAssignments, String reviewDescription,
                                     TaskStatus status, List<Long> initialFileIds) {
        ReviewTask task = new ReviewTask(Objects.requireNonNull(id), reviewType, taskName, projectNo, projectName, designerEmployeeNo, designerName, designName, pcbType,
                expectedCompletedDate, expertLeaderEmployeeNo, expertLeaderName, reviewRoles, reviewerAssignments, reviewDescription);
        task.initialFileIds.addAll(initialFileIds);
        task.status = status;
        return task;
    }

    public static ReviewTask restore(Long id, ReviewType reviewType, String taskName, String projectNo, String projectName, String designerEmployeeNo,
                                     String designerName, String designName, String pcbType, LocalDate expectedCompletedDate,
                                     String expertLeaderEmployeeNo, String expertLeaderName, List<ReviewRole> reviewRoles,
                                     List<TaskReviewerAssignment> reviewerAssignments, String reviewDescription,
                                     TaskStatus status, List<Long> initialFileIds, TaskReviewOptions reviewOptions) {
        ReviewTask task = new ReviewTask(Objects.requireNonNull(id), reviewType, taskName, projectNo, projectName, designerEmployeeNo, designerName, designName, pcbType,
                expectedCompletedDate, expertLeaderEmployeeNo, expertLeaderName, reviewRoles, reviewerAssignments, reviewDescription, reviewOptions);
        task.initialFileIds.addAll(initialFileIds);
        task.status = status;
        return task;
    }

    public void setPcbType(String pcbType) {
        ensureEditable();
        this.pcbType = pcbType;
    }

    public void addInitialFile(Long fileId) {
        ensureEditable();
        Long requiredFileId = Objects.requireNonNull(fileId);
        if (!initialFileIds.contains(requiredFileId)) {
            initialFileIds.add(requiredFileId);
        }
    }

    public void submit() {
        if (!status.isPendingSubmission()) {
            throw new IllegalStateException("当前任务不允许提交");
        }
        reviewOptions.validateSubmission(reviewType, reviewRoles);
        if (initialFileIds.isEmpty()) {
            throw new IllegalStateException("提交任务前必须关联初始设计文件");
        }
        if (workflowReviewType() == ReviewType.PCB && (pcbType == null || pcbType.isBlank())) {
            throw new IllegalStateException("PCB评审任务必须填写PCB类型");
        }
        status = workflowReviewType() == ReviewType.PCB ? TaskStatus.PCB_EXPERT_REVIEWING : TaskStatus.MUTUAL_CHECK_PENDING_ASSIGNMENT;
    }

    public void moveTo(TaskStatus targetStatus) {
        ensureNotFinished();
        status = Objects.requireNonNull(targetStatus);
    }

    public void finish() {
        if (status.isPendingSubmission() || TaskStatus.isClosed(status.name())) {
            throw new IllegalStateException("当前任务不允许结束");
        }
        status = TaskStatus.FINISHED;
    }

    private void ensureEditable() {
        ensureNotFinished();
        if (!status.isPendingSubmission()) {
            throw new IllegalStateException("提交后的任务不能修改草稿字段");
        }
    }

    private void ensureNotFinished() {
        if (TaskStatus.isClosed(status.name())) {
            throw new IllegalStateException("已结束任务不允许修改");
        }
    }

    private static String requireText(String value, String message) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(message);
        }
        return value;
    }

    public Long id() { return id; }
    public ReviewType reviewType() { return reviewType; }
    public ReviewType workflowReviewType() { return reviewType.workflowType(reviewOptions.ecnReviewType()); }
    public TaskReviewOptions reviewOptions() { return reviewOptions; }
    public String taskName() { return taskName; }
    public String projectNo() { return projectNo; }
    public String projectName() { return projectName; }
    public String designerEmployeeNo() { return designerEmployeeNo; }
    public String designerName() { return designerName; }
    public String designName() { return designName; }
    public String pcbType() { return pcbType; }
    public LocalDate expectedCompletedDate() { return expectedCompletedDate; }
    public String expertLeaderEmployeeNo() { return expertLeaderEmployeeNo; }
    public String expertLeaderName() { return expertLeaderName; }
    public List<ReviewRole> reviewRoles() { return reviewRoles; }
    public List<TaskReviewerAssignment> reviewerAssignments() { return reviewerAssignments; }
    public String reviewDescription() { return reviewDescription; }
    public List<Long> initialFileIds() { return List.copyOf(initialFileIds); }
    public TaskStatus status() { return status; }
}
