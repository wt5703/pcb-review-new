package com.bms.review.application;

import com.bms.review.domain.ReviewRole;

/** 评审人已确认完成；由 workflow 在同一事务中处理对应分支的后续状态。 */
public record ReviewCompletedEvent(long taskId, ReviewRole reviewRole, String reviewerEmployeeNo) { }
