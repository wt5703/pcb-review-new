package com.bms.task.infrastructure;

import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;
import java.util.List;

/**
 * @author 王涛
 * @date 2026-09-11
 * @description 定义 review_task 表的 MyBatis 数据访问契约，提供任务新增、更新、按标识查询及列表读取能力，不包含业务授权规则。
 */
@Mapper
public interface ReviewTaskMapper {
    /** 结构组长实际分配的互检人，只读投影，不向任务表冗余写入。 */
    String STRUCTURE_REVIEWER_COLUMN = "(SELECT b.reviewer_employee_no FROM pcb_review_branch b "
            + "WHERE b.task_id=review_task.id AND b.branch_type='STRUCTURE' AND b.delete_status=0 "
            + "AND CONCAT(',', review_task.review_roles, ',') LIKE '%,STRUCTURE,%') AS structureMutualCheckReviewerEmployeeNo, "
            + "(SELECT b.leader_employee_no FROM pcb_review_branch b WHERE b.task_id=review_task.id AND b.branch_type='STRUCTURE' "
            + "AND b.delete_status=0 AND CONCAT(',', review_task.review_roles, ',') LIKE '%,STRUCTURE,%') AS structureLeaderEmployeeNo, "
            + "COALESCE((SELECT f.operate_employee_no FROM task_flow_record f WHERE f.task_id=review_task.id AND f.delete_status=0 "
            + "AND f.action_code='START_PCB_MATUAL_REVIEW' ORDER BY f.id DESC LIMIT 1), "
            + "(SELECT CASE WHEN COUNT(*)=1 THEN MIN(w.employee_no) END FROM reviewer_whitelist w WHERE w.delete_status=0 "
            + "AND CONCAT(',', REPLACE(w.roles, ' ', ''), ',') LIKE '%,PCB-LEADER,%')) AS pcbLeaderEmployeeNo, ";

    @Insert("INSERT INTO review_task (optional_workflow_version, id, review_type, ecn_review_type, change_reason, cc_employee_nos, task_name, project_no, project_name, designer_employee_no, designer_name, design_name, pcb_type, " +
            "expected_completed_date, expert_leader_employee_no, expert_leader_name, review_roles, reviewer_assignments, assigned_reviewer_employee_nos, mutual_check_reviewer_employee_nos, review_description, task_status, initial_file_ids, version) " +
            "VALUES (#{optionalWorkflowVersion}, #{id}, #{reviewType}, #{ecnReviewType}, #{changeReason}, COALESCE(#{ccEmployeeNos}, ''), #{taskName}, COALESCE(#{projectNo}, ''), #{projectName}, #{designerEmployeeNo}, COALESCE(#{designerName}, CONCAT('设计者#', #{designerEmployeeNo})), #{designName}, #{pcbType}, " +
            "#{expectedCompletedDate}, #{expertLeaderEmployeeNo}, #{expertLeaderName}, COALESCE(#{reviewRoles}, ''), COALESCE(#{reviewerAssignments}, ''), COALESCE(#{assignedReviewerEmployeeNos}, ''), COALESCE(#{mutualCheckReviewerEmployeeNos}, ''), #{reviewDescription}, #{status}, #{initialFileIds}, #{version})")
    @Options(useGeneratedKeys = true, keyProperty = "id")
    int insert(ReviewTaskRecord record);

    @Select("SELECT " + STRUCTURE_REVIEWER_COLUMN + "optional_workflow_version AS optionalWorkflowVersion, id, review_type AS reviewType, ecn_review_type AS ecnReviewType, change_reason AS changeReason, cc_employee_nos AS ccEmployeeNos, task_name AS taskName, project_no AS projectNo, project_name AS projectName, designer_employee_no AS designerEmployeeNo, " +
            "designer_name AS designerName, design_name AS designName, pcb_type AS pcbType, expected_completed_date AS expectedCompletedDate, " +
            "expert_leader_employee_no AS expertLeaderEmployeeNo, expert_leader_name AS expertLeaderName, review_roles AS reviewRoles, reviewer_assignments AS reviewerAssignments, assigned_reviewer_employee_nos AS assignedReviewerEmployeeNos, mutual_check_reviewer_employee_nos AS mutualCheckReviewerEmployeeNos, review_description AS reviewDescription, " +
            "task_status AS status, initial_file_ids AS initialFileIds, version, created_at AS createdAt FROM review_task WHERE delete_status=0 AND id = #{id}")
    ReviewTaskRecord findById(long id);

