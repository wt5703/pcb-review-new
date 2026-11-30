package com.bms.review.application;

import com.bms.common.BusinessException;
import com.bms.common.ErrorCode;
import com.bms.identity.infrastructure.UserCenterUserProfileClient;
import com.bms.task.application.TaskProcessorAuthorizationService;
import com.bms.review.domain.OpinionType;
import com.bms.review.domain.ReviewCompletionSource;
import io.swagger.v3.oas.annotations.media.Schema;
import com.bms.review.domain.OpinionSeverity;
import com.bms.review.domain.OpinionStatus;
import com.bms.review.domain.ReplyType;
import com.bms.review.domain.ReviewRole;
import com.bms.review.infrastructure.OpinionConfirmationRecord;
import com.bms.review.infrastructure.OpinionReplyRecord;
import com.bms.review.infrastructure.ReviewOpinionMapper;
import com.bms.review.infrastructure.ReviewOpinionRecord;
import com.bms.review.infrastructure.ReviewSubmissionRecord;
import com.bms.review.infrastructure.TaskCheckItemMapper;
import com.bms.task.domain.ReviewType;
import com.bms.task.domain.TaskStatus;
import com.bms.task.domain.TaskReviewerAssignment;
import com.bms.task.domain.TaskReviewerAssignmentCodec;
import com.bms.task.infrastructure.ReviewTaskMapper;
import com.bms.task.infrastructure.ReviewTaskRecord;
import com.bms.workflow.domain.WorkflowAction;
import com.bms.workflow.infrastructure.TaskFlowMapper;
import org.springframework.stereotype.Service;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * @author 王涛
 * @date 2026-09-15
 * @description 编排统一评审意见的提出、设计者答复、提出人确认和撤回，并将固定检查项不合格与互检额外意见纳入相同的可追溯闭环。
 */
@Service
public class OpinionApplicationService {
    @org.springframework.beans.factory.annotation.Autowired
    private com.bms.workflow.application.PcbBranchApplicationService branches;

    private final ReviewOpinionMapper opinionMapper;
    private final ReviewTaskMapper taskMapper;
    private final TaskCheckItemMapper taskCheckItemMapper;
    private final TaskProcessorAuthorizationService taskProcessorAuthorizationService;
    private final TaskFlowMapper flowMapper;
    private final UserCenterUserProfileClient userProfileClient;

    @Autowired
    public OpinionApplicationService(ReviewOpinionMapper opinionMapper, ReviewTaskMapper taskMapper, TaskCheckItemMapper taskCheckItemMapper,
                                     TaskProcessorAuthorizationService taskProcessorAuthorizationService, TaskFlowMapper flowMapper,
                                     UserCenterUserProfileClient userProfileClient) {
        this.opinionMapper = opinionMapper;
        this.taskMapper = taskMapper;
        this.taskCheckItemMapper = taskCheckItemMapper;
        this.taskProcessorAuthorizationService = taskProcessorAuthorizationService;
        this.flowMapper = flowMapper;
        this.userProfileClient = userProfileClient;
    }

