package com.bms.review.application;

import com.bms.common.BusinessException;
import com.bms.common.ErrorCode;
import com.bms.identity.infrastructure.UserCenterUserProfileClient;
import com.bms.task.application.TaskProcessorAuthorizationService;
import com.bms.review.domain.CheckItemStatus;
import com.bms.review.domain.CheckResult;
import com.bms.review.domain.OpinionStatus;
import com.bms.review.domain.OpinionSeverity;
import com.bms.review.domain.OpinionType;
import com.bms.review.domain.ReviewRole;
import com.bms.review.domain.CheckScene;
import com.bms.review.domain.ExpertReviewAssignments;
import com.bms.review.domain.CheckItemScenario;
import com.bms.review.infrastructure.CheckItemTemplateMapper;
import com.bms.review.infrastructure.CheckItemTemplateRecord;
import com.bms.review.infrastructure.ReviewOpinionMapper;
import com.bms.review.infrastructure.ReviewOpinionRecord;
import com.bms.review.infrastructure.TaskCheckItemMapper;
import com.bms.review.infrastructure.TaskCheckItemRecord;
import com.bms.task.domain.TaskStatus;
import com.bms.task.infrastructure.TaskReviewerAssignmentCodec;
import com.bms.task.infrastructure.ReviewTaskMapper;
import com.bms.task.infrastructure.ReviewTaskRecord;
import com.bms.workflow.domain.PcbBranchStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.LinkedHashSet;

/**
 * @author 王涛
 * @date 2026-09-15
 * @description 维护任务内固定互检检查项：实例仅关联模板 itemId，名称从模板读取；进行中任务同步当前模板，已结束任务仅读取既有检查结果。
 */
@Service
public class TaskCheckItemApplicationService {
    private final com.bms.workflow.application.StructureWorkflowApplicationService branches;
    private static final java.util.Comparator<TaskCheckItemRecord> DISPLAY_ORDER =
            java.util.Comparator.comparing(TaskCheckItemRecord::getSortNo).thenComparingLong(item -> Math.abs(item.getId()));
    private record CheckContext(String scene, String templateType, ReviewRole reviewRole) { }
    private CheckContext mainContext(ReviewTaskRecord task) { return new CheckContext("MAIN", task.workflowReviewType().name(), task.workflowReviewType() == com.bms.task.domain.ReviewType.PCB ? ReviewRole.PCB : ReviewRole.HARDWARE); }
    private List<TaskCheckItemRecord> records(long taskId, CheckContext context) {
        if ("EXPERT_REVIEW".equals(context.scene())) return taskCheckItemMapper.findExpertItems(taskId, context.templateType());
        return "MAIN".equals(context.scene()) ? taskCheckItemMapper.findByTaskId(taskId)
                : taskCheckItemMapper.findByScene(taskId, context.scene());
    }

    private final ReviewTaskMapper taskMapper;
    private final CheckItemTemplateMapper templateMapper;
    private final TaskCheckItemMapper taskCheckItemMapper;
    private final TaskProcessorAuthorizationService taskProcessorAuthorizationService;
    private final ReviewOpinionMapper opinionMapper;
    private final UserCenterUserProfileClient userProfileClient;

    public TaskCheckItemApplicationService(ReviewTaskMapper taskMapper, CheckItemTemplateMapper templateMapper,
                                           TaskCheckItemMapper taskCheckItemMapper, TaskProcessorAuthorizationService taskProcessorAuthorizationService,
                                           ReviewOpinionMapper opinionMapper, UserCenterUserProfileClient userProfileClient) {
        this(taskMapper, templateMapper, taskCheckItemMapper, taskProcessorAuthorizationService, opinionMapper, userProfileClient, null);
    }

    @org.springframework.beans.factory.annotation.Autowired
    public TaskCheckItemApplicationService(ReviewTaskMapper taskMapper, CheckItemTemplateMapper templateMapper,
                                           TaskCheckItemMapper taskCheckItemMapper, TaskProcessorAuthorizationService taskProcessorAuthorizationService,
                                           ReviewOpinionMapper opinionMapper, UserCenterUserProfileClient userProfileClient,
                                           com.bms.workflow.application.StructureWorkflowApplicationService branches) {
        this.branches = branches;
        this.taskMapper = taskMapper;
        this.templateMapper = templateMapper;
        this.taskCheckItemMapper = taskCheckItemMapper;
        this.taskProcessorAuthorizationService = taskProcessorAuthorizationService;
        this.opinionMapper = opinionMapper;
        this.userProfileClient = userProfileClient;
    }

