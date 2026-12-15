package com.bms.review.domain;

/** 评审人已确认完成指定任务的某个评审角色。 */
public record ReviewCompletedEvent(long taskId, ReviewRole reviewRole, String reviewerEmployeeNo) { }
