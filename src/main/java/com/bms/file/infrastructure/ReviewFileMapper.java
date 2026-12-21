package com.bms.file.infrastructure;

import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/**
 * @author 王涛
 * @date 2026-09-16
 * @description 定义 review_file 表的文件读写操作，按任务和文件类别查询当前有效文件，不承担文件权限判断。
 */
@Mapper
public interface ReviewFileMapper {
    @Select("SELECT COALESCE(MAX(id), 0) + 1 FROM review_file")
    long nextId();

    @Select("SELECT branch_round AS branchRound, branch_step AS branchStep, id, task_id AS taskId, file_category AS fileCategory, "
            + "file_id AS fileId, file_name AS fileName, file_format AS fileFormat, file_size AS fileSize, md5, resource_path AS resourcePath, "
            + "is_latest AS latest, uploaded_by_employee_no AS uploadedByEmployeeNo, uploaded_at AS uploadedAt, uploaded_stage AS uploadedStage FROM review_file WHERE delete_status=0 AND id=#{id}")
    ReviewFileRecord findById(long id);

    @Select("SELECT branch_round AS branchRound, branch_step AS branchStep, id, task_id AS taskId, file_category AS fileCategory, "
            + "file_id AS fileId, file_name AS fileName, file_format AS fileFormat, file_size AS fileSize, md5, resource_path AS resourcePath, "
            + "is_latest AS latest, uploaded_by_employee_no AS uploadedByEmployeeNo, uploaded_at AS uploadedAt, uploaded_stage AS uploadedStage FROM review_file WHERE delete_status=0 AND file_id=#{fileId}")
    ReviewFileRecord findByFileId(String fileId);

    @Select("SELECT branch_round AS branchRound, branch_step AS branchStep, id, task_id AS taskId, file_category AS fileCategory, file_name AS fileName, "
            + "file_id AS fileId, file_format AS fileFormat, file_size AS fileSize, md5, resource_path AS resourcePath, is_latest AS latest, uploaded_by_employee_no AS uploadedByEmployeeNo, uploaded_at AS uploadedAt, uploaded_stage AS uploadedStage "
            + "FROM review_file WHERE delete_status=0 AND task_id=#{taskId} AND is_latest=TRUE ORDER BY id")
    java.util.List<ReviewFileRecord> findLatestByTaskId(long taskId);

    @Select("SELECT branch_round AS branchRound, branch_step AS branchStep, id, task_id AS taskId, file_category AS fileCategory, file_name AS fileName, "
            + "file_id AS fileId, file_format AS fileFormat, file_size AS fileSize, md5, resource_path AS resourcePath, is_latest AS latest, uploaded_by_employee_no AS uploadedByEmployeeNo, uploaded_at AS uploadedAt, uploaded_stage AS uploadedStage "
            + "FROM review_file WHERE delete_status=0 AND task_id=#{taskId} ORDER BY uploaded_at DESC, id DESC")
    java.util.List<ReviewFileRecord> findByTaskId(long taskId);

    @Select("<script>SELECT branch_round AS branchRound, branch_step AS branchStep, id, task_id AS taskId, file_category AS fileCategory, file_name AS fileName, "
            + "file_id AS fileId, file_format AS fileFormat, file_size AS fileSize, md5, resource_path AS resourcePath, is_latest AS latest, uploaded_by_employee_no AS uploadedByEmployeeNo, uploaded_at AS uploadedAt, uploaded_stage AS uploadedStage "
            + "FROM review_file WHERE delete_status=0 AND task_id=#{taskId} AND id IN <foreach collection='ids' item='id' open='(' separator=',' close=')'>#{id}</foreach> ORDER BY uploaded_at DESC, id DESC</script>")
    java.util.List<ReviewFileRecord> findRetainedFiles(long taskId, java.util.List<Long> ids);

    @Select("SELECT branch_round AS branchRound, branch_step AS branchStep, id, task_id AS taskId, file_category AS fileCategory, file_name AS fileName, "
            + "file_id AS fileId, file_format AS fileFormat, file_size AS fileSize, md5, resource_path AS resourcePath, is_latest AS latest, uploaded_by_employee_no AS uploadedByEmployeeNo, uploaded_at AS uploadedAt, uploaded_stage AS uploadedStage "
            + "FROM review_file WHERE delete_status=0 AND task_id=#{taskId} AND file_category=#{fileCategory} AND is_latest=TRUE ORDER BY uploaded_at DESC, id DESC")
    java.util.List<ReviewFileRecord> findLatestByTaskIdAndCategory(long taskId, String fileCategory);

    @Update("UPDATE review_file SET is_latest=FALSE WHERE delete_status=0 AND task_id=#{taskId} AND file_category=#{fileCategory} AND is_latest=TRUE")
    int markLatestAsHistorical(long taskId, String fileCategory);

    @Update("""
            <script>
            UPDATE review_file SET is_latest=FALSE
            WHERE delete_status=0 AND task_id=#{taskId} AND file_category=#{fileCategory} AND is_latest=TRUE
              AND id NOT IN
              <foreach collection="retainedIds" item="id" open="(" separator="," close=")">#{id}</foreach>
            </script>
            """)
    int markOmittedInitialFilesAsHistorical(long taskId, String fileCategory, java.util.List<Long> retainedIds);

    @Update("UPDATE review_file SET task_id=#{taskId}, file_category=#{fileCategory}, "
            + "is_latest=TRUE, uploaded_stage=#{uploadedStage} WHERE delete_status=0 AND id=#{id} AND task_id IS NULL")
    int bindToTask(ReviewFileRecord record);

    /**
     * 取消上传只解除文件与任务的关联，不删除公司资源服务中的原始文件。
     */
    @Update("UPDATE review_file SET task_id=NULL, uploaded_stage=NULL, is_latest=FALSE "
            + "WHERE delete_status=0 AND task_id=#{taskId} AND file_id=#{fileId}")
    int unbindFromTask(long taskId, String fileId);

    /** 取消最新版本后，用该类别最近的历史版本恢复为当前有效文件。 */
    @Select("SELECT branch_round AS branchRound, branch_step AS branchStep, id, task_id AS taskId, file_category AS fileCategory, file_id AS fileId, file_name AS fileName, "
            + "file_format AS fileFormat, file_size AS fileSize, md5, resource_path AS resourcePath, is_latest AS latest, "
            + "uploaded_by_employee_no AS uploadedByEmployeeNo, uploaded_at AS uploadedAt, uploaded_stage AS uploadedStage "
            + "FROM review_file WHERE delete_status=0 AND task_id=#{taskId} AND file_category=#{fileCategory} AND is_latest=FALSE "
            + "ORDER BY uploaded_at DESC, id DESC LIMIT 1")
    ReviewFileRecord findLatestHistoricalByTaskIdAndCategory(long taskId, String fileCategory);

    @Update("UPDATE review_file SET is_latest=TRUE WHERE delete_status=0 AND id=#{id} AND task_id=#{taskId}")
    int markAsLatest(long taskId, long id);

    @Insert("INSERT INTO review_file (branch_round, branch_step, id, task_id, file_category, file_name, file_format, file_size, md5, "
            + "file_id, resource_path, is_latest, uploaded_by_employee_no, uploaded_stage) VALUES (#{branchRound}, #{branchStep}, #{id}, #{taskId}, #{fileCategory}, #{fileName}, #{fileFormat}, "
            + "#{fileSize}, #{md5}, #{fileId}, #{resourcePath}, #{latest}, #{uploadedByEmployeeNo}, #{uploadedStage})")
    int insert(ReviewFileRecord record);
}
