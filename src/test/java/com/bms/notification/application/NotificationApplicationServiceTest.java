package com.bms.notification.application;

import com.bms.notification.infrastructure.NotificationSendRecord;
import com.bms.notification.infrastructure.NotificationSendRecordMapper;
import com.bms.notification.infrastructure.OutboxEventEntity;
import com.bms.notification.infrastructure.OutboxEventMapper;
import com.bms.notification.domain.MailMessage;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * @author 王涛
 * @date 2026-09-18
 * @description 验证 Outbox 通知事件的原子认领、成功投递记录、失败记录与重试状态更新，确保邮件异常不会传播并破坏已提交的业务事务。
 */
class NotificationApplicationServiceTest {
    private final OutboxEventMapper outboxEventMapper = mock(OutboxEventMapper.class);
    private final NotificationSendRecordMapper sendRecordMapper = mock(NotificationSendRecordMapper.class);
    private final MailGateway mailGateway = mock(MailGateway.class);
    private final NotificationApplicationService service = new NotificationApplicationService(outboxEventMapper, sendRecordMapper,
            mailGateway, new ObjectMapper(), new MailTemplateService(), true);

    @Test
    void shouldMarkClaimedEventPublishedAfterMockMailSuccess() {
        OutboxEventEntity event = event(11L, ReviewMailNotificationApplicationService.REVIEW_MAIL_EVENT, mailPayload("PCB_TASK_CREATED", "正常邮件"));
        when(outboxEventMapper.findDispatchable(20, 3, true)).thenReturn(List.of(event));
        when(outboxEventMapper.claimForDispatch(11L, 0)).thenReturn(1);

        NotificationApplicationService.DispatchResult result = service.dispatch(20, 3);

        assertThat(result.successCount()).isEqualTo(1);
        assertThat(result.failedCount()).isZero();
        verify(outboxEventMapper).markPublished(11L);
        ArgumentCaptor<NotificationSendRecord> recordCaptor = ArgumentCaptor.forClass(NotificationSendRecord.class);
        verify(sendRecordMapper).insert(recordCaptor.capture());
        assertThat(recordCaptor.getValue().attachments()).isEqualTo("PCB评审文件.zip");
    }

    @Test
    void shouldRecordFailureAndLeaveEventRetryableWhenMailFails() {
        OutboxEventEntity event = event(12L, ReviewMailNotificationApplicationService.REVIEW_MAIL_EVENT, mailPayload("PCB_TASK_FINISHED", "forceMailFailure"));
        when(outboxEventMapper.findDispatchable(20, 3, true)).thenReturn(List.of(event));
        when(outboxEventMapper.claimForDispatch(12L, 0)).thenReturn(1);
        doThrow(new IllegalStateException("邮件服务不可用")).when(mailGateway).send(any(MailMessage.class));

        NotificationApplicationService.DispatchResult result = service.dispatch(20, 3);

        assertThat(result.successCount()).isZero();
        assertThat(result.failedCount()).isEqualTo(1);
        verify(outboxEventMapper).markFailed(12L);
        verify(sendRecordMapper).insert(any(NotificationSendRecord.class));
    }

    private OutboxEventEntity event(long id, String eventType, String payload) {
        OutboxEventEntity event = new OutboxEventEntity();
        event.setId(id);
        event.setEventType(eventType);
        event.setPayload(payload);
        event.setRetryCount(0);
        event.setStatus("PENDING");
        return event;
    }

    private String mailPayload(String notificationType, String content) {
        try {
            return new ObjectMapper().writeValueAsString(new MailMessage(notificationType, "测试标题", content,
                    List.of(new MailMessage.MailRecipient("王工", "wang@bms.example.com")), List.of(),
                    List.of(new MailMessage.MailAttachment("file-001", "PCB评审文件.zip", "PCB", "/files/file-001"))));
        } catch (com.fasterxml.jackson.core.JsonProcessingException exception) {
            throw new AssertionError(exception);
        }
    }
}
