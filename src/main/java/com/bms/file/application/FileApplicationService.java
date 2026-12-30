package com.bms.file.application;

import com.bms.common.BusinessException;
import com.bms.common.ErrorCode;
import com.bms.file.domain.FileCategory;
import com.bms.review.domain.ReviewRole;
import com.bms.scrap.application.ScrapFileAccessService;
import com.bms.scrap.domain.ScrapStatus;
import com.bms.file.infrastructure.ResourceServiceClient;
import com.bms.file.infrastructure.ReviewFileMapper;
import com.bms.file.infrastructure.ReviewFileRecord;
import com.bms.task.infrastructure.ReviewTaskMapper;
import com.bms.task.infrastructure.ReviewTaskRecord;
import com.bms.task.domain.TaskStatus;
import org.springframework.stereotype.Service;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * @author 王涛
 * @date 2026-09-16
 * @description 编排任务文件上传、文件元数据登记和下载授权；每个公司文件标识独立保存，不维护业务文件键或文件版本号。
 */
@Service
public class FileApplicationService {
    private final com.bms.workflow.application.StructureWorkflowApplicationService branches;

    private final ReviewFileMapper fileMapper;
    private final ReviewTaskMapper taskMapper;
    private final ResourceServiceClient resourceServiceClient;
    private final ScrapFileAccessService scrapFileAccess;

    public FileApplicationService(ReviewFileMapper fileMapper, ReviewTaskMapper taskMapper,
                                  ResourceServiceClient resourceServiceClient) {
        this(fileMapper, taskMapper, resourceServiceClient, null, null);
    }

    public FileApplicationService(ReviewFileMapper fileMapper, ReviewTaskMapper taskMapper,
                                  ResourceServiceClient resourceServiceClient,
                                  com.bms.workflow.application.StructureWorkflowApplicationService branches) {
        this(fileMapper, taskMapper, resourceServiceClient, branches, null);
    }

    @Autowired
    public FileApplicationService(ReviewFileMapper fileMapper, ReviewTaskMapper taskMapper,
                                  ResourceServiceClient resourceServiceClient,
                                  com.bms.workflow.application.StructureWorkflowApplicationService branches,
                                  ScrapFileAccessService scrapFileAccess) {
        this.fileMapper = fileMapper;
        this.taskMapper = taskMapper;
        this.resourceServiceClient = resourceServiceClient;
        this.branches = branches;
        this.scrapFileAccess = scrapFileAccess;
    }

    /**
     * @author 王涛
     * @date 2026-09-22
     * @description 将创建任务前上传的多个文件主键 ID 绑定至任务；未绑定文件同样保存于 review_file，taskId 为空表示尚未关联任务。
     */
    @Transactional
    public List<FileView> bindPendingInitialFiles(long taskId, List<String> fileIds, String operatorEmployeeNo) {
        return bindPendingInitialFiles(taskId, fileIds, operatorEmployeeNo, false);
    }

    /** 管理员编辑已完成任务时绑定预上传的初始文件。 */
    @Transactional
    public List<FileView> bindPendingInitialFilesForAdmin(long taskId, List<String> fileIds, String operatorEmployeeNo) {
        return bindPendingInitialFiles(taskId, fileIds, operatorEmployeeNo, true);
    }

