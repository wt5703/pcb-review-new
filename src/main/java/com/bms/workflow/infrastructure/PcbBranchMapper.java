package com.bms.workflow.infrastructure;

import org.apache.ibatis.annotations.*;
import java.util.List;

/** 工艺结构分支进度持久化；更新不改逻辑删除标记。 */
@Mapper
public interface PcbBranchMapper {
    @Select("SELECT task_id AS taskId, branch_type AS branchType, round_no AS roundNo, branch_status AS status, "
            + "engineer_employee_no AS engineerEmployeeNo, leader_employee_no AS leaderEmployeeNo, "
            + "reviewer_employee_no AS reviewerEmployeeNo, initial_files_uploaded AS initialFilesUploaded "
            + "FROM pcb_review_branch WHERE delete_status=0 AND task_id=#{taskId} ORDER BY branch_type")
    List<PcbBranchRecord> findByTaskId(long taskId);

    @Insert("INSERT INTO pcb_review_branch(task_id, branch_type, round_no, branch_status, engineer_employee_no, initial_files_uploaded) "
            + "VALUES(#{taskId}, #{branchType}, #{roundNo}, #{status}, #{engineerEmployeeNo}, #{initialFilesUploaded})")
    int insert(PcbBranchRecord record);

    @Update("UPDATE pcb_review_branch SET round_no=#{roundNo}, branch_status=#{status}, engineer_employee_no=#{engineerEmployeeNo}, "
            + "leader_employee_no=#{leaderEmployeeNo}, reviewer_employee_no=#{reviewerEmployeeNo}, initial_files_uploaded=#{initialFilesUploaded}, "
            + "updated_at=CURRENT_TIMESTAMP WHERE delete_status=0 AND task_id=#{taskId} AND branch_type=#{branchType}")
    int update(PcbBranchRecord record);
}
