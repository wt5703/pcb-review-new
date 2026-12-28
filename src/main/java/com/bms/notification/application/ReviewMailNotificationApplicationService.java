package com.bms.notification.application;

import com.bms.file.domain.FileCategory;
import com.bms.file.infrastructure.ReviewFileMapper;
import com.bms.file.infrastructure.ReviewFileRecord;
import com.bms.identity.domain.SystemRole;
import com.bms.notification.domain.MailMessage;
import com.bms.notification.infrastructure.OutboxEventMapper;
import com.bms.notification.infrastructure.OutboxEventRecord;
import com.bms.review.domain.ReviewRole;
import com.bms.review.infrastructure.ReviewerWhitelistMapper;
import com.bms.review.infrastructure.ReviewerWhitelistRecord;
import com.bms.task.domain.ReviewTask;
import com.bms.task.domain.ReviewType;
import com.bms.task.domain.TaskReviewOptions;
import com.bms.task.domain.TaskReviewerAssignment;
import com.bms.task.infrastructure.TaskReviewerAssignmentCodec;
import com.bms.task.infrastructure.ReviewTaskRecord;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.beans.factory.annotation.Value;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
import java.util.stream.Collectors;

/**
 * @author 王涛
 * @date 2026-09-28
 * @description 根据任务真实分配人员组装评审邮件，并将待发送邮件写入 Outbox。此类不直接投递邮件，邮件异常不会影响任务主流程。
 */
@Service
public class ReviewMailNotificationApplicationService {
    public static final String REVIEW_MAIL_EVENT = "REVIEW_MAIL";
    private static final String HARDWARE_DEPARTMENT = "BMS硬件开发部";
    private static final Logger log = LoggerFactory.getLogger(ReviewMailNotificationApplicationService.class);

    private final OutboxEventMapper outboxEventMapper;
    private final ReviewFileMapper fileMapper;
    private final ReviewerWhitelistMapper whitelistMapper;
    private final ObjectMapper objectMapper;
    private final MailTemplateService mailTemplateService;
    private final boolean mailEnabled;

    public ReviewMailNotificationApplicationService(OutboxEventMapper outboxEventMapper, ReviewFileMapper fileMapper,
                                                    ReviewerWhitelistMapper whitelistMapper, ObjectMapper objectMapper,
                                                    MailTemplateService mailTemplateService,
                                                    @Value("${review-mail.enabled:true}") boolean mailEnabled) {
        this.outboxEventMapper = outboxEventMapper;
        this.fileMapper = fileMapper;
        this.whitelistMapper = whitelistMapper;
        this.objectMapper = objectMapper;
        this.mailTemplateService = mailTemplateService;
        this.mailEnabled = mailEnabled;
    }

    /** 任务提交后通知 PCB 首阶段实际分配的 PCB/EMC 专家；原理图任务通知其硬件部开发经理。 */
    public void enqueueTaskCreated(ReviewTask task) {
        if (!mailEnabled) return;
        List<TaskReviewerAssignment> assignments = assignments(task.reviewerAssignments(), task.expertLeaderEmployeeNo(), task.reviewRoles());
        if (task.workflowReviewType() == ReviewType.PCB) {
            List<TaskReviewerAssignment> receivers = filter(assignments,
                    assignment -> isPcbInitialReviewRole(assignment.reviewRole()));
            enqueue(reviewRoles(task.reviewRoles(), task.reviewerAssignments()), task.id(), ReviewMailType.PCB_TASK_CREATED, task.taskName(), task.reviewOptions(), recipients(receivers),
                    initialAttachments(task.initialFileIds(), FileCategory.PCB), Map.of("projectName", task.projectName()));
            return;
        }
        enqueue(reviewRoles(task.reviewRoles(), task.reviewerAssignments()), task.id(), ReviewMailType.SCHEMATIC_TASK_CREATED, task.taskName(), task.reviewOptions(), systemRoleRecipients(SystemRole.HARDWARE_MANAGER.code()),
                initialAttachments(task.initialFileIds(), FileCategory.HARDWARE), Map.of("projectName", task.projectName()));
    }

