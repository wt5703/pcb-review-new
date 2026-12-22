package com.bms.review.domain;

/** 互检单类型。 */
public enum CheckScene {
    PCB, SCHEMATIC, EMC, PROCESS, STRUCTURE, STRUCTURE_SELF;

    public ReviewRole reviewRole() {
        return switch (this) {
            case SCHEMATIC -> ReviewRole.HARDWARE;
            case STRUCTURE_SELF -> ReviewRole.STRUCTURE;
            default -> ReviewRole.valueOf(name());
        };
    }

    public static CheckScene fromCode(String code) {
        if (code == null || code.isBlank()) {
            return null;
        }
        String value = code.trim();
        return "HARDWARE".equals(value) ? SCHEMATIC : valueOf(value);
    }

    public static CheckScene forReviewRole(ReviewRole reviewRole) {
        return fromCode(reviewRole.name());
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
