package com.bms.scrap.application;

import com.bms.common.BusinessException;
import com.bms.common.ErrorCode;
import com.bms.scrap.domain.ScrapStatus;
import com.bms.scrap.infrastructure.ScrapTaskMapper;
import org.springframework.stereotype.Service;

/** 报废文件复用 review_file 存储，仅保留报废单及仓库节点的访问校验。 */
@Service
public class ScrapFileAccessService {
    private final ScrapTaskMapper tasks;
    private final ScrapTaskDirectory directory;

    public ScrapFileAccessService(ScrapTaskMapper tasks, ScrapTaskDirectory directory) {
        this.tasks = tasks;
        this.directory = directory;
    }

    /** 由文件应用服务在上传、取消上传的事务内锁定报废单。 */
    public void requireWarehouseOperator(long taskId, String employeeNo) {
        var task = tasks.lock(taskId);
        if (task == null) throw new BusinessException(ErrorCode.RESOURCE_NOT_FOUND, "报废任务不存在");
        if (task.status() != ScrapStatus.WAREHOUSE_PROCESSING) {
            throw new BusinessException(ErrorCode.TASK_STATUS_CONFLICT, "仅仓库处理节点可以上传或取消报废附件");
        }
        directory.requireOperator(task.status(), task.creatorEmployeeNo(), employeeNo);
    }

    public void requireTask(long taskId) {
        if (tasks.find(taskId) == null) {
            throw new BusinessException(ErrorCode.RESOURCE_NOT_FOUND, "报废任务不存在");
        }
    }
}
