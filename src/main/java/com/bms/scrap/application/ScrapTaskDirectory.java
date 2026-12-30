package com.bms.scrap.application;

import com.bms.common.BusinessException;
import com.bms.common.ErrorCode;
import com.bms.identity.domain.SystemRole;
import com.bms.notification.application.ReviewMailNotificationApplicationService;
import com.bms.notification.domain.MailMessage;
import com.bms.notification.domain.MailMessage.MailRecipient;
import com.bms.review.application.ReviewerWhitelistApplicationService;
import com.bms.review.domain.ReviewRole;
import com.bms.review.infrastructure.AssignableReviewerRecord;
import com.bms.review.infrastructure.ReviewerWhitelistMapper;
import com.bms.review.infrastructure.ReviewerWhitelistRecord;
import com.bms.scrap.domain.ScrapStatus;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** 从评审白名单解析报废流程的节点操作者及邮件收件人。 */
@Component
class ScrapTaskDirectory {
    private final ReviewerWhitelistMapper whitelistMapper;
    private final ReviewerWhitelistApplicationService whitelistService;
    private final ReviewMailNotificationApplicationService notification;

    ScrapTaskDirectory(ReviewerWhitelistMapper whitelistMapper, ReviewerWhitelistApplicationService whitelistService,
                       ReviewMailNotificationApplicationService notification) {
        this.whitelistMapper = whitelistMapper;
        this.whitelistService = whitelistService;
        this.notification = notification;
    }

    ReviewerWhitelistRecord requireCreatorRole(String employeeNo) {
        if (!hasRole(employeeNo, ReviewRole.PLANNING) && !hasRole(employeeNo, ReviewRole.RND)) {
            throw new BusinessException(ErrorCode.FORBIDDEN, "仅计划或研发角色可以创建报废任务");
        }
        return whitelistMapper.findActiveByEmployeeNo(employeeNo);
    }

    void requireOperator(ScrapStatus status, String creator, String employeeNo) {
        boolean allowed = switch (status) {
            case PENDING_INITIATION, CREATOR_CONFIRMING -> creator.equals(employeeNo);
            default -> canHandleRoleStage(status, employeeNo);
        };
        if (!allowed) {
            throw new BusinessException(ErrorCode.FORBIDDEN, "当前用户无权处理此报废节点");
        }
    }

    /** 与流程操作共用当前有效角色判断，每个请求计算一次，不按任务逐条查询角色。 */
    List<ScrapStatus> roleOperableStatuses(String employeeNo) {
        return java.util.Arrays.stream(ScrapStatus.values())
                .filter(status -> canHandleRoleStage(status, employeeNo)).toList();
    }

    private boolean canHandleRoleStage(ScrapStatus status, String employeeNo) {
        return switch (status) {
            case RND_REVIEWING -> hasRole(employeeNo, ReviewRole.RND);
            case HARDWARE_MANAGER_REVIEWING -> whitelistService.hasSystemRole(employeeNo, SystemRole.HARDWARE_MANAGER);
            case PROCESS_REVIEWING -> hasRole(employeeNo, ReviewRole.SCRAP_PROCESS);
            case WAREHOUSE_PROCESSING -> hasRole(employeeNo, ReviewRole.WAREHOUSE);
            default -> false;
        };
    }

    List<String> operators(ScrapStatus status, String creator) {
        return switch (status) {
            case PENDING_INITIATION, CREATOR_CONFIRMING -> List.of(creator);
            case RND_REVIEWING -> employeeNos(ReviewRole.RND);
            case HARDWARE_MANAGER_REVIEWING -> whitelistService.findSystemRoleEmployeeNos(SystemRole.HARDWARE_MANAGER);
            case PROCESS_REVIEWING -> employeeNos(ReviewRole.SCRAP_PROCESS);
            case WAREHOUSE_PROCESSING -> employeeNos(ReviewRole.WAREHOUSE);
            case FINISHED -> List.of();
        };
    }

    void notifyTransition(long taskId, String pcbName, String creator, ScrapStatus status,
                          List<String> nextOperators) {
        List<String> recipients = switch (status) {
            case WAREHOUSE_PROCESSING -> java.util.stream.Stream.concat(nextOperators.stream(),
                    employeeNos(ReviewRole.QUALITY).stream()).distinct().toList();
            case FINISHED -> List.of(creator);
            default -> nextOperators;
        };
        List<MailRecipient> to = mailRecipients(recipients);
        Set<String> toAddresses = to.stream().map(entry -> emailKey(entry.email()))
                .collect(java.util.stream.Collectors.toSet());
        List<MailRecipient> cc = status == ScrapStatus.FINISHED
                ? mailRecipients(whitelistService.findSystemRoleEmployeeNos(SystemRole.SCRAP_BUSINESS_LEADER)).stream()
                        .filter(entry -> !toAddresses.contains(emailKey(entry.email()))).toList()
                : List.of();
        String message = "报废任务 " + taskId + "（" + pcbName + "）"
                + "当前状态为" + status.displayName() + "。";
        notification.enqueueScrapMail(taskId, new MailMessage("PCB_SCRAP_" + status.name(),
                "PCB 报废任务 " + taskId + " " + status.displayName(), message, to, cc, List.of()));
    }

    private boolean hasRole(String employeeNo, ReviewRole role) {
        return whitelistMapper.findByRoleAndEmployeeNo(role.name(), employeeNo) != null;
    }

    private List<String> employeeNos(ReviewRole role) {
        return whitelistMapper.findAssignableUsersByRoles(List.of(role.name())).stream()
                .map(AssignableReviewerRecord::getEmployeeNo).distinct().toList();
    }

    private List<MailRecipient> mailRecipients(List<String> employeeNos) {
        if (employeeNos.isEmpty()) {
            return List.of();
        }
        var recipients = new LinkedHashMap<String, MailRecipient>();
        for (var person : whitelistMapper.findActiveByEmployeeNos(employeeNos)) {
            if (person.getEmail() != null && !person.getEmail().isBlank()) {
                String email = person.getEmail().trim();
                recipients.putIfAbsent(emailKey(email), new MailRecipient(person.getDisplayName(), email));
            }
        }
        return List.copyOf(recipients.values());
    }

    private static String emailKey(String email) {
        return email.toLowerCase(Locale.ROOT);
    }
}