    @Select("SELECT id FROM review_task WHERE delete_status=0 AND id=#{id} FOR UPDATE")
    Long lockById(long id);

    @Select("SELECT " + STRUCTURE_REVIEWER_COLUMN + "optional_workflow_version AS optionalWorkflowVersion, id, review_type AS reviewType, ecn_review_type AS ecnReviewType, change_reason AS changeReason, cc_employee_nos AS ccEmployeeNos, task_name AS taskName, project_no AS projectNo, project_name AS projectName, designer_employee_no AS designerEmployeeNo, " +
            "designer_name AS designerName, design_name AS designName, pcb_type AS pcbType, expected_completed_date AS expectedCompletedDate, " +
            "expert_leader_employee_no AS expertLeaderEmployeeNo, expert_leader_name AS expertLeaderName, review_roles AS reviewRoles, reviewer_assignments AS reviewerAssignments, assigned_reviewer_employee_nos AS assignedReviewerEmployeeNos, mutual_check_reviewer_employee_nos AS mutualCheckReviewerEmployeeNos, review_description AS reviewDescription, " +
            "task_status AS status, initial_file_ids AS initialFileIds, version FROM review_task WHERE delete_status=0 ORDER BY id")
    List<ReviewTaskRecord> findAll();

    /** 任务列表筛选和分页均在数据库执行；列表查询不按当前用户做数据隔离。 */
    @Select("<script>"
            + "SELECT COUNT(*) FROM review_task "
            + "<where>delete_status=0 "
            + "<if test='taskName != null and taskName != \"\"'>AND task_name LIKE CONCAT('%', #{taskName}, '%') </if>"
            + "<if test='projectNo != null and projectNo != \"\"'>AND project_no LIKE CONCAT('%', #{projectNo}, '%') </if>"
            + "<if test='projectName != null and projectName != \"\"'>AND project_name LIKE CONCAT('%', #{projectName}, '%') </if>"
            + "<if test='designerEmployeeNo != null and designerEmployeeNo != \"\"'>AND designer_employee_no=#{designerEmployeeNo} </if>"
            + "<if test='reviewType != null and reviewType != \"\"'>AND review_type=#{reviewType} </if>"
            + "<if test='statuses != null and statuses.size() > 0'>"
            + "AND task_status IN <foreach collection='statuses' item='status' open='(' separator=',' close=')'>#{status}</foreach> "
            + "</if>"
            + "<if test='taskId != null'>AND id=#{taskId} </if>"
            + "</where>"
            + "</script>")
    long countPage(@Param("taskName") String taskName, @Param("projectNo") String projectNo, @Param("projectName") String projectName,
                   @Param("designerEmployeeNo") String designerEmployeeNo, @Param("reviewType") String reviewType,
                   @Param("statuses") List<String> statuses, @Param("taskId") Long taskId);