    /**
     * 提交任务后使用已经持久化的角色—专家分配组装邮件，防止草稿编辑后的最新分配未被邮件通知读取。
     */
    public void enqueueTaskCreated(ReviewTaskRecord task) {
        enqueueTaskCreated(task, false);
    }

    public void enqueueTaskResubmitted(ReviewTaskRecord task) {
        enqueueTaskCreated(task, true);
    }

    private void enqueueTaskCreated(ReviewTaskRecord task, boolean resubmitted) {
        if (!mailEnabled) return;
        Map<String, String> variables = Map.of("projectName", task.getProjectName(), "resubmissionNotice", resubmitted
                ? "本任务已撤回并重新发起，专家分配已调整。请以本次通知及系统中的最新任务信息为准，重新开展评审。" : "");
        List<TaskReviewerAssignment> assignments = assignments(task);
        ReviewType reviewType = task.workflowReviewType();
        if (reviewType == ReviewType.PCB) {
            List<TaskReviewerAssignment> receivers = filter(assignments,
                    assignment -> isPcbInitialReviewRole(assignment.reviewRole()));
            enqueue(reviewRoles(parseRoles(task.getReviewRoles()), assignments(task)), task.getId(), ReviewMailType.PCB_TASK_CREATED, task.getTaskName(), task.reviewOptions(), recipients(receivers),
                    initialAttachments(parseInitialFileIds(task.getInitialFileIds()), FileCategory.PCB),
                    variables);
            return;
        }
        enqueue(reviewRoles(parseRoles(task.getReviewRoles()), assignments(task)), task.getId(), ReviewMailType.SCHEMATIC_TASK_CREATED, task.getTaskName(), task.reviewOptions(), systemRoleRecipients(SystemRole.HARDWARE_MANAGER.code()),
                initialAttachments(parseInitialFileIds(task.getInitialFileIds()), FileCategory.HARDWARE),
                variables);
    }

    /** PCB 设计者开启工艺和/或结构评审后，仅通知本次实际开启阶段的评审人员。 */
    public void enqueuePcbStageReview(ReviewTaskRecord task, Collection<FileCategory> requestedCategories) {
        if (!mailEnabled) return;
        List<ReviewRole> selectedRoles = parseRoles(task.getReviewRoles());
        List<FileCategory> categories = requestedCategories.stream()
                .filter(category -> category == FileCategory.PROCESS || category == FileCategory.STRUCTURE)
                .filter(category -> selectedRoles.contains(ReviewRole.valueOf(category.name())))
                .distinct().toList();
        if (categories.isEmpty()) {
            return;
        }
        boolean hasProcess = categories.contains(FileCategory.PROCESS);
        boolean hasStructure = categories.contains(FileCategory.STRUCTURE);
        List<TaskReviewerAssignment> receivers = filter(assignments(task), assignment -> (hasProcess && assignment.reviewRole() == ReviewRole.PROCESS)
                || (hasStructure && assignment.reviewRole() == ReviewRole.STRUCTURE));
        String reviewName = hasProcess && hasStructure ? "工艺评审与结构评审" : hasProcess ? "工艺评审" : "结构评审";
        enqueue(java.util.Set.copyOf(categories.stream().map(category -> ReviewRole.valueOf(category.name())).toList()), task.getId(), ReviewMailType.PCB_OPTIONAL_REVIEW, task.getTaskName(), task.reviewOptions(), recipients(receivers),
                latestAttachments(task.getId(), categories), Map.of("projectName", task.getProjectName(), "reviewName", reviewName));
    }

