package com.bms.archive.application;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JavaType;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.bms.archive.infrastructure.TaskArchiveSnapshotMapper;
import com.bms.review.domain.ReviewRole;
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
        return new StageFileView(file.getId(), file.getUploadedStage() == null ? null : stageNameForStatus(file.getUploadedStage()), file.getFileCategory(), file.getFileName(),
                file.getUploadedByEmployeeNo(), displayName(file.getUploadedByEmployeeNo()), file.getUploadedAt(),
                file.getResourcePath(), file.getFileFormat(), file.getFileSize(), file.getMd5(),
                "/leapmotor/pcb_review/files/download?fileId=" + (file.getFileId() == null ? file.getId() : file.getFileId()));
    }

    private FlowNodeView toFlowNode(TaskFlowRecord flow) {
        return new FlowNodeView(flow.getCreatedAt(), flow.getFromStatusName() == null ? flow.getActionName() : flow.getFromStatusName(),
                displayName(flow.getOperateEmployeeNo()), flow.getComment(), flow.getActionName(), null);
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
        public StageFileView {
            // 在反序列化旧快照时也按文件类别修正宽泛的上传阶段。
            if (fileCategory != null) {
                boolean generic = stageName == null || stageName.isBlank() || "专家评审".equals(stageName)
                        || "工艺/结构评审".equals(stageName);
                stageName = switch (fileCategory) {
                    case "PROCESS" -> "工艺评审";
                    case "STRUCTURE", "STRUCTURE_EXPERT" -> "结构评审";
                    case "PCB" -> generic ? "PCB评审" : stageName;
                    case "HARDWARE" -> generic ? "硬件评审" : stageName;
                    default -> stageName;
                };
            }
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record FlowNodeView(LocalDateTime occurredAt, String stageName, String operatorName,
                               @JsonAlias("comment") String content, String actionName, ReviewRole reviewRole) {
        public FlowNodeView {
            // 早期快照将动作名称写入 stageName，能够确定专业时恢复业务节点名。
            if (stageName != null) {
                stageName = switch (stageName) {
                    case "提交审核" -> "经理与组长审核";
                    case "完成工艺评审" -> "工艺评审";
                    case "完成硬件评审" -> "硬件评审";
                    case "完成PCB评审" -> "PCB评审";
                    case "完成EMC评审" -> "EMC评审";
                    case "SUBMIT_STRUCTURE_SELF_CHECK" -> "结构自检";
                    case "ASSIGN_STRUCTURE_MUTUAL_REVIEWER" -> "结构互检单分配";
                    case "完成结构互检评审", "SUBMIT_STRUCTURE_MUTUAL_REVIEW" -> "结构互检";
                    case "UPLOAD_STRUCTURE_DESIGNER_FILE" -> "设计者上传结构文件";
                    case "SUBMIT_STRUCTURE_ENGINEER_FILE" -> "结构工程师装配文件";
                    default -> stageName;
                };
                if (reviewRole == null) {
                    reviewRole = switch (stageName) {
                        case "工艺评审" -> ReviewRole.PROCESS;
                        case "PCB评审" -> ReviewRole.PCB;
                        case "硬件评审" -> ReviewRole.HARDWARE;
                        case "EMC评审" -> ReviewRole.EMC;
                        case "结构评审", "结构自检", "结构互检单分配", "结构互检",
                                "设计者上传结构文件", "结构工程师装配文件" -> ReviewRole.STRUCTURE;
                        default -> null;
                    };
                }
            }
        }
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