    @Select("<script>"
            + "SELECT " + STRUCTURE_REVIEWER_COLUMN + "optional_workflow_version AS optionalWorkflowVersion, id, review_type AS reviewType, ecn_review_type AS ecnReviewType, change_reason AS changeReason, cc_employee_nos AS ccEmployeeNos, task_name AS taskName, project_no AS projectNo, project_name AS projectName, designer_employee_no AS designerEmployeeNo, "
            + "designer_name AS designerName, design_name AS designName, pcb_type AS pcbType, expected_completed_date AS expectedCompletedDate, "
            + "expert_leader_employee_no AS expertLeaderEmployeeNo, expert_leader_name AS expertLeaderName, review_roles AS reviewRoles, reviewer_assignments AS reviewerAssignments, "
            + "assigned_reviewer_employee_nos AS assignedReviewerEmployeeNos, mutual_check_reviewer_employee_nos AS mutualCheckReviewerEmployeeNos, review_description AS reviewDescription, task_status AS status, initial_file_ids AS initialFileIds, version, created_at AS createdAt, "
            + "EXISTS (SELECT 1 FROM review_opinion o WHERE delete_status=0 AND o.task_id=review_task.id AND o.is_no_opinion=FALSE) AS hasReviewOpinions "
            + "FROM review_task "
            + "<where>delete_status=0 "
            + "<if test='taskName != null and taskName != \"\"'>AND task_name LIKE CONCAT('%', #{taskName}, '%') </if>"
            + "<if test='projectNo != null and projectNo != \"\"'>AND project_no LIKE CONCAT('%', #{projectNo}, '%') </if>"
            + "<if test='projectName != null and projectName != \"\"'>AND project_name LIKE CONCAT('%', #{projectName}, '%') </if>"
            + "<if test='designerEmployeeNo != null and designerEmployeeNo != \"\"'>AND designer_employee_no=#{designerEmployeeNo} </if>"
            + "<if test='reviewType != null and reviewType != \"\"'>AND review_type=#{reviewType} </if>"
            + "<if test='statuses != null and statuses.size() > 0'>"
            + "AND task_status IN <foreach collection='statuses' item='status' open='(' separator=',' close=')'>#{status}</foreach> "
            + "</if>"
            + "<if test='taskId != null'>AND id=#{taskId} </if>"
            + "</where>"
            + "ORDER BY id DESC LIMIT #{limit} OFFSET #{offset}"
            + "</script>")
    List<ReviewTaskRecord> findPage(@Param("taskName") String taskName, @Param("projectNo") String projectNo, @Param("projectName") String projectName,
                                    @Param("designerEmployeeNo") String designerEmployeeNo, @Param("reviewType") String reviewType,
                                    @Param("statuses") List<String> statuses, @Param("taskId") Long taskId,
                                    @Param("offset") long offset, @Param("limit") int limit);

    /** 我的待办只需要处理中任务，避免将已结束任务加载到应用层再过滤。 */
    @Select("SELECT " + STRUCTURE_REVIEWER_COLUMN + "optional_workflow_version AS optionalWorkflowVersion, id, review_type AS reviewType, ecn_review_type AS ecnReviewType, change_reason AS changeReason, cc_employee_nos AS ccEmployeeNos, task_name AS taskName, project_no AS projectNo, project_name AS projectName, designer_employee_no AS designerEmployeeNo, "
            + "designer_name AS designerName, design_name AS designName, pcb_type AS pcbType, expected_completed_date AS expectedCompletedDate, "
            + "expert_leader_employee_no AS expertLeaderEmployeeNo, expert_leader_name AS expertLeaderName, review_roles AS reviewRoles, reviewer_assignments AS reviewerAssignments, assigned_reviewer_employee_nos AS assignedReviewerEmployeeNos, mutual_check_reviewer_employee_nos AS mutualCheckReviewerEmployeeNos, review_description AS reviewDescription, "
            + "task_status AS status, initial_file_ids AS initialFileIds, version, created_at AS createdAt, "
            + "EXISTS (SELECT 1 FROM review_opinion o WHERE delete_status=0 AND o.task_id=review_task.id AND o.is_no_opinion=FALSE) AS hasReviewOpinions, "
            + "CASE WHEN task_status='PENDING_FINISH' THEN EXISTS (SELECT 1 FROM task_flow_record flow WHERE delete_status=0 AND flow.task_id=review_task.id AND flow.to_status='PENDING_FINISH') ELSE FALSE END AS finishApprovalInitialized, "
            + "CASE WHEN task_status='MUTUAL_CHECK_REVIEWING' THEN COALESCE((SELECT flow.action_code='RETURN' FROM task_flow_record flow "
            + "WHERE flow.delete_status=0 AND flow.task_id=review_task.id AND flow.to_status='MUTUAL_CHECK_REVIEWING' ORDER BY flow.id DESC LIMIT 1), FALSE) ELSE FALSE END AS returnedToMutualCheck "
            + "FROM review_task WHERE delete_status=0 AND task_status NOT IN ('FINISHED', 'TERMINATED') ORDER BY id DESC")
    List<ReviewTaskRecord> findAllUnfinished();

