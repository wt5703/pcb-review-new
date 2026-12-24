package com.bms.notification.infrastructure;

import com.bms.file.infrastructure.ResourceServiceClient;
import com.bms.notification.application.MailGateway;
import com.bms.notification.domain.MailMessage;
import jakarta.mail.MessagingException;
import jakarta.mail.internet.MimeMessage;
import org.eclipse.angus.mail.smtp.SMTPSendFailedException;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.mail.MailSendException;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.stereotype.Component;

import java.util.ArrayDeque;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;

/** 使用项目配置的 JavaMailSender 投递 Outbox 邮件，并从文件资源服务读取已登记的附件。 */
@Component
@ConditionalOnProperty(prefix = "spring.mail", name = "host")
public class JavaMailGateway implements MailGateway {
    private final JavaMailSender mailSender;
    private final ResourceServiceClient resourceServiceClient;

    public JavaMailGateway(JavaMailSender mailSender, ResourceServiceClient resourceServiceClient) {
        this.mailSender = mailSender;
        this.resourceServiceClient = resourceServiceClient;
    }

    @Override
    public void send(MailMessage message) {
        try {
            MimeMessage mimeMessage = mailSender.createMimeMessage();
            MimeMessageHelper helper = new MimeMessageHelper(mimeMessage, true, "UTF-8");
            if (mailSender instanceof org.springframework.mail.javamail.JavaMailSenderImpl sender
                    && sender.getUsername() != null && !sender.getUsername().isBlank()) {
                helper.setFrom(sender.getUsername());
            }
            helper.setTo(addresses(message.recipients()));
            String[] carbonCopies = addresses(message.carbonCopies());
            if (carbonCopies.length > 0) {
                helper.setCc(carbonCopies);
            }
            helper.setSubject(message.subject());
            helper.setText(message.content(), message.html());
            for (MailMessage.MailAttachment attachment : message.attachments()) {
                byte[] content = resourceServiceClient.download(attachment.fileName(), attachment.resourcePath());
                if (content == null || content.length == 0) {
                    throw new IllegalStateException("邮件附件内容为空：" + attachment.fileName());
                }
                helper.addAttachment(attachment.fileName(), new ByteArrayResource(content));
            }
            mailSender.send(mimeMessage);
        } catch (Exception exception) {
            if (isMessageTooLarge(exception)) {
                throw new MessageTooLargeException(exception);
            }
            throw new IllegalStateException("邮件投递失败：" + exception.getMessage(), exception);
        }
    }

    private boolean isMessageTooLarge(Throwable error) {
        var pending = new ArrayDeque<Throwable>();
        var visited = Collections.newSetFromMap(new IdentityHashMap<Throwable, Boolean>());
        pending.add(error);
        while (!pending.isEmpty()) {
            var current = pending.removeFirst();
            if (!visited.add(current)) continue;
            if (current instanceof SMTPSendFailedException smtp && smtp.getReturnCode() == 552 && smtp.getMessage() != null) {
                String response = smtp.getMessage().toLowerCase(Locale.ROOT);
                if (response.contains("5.3.4") || response.contains("message size exceeds fixed maximum message size")) return true;
            }
            if (current.getCause() != null) pending.add(current.getCause());
            if (current instanceof MessagingException message && message.getNextException() != null) {
                pending.add(message.getNextException());
            }
            if (current instanceof MailSendException send) {
                Collections.addAll(pending, send.getMessageExceptions());
            }
        }
        return false;
    }

    private String[] addresses(List<MailMessage.MailRecipient> recipients) {
        return recipients.stream().map(MailMessage.MailRecipient::email)
                .filter(email -> email != null && !email.isBlank()).distinct().toArray(String[]::new);
    }
}
