package com.bms.review.infrastructure;

import com.bms.review.domain.ReviewRole;
import com.bms.task.domain.TaskStatus;

/** 当前轮次的显式评审完成记录，独立于意见是否通过；互检固定项和额外意见共用一次完成操作。 */
public record ReviewSubmissionRecord(TaskStatus reviewStage, ReviewRole reviewRole, String reviewerEmployeeNo) {
    public boolean matches(TaskStatus stage, ReviewRole role, String employeeNo) {
        return reviewStage == stage && reviewRole == role && reviewerEmployeeNo.equals(employeeNo);
    }
}