    @Transactional
    public List<CheckItemCategoryView> listCurrent(long taskId, ReviewRole role, String employeeNo) {
        if (role != null && !ReviewRole.DESIGN_REVIEW_ROLES.contains(role)) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "评审角色不支持查询检查单");
        }
        taskMapper.lockById(taskId);
        ReviewTaskRecord task = requireTaskExists(taskId);
        if (task.workflowReviewType() == null) return List.of();
        if (task.usesPcbBranches() && (role == ReviewRole.PROCESS || role == ReviewRole.STRUCTURE)) {
            var branch = branches.find(taskId, role.name());
            if (branch == null || branch.getStatus() == PcbBranchStatus.NOT_STARTED || branch.getStatus() == PcbBranchStatus.PENDING_RESTART) return List.of();
            if (role == ReviewRole.PROCESS) {
                var people = branches.assigned(task, role);
                String owner = employeeNo != null && people.contains(employeeNo) ? employeeNo : people.stream().findFirst().orElse(null);
                return owner == null ? List.of() : list(task, CheckItemScenario.PROCESS_SELF, owner, role);
            }
            boolean selfCheck = branch.getStatus() == PcbBranchStatus.SELF_CHECK;
            String owner = selfCheck ? branch.getEngineerEmployeeNo() : branch.getReviewerEmployeeNo();
            return owner == null ? List.of() : list(task, selfCheck ? CheckItemScenario.STRUCTURE_SELF : CheckItemScenario.STRUCTURE_MUTUAL, owner, role);
        }
        boolean ordinaryMutual = TaskStatus.MUTUAL_CHECK_REVIEWING.name().equals(task.getStatus())
                && role == mainContext(task).reviewRole();
        if (role != null && !ordinaryMutual) {
            var expertAssignments = task.expertReviewAssignments();
            String owner = expertAssignments.roles(employeeNo).contains(role) ? employeeNo
                    : TaskReviewerAssignmentCodec.decode(task.getReviewerAssignments()).stream()
                    .filter(assignment -> assignment.reviewRole() == role).flatMap(assignment -> assignment.reviewerEmployeeNos().stream())
                    .findFirst().orElse(task.getExpertLeaderEmployeeNo());
            if (expertAssignments.roles(owner).contains(role)) return list(task, CheckItemScenario.EXPERT_REVIEW, owner, role);
            if (role != mainContext(task).reviewRole()) return List.of();
        }
        return list(task, CheckItemScenario.MAIN, null, null);
    }

    @Transactional
    public List<CheckItemCategoryView> list(long taskId, CheckItemScenario scene, String owner, ReviewRole reviewRole) {
        taskMapper.lockById(taskId);
        return list(requireTaskExists(taskId), scene, owner, reviewRole);
    }

    private List<CheckItemCategoryView> list(ReviewTaskRecord task, CheckItemScenario scene, String owner, ReviewRole reviewRole) {
        long taskId = task.getId();
        if (task.workflowReviewType() == null) return List.of(); // 尚未选择具体流程的 ECN 草稿无对应模板。
        CheckContext context = mainContext(task);
        if (scene == CheckItemScenario.EXPERT_REVIEW) {
            if (reviewRole == null || !task.expertReviewAssignments().roles(owner).contains(reviewRole))
                throw new BusinessException(ErrorCode.VALIDATION_ERROR, "专家检查单须指定已分配的人员及评审角色");
            context = new CheckContext(scene.name(), ExpertReviewAssignments.templateType(reviewRole), reviewRole);
        } else if (scene != null && scene != CheckItemScenario.MAIN) {
            branches.requireScene(task, scene, owner, false);
            context = new CheckContext(scene.name(),
                    branches.branchTemplateType(scene),
                    scene == CheckItemScenario.PROCESS_SELF ? ReviewRole.PROCESS : ReviewRole.STRUCTURE);
        }
        if (reviewRole != null && reviewRole != context.reviewRole())
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "评审角色与检查单场景不一致，专家检查单请使用 EXPERT_REVIEW 场景");
        List<TaskCheckItemRecord> records = records(taskId, context);
        boolean finished = isFinished(task);
        List<CheckItemTemplateRecord> latest = finished ? List.of() : templateMapper.findEnabledByReviewType(context.templateType());
        if (records.isEmpty() && finished) {
            records = taskCheckItemMapper.findArchivedItems(taskId, context.scene(), context.templateType());
        }
        List<CheckItemTemplateRecord> templates;
        if (records.isEmpty() && !finished) {
            materializeTemplate(taskId, context.scene(), latest);
            records = records(taskId, context);
            templates = latest;
        } else {
            if (!finished) {
                synchronizeLatestTemplate(task, records, context.scene(), latest);
                records = records(taskId, context);
            }
            templates = records.isEmpty() ? List.of()
                    : templateMapper.findSnapshotByIds(records.stream().map(TaskCheckItemRecord::getItemId).distinct().toList());
        }
        Map<Long, CheckItemTemplateRecord> templatesByItemId = new java.util.HashMap<>();
        latest.forEach(template -> templatesByItemId.put(template.getId(), template));
        templates.forEach(template -> templatesByItemId.put(template.getId(), template));
        records = withDisplayParents(records, templatesByItemId, latest);
        Map<Long, List<TaskCheckItemRecord>> itemsByParentId = records.stream().filter(record -> record.getParentId() != null)
                .collect(java.util.stream.Collectors.groupingBy(TaskCheckItemRecord::getParentId));
        List<CheckItemCategoryView> views = records.stream().filter(record -> record.getParentId() == null)
                .sorted(DISPLAY_ORDER)
                .map(category -> new CheckItemCategoryView(new CheckItemCategoryInfo(category.getId(),
                        itemNameOf(category, templatesByItemId), category.getSortNo()),
                        childItems(category.getId(), itemsByParentId, templatesByItemId)))
                .toList();
        boolean twoLevels = views.stream().noneMatch(view -> view.category().id() < 0)
                && views.stream().anyMatch(view -> !view.items().isEmpty())
                && views.stream().flatMap(view -> view.items().stream()).allMatch(item -> item.items().isEmpty());
        if (!twoLevels) return views;
        CheckItemTemplateRecord root = firstRoot(templateMapper.findEnabledByReviewType(context.templateType()));
        if (root == null) root = firstRoot(templateMapper.findAll(null));
        if (root == null) return views;
        List<CheckItemListItemView> categories = views.stream().map(view -> new CheckItemListItemView(
                view.category().id(), view.category().itemName(), view.category().sortNo(), null, view.items())).toList();
        return List.of(new CheckItemCategoryView(new CheckItemCategoryInfo(root.getId(), root.getItemName(), root.getSortNo()), categories));
    }

    /** 新快照只保存叶子项；兼容旧快照的任务父级 ID，同时按模板补齐缺少的展示节点。 */
    private List<TaskCheckItemRecord> withDisplayParents(List<TaskCheckItemRecord> records,
                                                        Map<Long, CheckItemTemplateRecord> templates,
                                                        List<CheckItemTemplateRecord> latest) {
        var display = new java.util.ArrayList<>(records);
        Map<Long, TaskCheckItemRecord> byTemplate = new java.util.HashMap<>();
        records.forEach(item -> byTemplate.putIfAbsent(item.getItemId(), item));
        // 加载已停用模板的历史父级，确保归档与模板替换后仍可显示结构。
        var missingParents = templates.values().stream().map(CheckItemTemplateRecord::getParentId)
                .filter(java.util.Objects::nonNull).filter(id -> !templates.containsKey(id)).distinct().toList();
        while (!missingParents.isEmpty()) {
            var parents = templateMapper.findSnapshotByIds(missingParents);
            parents.forEach(parent -> templates.put(parent.getId(), parent));
            missingParents = parents.stream().map(CheckItemTemplateRecord::getParentId)
                    .filter(java.util.Objects::nonNull).filter(id -> !templates.containsKey(id)).distinct().toList();
        }
        // 先补齐图中的节点，再计算展示树。负 ID 只用于未入库的工作表和分类。
        for (TaskCheckItemRecord item : records) {
            CheckItemTemplateRecord template = templateOf(item, templates);
            if (item.getParentId() == null && template.getParentId() != null) {
                item.setParentId(displayParent(template.getParentId(), byTemplate, templates, display));
            }
        }
        // 空工作表和空分类同样显示，但没有可提交的任务检查项 ID。
        for (CheckItemTemplateRecord template : latest) {
            var parent = templates.get(template.getParentId());
            if (template.getParentId() == null || parent != null && parent.getParentId() == null) {
                displayParent(template.getId(), byTemplate, templates, display);
            }
        }
        return display;
    }

    private Long displayParent(Long templateId, Map<Long, TaskCheckItemRecord> byTemplate,
                               Map<Long, CheckItemTemplateRecord> templates, List<TaskCheckItemRecord> display) {
        if (templateId == null || !templates.containsKey(templateId)) return null;
        var existing = byTemplate.get(templateId);
        if (existing != null) return existing.getId();
        var template = templates.get(templateId);
        var parent = new TaskCheckItemRecord();
        parent.setId(-templateId);
        parent.setItemId(templateId);
        parent.setSortNo(template.getSortNo());
        parent.setParentId(displayParent(template.getParentId(), byTemplate, templates, display));
        byTemplate.put(templateId, parent);
        display.add(parent);
        return parent.getId();
    }

    private CheckItemTemplateRecord firstRoot(List<CheckItemTemplateRecord> templates) {
        return templates.stream().filter(item -> item.getParentId() == null)
                .sorted(java.util.Comparator.comparing(CheckItemTemplateRecord::getSortNo)
                        .thenComparing(CheckItemTemplateRecord::getId)).findFirst().orElse(null);
    }

    private List<CheckItemListItemView> childItems(long parentId, Map<Long, List<TaskCheckItemRecord>> itemsByParentId,
                                                   Map<Long, CheckItemTemplateRecord> templatesByItemId) {
        return itemsByParentId.getOrDefault(parentId, List.of()).stream()
                .sorted(DISPLAY_ORDER)
                .map(item -> CheckItemListItemView.from(item, templateOf(item, templatesByItemId),
                        childItems(item.getId(), itemsByParentId, templatesByItemId)))
                .toList();
    }

    @Transactional
    public CheckItemView submit(long taskId, long itemId, SubmitCheckItemCommand command, String operatorEmployeeNo, String operatorName) {
        // 1. 只校验任务状态与当前节点处理权限；提交时绝不重新同步互检单模板。
        taskMapper.lockById(taskId);
        ReviewTaskRecord task = requireTaskExists(taskId);
        if (isFinished(task)) {
            throw new BusinessException(ErrorCode.TASK_STATUS_CONFLICT, "已结束任务不允许修改检查项");
        }

        // 2. 仅定位任务已经生成的检查项快照，防止模板修改影响本次保存。
        TaskCheckItemRecord record = taskCheckItemMapper.findByTaskIdAndId(taskId, itemId);
        if (record == null) {
            throw new BusinessException(ErrorCode.RESOURCE_NOT_FOUND, "检查项不存在或不属于当前任务");
        }
        requireWriter(task, record, operatorEmployeeNo);
        requireLeafCheckItem(record);

        // 3. 不合格创建/更新同源意见；专家改判为合格即确认该意见通过。
        ReviewOpinionRecord opinion = command.result() == CheckResult.FAIL
                ? createOrUpdateMutualOpinion(taskId, record, command.comment(), command.richText(), operatorEmployeeNo, operatorName, false) : null;
        if (command.result() == CheckResult.PASS) {
            confirmMutualOpinionWhenCheckPass(taskId, record, false);
        }

        // 4. 将结论、文字和富文本原样写入任务快照，再返回最新结果。
        record.setCheckResult(command.result() == null ? null : command.result().name());
        record.setComment(command.comment());
        record.setRichText(command.richText());
        record.setStatus(CheckItemStatus.COMPLETED.name());
        if (taskCheckItemMapper.submit(record) != 1) {
            throw new BusinessException(ErrorCode.RESOURCE_NOT_FOUND, "检查项不存在或不属于当前任务");
        }
        return toCheckItemView(record, opinion, itemNameOf(record));
    }

    /**
     * @author 王涛
     * @date 2026-09-18
     * @description 以互检单为原子单位提交多个检查项；不合格项自动建立或更新同源互检意见，NC 可不填写文字或富文本说明。
     */
    @Transactional
    public List<CheckItemView> submitBatch(long taskId, List<SubmitBatchItemCommand> commands, String operatorEmployeeNo, String operatorName) {
        return saveBatch(taskId, commands, operatorEmployeeNo, operatorName, false);
    }

    /**
     * 批量写入检查项。draft 为 true 时暂存草稿，允许说明留空，草稿意见不进入答复待办；
     * 为 false 时按正式提交规则校验并发布意见。
     */
    @Transactional
    public List<CheckItemView> saveBatch(long taskId, List<SubmitBatchItemCommand> commands,
                                         String operatorEmployeeNo, String operatorName, boolean draft) {
        // 1. 批量提交同样只处理既有任务快照，不在保存过程中读取或同步模板。
        taskMapper.lockById(taskId);
        ReviewTaskRecord task = requireTaskExists(taskId);
        if (isFinished(task)) { throw new BusinessException(ErrorCode.TASK_STATUS_CONFLICT, "当前任务状态不允许修改检查项"); }
        if (commands == null || commands.isEmpty()) {
            if (draft) throw new BusinessException(ErrorCode.VALIDATION_ERROR, "互检单至少需要提交一条检查项结果");
            taskProcessorAuthorizationService.requireCurrentTaskProcessor(taskId, operatorEmployeeNo);
            return List.of(); // 正式提交的非空校验由前端负责，空列表不修改既有结果。
        }

        // 2. 先逐项校验归属和重复提交；任一项失败会由事务整体回滚。
        Set<Long> duplicateGuard = new LinkedHashSet<>();
        List<CheckItemView> views = new java.util.ArrayList<>();
        TaskCheckItemRecord firstItem = null;
        for (SubmitBatchItemCommand command : commands) {
            if (!duplicateGuard.add(command.itemId())) { throw new BusinessException(ErrorCode.VALIDATION_ERROR, "互检单中存在重复检查项：" + command.itemId()); }
            TaskCheckItemRecord record = taskCheckItemMapper.findByTaskIdAndId(taskId, command.itemId());
            if (record == null) { throw new BusinessException(ErrorCode.RESOURCE_NOT_FOUND, "检查项不存在或不属于当前任务"); }
            if (firstItem == null) {
                firstItem = record;
            } else if (!firstItem.getCheckScene().equals(record.getCheckScene()) || firstItem.getReviewRole() != record.getReviewRole()) {
                throw new BusinessException(ErrorCode.VALIDATION_ERROR, "同一批次的检查项必须属于同一张检查单");
            }
            requireWriter(task, record, operatorEmployeeNo);
            requireLeafCheckItem(record);

            // 3. 结论与同源意见保持一致：保存时 FAIL 仅写草稿，提交时才发布为设计者可答复的意见。
            ReviewOpinionRecord opinion = command.result() == CheckResult.FAIL
                    ? createOrUpdateMutualOpinion(taskId, record, command.comment(), command.richText(), operatorEmployeeNo, operatorName, draft) : null;
            if (command.result() == CheckResult.PASS) {
                confirmMutualOpinionWhenCheckPass(taskId, record, draft);
            }

            // 4. 持久化当前任务检查项的结论和说明，不影响同任务的其他子项。
            record.setCheckResult(command.result() == null ? null : command.result().name()); record.setComment(command.comment()); record.setRichText(command.richText());
            record.setStatus(draft ? CheckItemStatus.SAVED.name() : CheckItemStatus.COMPLETED.name());
            if (taskCheckItemMapper.submit(record) != 1) { throw new BusinessException(ErrorCode.RESOURCE_NOT_FOUND, "检查项不存在或不属于当前任务"); }
            views.add(toCheckItemView(record, opinion, itemNameOf(record)));
        }
        return List.copyOf(views);
    }

    @Transactional
    public void materializeActiveTaskItems(long taskId) {
        taskMapper.lockById(taskId);
        ReviewTaskRecord task = requireTaskExists(taskId);
        if (!isFinished(task) && taskCheckItemMapper.findByTaskId(taskId).isEmpty()) {
            var context = mainContext(task);
            materializeTemplate(taskId, context.scene(), templateMapper.findEnabledByReviewType(context.templateType()));
        }
    }

    /** 同一模板 ID 复用任务记录；新模板 ID 新增，绝不按名称迁移结论。 */
    private void synchronizeLatestTemplate(ReviewTaskRecord task, List<TaskCheckItemRecord> existing, String scene,
                                           List<CheckItemTemplateRecord> latest) {
        Map<Long, TaskCheckItemRecord> byTemplate = existing.stream().collect(java.util.stream.Collectors.toMap(TaskCheckItemRecord::getItemId, item -> item));
        Map<Long, TaskCheckItemRecord> byId = existing.stream().collect(java.util.stream.Collectors.toMap(TaskCheckItemRecord::getId, item -> item));
        java.util.Set<Long> retained = new java.util.HashSet<>();
        for (TaskCheckItemRecord item : existing) {
            if (!CheckItemStatus.PENDING.name().equals(item.getStatus()) || item.getCheckResult() != null
                    || item.getComment() != null && !item.getComment().isEmpty()
                    || item.getRichText() != null && !item.getRichText().isEmpty()) {
                TaskCheckItemRecord ancestor = item;
                while (ancestor != null && retained.add(ancestor.getId())) ancestor = byId.get(ancestor.getParentId());
            }
        }
        Set<Long> leafIds = CheckItemTemplateApplicationService.leafTemplateIds(latest);
        for (CheckItemTemplateRecord template : latest) {
            TaskCheckItemRecord item = byTemplate.get(template.getId());
            if (item == null) {
                if (leafIds.contains(template.getId())) {
                    materializeSnapshot(task.getId(), template, scene);
                }
            } else {
                retained.add(item.getId());
                if (!java.util.Objects.equals(item.getSortNo(), template.getSortNo())) {
                    item.setSortNo(template.getSortNo());
                    taskCheckItemMapper.refreshTemplateSnapshot(item);
                }
            }
        }
        // 只移除未填写的过期快照；已保存项及其祖先始终保留。
        existing.stream().filter(item -> !retained.contains(item.getId()))
                .forEach(item -> taskCheckItemMapper.deleteUnfilledSnapshot(task.getId(), item.getId()));
    }

    /** 首次访问生成任务快照。 */
    private void materializeTemplate(long taskId, String scene, List<CheckItemTemplateRecord> templates) {
        Set<Long> leafIds = CheckItemTemplateApplicationService.leafTemplateIds(templates);
        templates.stream().filter(item -> leafIds.contains(item.getId()))
                .forEach(item -> materializeSnapshot(taskId, item, scene));
    }

    private void materializeSnapshot(long taskId, CheckItemTemplateRecord template, String scene) {
        TaskCheckItemRecord item = new TaskCheckItemRecord();
        item.setCheckScene(scene);
        item.setId(taskCheckItemMapper.nextId());
        item.setTaskId(taskId);
        item.setItemId(template.getId());
        item.setSortNo(template.getSortNo());
        item.setStatus(CheckItemStatus.PENDING.name());
        taskCheckItemMapper.insert(item);
    }

    private ReviewTaskRecord requireTaskExists(long taskId) {
        ReviewTaskRecord task = taskMapper.findById(taskId);
        if (task == null) {
            throw new BusinessException(ErrorCode.RESOURCE_NOT_FOUND, "评审任务不存在");
        }
        return task;
    }

    private boolean isFinished(ReviewTaskRecord task) {
        return TaskStatus.isClosed(task.getStatus());
    }

    private CheckItemView toCheckItemView(TaskCheckItemRecord record, ReviewOpinionRecord opinion, String itemName) {
        String raisedByName = opinion == null ? null
                : userProfileClient.getByEmployeeNo(opinion.getRaisedByEmployeeNo()).displayName();
        return CheckItemView.from(record, opinion, itemName, raisedByName);
    }

    /** 新一轮互检使用新快照，旧检查结果仍保留在历史记录中。 */
    public void resetMutualReview(long taskId) {
        taskCheckItemMapper.retireMutualCheckItems(taskId);
        opinionMapper.retireDraftsForArchivedCheckItems(taskId);
    }

    public void resetExpertReview(long taskId) {
        taskCheckItemMapper.retireCheckItems(taskId, List.of(CheckItemScenario.EXPERT_REVIEW.name()));
        opinionMapper.retireDraftsForArchivedCheckItems(taskId);
    }

    private void requireWriter(ReviewTaskRecord task, TaskCheckItemRecord item, String operator) {
        CheckItemScenario storedScene = CheckItemScenario.valueOf(item.getCheckScene());
        if (branches != null && branches.restartingRole(task) != null)
            throw new BusinessException(ErrorCode.TASK_STATUS_CONFLICT, "请等待设计者上传文件并重新提交退回的评审分支");
        if (storedScene == CheckItemScenario.MAIN) {
            if (TaskStatus.SCHEMATIC_REVIEWING.name().equals(task.getStatus()) && operator.equals(task.getDesignerEmployeeNo())
                    && task.expertReviewAssignments().roles(operator).isEmpty())
                throw new BusinessException(ErrorCode.FORBIDDEN, "设计者没有当前阶段的评审检查单");
            if (task.usesPcbBranches() && TaskStatus.PCB_PROCESS_STRUCTURE_REVIEWING.name().equals(task.getStatus()))
                throw new BusinessException(ErrorCode.TASK_STATUS_CONFLICT, "当前处于工艺/结构评审阶段，不能修改 PCB 主互检单，请打开当前分支的检查单");
            taskProcessorAuthorizationService.requireCurrentTaskProcessor(task.getId(), operator);
            if (opinionMapper.findSubmissionsByTaskId(task.getId()).stream().anyMatch(s->s.matches(TaskStatus.valueOf(task.getStatus()),mainContext(task).reviewRole(),operator)))
                throw new BusinessException(ErrorCode.TASK_STATUS_CONFLICT,"当前评审阶段已确认提交，不能修改互检单");
        } else if (storedScene == CheckItemScenario.EXPERT_REVIEW) {
            TaskStatus expected = task.workflowReviewType() == com.bms.task.domain.ReviewType.PCB ? TaskStatus.PCB_EXPERT_REVIEWING : TaskStatus.SCHEMATIC_REVIEWING;
            if (!expected.name().equals(task.getStatus())) throw new BusinessException(ErrorCode.TASK_STATUS_CONFLICT, "当前阶段不允许修改专家检查单");
            ReviewRole role = item.getReviewRole();
            if (!task.expertReviewAssignments().isChecklistOwner(role, operator))
                throw new BusinessException(ErrorCode.FORBIDDEN, "只能填写本人获分配角色的检查单");
            taskProcessorAuthorizationService.requireCurrentTaskProcessor(task.getId(), operator);
            if (opinionMapper.findSubmissionsByTaskId(task.getId()).stream().anyMatch(s -> s.matches(expected, item.getReviewRole(), operator)))
                throw new BusinessException(ErrorCode.TASK_STATUS_CONFLICT, "该角色已经评审完成，不能修改检查单");
        } else {
            branches.requireCheckWriter(task, item, operator);
            // 尚未提交流程时允许修正分支检查单；修改后原评审完成结果失效，需要重新确认。
            opinionMapper.deleteReviewerSubmission(task.getId(),TaskStatus.valueOf(task.getStatus()),opinionRole(item),operator);
        }
    }

    private ReviewRole opinionRole(TaskCheckItemRecord item) {
        if (item.getReviewRole() != null) return item.getReviewRole();
        return switch (CheckItemScenario.valueOf(item.getCheckScene())) {
            case PROCESS_SELF -> ReviewRole.PROCESS;
            case STRUCTURE_SELF, STRUCTURE_MUTUAL -> ReviewRole.STRUCTURE;
            default -> mainContext(requireTaskExists(item.getTaskId())).reviewRole();
        };
    }

    static void validateCheckType(ReviewTaskRecord task, TaskCheckItemRecord item, CheckScene checkType) {
        if (checkType == null) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "请选择互检单类型");
        }
        CheckScene expected = switch (CheckItemScenario.valueOf(item.getCheckScene())) {
            case MAIN -> CheckScene.valueOf(task.workflowReviewType().name());
            case EXPERT_REVIEW -> item.getReviewRole() == null ? null : CheckScene.forReviewRole(item.getReviewRole());
            default -> CheckItemScenario.valueOf(item.getCheckScene()).branchCheckType();
        };
        if (expected == null) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "关联检查项缺少有效模板类型");
        }
        if (checkType != expected) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "互检单类型与关联检查项不一致，应为 " + expected.name());
        }
    }

    private void requireLeafCheckItem(TaskCheckItemRecord record) {
        if (isGroup(record, taskCheckItemMapper)) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "互检类别不能直接提交，必须提交其下检查项");
        }
    }

    static boolean isGroup(TaskCheckItemRecord record, TaskCheckItemMapper mapper) {
        return record.getParentId() == null && !mapper.hasParentTemplate(record.getItemId())
                || mapper.hasChildren(record.getTaskId(), record.getId());
    }

    private ReviewOpinionRecord createOrUpdateMutualOpinion(long taskId, TaskCheckItemRecord item, String comment, String richText,
                                                            String operatorEmployeeNo, String operatorName, boolean draft) {
        // comment 是问题描述，必须保留前端传入的纯文本；richText 仅保存富文本内容。
        // 未传富文本时才以 comment 作为富文本回显的兜底值，不能反向覆盖 comment。
        String opinionComment = normalizeText(comment);
        String opinionRichText = normalizeText(richText);
        if (!draft && opinionRichText.isBlank()) {
            opinionRichText = opinionComment;
        }
        ReviewOpinionRecord opinion = opinionMapper.findActiveMutualCheckItemOpinion(taskId, item.getId());
        if (opinion == null) {
            opinion = new ReviewOpinionRecord(); opinion.setId(opinionMapper.nextOpinionId()); opinion.setTaskId(taskId);
            opinion.setReviewRole(opinionRole(item));
            opinion.setOpinionType(OpinionType.MUTUAL_CHECK_ITEM);
            opinion.setSourceItemId(item.getId()); opinion.setSeverity(OpinionSeverity.GENERAL);
            opinion.setComment(opinionComment); opinion.setRichText(opinionRichText); opinion.setRaisedByEmployeeNo(operatorEmployeeNo); opinion.setRaisedByName(operatorName);
            opinion.setDraft(draft);
            opinion.setStatus(OpinionStatus.PENDING_REPLY.name()); opinionMapper.insert(opinion);
        } else {
            if (draft && !opinion.isDraft() && !isClosedOpinion(opinion)) {
                throw new BusinessException(ErrorCode.OPINION_STATUS_CONFLICT, "已提交的互检意见不能保存为草稿");
            }
            String originalStatus = opinion.getStatus();
            opinion.setComment(opinionComment); opinion.setRichText(opinionRichText); opinion.setDraft(draft);
            if (opinionMapper.updateOpinion(opinion) != 1) { throw new BusinessException(ErrorCode.VERSION_CONFLICT, "关联互检意见已被其他操作更新，请刷新后重试"); }
            // 已确认通过的检查项再次被判定为不合格时，重新进入待设计者答复状态。
            if (!OpinionStatus.PENDING_REPLY.name().equals(originalStatus)) {
                opinion.setStatus(OpinionStatus.PENDING_REPLY.name());
                if (opinionMapper.updateStatus(opinion) != 1) { throw new BusinessException(ErrorCode.VERSION_CONFLICT, "关联互检意见状态更新失败，请刷新后重试"); }
            }
        }
        return opinion;
    }

    private String normalizeText(String value) {
        return value == null ? "" : value.trim();
    }

    /**
     * 专家将检查项由不合格改回合格，等同于确认该项意见已经通过。
     * 此处直接更新关联互检意见，意见总览会将其纳入 confirmedPass 统计。
     */
    private void confirmMutualOpinionWhenCheckPass(long taskId, TaskCheckItemRecord item, boolean draft) {
        ReviewOpinionRecord opinion = opinionMapper.findActiveMutualCheckItemOpinion(taskId, item.getId());
        if (opinion == null) {
            return;
        }
        if (draft && !opinion.isDraft() && !isClosedOpinion(opinion)) {
            throw new BusinessException(ErrorCode.OPINION_STATUS_CONFLICT, "已提交的互检意见不能保存为草稿");
        }
        if (opinion.isDraft() != draft) {
            opinion.setDraft(draft);
            if (opinionMapper.updateOpinion(opinion) != 1) {
                throw new BusinessException(ErrorCode.VERSION_CONFLICT, "关联互检意见草稿状态更新失败，请刷新后重试");
            }
        }
        if (OpinionStatus.CONFIRMED_PASS.name().equals(opinion.getStatus())) {
            return;
        }
        opinion.setStatus(OpinionStatus.CONFIRMED_PASS.name());
        if (opinionMapper.updateStatus(opinion) != 1) {
            throw new BusinessException(ErrorCode.VERSION_CONFLICT, "关联互检意见状态更新失败，请刷新后重试");
        }
    }

    private boolean isClosedOpinion(ReviewOpinionRecord opinion) {
        return OpinionStatus.CONFIRMED_PASS.name().equals(opinion.getStatus())
                || OpinionStatus.WITHDRAWN.name().equals(opinion.getStatus());
    }

    private String itemNameOf(TaskCheckItemRecord record) {
        CheckItemTemplateRecord template = templateMapper.findSnapshotById(record.getItemId());
        if (template == null) {
            throw new BusinessException(ErrorCode.RESOURCE_NOT_FOUND, "互检检查项模板不存在");
        }
        return template.getItemName();
    }

    private String itemNameOf(TaskCheckItemRecord record, Map<Long, CheckItemTemplateRecord> templatesByItemId) {
        return templateOf(record, templatesByItemId).getItemName();
    }

    private CheckItemTemplateRecord templateOf(TaskCheckItemRecord record, Map<Long, CheckItemTemplateRecord> templatesByItemId) {
        CheckItemTemplateRecord template = templatesByItemId.get(record.getItemId());
        if (template == null) {
            throw new BusinessException(ErrorCode.RESOURCE_NOT_FOUND, "互检检查项模板不存在");
        }
        return template;
    }

    public record SubmitCheckItemCommand(CheckResult result, String comment, String richText) { }
    public record SubmitBatchItemCommand(long itemId, CheckResult result, String comment, String richText) { }

    public record CheckItemCategoryView(CheckItemCategoryInfo category, List<CheckItemListItemView> items) { }
    public record CheckItemCategoryInfo(Long id, String itemName, int sortNo) { }
    /**
     * 互检单查询子项：检查结论、文字意见和富文本只存在于可空 opinion 内，避免把同一信息平铺在 items 中。
     * 模板富文本不属于任务检查项列表响应，页面只使用检查项名称。
     */
    public record CheckItemListItemView(Long id, String itemName, int sortNo, CheckItemListOpinionView opinion,
                                        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_EMPTY)
                                        List<CheckItemListItemView> items) {
        static CheckItemListItemView from(TaskCheckItemRecord record, CheckItemTemplateRecord template, List<CheckItemListItemView> items) {
            CheckItemListOpinionView opinion = record.getCheckResult() == null ? null
                    : new CheckItemListOpinionView(CheckResult.valueOf(record.getCheckResult()), record.getComment(), record.getRichText());
            return new CheckItemListItemView(record.getId(), template.getItemName(), record.getSortNo(), opinion, items);
        }
    }
    public record CheckItemListOpinionView(CheckResult result, String comment, String richText) { }
    public record CheckItemView(Long id, String itemName, int sortNo,
                                CheckResult result, String comment, String richText, CheckItemOpinionView opinion,
                                CheckItemStatus status) {
        static CheckItemView from(TaskCheckItemRecord record, ReviewOpinionRecord opinion, String itemName, String raisedByName) {
            return new CheckItemView(record.getId(), itemName,
                    record.getSortNo(), record.getCheckResult() == null ? null : CheckResult.valueOf(record.getCheckResult()), record.getComment(), record.getRichText(),
                    opinion == null ? null : CheckItemOpinionView.from(opinion, raisedByName), CheckItemStatus.valueOf(record.getStatus()));
        }
    }
    public record CheckItemOpinionView(Long id, ReviewRole reviewRole, OpinionType opinionType, String comment, String richText, String raisedByEmployeeNo, String raisedByName, OpinionSeverity severity,
                                       OpinionStatus status, java.time.LocalDateTime createdAt) {
        static CheckItemOpinionView from(ReviewOpinionRecord opinion, String raisedByName) {
            return new CheckItemOpinionView(opinion.getId(), opinion.getReviewRole(), opinion.getOpinionType(), opinion.getComment(), opinion.getRichText(), opinion.getRaisedByEmployeeNo(),
                    raisedByName, opinion.getSeverity(), OpinionStatus.valueOf(opinion.getStatus()), opinion.getCreatedAt());
        }
    }
}