    /** 工作台“本月已结束”仅统计当前设计者创建，并在指定自然月内结束的任务。 */
    @Select("SELECT COUNT(*) FROM review_task WHERE delete_status=0 AND designer_employee_no=#{designerEmployeeNo} AND task_status='FINISHED' "
            + "AND updated_at >= #{monthStart} AND updated_at < #{nextMonthStart}")
    long countFinishedByDesignerEmployeeNoInPeriod(@Param("designerEmployeeNo") String designerEmployeeNo,
                                                   @Param("monthStart") LocalDateTime monthStart,
                                                   @Param("nextMonthStart") LocalDateTime nextMonthStart);

    /** 提交任务或保存初始文件时，同步保存角色—专家分配，供邮件通知等后续流程读取。 */
    @Update("UPDATE review_task SET pcb_type=#{pcbType}, review_roles=#{reviewRoles}, reviewer_assignments=#{reviewerAssignments}, "
            + "task_status=#{status}, initial_file_ids=#{initialFileIds}, updated_at=CURRENT_TIMESTAMP WHERE delete_status=0 AND id=#{id}")
    int update(ReviewTaskRecord record);

    @Update("UPDATE review_task SET optional_workflow_version=2 WHERE delete_status=0 AND id=#{taskId}")
    int enablePcbBranches(long taskId);

    /** 取消初始文件上传时，同步去掉任务中冗余保存的文件主键。 */
    @Update("UPDATE review_task SET initial_file_ids=TRIM(BOTH ',' FROM REPLACE(CONCAT(',', COALESCE(initial_file_ids, ''), ','), "
            + "CONCAT(',', #{fileRecordId}, ','), ',')), updated_at=CURRENT_TIMESTAMP WHERE delete_status=0 AND id=#{taskId}")
    int removeInitialFileId(@Param("taskId") long taskId, @Param("fileRecordId") long fileRecordId);

    /** 仅维护当前流程节点待处理人员，不覆盖创建任务时保存的 reviewer_assignments。 */
    @Update("UPDATE review_task SET assigned_reviewer_employee_nos=#{assignedReviewerEmployeeNos}, " +
            "mutual_check_reviewer_employee_nos=COALESCE(#{mutualCheckReviewerEmployeeNos}, mutual_check_reviewer_employee_nos), " +
            "updated_at=CURRENT_TIMESTAMP WHERE delete_status=0 AND id=#{id}")
    int updateAssignedReviewerEmployeeNos(ReviewTaskRecord record);

    @Update("UPDATE review_task SET review_type=#{reviewType}, ecn_review_type=#{ecnReviewType}, change_reason=#{changeReason}, cc_employee_nos=#{ccEmployeeNos}, task_name=#{taskName}, project_no=#{projectNo}, project_name=#{projectName}, designer_name=#{designerName}, "
            + "design_name=#{designName}, pcb_type=#{pcbType}, expected_completed_date=#{expectedCompletedDate}, expert_leader_employee_no=#{expertLeaderEmployeeNo}, "
            + "expert_leader_name=#{expertLeaderName}, review_roles=#{reviewRoles}, reviewer_assignments=#{reviewerAssignments}, assigned_reviewer_employee_nos=#{assignedReviewerEmployeeNos}, mutual_check_reviewer_employee_nos=COALESCE(#{mutualCheckReviewerEmployeeNos}, mutual_check_reviewer_employee_nos), review_description=#{reviewDescription}, updated_at=CURRENT_TIMESTAMP "
            + "WHERE delete_status=0 AND id=#{id} AND task_status IN ('DRAFT', 'PENDING_INITIATION')")
    int updateDraft(ReviewTaskRecord record);

