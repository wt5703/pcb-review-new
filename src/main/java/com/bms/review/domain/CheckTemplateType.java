package com.bms.review.domain;

/** 检查单用途；结构自检和结构互检共用 STRUCTURE 模板，与任务评审类型独立。 */
public enum CheckTemplateType {
    PCB, SCHEMATIC, EMC, PROCESS, STRUCTURE, ECN;

    public String displayName() {
        return switch (this) {
            case PCB -> "PCB";
            case SCHEMATIC -> "原理图";
            case EMC -> "EMC";
            case PROCESS -> "工艺";
            case STRUCTURE -> "结构";
            case ECN -> "ECN";
        };
    }
}
