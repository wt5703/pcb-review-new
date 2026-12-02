package com.bms.review.domain;

import java.util.Arrays;

/**
 * @author 王涛
 * @date 2026-09-29
 * @description 白名单可配置的人员类别
 */
public enum ReviewerWhitelistRole {
    HARDWARE_EXPERT("硬件评审", ReviewRole.HARDWARE),
    EMC_EXPERT("EMC评审", ReviewRole.EMC),
    PCB_EXPERT("PCB评审", ReviewRole.PCB),
    PROCESS_EXPERT("工艺评审", ReviewRole.PROCESS),
    STRUCTURE_EXPERT("结构评审", ReviewRole.STRUCTURE);

    private final String displayName;
    private final ReviewRole reviewRole;

    ReviewerWhitelistRole(String displayName, ReviewRole reviewRole) {
        this.displayName = displayName;
        this.reviewRole = reviewRole;
    }

    public String displayName() {
        return displayName;
    }

    public ReviewRole reviewRole() {
        return reviewRole;
    }

    public static ReviewerWhitelistRole fromReviewRole(ReviewRole reviewRole) {
        return Arrays.stream(values())
                .filter(value -> value.reviewRole == reviewRole)
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("未配置白名单角色：" + reviewRole));
    }
}
