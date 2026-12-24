package com.bms.file.interfaces;

import com.bms.common.ApiResponse;
import com.bms.common.TraceIdFilter;
import com.bms.file.application.FileApplicationService;
import com.bms.file.domain.FileCategory;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.NotEmpty;
import org.springframework.http.ContentDisposition;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.validation.annotation.Validated;
import jakarta.validation.constraints.NotBlank;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;

/**
 * @author 王涛
 * @date 2026-09-22
 * @description 调用公司现有api实现文件的上传与下载。
 */
@RestController
@Validated
@Tag(name = "文件", description = "文件的上传与下载")
public class FileController {
    private final FileApplicationService fileApplicationService;

    public FileController(FileApplicationService fileApplicationService) {
        this.fileApplicationService = fileApplicationService;
    }

    @PostMapping(value = "/files/upload", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @Operation(summary = "上传文件", description = "上传文件统一调用该接口 创建任务的时候上传文件，此时taskId可不传")
    ApiResponse<UploadFileView> upload(@RequestPart("file") MultipartFile multipartFile,
                                       @RequestParam(required = false) Long taskId,
                                       @RequestParam @NotNull @Schema(description = "PCB评审=PCB，PCB工艺评审=PROCESS，结构工程师结构文件=STRUCTURE_EXPERT，PCB设计者结构文件=STRUCTURE，原理图评审=HARDWARE", requiredMode = Schema.RequiredMode.REQUIRED) FileCategory fileCategory,
                                       @NotBlank @RequestHeader("userId") String employeeNo, HttpServletRequest servletRequest) {
        if (taskId == null) {
            FileApplicationService.UploadedFileView uploaded = fileApplicationService.uploadPendingInitialFile(multipartFile, fileCategory, employeeNo);
            return ApiResponse.ok(new UploadFileView(uploaded.fileId(), uploaded.taskFileId(), uploaded.fileName(), uploaded.fileSize(), uploaded.fileCategory()), traceId(servletRequest));
        }
        FileApplicationService.FileView storedFile = fileApplicationService.upload(taskId, fileCategory, multipartFile, employeeNo);
        return ApiResponse.ok(new UploadFileView(storedFile.fileId(), storedFile.id(), storedFile.fileName(), storedFile.fileSize(), storedFile.category()), traceId(servletRequest));
    }

    @PostMapping(value = "/files/upload/batch", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @Operation(summary = "批量上传任务文件", description = "传 taskId、fileCategory 及多个同名 files 文件字段。整批上传成功后绑定任务，同类型原有最新文件转为历史，本批文件均为最新。")
    ApiResponse<List<UploadFileView>> uploadBatch(@RequestParam long taskId,
            @RequestPart("files") @NotEmpty List<MultipartFile> files, @RequestParam FileCategory fileCategory,
            @NotBlank @RequestHeader("userId") String employeeNo, HttpServletRequest servletRequest) {
        List<UploadFileView> uploaded = fileApplicationService.uploadBatch(taskId, fileCategory, files, employeeNo).stream()
                .map(file -> new UploadFileView(file.fileId(), file.id(), file.fileName(), file.fileSize(), file.category())).toList();
        return ApiResponse.ok(uploaded, traceId(servletRequest));
    }

    @PostMapping(value = "/files/upload/grouped", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @Operation(summary = "设计者提交工艺、结构评审文件", description = "文件分组仅支持 PROCESS（工艺）和 STRUCTURE（结构），每组可上传多个文件。"
            + "fileIds 传已有文件主键 taskFileId。新文件与已有文件合计须覆盖本次开启的评审专业。"
            + "fileCategories 指定本次提交的分组；仅保留已有文件时也传对应分组和 fileIds。")
    ApiResponse<List<UploadFileGroupView>> uploadGrouped(@RequestParam long taskId,
            @RequestParam(required = false) List<FileCategory> fileCategories,
            @RequestParam(required = false) @Schema(description = "本次保留为最新的文件主键 taskFileId 列表") List<Long> fileIds,
            org.springframework.web.multipart.MultipartHttpServletRequest request,
            @NotBlank @RequestHeader("userId") String employeeNo) {
        java.util.Map<FileCategory, List<MultipartFile>> groups = new java.util.LinkedHashMap<>();
        for (FileCategory category : fileCategories == null ? List.<FileCategory>of() : fileCategories) {
            if (groups.putIfAbsent(category, request.getFiles(category.name())) != null) {
                throw new com.bms.common.BusinessException(com.bms.common.ErrorCode.VALIDATION_ERROR, "文件类型不能重复");
            }
        }
        if (!groups.keySet().stream().map(Enum::name).collect(java.util.stream.Collectors.toSet()).containsAll(request.getMultiFileMap().keySet())) {
            throw new com.bms.common.BusinessException(com.bms.common.ErrorCode.VALIDATION_ERROR, "文件字段名必须与 fileCategories 对应");
        }
        var result = fileApplicationService.uploadGrouped(taskId, groups, fileIds, employeeNo).stream()
                .map(group -> new UploadFileGroupView(group.fileCategory(), group.files().stream()
                        .map(file -> new UploadFileView(file.fileId(), file.id(), file.fileName(), file.fileSize(), file.category())).toList())).toList();
        return ApiResponse.ok(result, traceId(request));
    }

    @Schema(description = "按文件类型返回的上传结果")
    record UploadFileGroupView(@Schema(description = "文件业务类型") FileCategory fileCategory,
                               @Schema(description = "该类型本次上传的所有文件") List<UploadFileView> files) { }

    @RequestMapping(path = "/files/download", method = {RequestMethod.GET, RequestMethod.POST})
    @Operation(summary = "下载文件", description = "fileId 传上传响应中的文件 UUID（fileId）。创建页上传后即可由上传人下载，无需 taskId。文件关联任务后，所有登录用户均可下载。")
    ResponseEntity<byte[]> downloadContent(@RequestParam @NotBlank String fileId,
                                           @NotBlank @RequestHeader("userId") String employeeNo) {
        FileApplicationService.DownloadContent content = fileApplicationService.downloadFile(fileId, employeeNo);
        return ResponseEntity.ok().header("Content-Disposition", ContentDisposition.attachment().filename(content.fileName()).build().toString())
                .contentType(MediaType.APPLICATION_OCTET_STREAM).body(content.content());
    }

    @DeleteMapping("/files")
    @Operation(summary = "取消上传文件", description = "fileId 为上传接口返回的文件 UUID，不是 review_file 主键。仅解除该文件与 taskId 的绑定关系，不删除公司资源服务中的原始文件。")
    ApiResponse<Void> unbind(@RequestParam long taskId,
                             @RequestParam @NotBlank @Schema(description = "文件 UUID，即上传接口返回的 fileId", requiredMode = Schema.RequiredMode.REQUIRED) String fileId,
                             @NotBlank @RequestHeader("userId") String employeeNo,
                             HttpServletRequest servletRequest) {
        fileApplicationService.unbindFile(taskId, fileId, employeeNo);
        return ApiResponse.ok(null, traceId(servletRequest));
    }

    @GetMapping("/files/latest")
    @Operation(summary = "查询任务当前节点的最新文件", description = "fileCategory 支持文件类别及 EMC。EMC 返回当前评审流程的最新主设计文件。")
    ApiResponse<java.util.List<FileApplicationService.FileView>> latest(@RequestParam long taskId,
                                                                        @RequestParam String fileCategory, @NotBlank @RequestHeader("userId") String employeeNo, HttpServletRequest servletRequest) {
        String category = fileCategory.trim();
        if ("EMC".equals(category)) return ApiResponse.ok(fileApplicationService.listLatestForEmc(taskId, employeeNo), traceId(servletRequest));
        return ApiResponse.ok(fileApplicationService.listLatestByCategory(taskId, FileCategory.valueOf(category), employeeNo), traceId(servletRequest));
    }

    private String traceId(HttpServletRequest request) { return request.getAttribute(TraceIdFilter.TRACE_ID_ATTRIBUTE).toString(); }

    record UploadFileView(String fileId, Long taskFileId, String fileName, long fileSize, FileCategory fileCategory) { }
}
