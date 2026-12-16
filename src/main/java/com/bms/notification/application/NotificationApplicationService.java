package com.bms.notification.application;

import com.bms.notification.domain.NotificationDeliveryStatus;
import com.bms.notification.domain.MailMessage;
import com.bms.notification.infrastructure.NotificationSendRecord;
import com.bms.notification.infrastructure.NotificationSendRecordMapper;
import com.bms.notification.infrastructure.OutboxEventEntity;
import com.bms.notification.infrastructure.OutboxEventMapper;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;

import java.util.List;
import java.util.stream.Collectors;

/**
 * @author 王涛
 * @date 2026-09-18
 * @description 消费业务 Outbox 事件并通过邮件网关投递，记录每次成功或失败尝试；每条事件独立认领和更新，单条异常不会中断其他事件。
 */
@Service
public class NotificationApplicationService {
    private static final Logger log = LoggerFactory.getLogger(NotificationApplicationService.class);

    private final OutboxEventMapper outboxEventMapper;
    private final NotificationSendRecordMapper sendRecordMapper;
    private final MailGateway mailGateway;
    private final ObjectMapper objectMapper;
    private final MailTemplateService mailTemplates;
    private final boolean mailEnabled;

    public NotificationApplicationService(OutboxEventMapper outboxEventMapper, NotificationSendRecordMapper sendRecordMapper,
                                          MailGateway mailGateway, ObjectMapper objectMapper,
                                          MailTemplateService mailTemplates,
                                          @Value("${review-mail.enabled:true}") boolean mailEnabled) {
        this.outboxEventMapper = outboxEventMapper;
        this.sendRecordMapper = sendRecordMapper;
        this.mailGateway = mailGateway;
        this.objectMapper = objectMapper;
        this.mailTemplates = mailTemplates;
        this.mailEnabled = mailEnabled;
    }

    public DispatchResult dispatch(int limit, int maxRetries) {
        int success = 0;
        int failed = 0;
        for (OutboxEventEntity event : outboxEventMapper.findDispatchable(normalizeLimit(limit), normalizeRetries(maxRetries), mailEnabled)) {
            if (dispatchOne(event)) {
                success++;
            } else {
                failed++;
            }
        }
        return new DispatchResult(success, failed);
    }

    private boolean dispatchOne(OutboxEventEntity event) {
        if (outboxEventMapper.claimForDispatch(event.getId(), event.getRetryCount()) != 1) {
            return true;
        }
        // 只有明确组装完成的 REVIEW_MAIL 事件才调用邮件网关。任务状态、意见等普通领域事件
        // 仍可保留在 Outbox 供其他订阅方使用，但不能被误投递成一封通用邮件。
        if (!ReviewMailNotificationApplicationService.REVIEW_MAIL_EVENT.equals(event.getEventType())) {
            outboxEventMapper.markPublished(event.getId());
            return true;
        }
        MailMessage message = null;
        try {
            message = parseMail(event.getPayload());
            mailGateway.send(message);
            appendSendRecord(event, message, NotificationDeliveryStatus.SUCCESS.name(), null);
            outboxEventMapper.markPublished(event.getId());
            return true;
        } catch (RuntimeException exception) {
            // 发送失败、载荷解析失败和失败日志写入失败均不能中断后续事件消费；Outbox 状态必须尽力回到可重试状态。
            recordFailure(event, message, exception);
            try {
                reschedule(event, message, exception);
            } catch (RuntimeException stateException) {
                // 状态更新失败时保留完整日志，下一次调度会通过监控发现 PROCESSING 状态的异常事件。
                log.error("更新邮件 Outbox 失败状态失败：eventId={}", event.getId(), stateException);
            }
            return false;
        }
    }

    private void reschedule(OutboxEventEntity event, MailMessage message, RuntimeException failure) {
        if (failure instanceof MailGateway.MessageTooLargeException && message != null
                && !message.attachments().isEmpty() && event.getAggregateId() != null) {
            try {
                String content = message.content() + "\n\n"
                        + mailTemplates.renderAttachmentDownloads(event.getAggregateId(), message.attachments());
                var downloadMail = new MailMessage(message.notificationType(), message.subject(), content,
                        message.recipients(), message.carbonCopies(), List.of());
                if (outboxEventMapper.queueDownloadRetry(event.getId(), objectMapper.writeValueAsString(downloadMail)) == 1) {
                    log.info("邮件附件超限，下次从任务详情下载：eventId={}", event.getId());
                    return;
                }
            } catch (JsonProcessingException exception) {
                log.error("生成邮件附件下载载荷失败：eventId={}", event.getId(), exception);
            }
        }
        outboxEventMapper.markFailed(event.getId());
    }

    /** 本地环境每五秒消费一次已提交的邮件 Outbox；生产可通过配置调整频率或替换为消息队列消费者。 */
    @Scheduled(fixedDelayString = "${notification.dispatch.fixed-delay-ms:5000}",
            initialDelayString = "${notification.dispatch.initial-delay-ms:0}")
    public void dispatchPending() {
        dispatch(20, 3);
    }

    private void recordFailure(OutboxEventEntity event, MailMessage message, RuntimeException exception) {
        try {
            appendSendRecord(event, message, NotificationDeliveryStatus.FAILED.name(), exception.getMessage());
        } catch (RuntimeException recordException) {
            log.error("记录邮件失败尝试失败：eventId={}, 原始错误={}", event.getId(), exception.getMessage(), recordException);
        }
        log.error("邮件投递失败：eventId={}, retryCount={}, eventType={}",
                event.getId(), event.getRetryCount(), event.getEventType(), exception);
    }

    private MailMessage parseMail(String payload) {
        try {
            return objectMapper.readValue(payload, MailMessage.class);
        } catch (JsonProcessingException exception) {
            throw new IllegalArgumentException("邮件通知载荷格式错误", exception);
        }
    }

    private String recipients(MailMessage message) {
        return message.recipients().stream().map(MailMessage.MailRecipient::email)
                .filter(email -> email != null && !email.isBlank()).collect(Collectors.joining(","));
    }

    private void appendSendRecord(OutboxEventEntity event, MailMessage message, String status, String failureReason) {
        String eventType = message == null ? event.getEventType() : message.notificationType();
        String recipient = message == null ? "" : recipients(message);
        String carbonCopies = message == null ? "" : message.carbonCopies().stream().map(MailMessage.MailRecipient::email)
                .filter(email -> email != null && !email.isBlank()).collect(Collectors.joining(","));
        String attachments = message == null ? "" : message.attachments().stream()
                .map(MailMessage.MailAttachment::fileName)
                .filter(fileName -> fileName != null && !fileName.isBlank())
                .collect(Collectors.joining(","));
        String subject = message == null ? "" : message.subject();
        sendRecordMapper.insert(new NotificationSendRecord(event.getId(), event.getAggregateId(), eventType, recipient,
                carbonCopies, attachments, subject, eventType, status, failureReason, null));
    }

    private int normalizeLimit(int limit) { return limit < 1 ? 20 : Math.min(limit, 100); }
    private int normalizeRetries(int maxRetries) { return maxRetries < 1 ? 3 : Math.min(maxRetries, 10); }

    public record DispatchResult(int successCount, int failedCount) {
    }
}
