package com.bms.scrap.application;

import com.bms.common.BusinessException;
import com.bms.common.ErrorCode;
import com.bms.file.domain.FileCategory;
import com.bms.file.infrastructure.ResourceServiceClient;
import com.bms.file.infrastructure.ReviewFileRecord;
import com.bms.scrap.domain.ScrapStatus;
import com.bms.scrap.infrastructure.ScrapTaskMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;
import java.util.UUID;

/** 为统一文件接口提供报废附件存储，沿用既有附件数据与仓库节点权限。 */
@Service
public class ScrapAttachmentApplicationService {
    private final ScrapTaskMapper mapper;
    private final ScrapTaskDirectory directory;
    private final ResourceServiceClient resources;

    public ScrapAttachmentApplicationService(ScrapTaskMapper mapper, ScrapTaskDirectory directory,
                                             ResourceServiceClient resources) {
        this.mapper = mapper;
        this.directory = directory;
        this.resources = resources;
    }

    @Transactional
    public List<ReviewFileRecord> upload(long taskId, FileCategory category, List<MultipartFile> files, String employeeNo) {
        requireWarehouseOperator(taskId, employeeNo);
        for (MultipartFile file : files) {
            String name = file.getOriginalFilename();
            if (name == null || name.isBlank() || name.length() > 512 || name.chars().anyMatch(Character::isISOControl)) {
                throw new BusinessException(ErrorCode.VALIDATION_ERROR, "请上传有效文件，文件名最多512字符");
            }
        }
        return files.stream().map(file -> {
            var resource = resources.upload(file, UUID.randomUUID().toString());
            mapper.insertFile(taskId, category, resource.resourceId(), file.getOriginalFilename(), file.getSize(),
                    resource.resourcePath(), employeeNo);
            return toFileRecord(mapper.fileByUuid(resource.resourceId()));
        }).toList();
    }

    public ReviewFileRecord findByUuid(String fileId) {
        var file = mapper.fileByUuid(fileId);
        if (file == null) return null;
        requireTask(file.taskId());
        return toFileRecord(file);
    }

    public List<ReviewFileRecord> list(long taskId, FileCategory category) {
        requireTask(taskId);
        return mapper.files(taskId).stream().filter(file -> file.type() == category)
                .map(this::toFileRecord).toList();
    }

    @Transactional
    public void unbind(long taskId, String fileId, String employeeNo) {
        requireWarehouseOperator(taskId, employeeNo);
        if (mapper.removeFile(taskId, fileId) != 1) {
            throw new BusinessException(ErrorCode.RESOURCE_NOT_FOUND, "当前任务不存在该报废附件");
        }
    }

    private void requireWarehouseOperator(long taskId, String employeeNo) {
        var task = mapper.lock(taskId);
        if (task == null) throw new BusinessException(ErrorCode.RESOURCE_NOT_FOUND, "报废任务不存在");
        if (task.status() != ScrapStatus.WAREHOUSE_PROCESSING) {
            throw new BusinessException(ErrorCode.TASK_STATUS_CONFLICT, "仅仓库处理节点可以上传或取消报废附件");
        }
        directory.requireOperator(task.status(), task.creatorEmployeeNo(), employeeNo);
    }

    private void requireTask(long taskId) {
        if (mapper.find(taskId) == null) {
            throw new BusinessException(ErrorCode.RESOURCE_NOT_FOUND, "报废任务不存在");
        }
    }

    private ReviewFileRecord toFileRecord(ScrapTaskMapper.Attachment file) {
        ReviewFileRecord record = new ReviewFileRecord();
        record.setId(file.id());
        record.setTaskId(file.taskId());
        record.setFileId(file.fileId());
        record.setFileCategory(file.type().name());
        record.setFileName(file.fileName());
        record.setFileSize(file.fileSize());
        record.setResourcePath(file.resourcePath());
        record.setUploadedByEmployeeNo(file.uploadedByEmployeeNo());
        record.setUploadedAt(file.uploadedAt());
        record.setUploadedStage(ScrapStatus.WAREHOUSE_PROCESSING.name());
        record.setLatest(true);
        int separator = file.fileName().lastIndexOf('.');
        record.setFileFormat(separator < 0 ? "" : file.fileName().substring(separator + 1));
        return record;
    }
}