    /** 硬件部开发经理完成原理图硬件专家分配后，通知刚进入评审阶段的全部实际专家。 */
    public void enqueueSchematicReviewStarted(ReviewTaskRecord task) {
        if (!mailEnabled) return;
        List<TaskReviewerAssignment> receivers = filter(TaskReviewerAssignmentCodec.decode(task.getReviewerAssignments()), assignment ->
                assignment.reviewRole() == ReviewRole.HARDWARE || assignment.reviewRole() == ReviewRole.EMC);
        List<MailMessage.MailAttachment> attachments = latestAttachments(task.getId(), List.of(FileCategory.HARDWARE));
        if (attachments.isEmpty()) {
            attachments = initialAttachments(parseInitialFileIds(task.getInitialFileIds()), FileCategory.HARDWARE);
        }
        enqueue(reviewRoles(parseRoles(task.getReviewRoles()), assignments(task)), task.getId(), ReviewMailType.SCHEMATIC_TASK_CREATED, task.getTaskName(), task.reviewOptions(), recipients(receivers),
                attachments,
                Map.of("projectName", task.getProjectName()));
    }

    /** 任务结束后发送当前任务中实际分配人员所需的终版文件。 */
    public void enqueueTaskFinished(ReviewTaskRecord task) {
        if (!mailEnabled) return;
        ReviewType reviewType = task.workflowReviewType();
        if (reviewType == ReviewType.PCB) {
            List<TaskReviewerAssignment> hardwareReceivers = filter(assignments(task),
                    assignment -> isPcbInitialReviewRole(assignment.reviewRole()));
            enqueue(reviewRoles(parseRoles(task.getReviewRoles()), assignments(task)), task.getId(), ReviewMailType.PCB_TASK_FINISHED, task.getTaskName(), task.reviewOptions(), recipients(hardwareReceivers),
                    latestAttachments(task.getId(), List.of(FileCategory.PCB)), Map.of("projectName", task.getProjectName()));
            return;
        }
        var reviewers = new java.util.LinkedHashSet<>(TaskReviewerAssignmentCodec.decodeReviewerEmployeeNos(task.getMutualCheckReviewerEmployeeNos()));
        TaskReviewerAssignmentCodec.decode(task.getReviewerAssignments()).stream()
                .filter(assignment -> assignment.reviewRole() == ReviewRole.HARDWARE || assignment.reviewRole() == ReviewRole.EMC)
                .flatMap(assignment -> assignment.reviewerEmployeeNos().stream()).forEach(reviewers::add);
        enqueue(reviewRoles(parseRoles(task.getReviewRoles()), assignments(task)), task.getId(), ReviewMailType.SCHEMATIC_TASK_FINISHED,
                task.getTaskName(), task.reviewOptions(), List.copyOf(recipientsForEmployeeNos(List.copyOf(reviewers)).values()),
                latestAttachments(task.getId(), List.of(FileCategory.HARDWARE)), Map.of("projectName", task.getProjectName()));
    }

    /** 所有评审邮件的标题统一使用所属任务名称。 */
    private void enqueue(java.util.Set<ReviewRole> taskRoles, long taskId, ReviewMailType type, String taskName, TaskReviewOptions options, List<MailMessage.MailRecipient> recipients,
                         List<MailMessage.MailAttachment> attachments, Map<String, String> variables) {
        if (recipients.isEmpty()) {
            // 保留失败投递意图，由异步消费者写入失败记录；不能让已成功的任务创建或流程推进回滚。
            log.error("邮件收件人资料不完整：taskId={}, mailType={}，将记录为一次失败投递", taskId, type);
        }
        Map<String, String> templateVariables = new LinkedHashMap<>(variables);
        templateVariables.put("taskId", Long.toString(taskId));
        templateVariables.put("recipientNames", recipientNames(recipients));
        templateVariables.put("greeting", recipients.size() == 1 ? "您好" : "你们好");
        String content = mailTemplateService.render(type, templateVariables);
        MailMessage message = new MailMessage(type.name(), taskName, content, recipients, carbonCopies(type, taskRoles, options, recipients), attachments);
        enqueueMessage("REVIEW_TASK", taskId, message);
    }

    public void enqueueScrapMail(long taskId, MailMessage message) {
        if (mailEnabled) {
            enqueueMessage("PCB_SCRAP", taskId, message);
        }
    }

