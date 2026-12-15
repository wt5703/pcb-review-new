package com.bms.scrap.interfaces;

import com.bms.common.ApiResponse;
import com.bms.common.TraceIdFilter;
import com.bms.scrap.application.PcbScrapApplicationService;
import com.bms.scrap.application.PcbScrapApplicationService.Decision;
import com.bms.scrap.application.PcbScrapApplicationService.TaskPage;
import com.bms.scrap.application.PcbScrapApplicationService.TaskView;
import com.bms.scrap.domain.PcbScrapMaterial;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.nio.charset.StandardCharsets;

/** PCB 报废任务、审核流程及退料单接口。 */
@RestController
@Validated
@RequestMapping("/pcb-scrap-tasks")
@Tag(name = "PCB 报废流程")
public class PcbScrapController {
    private final PcbScrapApplicationService service;

    public PcbScrapController(PcbScrapApplicationService service) {
        this.service = service;
    }

    @PostMapping
    @Operation(summary = "创建 PCB 报废任务", description = "计划或研发人员提交后进入研发审核。")
    ApiResponse<TaskView> create(@Valid @RequestBody MaterialRequest request,
                                 @NotBlank @RequestHeader("userId") String employeeNo, HttpServletRequest servlet) {
        return ApiResponse.ok(service.create(request.toMaterial(), employeeNo), traceId(servlet));
    }

    @GetMapping
    @Operation(summary = "分页查询 PCB 报废任务", description = "pendingOnly=true 仅返回当前人员可办理的任务。")
    ApiResponse<TaskPage> list(@RequestParam(defaultValue = "false") boolean pendingOnly,
                               @RequestParam(defaultValue = "1") @Min(1) int pageNum,
                               @RequestParam(defaultValue = "20") @Min(1) @Max(100) int pageSize,
                               @NotBlank @RequestHeader("userId") String employeeNo, HttpServletRequest servlet) {
        return ApiResponse.ok(service.list(employeeNo, pendingOnly, pageNum, pageSize), traceId(servlet));
    }

    @GetMapping("/{id}")
    @Operation(summary = "查询 PCB 报废任务详情和流转记录")
    ApiResponse<TaskView> detail(@PathVariable long id, @NotBlank @RequestHeader("userId") String employeeNo,
                                 HttpServletRequest servlet) {
        return ApiResponse.ok(service.detail(id, employeeNo), traceId(servlet));
    }

    @PostMapping("/{id}/review")
    @Operation(summary = "审核 PCB 报废任务", description = "APPROVE 通过，RETURN 退回发起人，退回时 comment 必填。")
    ApiResponse<TaskView> review(@PathVariable long id, @Valid @RequestBody ReviewRequest request,
                                 @NotBlank @RequestHeader("userId") String employeeNo, HttpServletRequest servlet) {
        return ApiResponse.ok(service.review(id, request.version(), request.decision(), request.comment(), employeeNo), traceId(servlet));
    }

    @PostMapping("/{id}/resubmit")
    @Operation(summary = "发起人修改后重新提交被退回的任务")
    ApiResponse<TaskView> resubmit(@PathVariable long id, @Valid @RequestBody ResubmitRequest request,
                                   @NotBlank @RequestHeader("userId") String employeeNo, HttpServletRequest servlet) {
        return ApiResponse.ok(service.resubmit(id, request.version(), request.material().toMaterial(), employeeNo), traceId(servlet));
    }

    @PostMapping(value = "/{id}/return-slip", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @Operation(summary = "仓库上传退料单并移交任务发起人")
    ApiResponse<TaskView> uploadReturnSlip(@PathVariable long id, @RequestParam @PositiveOrZero long version,
                                           @RequestPart("file") MultipartFile file,
                                           @NotBlank @RequestHeader("userId") String employeeNo, HttpServletRequest servlet) {
        return ApiResponse.ok(service.uploadReturnSlip(id, version, file, employeeNo), traceId(servlet));
    }

    @GetMapping("/{id}/return-slip")
    @Operation(summary = "下载报废任务退料单")
    ResponseEntity<byte[]> downloadReturnSlip(@PathVariable long id, @NotBlank @RequestHeader("userId") String employeeNo) {
        var file = service.downloadReturnSlip(id, employeeNo);
        return ResponseEntity.ok().header(HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.attachment().filename(file.fileName(), StandardCharsets.UTF_8).build().toString())
                .contentType(MediaType.APPLICATION_OCTET_STREAM).body(file.content());
    }

    @PostMapping("/{id}/finish")
    @Operation(summary = "报废任务发起人确认结束")
    ApiResponse<TaskView> finish(@PathVariable long id, @Valid @RequestBody FinishRequest request,
                                 @NotBlank @RequestHeader("userId") String employeeNo, HttpServletRequest servlet) {
        return ApiResponse.ok(service.finish(id, request.version(), employeeNo), traceId(servlet));
    }

    private String traceId(HttpServletRequest request) {
        return request.getAttribute(TraceIdFilter.TRACE_ID_ATTRIBUTE).toString();
    }

    record ReviewRequest(@NotNull @PositiveOrZero Long version, @NotNull Decision decision,
                         @Size(max = 2000) String comment) { }

    record ResubmitRequest(@NotNull @PositiveOrZero Long version, @NotNull @Valid MaterialRequest material) { }

    record MaterialRequest(
            @NotBlank @Size(max = 100) String materialNo,
            @NotBlank @Size(max = 100) String boardPositionNo,
            @NotBlank @Size(max = 2000) String scrapReason,
            @NotNull @PositiveOrZero Long stockQuantity,
            @NotBlank @Size(max = 200) String storageLocation,
            @NotBlank @Size(max = 200) String projectName,
            @NotBlank @Size(max = 100) String boardVersion,
            @NotBlank @Size(max = 100) String materialStatus,
            @NotBlank @Size(max = 200) String boardSupplier,
            @NotBlank @Size(max = 200) String handlingMethod,
            @NotBlank @Size(max = 100) String scrapType) {

        PcbScrapMaterial toMaterial() {
            return new PcbScrapMaterial(materialNo, boardPositionNo, scrapReason, stockQuantity, storageLocation,
                    projectName, boardVersion, materialStatus, boardSupplier, handlingMethod, scrapType);
        }
    }

    record FinishRequest(@NotNull @PositiveOrZero Long version) { }
}
