package com.bms.notification.application;

import com.bms.notification.domain.MailMessage;
import org.springframework.stereotype.Service;
import org.springframework.web.util.HtmlUtils;
import org.springframework.web.util.UriComponentsBuilder;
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

    @Value("${review-mail.attachment-download-url:}")
    private String attachmentDownloadUrl = "";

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

    public String renderAttachmentDownloads(String originalContent, long taskId, List<MailMessage.MailAttachment> attachments) {
        String downloadUrl = attachmentDownloadUrl.isBlank()
                ? UriComponentsBuilder.fromUriString(taskDetailUrl)
                        .replacePath("/leapmotor/pcb_review/files/download").replaceQuery(null).fragment(null).toUriString()
                : attachmentDownloadUrl;
        String links = attachments.stream().map(attachment -> {
            String url = UriComponentsBuilder.fromUriString(downloadUrl)
                    .replaceQueryParam("fileId", "{fileId}").replaceQueryParam("taskId", "{taskId}")
                    .encode().buildAndExpand(attachment.fileId(), taskId).toUriString();
            return "<li><a href=\"" + HtmlUtils.htmlEscape(url) + "\">"
                    + HtmlUtils.htmlEscape(attachment.fileName()) + "</a></li>";
        }).collect(Collectors.joining());
        return "<p>" + HtmlUtils.htmlEscape(originalContent).replace("\n", "<br>") + "</p>"
                + "<p>附件下载<br>邮件附件过大，请点击以下文件名下载。</p><ul>" + links + "</ul>";
    }
}
