package com.bms.review.domain;

/** 任务检查项保存的流程场景，用于区分主互检、专家检查和各分支的检查项。 */
public enum CheckItemScenario {
    MAIN, EXPERT_REVIEW, PROCESS_SELF, STRUCTURE_SELF, STRUCTURE_MUTUAL;

    public CheckScene branchCheckType() {
        return switch (this) {
            case PROCESS_SELF -> CheckScene.PROCESS;
            case STRUCTURE_SELF -> CheckScene.STRUCTURE_SELF;
            case STRUCTURE_MUTUAL -> CheckScene.STRUCTURE;
            default -> throw new IllegalArgumentException("当前场景没有工艺或结构分支类型");
        };
    }
}
