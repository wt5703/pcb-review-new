package com.bms.review.domain;

/** 按具体用途划分的检查单模板类型。 */
public enum CheckScene {
    PCB, SCHEMATIC, EMC, PROCESS, STRUCTURE, STRUCTURE_SELF;

    public ReviewRole reviewRole() {
        return switch (this) {
            case SCHEMATIC -> ReviewRole.HARDWARE;
            case STRUCTURE_SELF -> ReviewRole.STRUCTURE;
            default -> ReviewRole.valueOf(name());
        };
    }

    public static CheckScene forReviewRole(ReviewRole reviewRole) {
        return reviewRole == ReviewRole.HARDWARE ? SCHEMATIC : valueOf(reviewRole.name());
    }

    public String displayName() {
        return switch (this) {
            case PCB -> "PCB";
            case SCHEMATIC -> "原理图";
            case EMC -> "EMC";
            case PROCESS -> "工艺";
            case STRUCTURE -> "结构互检";
            case STRUCTURE_SELF -> "结构自检";
        };
    }
}