    /**
     * @author 王涛
     * @date 2026-09-18
     * @description 意见按评审专业与产生方式分类，流程阶段由任务自动记录，不由前端指定。
     */
    @Transactional
    public OpinionView raise(RaiseOpinionCommand command, String operatorEmployeeNo, String operatorName) {
        taskMapper.lockById(command.taskId());
        ReviewTaskRecord task = requireOpenTask(command.taskId());
        taskProcessorAuthorizationService.requireCurrentTaskProcessor(command.taskId(), operatorEmployeeNo);
        requireReviewActor(task, command.reviewRole(), operatorEmployeeNo, false);
        if (command.opinionType() == null) throw new BusinessException(ErrorCode.VALIDATION_ERROR, "意见类型不能为空");
        if (command.opinionType() == OpinionType.MUTUAL_CHECK_ITEM) {
            var item = command.sourceItemId() == null ? null
                    : taskCheckItemMapper.findByTaskIdAndId(task.getId(), command.sourceItemId());
            if (item == null) throw new BusinessException(ErrorCode.RESOURCE_NOT_FOUND, "检查项不存在或不属于当前任务");
            if (item.getParentId() == null || taskCheckItemMapper.hasChildren(task.getId(), item.getId()))
                throw new BusinessException(ErrorCode.VALIDATION_ERROR, "意见必须关联具体检查项，不能关联类别");
            if (item.getReviewRole() != null && item.getReviewRole() != command.reviewRole())
                throw new BusinessException(ErrorCode.VALIDATION_ERROR, "意见专业与关联检查单不一致");
            if ("EXPERT_REVIEW".equals(item.getCheckScene())) {
                TaskStatus expectedStage = task.workflowReviewType() == ReviewType.PCB ? TaskStatus.PCB_EXPERT_REVIEWING : TaskStatus.SCHEMATIC_REVIEWING;
                if (!expectedStage.name().equals(task.getStatus()))
                    throw new BusinessException(ErrorCode.TASK_STATUS_CONFLICT, "当前阶段不能关联专家检查单");
                if (!operatorEmployeeNo.equals(item.getCheckerEmployeeNo()) || command.reviewRole() != item.getReviewRole())
                    throw new BusinessException(ErrorCode.FORBIDDEN, "只能关联本人当前评审角色的检查项");
            } else if (!"MAIN".equals(item.getCheckScene())) {
                branches.requireCheckWriter(task, item, operatorEmployeeNo);
                ReviewRole expected = "PROCESS_SELF".equals(item.getCheckScene()) ? ReviewRole.PROCESS_EXPERT : ReviewRole.STRUCTURE_EXPERT;
                if ("STRUCTURE_SELF".equals(item.getCheckScene()) || command.reviewRole() != expected)
                    throw new BusinessException(ErrorCode.VALIDATION_ERROR, "意见专业与检查单场景不一致");
            } else if (task.usesPcbBranches() && TaskStatus.PCB_PROCESS_STRUCTURE_REVIEWING.name().equals(task.getStatus())) {
                throw new BusinessException(ErrorCode.VALIDATION_ERROR, "工艺结构阶段须关联对应分支的检查项");
            }
        } else if (command.sourceItemId() != null) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "评审意见不关联检查项，请使用互检单意见类型");
        }
        ReviewOpinionRecord record = new ReviewOpinionRecord();
        record.setId(opinionMapper.nextOpinionId());
        record.setTaskId(command.taskId());
        record.setReviewRole(command.reviewRole());
        record.setOpinionType(command.opinionType());
        record.setReviewStage(TaskStatus.valueOf(task.getStatus()));
        record.setSourceItemId(command.sourceItemId());
        record.setSeverity(command.severity() == null ? OpinionSeverity.GENERAL : command.severity());
        record.setNoOpinion(false);
        requireComment(command.comment());
        String richText = command.richText() == null || command.richText().isBlank()
                ? command.comment() : command.richText();
        record.setComment(command.comment());
        record.setRichText(richText);
        record.setRaisedByEmployeeNo(operatorEmployeeNo);
        record.setRaisedByName(operatorName);
        record.setStatus(OpinionStatus.PENDING_REPLY.name());
        opinionMapper.deleteReviewerSubmission(command.taskId(), record.getReviewStage(), command.reviewRole(), operatorEmployeeNo);
        opinionMapper.insert(record);
        return toView(record);
    }

    /**
     * 评审人确认当前阶段的评审结果已经提交完毕。没有提出意见时保存一条无意见记录；
     * 已提出意见时，必须等本人该阶段的全部意见均确认通过或撤回，且没有草稿后才允许提交。
     */
    @Transactional
    public ReviewCompletionResult submitNoOpinion(long taskId, ReviewCompletionSource sourceType, String operatorEmployeeNo, String operatorName) {
        taskMapper.lockById(taskId);
        ReviewTaskRecord task = requireOpenTask(taskId);
        TaskStatus stage = TaskStatus.valueOf(task.getStatus());
        boolean available = sourceType != null && switch (sourceType) {
            case PCB_REVIEW -> task.workflowReviewType() == ReviewType.PCB && stage == TaskStatus.PCB_EXPERT_REVIEWING;
            case SCHEMATIC_REVIEW -> task.workflowReviewType() == ReviewType.SCHEMATIC
                    && (stage == TaskStatus.SCHEMATIC_REVIEWING || stage == TaskStatus.MUTUAL_CHECK_REVIEWING);
            case PCB_PROCESS_REVIEW, PCB_STRUCTURE_REVIEW -> task.workflowReviewType() == ReviewType.PCB
                    && stage == TaskStatus.PCB_PROCESS_STRUCTURE_REVIEWING;
            case MUTUAL_CHECK_ITEM, MUTUAL_EXTRA -> stage == TaskStatus.MUTUAL_CHECK_REVIEWING;
        };
        if (!available) throw new BusinessException(ErrorCode.TASK_STATUS_CONFLICT, "当前评审节点不支持确认提交");
        if (sourceType == ReviewCompletionSource.PCB_PROCESS_REVIEW || sourceType == ReviewCompletionSource.PCB_STRUCTURE_REVIEW) {
            ReviewRole role = sourceType == ReviewCompletionSource.PCB_PROCESS_REVIEW ? ReviewRole.PROCESS_EXPERT : ReviewRole.STRUCTURE_EXPERT;
            requireReviewActor(task, role, operatorEmployeeNo, false);
        }
        OpinionView view = submitNoOpinion(taskId, operatorEmployeeNo, operatorName);
        ReviewOpinionRecord record = opinionMapper.findById(view.id());
        ReviewCompletionSource responseSource = sourceType;
        if (!record.isNoOpinion() && view.opinionType() == OpinionType.MUTUAL_CHECK_ITEM) responseSource = ReviewCompletionSource.MUTUAL_CHECK_ITEM;
        else if (!record.isNoOpinion() && stage == TaskStatus.MUTUAL_CHECK_REVIEWING) responseSource = ReviewCompletionSource.MUTUAL_EXTRA;
        return new ReviewCompletionResult(view, responseSource);
    }

    @Transactional
    public OpinionView submitNoOpinion(long taskId, String operatorEmployeeNo, String operatorName) {
        taskMapper.lockById(taskId);
        ReviewTaskRecord task = requireOpenTask(taskId);
        taskProcessorAuthorizationService.requireCurrentTaskProcessor(taskId, operatorEmployeeNo);
        List<ReviewRole> roles = activeRolesForReviewer(task, operatorEmployeeNo);
        if (roles.size() != 1) {
            throw new BusinessException(ErrorCode.OPINION_STATUS_CONFLICT, "无法确定当前阶段的评审角色，请检查任务人员分配");
        }
        ReviewRole reviewRole = roles.get(0);
        requireReviewActor(task, reviewRole, operatorEmployeeNo, true);
        List<ReviewOpinionRecord> reviewerOpinions = opinionsRaisedByReviewer(task, reviewRole, operatorEmployeeNo);
        ReviewOpinionRecord previousNoOpinion = reviewerOpinions.stream()
                .filter(ReviewOpinionRecord::isNoOpinion).findFirst().orElse(null);
        if (opinionMapper.findSubmissionsByTaskId(taskId).stream().anyMatch(item -> item.matches(TaskStatus.valueOf(task.getStatus()), reviewRole, operatorEmployeeNo))) {
            throw new BusinessException(ErrorCode.OPINION_STATUS_CONFLICT, "当前评审阶段已确认提交");
        }

        List<ReviewOpinionRecord> actualOpinions = reviewerOpinions.stream()
                .filter(item -> !item.isNoOpinion())
                .toList();
        if (!actualOpinions.isEmpty()) {
            boolean allClosed = actualOpinions.stream()
                    .allMatch(item -> !item.isDraft() && isClosedPassedOpinion(item));
            if (!allClosed) {
                throw new BusinessException(ErrorCode.OPINION_STATUS_CONFLICT,
                        "仍存在未答复、未确认或未确认通过的评审意见，不能确认提交");
            }
            // 评审意见全部确认通过后，明确由本次确认提交操作结束该专家在当前阶段的待办。
            recordSubmissionAndReleaseReviewer(taskId, operatorEmployeeNo, reviewRole);
            return toView(actualOpinions.get(actualOpinions.size() - 1));
        }

        if (previousNoOpinion != null) {
            recordSubmissionAndReleaseReviewer(taskId, operatorEmployeeNo, reviewRole);
            return toView(previousNoOpinion);
        }

        // 没有提出具体意见时，保存无意见记录，保证该阶段的提交结果可审计、可追溯。
        ReviewOpinionRecord record = new ReviewOpinionRecord();
        record.setId(opinionMapper.nextOpinionId());
        record.setTaskId(taskId);
        record.setReviewRole(reviewRole);
        record.setOpinionType(OpinionType.REVIEW);
        record.setReviewStage(TaskStatus.valueOf(task.getStatus()));
        record.setSeverity(OpinionSeverity.GENERAL);
        record.setNoOpinion(true);
        record.setComment("无意见，确认提交");
        record.setRichText("无意见，确认提交");
        record.setRaisedByEmployeeNo(operatorEmployeeNo);
        record.setRaisedByName(operatorName);
        record.setStatus(OpinionStatus.CONFIRMED_PASS.name());
        opinionMapper.insert(record);
        recordSubmissionAndReleaseReviewer(taskId, operatorEmployeeNo, reviewRole);
        return toView(record);
    }

    /** 编辑仅限尚未被设计者答复的本人意见，防止改变已进入闭环的评审事实。 */
    @Transactional
    public OpinionView update(long opinionId, UpdateOpinionCommand command, String operatorEmployeeNo) {
        ReviewOpinionRecord opinion = requireOpinion(opinionId);
        requireOpenTask(opinion.getTaskId());
        requireOpinionOwner(opinion, operatorEmployeeNo, "编辑");
        requireNoDesignerReply(opinionId);
        requireComment(command.comment());
        String richText = requireComment(command.richText() == null ? command.comment() : command.richText());
        opinion.setSeverity(command.severity() == null ? opinion.getSeverity() : command.severity());
        opinion.setComment(command.comment());
        opinion.setRichText(richText);
        if (opinionMapper.updateUnrepliedOpinion(opinion) != 1) {
            // 数据库更新条件覆盖状态与答复历史；失败后再次读取答复历史，给调用方返回准确原因。
            requireNoDesignerReply(opinionId);
            throw new BusinessException(ErrorCode.OPINION_STATUS_CONFLICT, "当前意见状态不允许编辑，请刷新后重试");
        }
        return toView(opinion);
    }

    /** 删除仅限尚未被设计者答复的本人意见；流程审计记录会保留。 */
    @Transactional
    public void delete(long opinionId, String operatorEmployeeNo) {
        ReviewOpinionRecord opinion = requireOpinion(opinionId);
        requireOpenTask(opinion.getTaskId());
        requirePendingReplyOwner(opinion, operatorEmployeeNo, "删除");
        if (opinionMapper.deletePendingReply(opinionId) != 1) {
            throw new BusinessException(ErrorCode.OPINION_STATUS_CONFLICT, "意见已被答复，不能删除");
        }
    }

    @Transactional(isolation = org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public OpinionView reply(long opinionId, ReplyOpinionCommand command, String operatorEmployeeNo) {
        ReviewOpinionRecord opinion = lockOpinionForReply(opinionId);
        ReviewTaskRecord task = requireOpenTask(opinion.getTaskId());
        if (opinion.isDraft()) {
            throw new BusinessException(ErrorCode.OPINION_STATUS_CONFLICT, "互检单草稿尚未提交，不能答复");
        }
        if (!task.getDesignerEmployeeNo().equals(operatorEmployeeNo) && (!task.usesPcbBranches() || !branches.canReply(task, opinion, operatorEmployeeNo))) {
            throw new BusinessException(ErrorCode.FORBIDDEN, "只有任务设计者或当前结构互检阶段的结构工程师可以答复意见");
        }
        if (!OpinionStatus.PENDING_REPLY.name().equals(opinion.getStatus()) && !OpinionStatus.CONFIRMED_REJECTED.name().equals(opinion.getStatus())) {
            throw new BusinessException(ErrorCode.OPINION_STATUS_CONFLICT, "当前意见不允许答复");
        }
        OpinionReplyRecord reply = new OpinionReplyRecord();
        reply.setId(opinionMapper.nextReplyId());
        reply.setOpinionId(opinionId);
        reply.setReplyType(command.replyType().name());
        reply.setReason(command.reason());
        reply.setRepliedByEmployeeNo(operatorEmployeeNo);
        reply.setReplyNo(nextReplyNo(opinionId));
        opinionMapper.insertReply(reply);
        updateStatus(opinion, OpinionStatus.PENDING_CONFIRMATION);
        return toView(opinion);
    }

    @Transactional(isolation = org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public OpinionView confirm(long opinionId, ConfirmOpinionCommand command, String operatorEmployeeNo) {
        ReviewOpinionRecord opinion = lockOpinionForReply(opinionId);
        requireOpenTask(opinion.getTaskId());
        if (!opinion.getRaisedByEmployeeNo().equals(operatorEmployeeNo)) {
            throw new BusinessException(ErrorCode.FORBIDDEN, "只有意见提出人可以确认答复");
        }
        requireStatus(opinion, OpinionStatus.PENDING_CONFIRMATION, "当前意见不允许确认");
        OpinionReplyRecord reply = opinionMapper.findLatestReply(opinionId);
        if (reply == null) {
            throw new BusinessException(ErrorCode.OPINION_STATUS_CONFLICT, "意见不存在可确认的答复");
        }
        OpinionConfirmationRecord confirmation = new OpinionConfirmationRecord();
        confirmation.setId(opinionMapper.nextConfirmationId());
        confirmation.setOpinionId(opinionId);
        confirmation.setReplyId(reply.getId());
        confirmation.setPassed(command.passed());
        confirmation.setComment(command.comment());
        confirmation.setConfirmedByEmployeeNo(operatorEmployeeNo);
        opinionMapper.insertConfirmation(confirmation);
        updateStatus(opinion, command.passed() ? OpinionStatus.CONFIRMED_PASS : OpinionStatus.CONFIRMED_REJECTED);
        if (command.passed() && opinion.getOpinionType() == OpinionType.MUTUAL_CHECK_ITEM) {
            if (opinion.getSourceItemId() == null || taskCheckItemMapper.markConfirmedPass(opinion.getTaskId(), opinion.getSourceItemId()) != 1) {
                throw new BusinessException(ErrorCode.RESOURCE_NOT_FOUND, "意见对应的互检项不存在");
            }
        }
        return toView(opinion);
    }

    @Transactional
    public OpinionView withdraw(long opinionId, WithdrawOpinionCommand command, String operatorEmployeeNo) {
        ReviewOpinionRecord opinion = requireOpinion(opinionId);
        requireOpenTask(opinion.getTaskId());
        if (!opinion.getRaisedByEmployeeNo().equals(operatorEmployeeNo)) {
            throw new BusinessException(ErrorCode.FORBIDDEN, "只有意见提出人可以撤回");
        }
        if (OpinionStatus.CONFIRMED_PASS.name().equals(opinion.getStatus()) || OpinionStatus.WITHDRAWN.name().equals(opinion.getStatus())) {
            throw new BusinessException(ErrorCode.OPINION_STATUS_CONFLICT, "已关闭意见不能撤回");
        }
        if (command.reason() == null || command.reason().isBlank()) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "撤回原因不能为空");
        }
        updateStatus(opinion, OpinionStatus.WITHDRAWN);
        return toView(opinion);
    }

    public List<OpinionView> list(long taskId, OpinionSeverity severity, OpinionStatus status, ReviewRole reviewRole,
                                  OpinionType opinionType, String scene, String operatorEmployeeNo) {
        return listInStage(taskId, severity, status, reviewRole, opinionType, currentOpinionStage(requireTask(taskId)), scene, operatorEmployeeNo);
    }

    private List<OpinionView> listInStage(long taskId, OpinionSeverity severity, OpinionStatus status, ReviewRole reviewRole,
                                         OpinionType opinionType, TaskStatus reviewStage, String scene, String operatorEmployeeNo) {
        boolean reviewWorkspace = "REVIEW_WORKSPACE".equalsIgnoreCase(scene);
        List<ReviewOpinionRecord> records = opinionMapper.findByTaskId(taskId).stream()
                .filter(item -> !item.isNoOpinion() && !item.isDraft())
                .filter(item -> severity == null || severity == item.getSeverity())
                .filter(item -> status == null || status.name().equals(item.getStatus()))
                .filter(item -> reviewRole == null || reviewRole == item.getReviewRole())
                .filter(item -> opinionType == null || opinionType == item.getOpinionType())
                .filter(item -> reviewStage == null || reviewStage == item.getReviewStage())
                .filter(item -> !reviewWorkspace || operatorEmployeeNo.equals(item.getRaisedByEmployeeNo()))
                .sorted(java.util.Comparator.comparing(ReviewOpinionRecord::getCreatedAt, java.util.Comparator.nullsLast(java.util.Comparator.reverseOrder()))
                        .thenComparing(ReviewOpinionRecord::getId, java.util.Comparator.reverseOrder())).toList();
        Map<String, UserCenterUserProfileClient.UserProfile> profiles = userProfileClient.getByEmployeeNos(
                records.stream().map(ReviewOpinionRecord::getRaisedByEmployeeNo).toList());
        return records.stream().map(record -> toView(record, profileName(record.getRaisedByEmployeeNo(), profiles))).toList();
    }

    /** 列表按角色和类型独立筛选；只传角色可查看该专业全部意见，分页与总数使用相同条件。 */
    public OpinionPage listPage(long taskId, OpinionSeverity severity, OpinionStatus status, ReviewRole reviewRole,
                                OpinionType opinionType, String scene, Integer pageNum, Integer pageSize,
                                String operatorEmployeeNo) {
        int normalizedPageNum = pageNum == null ? 1 : pageNum;
        int normalizedPageSize = pageSize == null ? 20 : pageSize;
        if (normalizedPageNum < 1 || normalizedPageSize < 1 || normalizedPageSize > 100)
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "意见分页参数不合法");
        TaskStatus reviewStage = currentOpinionStage(requireTask(taskId));
        String raisedByEmployeeNo = "REVIEW_WORKSPACE".equalsIgnoreCase(scene) ? operatorEmployeeNo : null;
        String statusName = status == null ? null : status.name();
        long total = opinionMapper.countPage(taskId, severity, statusName, reviewRole, opinionType, reviewStage, raisedByEmployeeNo);
        long offset = (long) (normalizedPageNum - 1) * normalizedPageSize;
        List<ReviewOpinionRecord> records = total == 0 ? List.of()
                : opinionMapper.findPage(taskId, severity, statusName, reviewRole, opinionType, reviewStage,
                raisedByEmployeeNo, offset, normalizedPageSize);
        Map<String, UserCenterUserProfileClient.UserProfile> profiles = userProfileClient.getByEmployeeNos(
                records.stream().map(ReviewOpinionRecord::getRaisedByEmployeeNo).toList());
        return new OpinionPage(total, normalizedPageNum, normalizedPageSize,
                records.stream().map(record -> toView(record, profileName(record.getRaisedByEmployeeNo(), profiles))).toList());
    }

    public List<OpinionView> list(long taskId, String operatorEmployeeNo) {
        return list(taskId, null, null, null, null, "DESIGNER_REPLY", operatorEmployeeNo);
    }

    public OpinionSummary summary(long taskId, ReviewRole reviewRole, OpinionType opinionType) {
        ReviewTaskRecord task = requireTask(taskId);
        List<OpinionView> opinions = listInStage(taskId, null, null, reviewRole, opinionType, currentOpinionStage(task), "DESIGNER_REPLY", null);
        return new OpinionSummary(opinions.size(), count(opinions, OpinionStatus.PENDING_REPLY), count(opinions, OpinionStatus.PENDING_CONFIRMATION),
                count(opinions, OpinionStatus.CONFIRMED_PASS), count(opinions, OpinionStatus.CONFIRMED_REJECTED), count(opinions, OpinionStatus.WITHDRAWN),
                opinions.stream().filter(item -> item.status() == OpinionStatus.PENDING_CONFIRMATION || item.status() == OpinionStatus.CONFIRMED_REJECTED)
                        .map(item -> new OutstandingOpinionView(item.id(), item.comment(), item.raisedByEmployeeNo(), item.raisedByName(), item.status())).toList(),
                unsubmittedReviewers(task, reviewRole));
    }

    /** 阶段只取数据库任务状态；待分配、待结束及已关闭等状态展示全部阶段，避免详情意见消失。 */
    private TaskStatus currentOpinionStage(ReviewTaskRecord task) {
        TaskStatus status = TaskStatus.valueOf(task.getStatus());
        return switch (status) {
            case PCB_EXPERT_REVIEWING, SCHEMATIC_REVIEWING, PCB_PROCESS_STRUCTURE_REVIEWING, MUTUAL_CHECK_REVIEWING -> status;
            default -> null;
        };
    }

    private void requireReviewActor(ReviewTaskRecord task, ReviewRole role, String operator, boolean completion) {
        if (role == null) throw new BusinessException(ErrorCode.VALIDATION_ERROR, "评审角色不能为空");
        if (task.usesPcbBranches() && TaskStatus.PCB_PROCESS_STRUCTURE_REVIEWING.name().equals(task.getStatus())) {
            branches.requireReviewActor(task, role, operator, completion);
            return;
        }
        if (!activeRolesForReviewer(task, operator).contains(role))
            throw new BusinessException(ErrorCode.FORBIDDEN, "当前人员未被分配该专业在当前阶段的评审任务");
    }

    private List<ReviewOpinionRecord> opinionsRaisedByReviewer(ReviewTaskRecord task, ReviewRole role, String reviewer) {
        return opinionMapper.findByTaskId(task.getId()).stream()
                .filter(item -> reviewer.equals(item.getRaisedByEmployeeNo()) && role == item.getReviewRole()
                        && TaskStatus.valueOf(task.getStatus()) == item.getReviewStage()).toList();
    }

    /** 完成按阶段和角色记录，类型筛选只影响意见统计，不拆分完成次数。 */
    private List<OutstandingReviewerView> unsubmittedReviewers(ReviewTaskRecord task, ReviewRole role) {
        TaskStatus currentStage = TaskStatus.valueOf(task.getStatus());
        java.util.Set<String> reviewers = new java.util.LinkedHashSet<>();
        TaskReviewerAssignmentCodec.decode(task.getReviewerAssignments()).forEach(a -> reviewers.addAll(a.reviewerEmployeeNos()));
        if (task.getExpertLeaderEmployeeNo() != null) reviewers.add(task.getExpertLeaderEmployeeNo());
        reviewers.addAll(TaskReviewerAssignmentCodec.decodeReviewerEmployeeNos(task.getAssignedReviewerEmployeeNos()));
        reviewers.addAll(TaskReviewerAssignmentCodec.decodeReviewerEmployeeNos(task.getMutualCheckReviewerEmployeeNos()));
        if (task.usesPcbBranches() && currentStage == TaskStatus.PCB_PROCESS_STRUCTURE_REVIEWING)
            reviewers.addAll(branches.requiredReviewers(task, ReviewRole.STRUCTURE_EXPERT));
        List<AssignedReviewer> assignments = reviewers.stream().flatMap(reviewer -> activeRolesForReviewer(task, reviewer).stream()
                .filter(r -> role == null || r == role).map(r -> new AssignedReviewer(r, reviewer))).distinct().toList();
        var submissions = opinionMapper.findSubmissionsByTaskId(task.getId());
        var profiles = userProfileClient.getByEmployeeNos(assignments.stream().map(AssignedReviewer::reviewerEmployeeNo).toList());
        return assignments.stream().filter(a -> submissions.stream().noneMatch(s -> s.matches(currentStage, a.role(), a.reviewerEmployeeNo())))
                .map(a -> new OutstandingReviewerView(a.reviewerEmployeeNo(), profileName(a.reviewerEmployeeNo(), profiles), a.role().name(), "PENDING")).toList();
    }

    private record AssignedReviewer(ReviewRole role, String reviewerEmployeeNo) { }

    private ReviewTaskRecord requireOpenTask(long taskId) {
        ReviewTaskRecord task = requireTask(taskId);
        if (TaskStatus.isClosed(task.getStatus()) || TaskStatus.PENDING_INITIATION.name().equals(task.getStatus())) {
            throw new BusinessException(ErrorCode.TASK_STATUS_CONFLICT, "当前任务状态不允许修改意见");
        }
        return task;
    }

    private ReviewTaskRecord requireTask(long taskId) {
        ReviewTaskRecord task = taskMapper.findById(taskId);
        if (task == null) {
            throw new BusinessException(ErrorCode.RESOURCE_NOT_FOUND, "评审任务不存在");
        }
        return task;
    }

    private ReviewOpinionRecord requireOpinion(long opinionId) {
        ReviewOpinionRecord opinion = opinionMapper.findById(opinionId);
        if (opinion == null) {
            throw new BusinessException(ErrorCode.RESOURCE_NOT_FOUND, "评审意见不存在");
        }
        return opinion;
    }

    private ReviewOpinionRecord lockOpinionForReply(long opinionId) {
        // 与流程推进统一锁顺序：任务在前、意见在后。锁前查询仅用于定位所属任务。
        taskMapper.lockById(requireOpinion(opinionId).getTaskId());
        ReviewOpinionRecord opinion = opinionMapper.findByIdForUpdate(opinionId);
        if (opinion == null) throw new BusinessException(ErrorCode.RESOURCE_NOT_FOUND, "评审意见不存在");
        return opinion;
    }

    private void requirePendingReplyOwner(ReviewOpinionRecord opinion, String operatorEmployeeNo, String action) {
        requireOpinionOwner(opinion, operatorEmployeeNo, action);
        if (!OpinionStatus.PENDING_REPLY.name().equals(opinion.getStatus())) {
            throw new BusinessException(ErrorCode.OPINION_STATUS_CONFLICT, "意见已被答复，不能" + action);
        }
    }

    private void requireOpinionOwner(ReviewOpinionRecord opinion, String operatorEmployeeNo, String action) {
        if (!opinion.getRaisedByEmployeeNo().equals(operatorEmployeeNo)) {
            throw new BusinessException(ErrorCode.FORBIDDEN, "只有意见提出人可以" + action + "意见");
        }
    }

    /** 编辑权限依据“是否存在设计者答复”判断，不能把当前状态误当成答复历史。 */
    private void requireNoDesignerReply(long opinionId) {
        if (opinionMapper.existsReply(opinionId)) {
            throw new BusinessException(ErrorCode.OPINION_STATUS_CONFLICT, "意见已被答复，不能编辑");
        }
    }

    private void updateStatus(ReviewOpinionRecord opinion, OpinionStatus status) {
        opinion.setStatus(status.name());
        if (opinionMapper.updateStatus(opinion) != 1) {
            throw new BusinessException(ErrorCode.RESOURCE_NOT_FOUND, "评审意见不存在");
        }
    }

    /** 记录当前阶段的评审完成状态，并释放专家待办或推进对应分支。 */
    private void recordSubmissionAndReleaseReviewer(long taskId, String reviewer, ReviewRole role) {
        ReviewTaskRecord task = requireTask(taskId);
        TaskStatus stage = TaskStatus.valueOf(task.getStatus());
        opinionMapper.insertSubmission(taskId, stage, role, reviewer);
        if (task.usesPcbBranches() && stage == TaskStatus.PCB_PROCESS_STRUCTURE_REVIEWING) {
            branches.afterReviewCompleted(task, role, reviewer);
            return;
        }
        var active = new java.util.LinkedHashSet<>(TaskReviewerAssignmentCodec.decodeReviewerEmployeeNos(task.getAssignedReviewerEmployeeNos()));
        if (!active.remove(reviewer)) return;
        task.setAssignedReviewerEmployeeNos(TaskReviewerAssignmentCodec.encodeReviewerEmployeeNos(active));
        if (taskMapper.updateAssignedReviewerEmployeeNos(task) != 1) throw new BusinessException(ErrorCode.RESOURCE_NOT_FOUND, "任务不存在");
    }

    private List<ReviewRole> activeRolesForReviewer(ReviewTaskRecord task, String reviewer) {
        TaskStatus stage = TaskStatus.valueOf(task.getStatus());
        if (stage == TaskStatus.PCB_EXPERT_REVIEWING || stage == TaskStatus.SCHEMATIC_REVIEWING)
            return com.bms.review.domain.ExpertReviewAssignments.roles(task, reviewer);
        if (stage == TaskStatus.MUTUAL_CHECK_REVIEWING) {
            var reviewers = TaskReviewerAssignmentCodec.decodeReviewerEmployeeNos(task.getMutualCheckReviewerEmployeeNos());
            if (reviewers.isEmpty()) reviewers = TaskReviewerAssignmentCodec.decodeReviewerEmployeeNos(task.getAssignedReviewerEmployeeNos());
            return reviewers.contains(reviewer) ? List.of(task.workflowReviewType() == ReviewType.PCB ? ReviewRole.PCB_EXPERT : ReviewRole.HARDWARE_EXPERT) : List.of();
        }
        if (task.usesPcbBranches() && stage == TaskStatus.PCB_PROCESS_STRUCTURE_REVIEWING) {
            return List.of(ReviewRole.PROCESS_EXPERT, ReviewRole.STRUCTURE_EXPERT).stream()
                    .filter(r -> branches.requiredReviewers(task, r).contains(reviewer)).toList();
        }
        List<ReviewRole> stageRoles = switch (stage) {
            case PCB_PROCESS_STRUCTURE_REVIEWING -> List.of(ReviewRole.PROCESS_EXPERT, ReviewRole.STRUCTURE_EXPERT).stream()
                    .filter(r -> hasStarted(task.getId(), r == ReviewRole.PROCESS_EXPERT ? WorkflowAction.START_PCB_PROCESS_REVIEW : WorkflowAction.START_PCB_STRUCTURE_REVIEW)).toList();
            default -> List.of();
        };
        var assignments = TaskReviewerAssignmentCodec.decode(task.getReviewerAssignments());
        if (!assignments.isEmpty()) return assignments.stream().filter(a -> a.reviewerEmployeeNos().contains(reviewer))
                .map(TaskReviewerAssignment::reviewRole).filter(stageRoles::contains).distinct().toList();
        if (!reviewer.equals(task.getExpertLeaderEmployeeNo())
                && !TaskReviewerAssignmentCodec.decodeReviewerEmployeeNos(task.getAssignedReviewerEmployeeNos()).contains(reviewer)) return List.of();
        String configured = task.getReviewRoles();
        if (configured != null && !configured.isBlank()) return stageRoles.stream()
                .filter(r -> java.util.Arrays.stream(configured.split(",")).anyMatch(v -> v.trim().equals(r.name()))).toList();
        return stageRoles;
    }

    private boolean hasStarted(long taskId, WorkflowAction action) {
        List<com.bms.workflow.infrastructure.TaskFlowRecord> records = flowMapper.findByTaskId(taskId);
        return (records == null ? List.<com.bms.workflow.infrastructure.TaskFlowRecord>of() : records).stream()
                .anyMatch(record -> action.name().equals(record.getAction())
                        || (action == WorkflowAction.START_PCB_PROCESS_REVIEW || action == WorkflowAction.START_PCB_STRUCTURE_REVIEW)
                        && WorkflowAction.START_PCB_PROCESS_STRUCTURE_REVIEW.name().equals(record.getAction()));
    }

    private boolean isClosedPassedOpinion(ReviewOpinionRecord opinion) {
        return OpinionStatus.CONFIRMED_PASS.name().equals(opinion.getStatus())
                || OpinionStatus.WITHDRAWN.name().equals(opinion.getStatus());
    }

    private int nextReplyNo(long opinionId) {
        OpinionReplyRecord reply = opinionMapper.findLatestReply(opinionId);
        return reply == null ? 1 : reply.getReplyNo() + 1;
    }

    private void requireStatus(ReviewOpinionRecord opinion, OpinionStatus status, String message) {
        if (!status.name().equals(opinion.getStatus())) {
            throw new BusinessException(ErrorCode.OPINION_STATUS_CONFLICT, message);
        }
    }

    private String requireComment(String comment) {
        if (comment == null || comment.isBlank()) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "意见内容不能为空");
        }
        return comment;
    }

    private int count(List<OpinionView> opinions, OpinionStatus status) {
        return (int) opinions.stream().filter(opinion -> opinion.status() == status).count();
    }

    private OpinionView toView(ReviewOpinionRecord record) {
        return toView(record, profileName(record.getRaisedByEmployeeNo()));
    }

    private OpinionView toView(ReviewOpinionRecord record, String raisedByName) {
        List<OpinionReplyRecord> replies = opinionMapper.findRepliesByOpinionId(record.getId());
        List<OpinionConfirmationRecord> confirmations = opinionMapper.findConfirmationsByOpinionId(record.getId());
        Map<Long, OpinionConfirmationRecord> confirmationByReplyId = (confirmations == null ? List.<OpinionConfirmationRecord>of() : confirmations).stream()
                .filter(item -> item.getReplyId() != null)
                .collect(Collectors.toMap(OpinionConfirmationRecord::getReplyId, Function.identity(),
                        (left, right) -> left.getId() >= right.getId() ? left : right));
        List<ReplyView> replyViews = (replies == null ? List.<OpinionReplyRecord>of() : replies).stream()
                .map(reply -> ReplyView.from(reply, confirmationByReplyId.get(reply.getId())))
                .toList();
        return OpinionView.from(record, raisedByName, replyViews);
    }

    private String profileName(String employeeNo) {
        return userProfileClient.getByEmployeeNo(employeeNo).displayName();
    }

    private String profileName(String employeeNo, Map<String, UserCenterUserProfileClient.UserProfile> profiles) {
        UserCenterUserProfileClient.UserProfile profile = profiles.get(employeeNo);
        return profile == null ? employeeNo : profile.displayName();
    }

    public record RaiseOpinionCommand(long taskId, ReviewRole reviewRole, OpinionType opinionType, Long sourceItemId,
                                      String comment, String richText, OpinionSeverity severity) { }
    public record UpdateOpinionCommand(String comment, String richText, OpinionSeverity severity) { }
    public record ReplyOpinionCommand(ReplyType replyType, String reason) {
        public ReplyOpinionCommand(ReplyType replyType, String reason, Long ignoredFileVersionId) {
            this(replyType, reason);
        }
    }
    public record ReviewCompletionResult(OpinionView opinion, ReviewCompletionSource sourceType) { }

    public record ConfirmOpinionCommand(boolean passed, String comment) {
    }
    public record WithdrawOpinionCommand(String reason) {
    }
    @Schema(description = "一条评审意见及全部答复、确认记录；专业与意见类型为独立维度")
    public record OpinionView(Long id, Long taskId,
                              @Schema(description = "意见专业：EMC、硬件、结构、工艺、PCB，对应 ReviewRole 五个值") ReviewRole reviewRole,
                              @Schema(description = "REVIEW 评审意见（含额外意见）；MUTUAL_CHECK_ITEM 互检单意见") OpinionType opinionType,
                              @Schema(description = "意见产生时的流程阶段，由后端记录，与意见分类独立") TaskStatus reviewStage,
                              @Schema(description = "互检单意见关联的任务检查项实例 ID；评审意见为空") Long sourceItemId, String comment, String richText,
                              String raisedByEmployeeNo, String raisedByName, OpinionSeverity severity, java.time.LocalDateTime createdAt,
                              OpinionStatus status, List<ReplyView> replies) {
        static OpinionView from(ReviewOpinionRecord record, String raisedByName, List<ReplyView> replies) {
            return new OpinionView(record.getId(), record.getTaskId(), record.getReviewRole(), record.getOpinionType(), record.getReviewStage(), record.getSourceItemId(),
                    record.getComment(), record.getRichText(), record.getRaisedByEmployeeNo(), raisedByName, record.getSeverity(), record.getCreatedAt(),
                    OpinionStatus.valueOf(record.getStatus()), replies);
        }
    }

    /** 意见列表分页结果，items 中每项均包含全部答复及其对应确认记录。 */
    /** 分页响应字段与前端约定为 pageNum、pageSize、total。 */
    public record OpinionPage(long total, int pageNum, int pageSize, List<OpinionView> items) {
        public OpinionPage {
            items = List.copyOf(items);
        }
    }

    /** 一轮设计者答复及其唯一对应的专家确认意见；未确认时 confirmation 为 null。 */
    public record ReplyView(Long id, Integer replyNo, ReplyType replyType, String reason, String repliedByEmployeeNo,
                            java.time.LocalDateTime repliedAt, ConfirmationView confirmation) {
        static ReplyView from(OpinionReplyRecord reply, OpinionConfirmationRecord confirmation) {
            return new ReplyView(reply.getId(), reply.getReplyNo(), ReplyType.valueOf(reply.getReplyType()), reply.getReason(),
                    reply.getRepliedByEmployeeNo(), reply.getCreatedAt(), ConfirmationView.from(confirmation));
        }
    }

    /** 一条确认意见仅归属一轮答复，通过 replyId 与设计者答复一一关联。 */
    public record ConfirmationView(Long id, Boolean passed, String comment, String confirmedByEmployeeNo,
                                   java.time.LocalDateTime confirmedAt) {
        static ConfirmationView from(OpinionConfirmationRecord confirmation) {
            return confirmation == null ? null : new ConfirmationView(confirmation.getId(), confirmation.getPassed(), confirmation.getComment(),
                    confirmation.getConfirmedByEmployeeNo(), confirmation.getCreatedAt());
        }
    }

    public record OpinionSummary(int total, int pendingReply, int pendingConfirmation, int confirmedPass, int confirmedRejected, int withdrawn,
                                 List<OutstandingOpinionView> unconfirmedOpinions, List<OutstandingReviewerView> unsubmittedReviewers) {
    }
    public record OutstandingOpinionView(Long opinionId, String comment, String expertEmployeeNo, String expertName, OpinionStatus status) { }
    public record OutstandingReviewerView(String reviewerEmployeeNo, String reviewerName, String reviewRole, String processStatus) { }

}