    private List<FileView> bindPendingInitialFiles(long taskId, List<String> fileIds, String operatorEmployeeNo, boolean admin) {
        if (fileIds == null || fileIds.isEmpty()) {
            return List.of();
        }
        ReviewTaskRecord task = requireTask(taskId);
        FileCategory initialCategory = initialCategory(task);
        if (!admin) requireTaskAccess(taskId, operatorEmployeeNo, initialCategory, true);
        java.util.Set<Long> requestFileIds = new java.util.LinkedHashSet<>();
        List<FileView> result = new ArrayList<>();
        for (String fileId : fileIds) {
            ReviewFileRecord pending = findFileReference(fileId);
            if (pending == null || !initialCategory.name().equals(pending.getFileCategory())) {
                throw new BusinessException(ErrorCode.RESOURCE_NOT_FOUND, "初始文件不存在或不可用于创建任务");
            }
            if (!requestFileIds.add(pending.getId()))
                throw new BusinessException(ErrorCode.VALIDATION_ERROR, "初始文件不能重复");
            if (pending.getTaskId() != null) {
                // 编辑草稿时，前端会连同已回显文件一起提交。该文件已绑定到当前任务即视为幂等成功，
                // 直接返回既有记录，既不重复更新，也不再创建任何文件关联。
                if (Long.valueOf(taskId).equals(pending.getTaskId())) {
                    result.add(FileView.from(pending));
                    continue;
                }
                throw new BusinessException(ErrorCode.VALIDATION_ERROR, "该文件已绑定到其他任务，不能重复关联");
            }
            if (!admin && !operatorEmployeeNo.equals(pending.getUploadedByEmployeeNo())) {
                throw new BusinessException(ErrorCode.FORBIDDEN, "仅文件上传人可以将该文件关联到任务");
            }
            pending.setTaskId(taskId);
            pending.setLatest(true);
            pending.setUploadedStage(TaskStatus.DRAFT.name());
            if (fileMapper.bindToTask(pending) != 1) {
                throw new BusinessException(ErrorCode.VALIDATION_ERROR, "该任务已保存对应文件，不能重复保存");
            }
            result.add(FileView.from(pending));
        }
        return List.copyOf(result);
    }

    /**
     * 按请求中的文件列表更新任务初始文件，保留未选中文件的历史记录。
     */
    @Transactional
    public List<FileView> replaceInitialFiles(long taskId, List<String> fileIds, String operatorEmployeeNo) {
        if (fileIds == null || fileIds.isEmpty()) {
            return List.of();
        }
        ReviewTaskRecord task = requireTask(taskId);
        FileCategory category = initialCategory(task);
        requireTaskAccess(taskId, operatorEmployeeNo, category, true);
        java.util.Set<Long> requestedFileIds = new java.util.LinkedHashSet<>();
        List<ReviewFileRecord> requestedFiles = new ArrayList<>();
        for (String fileId : fileIds) {
            ReviewFileRecord file = findFileReference(fileId);
            if (file == null || !category.name().equals(file.getFileCategory())) {
                throw new BusinessException(ErrorCode.RESOURCE_NOT_FOUND, "初始文件不存在或文件类型不匹配");
            }
            if (!requestedFileIds.add(file.getId())) {
                throw new BusinessException(ErrorCode.VALIDATION_ERROR, "初始文件不能重复");
            }
            if (file.getTaskId() != null && !file.getTaskId().equals(taskId)) {
                throw new BusinessException(ErrorCode.VALIDATION_ERROR, "该文件已绑定到其他任务，不能重复关联");
            }
            if (file.getTaskId() == null && !operatorEmployeeNo.equals(file.getUploadedByEmployeeNo())) {
                throw new BusinessException(ErrorCode.FORBIDDEN, "仅文件上传人可以将重新上传的文件关联到任务");
            }
            requestedFiles.add(file);
        }
        fileMapper.markOmittedInitialFilesAsHistorical(taskId, category.name(),
                requestedFiles.stream().map(ReviewFileRecord::getId).toList());
        for (ReviewFileRecord file : requestedFiles) {
            if (file.getTaskId() != null) {
                if (!Boolean.TRUE.equals(file.getLatest())) {
                    if (fileMapper.markAsLatest(taskId, file.getId()) != 1) {
                        throw new BusinessException(ErrorCode.VALIDATION_ERROR, "恢复任务历史文件失败");
                    }
                    file.setLatest(true);
                }
                continue;
            }
            file.setTaskId(taskId);
            file.setLatest(true);
            file.setUploadedStage(task.getStatus());
            if (fileMapper.bindToTask(file) != 1) {
                throw new BusinessException(ErrorCode.VALIDATION_ERROR, "重新上传的文件关联任务失败");
            }
        }
        return requestedFiles.stream().map(FileView::from).toList();
    }