    private void enqueueMessage(String aggregateType, long taskId, MailMessage message) {
        final String payload;
        try {
            payload = objectMapper.writeValueAsString(message);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("邮件通知载荷序列化失败：taskId=" + taskId, exception);
        }
        // Outbox 是核心事务的一部分。写入失败必须让外层事务失败，不能让流程成功但邮件意图丢失。
        if (outboxEventMapper.insert(new OutboxEventRecord(REVIEW_MAIL_EVENT, aggregateType, taskId, payload, "PENDING")) != 1) {
            throw new IllegalStateException("邮件通知 Outbox 写入失败：taskId=" + taskId + ", mailType=" + message.notificationType());
        }
    }

    /**
     * 需要抄送的评审邮件查询白名单中 BMS 硬件开发部人员的邮箱。
     * 工艺结构开启邮件仅使用本次开启类别的手选抄送名单，并从抄送中排除实际收件人。
     */
    private List<MailMessage.MailRecipient> carbonCopies(ReviewMailType type, java.util.Set<ReviewRole> taskRoles, TaskReviewOptions options,
                                                       List<MailMessage.MailRecipient> recipients) {
        Map<String, MailMessage.MailRecipient> copies = new LinkedHashMap<>();
        if (type != ReviewMailType.PCB_OPTIONAL_REVIEW) {
            whitelistMapper.findActiveByDepartmentName(HARDWARE_DEPARTMENT).stream()
                .filter(person -> person.getEmail() != null && !person.getEmail().isBlank())
                .forEach(person -> copies.putIfAbsent(emailKey(person.getEmail()),
                        new MailMessage.MailRecipient(person.getDisplayName(), person.getEmail().trim())));
        }
        if (type != ReviewMailType.PCB_OPTIONAL_REVIEW && taskRoles.contains(ReviewRole.EMC)) {
            systemRoleRecipients("EMC-LEADER").forEach(person -> copies.putIfAbsent(emailKey(person.email()), person));
        }
        List<String> selected = type == ReviewMailType.PCB_OPTIONAL_REVIEW ? options.ccEmployeeNos(List.copyOf(taskRoles)) : List.of();
        if (!selected.isEmpty()) {
            whitelistMapper.findActiveByEmployeeNos(selected).stream()
                    .filter(person -> person.getEmail() != null && !person.getEmail().isBlank())
                    .forEach(person -> copies.putIfAbsent(emailKey(person.getEmail()),
                            new MailMessage.MailRecipient(person.getDisplayName(), person.getEmail().trim())));
        }
        recipients.forEach(recipient -> copies.remove(emailKey(recipient.email())));
        return List.copyOf(copies.values());
    }

    private List<MailMessage.MailRecipient> systemRoleRecipients(String role) {
        Map<String, MailMessage.MailRecipient> result = new LinkedHashMap<>();
        whitelistMapper.findActiveWithSystemRoles().stream()
                .filter(person -> person.getRoles() != null && java.util.Arrays.stream(person.getRoles().split(","))
                        .map(String::trim).anyMatch(role::equals))
                .forEach(person -> addRecipient(result, person));
        return List.copyOf(result.values());
    }

    private java.util.Set<ReviewRole> reviewRoles(List<ReviewRole> roles, List<TaskReviewerAssignment> assignments) {
        java.util.Set<ReviewRole> result = new java.util.LinkedHashSet<>();
        if (roles != null) result.addAll(roles);
        if (assignments != null) assignments.forEach(item -> result.add(item.reviewRole()));
        return result;
    }

    private List<TaskReviewerAssignment> assignments(ReviewTaskRecord task) {
        return assignments(TaskReviewerAssignmentCodec.decode(task.getReviewerAssignments()), task.getExpertLeaderEmployeeNo(), parseRoles(task.getReviewRoles()));
    }

    private List<TaskReviewerAssignment> assignments(List<TaskReviewerAssignment> assignments, String fallbackEmployeeNo, List<ReviewRole> roles) {
        if (assignments != null && !assignments.isEmpty()) {
            return assignments;
        }
        if (fallbackEmployeeNo == null || fallbackEmployeeNo.isBlank()) {
            return List.of();
        }
        ReviewRole fallbackRole = roles.isEmpty() ? ReviewRole.HARDWARE : roles.get(0);
        return List.of(new TaskReviewerAssignment(fallbackRole, List.of(fallbackEmployeeNo)));
    }

