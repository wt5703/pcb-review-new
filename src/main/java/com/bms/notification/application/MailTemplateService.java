package com.bms.notification.application;

import com.bms.notification.domain.MailMessage;
import org.springframework.stereotype.Service;
import org.springframework.beans.factory.annotation.Value;
import org.thymeleaf.TemplateEngine;
import org.thymeleaf.context.Context;
import org.thymeleaf.templateresolver.ClassLoaderTemplateResolver;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/** 从独立文本模板渲染邮件正文，业务服务只提供变量，不拼接完整邮件内容。 */
@Service
public class MailTemplateService {
    private final TemplateEngine templateEngine;

    @Value("${review-mail.todo-url:http://10.195.135.149:31792/myTodo}")
    private String todoUrl = "http://10.195.135.149:31792/myTodo";

    /** 任务详情地址前缀，结束邮件模板在其后追加上下文中的当前任务 ID。 */
    @Value("${review-mail.task-detail-url:http://10.195.135.149:31792/task/detail?id=}")
    private String taskDetailUrl = "http://10.195.135.149:31792/task/detail?id=";

    public MailTemplateService() {
        ClassLoaderTemplateResolver resolver = new ClassLoaderTemplateResolver();
        resolver.setPrefix("mail/");
        resolver.setSuffix(".txt");
        resolver.setTemplateMode("TEXT");
        resolver.setCharacterEncoding("UTF-8");
        resolver.setCacheable(true);
        templateEngine = new TemplateEngine();
        templateEngine.setTemplateResolver(resolver);
    }

    public String render(ReviewMailType type, Map<String, String> variables) {
        Context context = new Context(java.util.Locale.CHINA);
        context.setVariable("todoUrl", todoUrl);
        context.setVariable("taskDetailUrl", taskDetailUrl);
        context.setVariable("resubmissionNotice", "");
        variables.forEach(context::setVariable);
        return templateEngine.process(type.templateName(), context).trim();
    }

    public String renderAttachmentDownloads(long taskId, List<MailMessage.MailAttachment> attachments) {
        String fileNames = attachments.stream().map(MailMessage.MailAttachment::fileName)
                .map(fileName -> "- " + fileName).collect(Collectors.joining("\n"));
        return """
                附件下载
                邮件附件过大，请登录评审平台，在任务详情下载以下文件。

                %s

                %s
                """.formatted(fileNames, taskDetailUrl + taskId);
    }
}
