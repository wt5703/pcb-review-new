package com.bms.task.application;

import com.bms.task.infrastructure.ReviewTaskRecord;
import com.bms.workflow.application.WorkflowStateViewService;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * @deprecated 状态投影已归 workflow 模块统一维护；保留该门面以避免改动现有任务查询调用方。
 */
@Deprecated
@Service
public class TaskStatusViewService {
    private final WorkflowStateViewService workflowStateViewService;

    public TaskStatusViewService(WorkflowStateViewService workflowStateViewService) {
        this.workflowStateViewService = workflowStateViewService;
    }

    public List<TaskStatusView> forTask(long taskId) {
        return workflowStateViewService.forTask(taskId);
    }

    public List<TaskStatusView> forTask(ReviewTaskRecord task) {
        return workflowStateViewService.forTask(task);
    }
}
