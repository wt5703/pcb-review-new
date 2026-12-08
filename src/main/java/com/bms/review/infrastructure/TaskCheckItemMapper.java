package com.bms.review.infrastructure;

import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;

/**
 * @author 王涛
 * @date 2026-09-15
 * @description 定义任务内检查项实例的数据访问接口，支持模板同步后的新增、显示字段刷新、任务查询和检查结论提交。
 */
@Mapper
public interface TaskCheckItemMapper {
    @Update("UPDATE task_check_item SET delete_status=1 WHERE delete_status=0 AND task_id=#{taskId} AND check_scene='MAIN'")
    int retireMutualCheckItems(long taskId);

    @Update("UPDATE task_check_item SET check_result='PASS', check_status='COMPLETED', updated_at=CURRENT_TIMESTAMP WHERE delete_status=0 AND task_id=#{taskId} AND id=#{id}")
    int markConfirmedPass(long taskId, long id);
    @Update("UPDATE task_check_item SET delete_status=1 WHERE delete_status=0 AND task_id=#{taskId} AND id=#{id} AND check_status='PENDING' AND check_result IS NULL AND (check_comment IS NULL OR check_comment='') AND (rich_text IS NULL OR rich_text='')")
    int deleteUnfilledSnapshot(long taskId, long id);
    @Select("SELECT COALESCE(MAX(id), 0) + 1 FROM task_check_item")
    long nextId();

    @Insert("INSERT INTO task_check_item (review_role, check_scene, checker_employee_no, branch_round, id, task_id, item_id, parent_id, sort_no, check_status) "
            + "VALUES (#{reviewRole}, #{checkScene}, #{checkerEmployeeNo}, #{branchRound}, #{id}, #{taskId}, #{itemId}, #{parentId}, #{sortNo}, #{status})")
    int insert(TaskCheckItemRecord record);

    @Update("UPDATE task_check_item SET parent_id=#{parentId}, sort_no=#{sortNo}, updated_at=CURRENT_TIMESTAMP "
            + "WHERE delete_status=0 AND task_id=#{taskId} AND id=#{id}")
    int refreshTemplateSnapshot(TaskCheckItemRecord record);

    @Select("SELECT review_role AS reviewRole, check_scene AS checkScene, checker_employee_no AS checkerEmployeeNo, branch_round AS branchRound, id, task_id AS taskId, item_id AS itemId, parent_id AS parentId, sort_no AS sortNo, "
            + "check_result AS checkResult, check_comment AS comment, rich_text AS richText, check_status AS status FROM task_check_item WHERE delete_status=0 AND task_id=#{taskId} AND check_scene='MAIN' ORDER BY sort_no, id")
    List<TaskCheckItemRecord> findByTaskId(long taskId);

    @Select("SELECT review_role AS reviewRole, check_scene AS checkScene, checker_employee_no AS checkerEmployeeNo, branch_round AS branchRound, id, task_id AS taskId, item_id AS itemId, parent_id AS parentId, sort_no AS sortNo, "
            + "check_result AS checkResult, check_comment AS comment, rich_text AS richText, check_status AS status FROM task_check_item WHERE delete_status=0 AND task_id=#{taskId} AND id=#{id}")
    TaskCheckItemRecord findByTaskIdAndId(long taskId, long id);

    @Select("SELECT review_role AS reviewRole, check_scene AS checkScene, checker_employee_no AS checkerEmployeeNo, branch_round AS branchRound, "
            + "id, task_id AS taskId, item_id AS itemId, parent_id AS parentId, sort_no AS sortNo, "
            + "check_result AS checkResult, check_comment AS comment, rich_text AS richText, check_status AS status "
            + "FROM task_check_item WHERE delete_status=0 AND task_id=#{taskId} AND check_scene=#{scene} "
            + "AND checker_employee_no=#{employeeNo} AND branch_round=#{round} ORDER BY sort_no,id")
    List<TaskCheckItemRecord> findByScene(long taskId, String scene, String employeeNo, int round);

    @Select("SELECT review_role AS reviewRole, check_scene AS checkScene, checker_employee_no AS checkerEmployeeNo, branch_round AS branchRound, "
            + "id, task_id AS taskId, item_id AS itemId, parent_id AS parentId, sort_no AS sortNo, check_result AS checkResult, "
            + "check_comment AS comment, rich_text AS richText, check_status AS status FROM task_check_item "
            + "WHERE delete_status=0 AND task_id=#{taskId} AND check_scene='EXPERT_REVIEW' AND checker_employee_no=#{employeeNo} AND review_role=#{reviewRole} ORDER BY sort_no,id")
    List<TaskCheckItemRecord> findExpertItems(long taskId, String employeeNo, com.bms.review.domain.ReviewRole reviewRole);

    @Select("SELECT EXISTS (SELECT 1 FROM task_check_item WHERE delete_status=0 AND task_id=#{taskId} AND parent_id=#{parentId})")
    boolean hasChildren(Long taskId, long parentId);

    @Update("UPDATE task_check_item SET check_result=#{checkResult}, check_comment=#{comment}, rich_text=#{richText}, check_status=#{status}, "
            + "updated_at=CURRENT_TIMESTAMP WHERE delete_status=0 AND id=#{id} AND task_id=#{taskId}")
    int submit(TaskCheckItemRecord record);
}
