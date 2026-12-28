package com.bms.scrap.interfaces;

import com.bms.common.ApiResponse;
import com.bms.common.TraceIdFilter;
import com.bms.scrap.application.ScrapTaskApplicationService;
import com.bms.scrap.domain.ScrapModels.Advance;
import com.bms.scrap.domain.ScrapModels.AttachmentType;
import com.bms.scrap.domain.ScrapModels.AttachmentView;
import com.bms.scrap.domain.ScrapModels.DictionaryValue;
import com.bms.scrap.domain.ScrapModels.Download;
import com.bms.scrap.domain.ScrapModels.Form;
import com.bms.scrap.domain.ScrapModels.Page;
import com.bms.scrap.domain.ScrapModels.ReturnRequest;
import com.bms.scrap.domain.ScrapModels.TaskDetail;
import com.bms.scrap.domain.ScrapStatus;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import org.springframework.http.ContentDisposition;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.nio.charset.StandardCharsets;
import java.util.List;

/** 提供 PCB 报废任务、流程操作和仓库附件的接口。 */
@RestController
@Validated
@RequestMapping("/scrap-tasks")
@Tag(name = "PCB 报废任务")
public class ScrapTaskController {
    private final ScrapTaskApplicationService service;

    public ScrapTaskController(ScrapTaskApplicationService service) {
        this.service = service;
    }

    @PostMapping
    @Operation(summary = "创建并发起报废任务")
    ApiResponse<Created> create(@Valid @RequestBody Form form, @NotBlank @RequestHeader("userId") String employeeNo,
                                HttpServletRequest request) {
        return ok(new Created(service.create(form, employeeNo)), request);
    }

    @PutMapping("/{taskId}")
    @Operation(summary = "修改待发起的报废任务")
    ApiResponse<Void> update(@PathVariable long taskId, @RequestParam long version, @Valid @RequestBody Form form,
                             @NotBlank @RequestHeader("userId") String employeeNo, HttpServletRequest request) {
        service.update(taskId, version, form, employeeNo);
        return ok(null, request);
    }

    @GetMapping
    @Operation(summary = "分页查询报废任务")
    ApiResponse<Page> page(@RequestParam(required = false) List<ScrapStatus> statuses,
                           @RequestParam(required = false) String projectNo,
                           @RequestParam(required = false) String projectName,
                           @RequestParam(defaultValue = "1") @Min(1) int pageNum,
                           @RequestParam(defaultValue = "20") @Min(1) @Max(100) int pageSize,
                           @NotBlank @RequestHeader("userId") String employeeNo, HttpServletRequest request) {
        return ok(service.page(statuses, projectNo, projectName, pageNum, pageSize), request);
    }

    @GetMapping("/{taskId}")
    @Operation(summary = "查询报废任务详情、附件及流程日志")
    ApiResponse<TaskDetail> detail(@PathVariable long taskId, @NotBlank @RequestHeader("userId") String employeeNo,
                                   HttpServletRequest request) {
        return ok(service.detail(taskId), request);
    }

    @PostMapping("/{taskId}/workflow/transitions")
    @Operation(summary = "推进报废流程", description = "传详情返回的 status.code、version，仓库处理时须传 result。")
    ApiResponse<Void> advance(@PathVariable long taskId, @Valid @RequestBody Advance command,
                              @NotBlank @RequestHeader("userId") String employeeNo, HttpServletRequest request) {
        service.advance(taskId, command, employeeNo);
        return ok(null, request);
    }

    @PostMapping("/{taskId}/workflow/return")
    @Operation(summary = "退回到指定节点")
    ApiResponse<Void> returnTo(@PathVariable long taskId, @Valid @RequestBody ReturnRequest command,
                               @NotBlank @RequestHeader("userId") String employeeNo, HttpServletRequest request) {
        service.returnTo(taskId, command, employeeNo);
        return ok(null, request);
    }

    @GetMapping("/{taskId}/workflow/return-targets")
    @Operation(summary = "查询当前节点可退回的节点")
    ApiResponse<List<DictionaryValue>> returnTargets(@PathVariable long taskId,
                                                     @NotBlank @RequestHeader("userId") String employeeNo,
                                                     HttpServletRequest request) {
        return ok(service.returnTargets(taskId, employeeNo), request);
    }

    @PostMapping(path = "/{taskId}/attachments", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @Operation(summary = "仓库上传 OA 报废流程或退料单")
    ApiResponse<AttachmentView> upload(@PathVariable long taskId, @RequestParam AttachmentType type,
                                       @RequestPart("file") MultipartFile file,
                                       @NotBlank @RequestHeader("userId") String employeeNo, HttpServletRequest request) {
        return ok(service.upload(taskId, type, file, employeeNo), request);
    }

    @GetMapping("/{taskId}/attachments/{attachmentId}")
    @Operation(summary = "下载报废附件")
    ResponseEntity<byte[]> download(@PathVariable long taskId, @PathVariable long attachmentId,
                                    @NotBlank @RequestHeader("userId") String employeeNo) {
        Download file = service.download(taskId, attachmentId);
        return ResponseEntity.ok()
                .headers(headers -> headers.setContentDisposition(
                        ContentDisposition.attachment().filename(file.fileName(), StandardCharsets.UTF_8).build()))
                .contentType(MediaType.APPLICATION_OCTET_STREAM).body(file.content());
    }

    private static <T> ApiResponse<T> ok(T data, HttpServletRequest request) {
        return ApiResponse.ok(data, request.getAttribute(TraceIdFilter.TRACE_ID_ATTRIBUTE).toString());
    }

    public record Created(long id) { }
}