    /** 任务基本信息独立修改，不改变任务状态、评审角色或流程分配。 */
    @Update("UPDATE review_task SET project_no=#{projectNo}, project_name=#{projectName}, updated_at=CURRENT_TIMESTAMP "
            + "WHERE delete_status=0 AND id=#{id} AND task_status NOT IN ('FINISHED', 'TERMINATED')")
    int updateBasicInfo(ReviewTaskRecord record);

    /** 管理员修改已完成任务的完整基础信息，保留当前流程状态和待办快照。 */
    @Update("UPDATE review_task SET review_type=#{reviewType}, ecn_review_type=#{ecnReviewType}, change_reason=#{changeReason}, cc_employee_nos=#{ccEmployeeNos}, task_name=#{taskName}, project_no=#{projectNo}, project_name=#{projectName}, designer_employee_no=#{designerEmployeeNo}, designer_name=#{designerName}, design_name=#{designName}, pcb_type=#{pcbType}, expected_completed_date=#{expectedCompletedDate}, expert_leader_employee_no=#{expertLeaderEmployeeNo}, expert_leader_name=#{expertLeaderName}, review_roles=#{reviewRoles}, reviewer_assignments=#{reviewerAssignments}, review_description=#{reviewDescription}, updated_at=CURRENT_TIMESTAMP WHERE delete_status=0 AND id=#{id}")
    int updateAdmin(ReviewTaskRecord record);

    @Select("SELECT id FROM outbox_event WHERE delete_status=0 AND aggregate_type='REVIEW_TASK' AND aggregate_id=#{taskId} FOR UPDATE")
    List<Long> lockTaskOutbox(long taskId);

    @Update("UPDATE notification_send_record SET delete_status=1 WHERE delete_status=0 AND (task_id=#{taskId} OR outbox_event_id IN "
            + "(SELECT id FROM outbox_event WHERE aggregate_type='REVIEW_TASK' AND aggregate_id=#{taskId}))")
    int deleteTaskNotifications(long taskId);

    @Update("UPDATE outbox_event SET delete_status=1 WHERE delete_status=0 AND aggregate_type='REVIEW_TASK' AND aggregate_id=#{taskId}")
    int deleteTaskOutbox(long taskId);

    @Update("UPDATE opinion_reply SET delete_status=1 WHERE delete_status=0 AND opinion_id IN (SELECT id FROM review_opinion WHERE task_id=#{taskId})")
    int deleteTaskOpinionReplies(long taskId);

    @Update("UPDATE opinion_confirmation SET delete_status=1 WHERE delete_status=0 AND opinion_id IN (SELECT id FROM review_opinion WHERE task_id=#{taskId})")
    int deleteTaskOpinionConfirmations(long taskId);

    @Update("UPDATE review_opinion SET delete_status=1 WHERE delete_status=0 AND task_id=#{taskId}")
    int deleteTaskOpinions(long taskId);

    @Update("UPDATE review_submission SET delete_status=1 WHERE delete_status=0 AND task_id=#{taskId}")
    int deleteTaskReviewSubmissions(long taskId);

    @Update("UPDATE task_check_item SET delete_status=1 WHERE delete_status=0 AND task_id=#{taskId}")
    int deleteTaskCheckItems(long taskId);

    @Update("UPDATE review_file SET delete_status=1 WHERE delete_status=0 AND task_id=#{taskId}")
    int deleteTaskFileRecords(long taskId);

    @Update("UPDATE task_flow_record SET delete_status=1 WHERE delete_status=0 AND task_id=#{taskId}")
    int deleteTaskFlowRecords(long taskId);

    @Update("UPDATE task_archive_snapshot SET delete_status=1 WHERE delete_status=0 AND task_id=#{taskId}")
    int deleteTaskArchive(long taskId);

    @Update("UPDATE pcb_review_branch SET delete_status=1 WHERE delete_status=0 AND task_id=#{taskId}")
    int deleteTaskBranches(long taskId);

    @Update("UPDATE review_task SET delete_status=1 WHERE delete_status=0 AND id=#{taskId}")
    int deleteById(long taskId);
}
