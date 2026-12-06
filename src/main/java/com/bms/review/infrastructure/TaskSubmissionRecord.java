package com.bms.review.infrastructure;

import com.bms.task.domain.TaskStatus;
import com.bms.review.domain.ReviewRole;

/** 批量查询任务评审完成记录时携带任务标识，避免工作台逐任务查询。 */
public record TaskSubmissionRecord(Long taskId, TaskStatus reviewStage, ReviewRole reviewRole,
                                   String reviewerEmployeeNo) {
    public ReviewSubmissionRecord submission() {
        return new ReviewSubmissionRecord(reviewStage, reviewRole, reviewerEmployeeNo);
    }
}
