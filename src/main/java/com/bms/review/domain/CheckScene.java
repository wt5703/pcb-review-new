package com.bms.review.domain;

/** MAIN 为原 PCB/原理图互检；其他场景按人员和分支轮次隔离结果。 */
public enum CheckScene { MAIN, EXPERT_REVIEW, PROCESS_SELF, STRUCTURE_SELF, STRUCTURE_MUTUAL }
