package com.bms.review.domain;

/** 按具体用途划分的检查单模板类型。 */
public enum CheckScene {
    PCB, HARDWARE, EMC, PROCESS, STRUCTURE, STRUCTURE_SELF;

    public String templateCode() {
        return this == HARDWARE ? "SCHEMATIC" : name();
    }

    public static CheckScene fromTemplateCode(String code) {
        return "SCHEMATIC".equals(code) ? HARDWARE : valueOf(code);
    }

    public String branchStorageCode() {
        return switch (this) {
            case PROCESS -> "PROCESS_SELF";
            case STRUCTURE -> "STRUCTURE_MUTUAL";
            case STRUCTURE_SELF -> name();
            default -> throw new IllegalArgumentException("非分支检查单类型");
        };
    }

    public static CheckScene fromBranchStorageCode(String code) {
        return switch (code) {
            case "PROCESS_SELF" -> PROCESS;
            case "STRUCTURE_MUTUAL" -> STRUCTURE;
            case "STRUCTURE_SELF" -> STRUCTURE_SELF;
            default -> throw new IllegalArgumentException("未知的分支检查单");
        };
    }

    public ReviewRole reviewRole() {
        return switch (this) {
            case HARDWARE -> ReviewRole.HARDWARE;
            case STRUCTURE_SELF -> ReviewRole.STRUCTURE;
            default -> ReviewRole.valueOf(name());
        };
    }

    public static CheckScene forReviewRole(ReviewRole reviewRole) {
        return reviewRole == ReviewRole.HARDWARE ? HARDWARE : valueOf(reviewRole.name());
    }

    public String displayName() {
        return switch (this) {
            case PCB -> "PCB";
            case HARDWARE -> "原理图";
            case EMC -> "EMC";
            case PROCESS -> "工艺";
            case STRUCTURE -> "结构互检";
            case STRUCTURE_SELF -> "结构自检";
        };
    }
}
