package com.bms.domain;

import com.bms.task.domain.*;
import com.bms.review.domain.ReviewRole;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

/** 使用生产构造和推进方法验证任务生命周期。 */
class TaskLifecycleTest {
    @Test void pcbTaskMustHavePcbTypeAndInitialFileBeforeSubmit() {
        assertThatThrownBy(task(null, List.of())::submit).hasMessageContaining("初始设计文件");
        assertThatThrownBy(task(null, List.of(100L))::submit).hasMessageContaining("PCB类型");
        var task = task("BMU", List.of(100L));
        task.submit();
        assertThat(task.status()).isEqualTo(TaskStatus.PCB_EXPERT_REVIEWING);
    }
    @Test void finishedTaskCannotMoveOrSubmitAgain() {
        var task = task("BMU", List.of(100L));
        task.submit(); task.moveTo(TaskStatus.FINISHED);
        assertThatThrownBy(() -> task.moveTo(TaskStatus.PCB_EXPERT_REVIEWING)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(task::submit).isInstanceOf(IllegalStateException.class);
    }
    private ReviewTask task(String pcbType, List<Long> files) {
        return ReviewTask.restore(1L, ReviewType.PCB, "任务", "P1", "项目", "BMS020", "设计者", "PCB-A", pcbType,
                LocalDate.now(), "BMS001", "组长", List.of(ReviewRole.PCB), List.of(), null, TaskStatus.DRAFT, files, TaskReviewOptions.EMPTY);
    }
}