    /** 上传尚未创建任务的初始文件，持久化元数据并返回文件主键 taskFileId 供前端保存任务时关联。 */
    @Transactional
    public UploadedFileView uploadPendingInitialFile(MultipartFile file, FileCategory category, String operatorEmployeeNo) {
        if (category != FileCategory.PCB && category != FileCategory.HARDWARE) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "未关联任务的上传仅允许 PCB 或 HARDWARE");
        }
        if (file == null || file.isEmpty() || file.getOriginalFilename() == null || file.getOriginalFilename().isBlank()) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "上传文件不能为空");
        }
        String fileId = UUID.randomUUID().toString();
        ResourceServiceClient.StoredResource resource = resourceServiceClient.upload(file, fileId);
        ReviewFileRecord record = new ReviewFileRecord();
        record.setId(nextId()); record.setFileId(resource.resourceId()); record.setTaskId(null); record.setFileCategory(category.name());
        record.setFileName(file.getOriginalFilename());
        record.setFileFormat(fileFormat(file.getOriginalFilename())); record.setFileSize(file.getSize()); record.setMd5(md5(file));
        record.setResourcePath(resource.resourcePath()); record.setLatest(true); record.setUploadedByEmployeeNo(operatorEmployeeNo); record.setUploadedStage(null);
        fileMapper.insert(record);
        return new UploadedFileView(record.getFileId(), record.getId(), record.getFileName(), record.getFileSize(), category);
    }

    @Transactional
    public FileView upload(long taskId, FileCategory category, MultipartFile file, String operatorEmployeeNo) {
        return uploadBatch(taskId, category, java.util.Collections.singletonList(file), operatorEmployeeNo).get(0);
    }

    /** 按类别整体上传；先校验全部文件，避免后面的空分组导致前面的文件已上传。 */
    @Transactional
    public List<FileGroupView> uploadGrouped(long taskId, java.util.Map<FileCategory, List<MultipartFile>> groups, String operatorEmployeeNo) {
        return uploadGrouped(taskId, groups, List.of(), operatorEmployeeNo);
    }

    @Transactional
    public List<FileGroupView> uploadGrouped(long taskId, java.util.Map<FileCategory, List<MultipartFile>> groups,
                                             List<Long> fileIds, String operatorEmployeeNo) {
        taskMapper.lockById(taskId);
        ReviewTaskRecord task = requireTask(taskId);
        if (!operatorEmployeeNo.equals(task.getDesignerEmployeeNo()))
            throw new BusinessException(ErrorCode.FORBIDDEN, "仅任务设计者可以上传工艺、结构评审文件");
        if (groups.keySet().stream().anyMatch(category -> category != FileCategory.PROCESS && category != FileCategory.STRUCTURE)) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "分组上传仅支持 PROCESS 和 STRUCTURE，报废附件请通过普通上传接口提交");
        }
        if (TaskStatus.isClosed(task.getStatus()))
            throw new BusinessException(ErrorCode.TASK_STATUS_CONFLICT, "已结束任务不允许上传新文件");
        var retained = new java.util.EnumMap<FileCategory, List<ReviewFileRecord>>(FileCategory.class);
        if (fileIds != null && !fileIds.isEmpty()) {
            for (var file : fileMapper.findRetainedFiles(taskId, fileIds)) {
                retained.computeIfAbsent(FileCategory.valueOf(file.getFileCategory()), key -> new ArrayList<>()).add(file);
            }
        }
        var uploads = new java.util.LinkedHashMap<FileCategory, List<MultipartFile>>();
        groups.forEach((category, parts) -> uploads.put(category, parts == null ? List.of() :
                parts.stream().filter(file -> file != null && !file.isEmpty()).toList()));
        for (var category : List.of(FileCategory.PROCESS, FileCategory.STRUCTURE)) {
            if (branches.selected(task, com.bms.review.domain.ReviewRole.valueOf(category.name()))
                    && (!uploads.containsKey(category) || uploads.get(category).isEmpty() && !retained.containsKey(category))) {
                throw new BusinessException(ErrorCode.VALIDATION_ERROR, category == FileCategory.PROCESS ? "请提供工艺文件" : "请提供结构文件");
            }
        }
        var result = new ArrayList<FileGroupView>();
        for (var entry : uploads.entrySet()) {
            var category = entry.getKey();
            var existing = retained.getOrDefault(category, List.of());
            if (entry.getValue().isEmpty() && existing.isEmpty()) continue;
            var latest = new ArrayList<FileView>();
            if (entry.getValue().isEmpty()) {
                fileMapper.markOmittedInitialFilesAsHistorical(taskId, category.name(), existing.stream().map(ReviewFileRecord::getId).toList());
            } else {
                latest.addAll(storeLatestBatch(task, category, entry.getValue(), operatorEmployeeNo));
            }
            for (var file : existing) {
                fileMapper.markAsLatest(taskId, file.getId());
                file.setLatest(true);
                latest.add(FileView.from(file));
            }
            result.add(new FileGroupView(category, latest));
        }
        return result;
    }

    /** 只统计仍关联任务、未删除且为最新批次的设计者上传文件。 */
    public java.util.Map<FileCategory, Boolean> designerUploadStatus(long taskId) {
        ReviewTaskRecord task = requireTask(taskId);
        var result = new java.util.EnumMap<FileCategory, Boolean>(FileCategory.class);
        boolean restarting = branches.isRestarting(task);
        for (FileCategory category : List.of(FileCategory.STRUCTURE, FileCategory.PROCESS)) {
            if (restarting && branches.selected(task, ReviewRole.valueOf(category.name()))) {
                result.put(category, branches.hasRestartFile(task, category));
                continue;
            }
            result.put(category, fileMapper.findLatestByTaskIdAndCategory(taskId, category.name()).stream()
                    .anyMatch(file -> java.util.Objects.equals(task.getDesignerEmployeeNo(), file.getUploadedByEmployeeNo())));
        }
        return result;
    }

    public record FileGroupView(FileCategory fileCategory, List<FileView> files) { }

    @Transactional
    public List<FileView> uploadBatch(long taskId, FileCategory category, List<MultipartFile> files, String operatorEmployeeNo) {
        if (category == null || files == null || files.isEmpty()
                || files.stream().anyMatch(file -> file == null || file.isEmpty()
                || file.getOriginalFilename() == null || file.getOriginalFilename().isBlank())) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "文件类型和上传文件不能为空");
        }
        if (category.isScrapAttachment()) {
            scrapFileAccess.requireWarehouseOperator(taskId, operatorEmployeeNo);
            if (files.stream().anyMatch(file -> file.getOriginalFilename().length() > 512
                    || file.getOriginalFilename().chars().anyMatch(Character::isISOControl))) {
                throw new BusinessException(ErrorCode.VALIDATION_ERROR, "请上传有效文件，文件名最多512字符");
            }
            // 报废单各份附件均保留有效，复用相同的文件上传和元数据存储过程。
            var uploaded = files.stream().map(file -> uploadTaskFile(taskId, ScrapStatus.WAREHOUSE_PROCESSING.name(),
                    category, file, operatorEmployeeNo)).toList();
            return saveUploadedFiles(uploaded);
        }
        taskMapper.lockById(taskId);
        ReviewTaskRecord task = requireTaskAccess(taskId, operatorEmployeeNo, category, true);
        return storeLatestBatch(task, category, files, operatorEmployeeNo);
    }

    private List<FileView> storeLatestBatch(ReviewTaskRecord task, FileCategory category,
                                           List<MultipartFile> files, String operatorEmployeeNo) {
        long taskId = task.getId();
        List<ReviewFileRecord> uploaded = files.stream()
                .map(file -> uploadTaskFile(taskId, task.getStatus(), category, file, operatorEmployeeNo)).toList();
        if (task.usesPcbBranches()) uploaded.forEach(record -> branches.describeUpload(task, category, record));
        fileMapper.markLatestAsHistorical(taskId, category.name());
        var stored = saveUploadedFiles(uploaded);
        if (task.usesPcbBranches()) branches.afterFileUploaded(task, category, operatorEmployeeNo);
        return stored;
    }

    private List<FileView> saveUploadedFiles(List<ReviewFileRecord> uploaded) {
        for (ReviewFileRecord record : uploaded) {
            record.setId(nextId());
            if (fileMapper.insert(record) != 1) {
                throw new BusinessException(ErrorCode.EXTERNAL_SERVICE_UNAVAILABLE, "保存任务文件失败");
            }
        }
        return uploaded.stream().map(FileView::from).toList();
    }

    private ReviewFileRecord uploadTaskFile(long taskId, String stage, FileCategory category, MultipartFile file,
                                            String operatorEmployeeNo) {
        String md5 = md5(file);
        String fileId = UUID.randomUUID().toString();
        ResourceServiceClient.StoredResource resource = resourceServiceClient.upload(file, fileId);
        ReviewFileRecord record = new ReviewFileRecord();
        record.setTaskId(taskId);
        record.setFileCategory(category.name());
        record.setFileName(file.getOriginalFilename());
        record.setFileFormat(fileFormat(file.getOriginalFilename()));
        record.setFileSize(file.getSize());
        record.setMd5(md5);
        record.setFileId(resource.resourceId());
        record.setResourcePath(resource.resourcePath());
        record.setLatest(true);
        record.setUploadedByEmployeeNo(operatorEmployeeNo);
        record.setUploadedStage(stage);
        return record;
    }

    /**
     * 按文件主键下载。任务归属由文件记录决定，调用方不需要、也不能重复传 taskId。
     */
    public DownloadContent downloadFile(String fileId, String operatorEmployeeNo) {
        ReviewFileRecord file = findFileReference(fileId);
        if (file == null) {
            throw new BusinessException(ErrorCode.RESOURCE_NOT_FOUND, "文件不存在");
        }
        if (file.getTaskId() != null) {
            FileCategory category = FileCategory.valueOf(file.getFileCategory());
            if (category.isScrapAttachment()) scrapFileAccess.requireTask(file.getTaskId());
            else requireTaskAccess(file.getTaskId(), operatorEmployeeNo, category, false);
        } else if (file.getTaskId() == null && (operatorEmployeeNo == null || !operatorEmployeeNo.equals(file.getUploadedByEmployeeNo()))) {
            throw new BusinessException(ErrorCode.FORBIDDEN, "仅上传人可下载尚未关联任务的文件");
        }
        byte[] content = resourceServiceClient.download(file.getFileName(), file.getResourcePath());
        return new DownloadContent(file.getFileName(), content);
    }

    public List<FileView> listLatestByCategory(long taskId, FileCategory category, String operatorEmployeeNo) {
        if (category.isScrapAttachment()) {
            scrapFileAccess.requireTask(taskId);
        } else requireTaskAccess(taskId, operatorEmployeeNo, category, false);
        return fileMapper.findLatestByTaskIdAndCategory(taskId, category.name()).stream().map(FileView::from).toList();
    }

    public List<FileView> listLatestForEmc(long taskId, String operatorEmployeeNo) {
        var task = requireTask(taskId);
        if (task.workflowReviewType() == null) return List.of();
        var category = task.workflowReviewType() == com.bms.task.domain.ReviewType.PCB ? FileCategory.PCB : FileCategory.HARDWARE;
        return listLatestByCategory(taskId, category, operatorEmployeeNo);
    }

    /**
     * 取消用户刚上传的文件与任务之间的关联。文件元数据和公司资源均保留，避免误删可恢复的上传内容。
     */
    @Transactional
    public void unbindFile(long taskId, String fileId, String operatorEmployeeNo) {
        String normalizedFileId = requireFileUuid(fileId);
        ReviewFileRecord file = fileMapper.findByFileId(normalizedFileId);
        if (file == null || !Long.valueOf(taskId).equals(file.getTaskId())) {
            throw new BusinessException(ErrorCode.RESOURCE_NOT_FOUND, "当前任务不存在该文件");
        }
        if (FileCategory.valueOf(file.getFileCategory()).isScrapAttachment()) {
            scrapFileAccess.requireWarehouseOperator(taskId, operatorEmployeeNo);
            if (fileMapper.removeScrapFile(taskId, normalizedFileId) != 1) {
                throw new BusinessException(ErrorCode.RESOURCE_NOT_FOUND, "当前任务不存在该报废附件");
            }
            return;
        }
        taskMapper.lockById(taskId);
        ReviewTaskRecord task = requireTaskAccess(taskId, operatorEmployeeNo,
                FileCategory.valueOf(file.getFileCategory()), false);
        if (TaskStatus.isClosed(task.getStatus())) {
            throw new BusinessException(ErrorCode.TASK_STATUS_CONFLICT, "已结束任务不允许取消文件上传");
        }
        if (task.usesPcbBranches() && branches.handlesFile(task, FileCategory.valueOf(file.getFileCategory()))) {
            branches.beforeFileUnbound(task, file, operatorEmployeeNo);
        } else if (!operatorEmployeeNo.equals(task.getDesignerEmployeeNo())) {
            throw new BusinessException(ErrorCode.FORBIDDEN, "仅任务设计者可以取消文件上传");
        }
        if (fileMapper.unbindFromTask(taskId, normalizedFileId) != 1) {
            throw new BusinessException(ErrorCode.RESOURCE_NOT_FOUND, "当前任务不存在该文件");
        }
        if (task.usesPcbBranches() && branches.handlesFile(task, FileCategory.valueOf(file.getFileCategory())))
            branches.afterFileUnbound(task);
        else restorePreviousLatestFile(taskId, file);
        // 初始文件主键属于任务表的冗余字段；解除关联后必须同步清理，避免草稿误认为仍有该文件。
        taskMapper.removeInitialFileId(taskId, file.getId());
    }

    private void restorePreviousLatestFile(long taskId, ReviewFileRecord cancelledFile) {
        if (!Boolean.TRUE.equals(cancelledFile.getLatest())
                || !fileMapper.findLatestByTaskIdAndCategory(taskId, cancelledFile.getFileCategory()).isEmpty()) {
            return;
        }
        ReviewFileRecord previousFile = fileMapper.findLatestHistoricalByTaskIdAndCategory(taskId,
                cancelledFile.getFileCategory());
        if (previousFile != null) {
            fileMapper.markAsLatest(taskId, previousFile.getId());
        }
    }

    private ReviewTaskRecord requireTaskAccess(long taskId, String operatorEmployeeNo, FileCategory category, boolean upload) {
        ReviewTaskRecord task = taskMapper.findById(taskId);
        if (task == null) {
            throw new BusinessException(ErrorCode.RESOURCE_NOT_FOUND, "任务不存在");
        }
        if (upload && TaskStatus.isClosed(task.getStatus())) {
            throw new BusinessException(ErrorCode.TASK_STATUS_CONFLICT, "已结束任务不允许上传新文件");
        }
        if (upload && task.usesPcbBranches() && branches.handlesFile(task, category)) {
            branches.requireFileUpload(task, category, operatorEmployeeNo);
            return task;
        }
        if (upload && (category == FileCategory.PCB || category == FileCategory.HARDWARE
                || category == FileCategory.PROCESS || category == FileCategory.STRUCTURE)
                && !task.getDesignerEmployeeNo().equals(operatorEmployeeNo)) {
            throw new BusinessException(ErrorCode.FORBIDDEN, "仅任务设计者可以上传该任务的 PCB 或原理图文件");
        }
        if (upload && category == FileCategory.STRUCTURE_EXPERT)
            throw new BusinessException(ErrorCode.FORBIDDEN, "结构工程师文件须在结构分支中上传");
        return task;
    }

    private synchronized long nextId() {
        return fileMapper.nextId();
    }

    private ReviewTaskRecord requireTask(long taskId) {
        ReviewTaskRecord task = taskMapper.findById(taskId);
        if (task == null) {
            throw new BusinessException(ErrorCode.RESOURCE_NOT_FOUND, "任务不存在");
        }
        return task;
    }

    private FileCategory initialCategory(ReviewTaskRecord task) {
        if (task.workflowReviewType() == null) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "关联初始文件前，请先选择 ECN 的 PCB 或原理图流程");
        }
        return task.workflowReviewType() == com.bms.task.domain.ReviewType.PCB ? FileCategory.PCB : FileCategory.HARDWARE;
    }

    private String md5(MultipartFile file) {
        try {
            byte[] hash = MessageDigest.getInstance("MD5").digest(file.getBytes());
            StringBuilder result = new StringBuilder();
            for (byte value : hash) { result.append(String.format("%02x", value)); }
            return result.toString();
        } catch (NoSuchAlgorithmException | IOException exception) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "无法读取评审文件：" + exception.getMessage());
        }
    }

    private String fileFormat(String fileName) {
        int separator = fileName == null ? -1 : fileName.lastIndexOf('.');
        return separator < 0 || separator == fileName.length() - 1 ? "" : fileName.substring(separator + 1).toLowerCase(java.util.Locale.ROOT);
    }

    private ReviewFileRecord findFileReference(String fileId) {
        // 兼容旧版前端以及历史归档链接使用的数字主键。
        if (fileId != null && fileId.matches("[0-9]+")) {
            try {
                return fileMapper.findById(Long.parseLong(fileId));
            } catch (NumberFormatException exception) {
                throw new BusinessException(ErrorCode.VALIDATION_ERROR, "文件标识无效");
            }
        }
        return fileMapper.findByFileId(requireFileUuid(fileId));
    }

    private String requireFileUuid(String fileId) {
        if (fileId == null || fileId.isBlank()) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "初始文件 UUID 不能为空");
        }
        try {
            return UUID.fromString(fileId.trim()).toString();
        } catch (IllegalArgumentException exception) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "初始文件标识必须是 UUID");
        }
    }

    /** 创建任务前上传文件的最小返回模型；保存或提交任务仅回传 fileId UUID 数组。 */
    public record UploadedFileView(String fileId, Long taskFileId, String fileName, long fileSize, FileCategory fileCategory) { }

    public record DownloadContent(String fileName, byte[] content) {
    }

    public record FileView(Long id, Long taskId, FileCategory category, String fileName, String fileFormat,
                           Long fileSize, String md5, String fileId, String resourcePath, String uploadedByEmployeeNo, java.time.LocalDateTime uploadedAt,
                           String uploadedStage, boolean latest, int branchRound, String branchStep) {
        static FileView from(ReviewFileRecord record) {
            return new FileView(record.getId(), record.getTaskId(), FileCategory.valueOf(record.getFileCategory()), record.getFileName(),
                    record.getFileFormat(), record.getFileSize(), record.getMd5(), record.getFileId(), record.getResourcePath(), record.getUploadedByEmployeeNo(),
                    record.getUploadedAt(), record.getUploadedStage(), Boolean.TRUE.equals(record.getLatest()), record.getBranchRound(), record.getBranchStep());
        }
    }

}

