package com.bms.workflow.interfaces;

import com.bms.common.BusinessException;
import com.bms.common.ErrorCode;
import com.bms.review.application.ReviewerWhitelistApplicationService;
import com.bms.review.domain.ReviewerWhitelistRole;
import com.bms.task.domain.TaskReviewerAssignment;
import com.bms.workflow.application.WorkflowApplicationService.TransitionBatchCommand;
import org.springframework.stereotype.Component;

import java.util.List;

/** 将流程 JSON 中的业务数据转换为应用服务命令；流程动作由应用服务根据任务上下文推导。 */
@Component
final class WorkflowTransitionRequestMapper {
    private final ReviewerWhitelistApplicationService whitelist;

    WorkflowTransitionRequestMapper(ReviewerWhitelistApplicationService whitelist) {
        this.whitelist = whitelist;
    }

    TransitionBatchCommand map(TransitionRequest request) {
        if (!request.getReviewerAssignments().isEmpty()) return withSchematicExperts(request);
        return new TransitionBatchCommand(List.of(), request.getComment(), request.getReviewerEmployeeNos());
    }

    private TransitionBatchCommand withSchematicExperts(TransitionRequest request) {
        if (!request.getReviewerEmployeeNos().isEmpty()) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR,
                    "原理图专家分配必须按 reviewerAssignments 传递角色和人员");
        }
        List<TaskReviewerAssignment> assignments = request.getReviewerAssignments().stream()
                .map(assignment -> new TaskReviewerAssignment(assignment.getReviewRole(),
                        resolveEmployeeNos(ReviewerWhitelistRole.fromReviewRole(assignment.getReviewRole()),
                                assignment.getReviewerEmployeeNos())))
                .toList();
        return new TransitionBatchCommand(List.of(), request.getComment(), List.of(), assignments);
    }

    private List<String> resolveEmployeeNos(ReviewerWhitelistRole role, List<String> employeeNos) {
        return whitelist.findByRoleAndEmployeeNos(role, employeeNos).stream()
                .map(ReviewerWhitelistApplicationService.WhitelistPersonView::employeeNo)
                .toList();
    }

}
