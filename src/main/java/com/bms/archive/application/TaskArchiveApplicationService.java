package com.bms.archive.application;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JavaType;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.bms.archive.infrastructure.TaskArchiveSnapshotMapper;
import com.bms.file.domain.FileCategory;
import com.bms.archive.infrastructure.TaskArchiveSnapshotRecord;
import com.bms.common.BusinessException;
import com.bms.common.ErrorCode;
import com.bms.file.infrastructure.ReviewFileMapper;
import com.bms.file.infrastructure.ReviewFileRecord;
import com.bms.notification.infrastructure.NotificationSendRecord;
import com.bms.notification.infrastructure.NotificationSendRecordMapper;
import com.bms.identity.infrastructure.UserCenterUserProfileClient;
import com.bms.task.domain.TaskStatus;
import com.bms.task.infrastructure.ReviewTaskRecord;
import com.bms.workflow.infrastructure.TaskFlowMapper;
import com.bms.workflow.infrastructure.TaskFlowRecord;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.List;

/**
 * @author 王涛
 * @date 2026-09-18
 * @description 在任务结束事务内冻结阶段文件、邮件投递记录和 task_flow_record 中的流程流转记录，归档读取不依赖后续实时数据。
 */
@Service
public class TaskArchiveApplicationService {
    private final TaskArchiveSnapshotMapper snapshotMapper;
    private final ReviewFileMapper fileMapper;
    private final TaskFlowMapper flowMapper;
    private final NotificationSendRecordMapper notificationSendRecordMapper;
    private final UserCenterUserProfileClient userProfileClient;
    private final ObjectMapper objectMapper;

    public TaskArchiveApplicationService(TaskArchiveSnapshotMapper snapshotMapper, ReviewFileMapper fileMapper,
                                         TaskFlowMapper flowMapper,
                                         NotificationSendRecordMapper notificationSendRecordMapper,
                                         UserCenterUserProfileClient userProfileClient,
                                         ObjectMapper objectMapper) {
        this.snapshotMapper = snapshotMapper;
        this.fileMapper = fileMapper;
        this.flowMapper = flowMapper;
        this.notificationSendRecordMapper = notificationSendRecordMapper;
        this.userProfileClient = userProfileClient;
        this.objectMapper = objectMapper;
    }

    public void archive(ReviewTaskRecord task) {
        if (snapshotMapper.existsByTaskId(task.getId())) {
            return;
        }
        long taskId = task.getId();
        List<StageFileView> stageFiles = fileMapper.findLatestByTaskId(taskId).stream().map(this::toStageFile).toList();
        List<FlowNodeView> flowNodes = flowMapper.findByTaskId(taskId).stream().map(this::toFlowNode).toList();
        List<NotificationRecordView> notificationRecords = notificationSendRecordMapper.findByTaskId(taskId).stream()
                .map(NotificationRecordView::from).toList();
        snapshotMapper.insert(new TaskArchiveSnapshotRecord(taskId, json(stageFiles), json(flowNodes), json(notificationRecords)));
    }

    public ArchiveView get(long taskId) {
        TaskArchiveSnapshotRecord snapshot = snapshotMapper.findByTaskId(taskId);
        if (snapshot == null) {
            throw new BusinessException(ErrorCode.RESOURCE_NOT_FOUND, "任务尚未结束归档");
        }
        return new ArchiveView(readList(snapshot.flowSnapshot(), FlowNodeView.class),
                readList(snapshot.fileSnapshot(), StageFileView.class),
                readList(snapshot.notificationSnapshot(), NotificationRecordView.class));
    }

    private StageFileView toStageFile(ReviewFileRecord file) {
        return new StageFileView(file.getId(), stageNameForFile(file), file.getFileCategory(), file.getFileName(),
                file.getUploadedByEmployeeNo(), displayName(file.getUploadedByEmployeeNo()), file.getUploadedAt(),
                file.getResourcePath(), file.getFileFormat(), file.getFileSize(), file.getMd5(),
                "/leapmotor/pcb_review/files/download?fileId=" + file.getId());
    }

    private FlowNodeView toFlowNode(TaskFlowRecord flow) {
        return new FlowNodeView(flow.getCreatedAt(), flow.getActionName(), displayName(flow.getOperateEmployeeNo()), flow.getComment());
    }

    private String stageNameForFileCategory(String category) {
        try {
            return switch (FileCategory.valueOf(category)) {
                case PCB_REVIEW -> "PCB评审";
                case SCHEMATIC_REVIEW -> "原理图评审";
                case PCB_PROCESS_REVIEW -> "PCB工艺评审";
                case PCB_STRUCTURE_REVIEW -> "结构工程师结构文件";
                case PCB_STRUCTURE_DESIGNER_REVIEW -> "PCB设计者结构文件";
            };
        } catch (IllegalArgumentException exception) {
            return category;
        }
    }

    private String stageNameForFile(ReviewFileRecord file) {
        return file.getUploadedStage() == null || file.getUploadedStage().isBlank()
                ? stageNameForFileCategory(file.getFileCategory()) : stageNameForStatus(file.getUploadedStage());
    }

    private String stageNameForStatus(String status) {
        try {
            return TaskStatus.valueOf(status).displayName();
        } catch (IllegalArgumentException ignored) {
            return status;
        }
    }

    private String displayName(String employeeNo) {
        return employeeNo == null ? null : userProfileClient.getByEmployeeNo(employeeNo).displayName();
    }

    private String json(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException exception) {
            throw new BusinessException(ErrorCode.EXTERNAL_SERVICE_UNAVAILABLE, "归档快照序列化失败");
        }
    }

    private <T> T read(String value, Class<T> type) {
        try {
            return objectMapper.readValue(value, type);
        } catch (JsonProcessingException exception) {
            throw new BusinessException(ErrorCode.RESOURCE_NOT_FOUND, "归档快照格式无法读取");
        }
    }

    private <T> List<T> readList(String value, Class<T> elementType) {
        try {
            JavaType type = objectMapper.getTypeFactory().constructCollectionType(List.class, elementType);
            return objectMapper.readValue(value, type);
        } catch (JsonProcessingException exception) {
            throw new BusinessException(ErrorCode.RESOURCE_NOT_FOUND, "归档快照格式无法读取");
        }
    }

    public record ArchiveView(List<FlowNodeView> flowNodes, List<StageFileView> stageFiles,
                              List<NotificationRecordView> notificationRecords) {
    }

    public record StageFileView(Long fileId, String stageName, String fileCategory, String fileName,
                                String uploaderEmployeeNo, String uploaderName, LocalDateTime uploadedAt,
                                String resourcePath, String fileFormat, Long fileSize, String md5, String downloadPath) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record FlowNodeView(LocalDateTime occurredAt, String stageName, String operatorName,
                               @JsonAlias("comment") String content) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record NotificationRecordView(Long taskId, String eventType, String subject, String recipient,
                                         String carbonCopies, String attachments, String templateCode,
                                         String deliveryStatus, String failureReason, LocalDateTime attemptedAt) {
        static NotificationRecordView from(NotificationSendRecord record) {
            return new NotificationRecordView(record.taskId(), record.eventType(), record.subject(), record.recipient(),
                    record.carbonCopies(), record.attachments(), record.templateCode(), record.deliveryStatus(),
                    record.failureReason(), record.attemptedAt());
        }
    }

}