    private List<ReviewRole> parseRoles(String reviewRoles) {
        if (reviewRoles == null || reviewRoles.isBlank()) {
            return List.of();
        }
        return java.util.Arrays.stream(reviewRoles.split(","))
                .map(String::trim).filter(value -> !value.isBlank()).map(ReviewRole::valueOf).toList();
    }

    private List<TaskReviewerAssignment> filter(List<TaskReviewerAssignment> source, Predicate<TaskReviewerAssignment> predicate) {
        return source.stream().filter(predicate).toList();
    }

    /** PCB 现行首阶段使用 PCB、EMC 两类专家；HARDWARE_EXPERT 仅兼容历史任务。 */
    private boolean isPcbInitialReviewRole(ReviewRole role) {
        return role == ReviewRole.PCB || role == ReviewRole.EMC || role == ReviewRole.HARDWARE;
    }

    private List<Long> parseInitialFileIds(String initialFileIds) {
        if (initialFileIds == null || initialFileIds.isBlank()) {
            return List.of();
        }
        return java.util.Arrays.stream(initialFileIds.split(","))
                .map(String::trim)
                .filter(value -> !value.isBlank())
                .map(Long::valueOf)
                .toList();
    }

    private List<MailMessage.MailRecipient> recipients(List<TaskReviewerAssignment> assignments) {
        var employeeNos = assignments.stream().flatMap(item -> item.reviewerEmployeeNos().stream()).toList();
        return List.copyOf(recipientsForEmployeeNos(employeeNos).values());
    }

    private Map<String, MailMessage.MailRecipient> recipientsForEmployeeNos(List<String> employeeNos) {
        Map<String, MailMessage.MailRecipient> recipients = new LinkedHashMap<>();
        employeeNos.stream().distinct().forEach(employeeNo ->
                addRecipient(recipients, whitelistMapper.findActiveByEmployeeNo(employeeNo)));
        return recipients;
    }

    private void addRecipient(Map<String, MailMessage.MailRecipient> recipients, ReviewerWhitelistRecord person) {
        if (person != null && person.getEmail() != null && !person.getEmail().isBlank()) {
            recipients.putIfAbsent(emailKey(person.getEmail()), new MailMessage.MailRecipient(person.getDisplayName(), person.getEmail().trim()));
        }
    }

    private String recipientNames(List<MailMessage.MailRecipient> recipients) {
        String names = recipients.stream().map(MailMessage.MailRecipient::name)
                .filter(name -> name != null && !name.isBlank()).collect(Collectors.joining("、"));
        return names.isBlank() ? "各位专家" : names;
    }

    private List<MailMessage.MailAttachment> initialAttachments(List<Long> initialFileIds, FileCategory category) {
        return initialFileIds.stream().map(fileMapper::findById).filter(java.util.Objects::nonNull)
                .filter(file -> category.name().equals(file.getFileCategory())).map(this::toAttachment).toList();
    }

    private List<MailMessage.MailAttachment> latestAttachments(long taskId, Collection<FileCategory> categories) {
        Map<String, MailMessage.MailAttachment> attachments = new LinkedHashMap<>();
        categories.stream().flatMap(category -> fileMapper.findLatestByTaskIdAndCategory(taskId, category.name()).stream())
                .map(this::toAttachment).forEach(attachment -> attachments.putIfAbsent(attachment.fileId(), attachment));
        return List.copyOf(attachments.values());
    }

    private MailMessage.MailAttachment toAttachment(ReviewFileRecord file) {
        return new MailMessage.MailAttachment(file.getFileId(), file.getFileName(), file.getFileCategory(), file.getResourcePath());
    }

    private String emailKey(String email) { return email.trim().toLowerCase(java.util.Locale.ROOT); }

}
