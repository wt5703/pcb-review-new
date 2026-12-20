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
    String ITEM_COLUMNS = "i.check_scene AS checkScene, CASE WHEN i.check_scene='EXPERT_REVIEW' THEN CASE WHEN t.review_type='SCHEMATIC' THEN 'HARDWARE' ELSE t.review_type END END AS expertTemplateType, "
            + "i.id, i.task_id AS taskId, i.item_id AS itemId, i.parent_id AS parentId, i.sort_no AS sortNo, "
            + "i.check_result AS checkResult, i.check_comment AS comment, i.rich_text AS richText, i.check_status AS status ";
    String ITEM_SOURCE = "FROM task_check_item i LEFT JOIN check_item_template t ON t.id=i.item_id WHERE i.task_id=#{taskId} ";
    String ACTIVE_ITEMS = ITEM_SOURCE + "AND i.delete_status=0 ";

    @Update("UPDATE task_check_item SET delete_status=1 WHERE delete_status=0 AND task_id=#{taskId} AND check_scene='MAIN'")
    int retireMutualCheckItems(long taskId);

    @Update("""
            <script>UPDATE task_check_item SET delete_status=1 WHERE delete_status=0 AND task_id=#{taskId} AND check_scene IN
            <foreach collection="scenes" item="scene" open="(" separator="," close=")">#{scene}</foreach>
            </script>
            """)
    int retireCheckItems(long taskId, List<String> scenes);

    @Update("UPDATE task_check_item SET check_result='PASS', check_status='COMPLETED', updated_at=CURRENT_TIMESTAMP WHERE delete_status=0 AND task_id=#{taskId} AND id=#{id}")
    int markConfirmedPass(long taskId, long id);
    @Update("UPDATE task_check_item SET delete_status=1 WHERE delete_status=0 AND task_id=#{taskId} AND id=#{id} AND check_status='PENDING' AND check_result IS NULL AND (check_comment IS NULL OR check_comment='') AND (rich_text IS NULL OR rich_text='')")
    int deleteUnfilledSnapshot(long taskId, long id);
    @Select("SELECT COALESCE(MAX(id), 0) + 1 FROM task_check_item")
    long nextId();

    @Insert("INSERT INTO task_check_item (check_scene, id, task_id, item_id, parent_id, sort_no, check_status) "
            + "VALUES (#{checkScene}, #{id}, #{taskId}, #{itemId}, #{parentId}, #{sortNo}, #{status})")
    int insert(TaskCheckItemRecord record);

    @Update("UPDATE task_check_item SET parent_id=#{parentId}, sort_no=#{sortNo}, updated_at=CURRENT_TIMESTAMP "
            + "WHERE delete_status=0 AND task_id=#{taskId} AND id=#{id}")
    int refreshTemplateSnapshot(TaskCheckItemRecord record);

    @Select("SELECT " + ITEM_COLUMNS + ACTIVE_ITEMS + "AND i.check_scene='MAIN' ORDER BY i.sort_no, i.id")
    List<TaskCheckItemRecord> findByTaskId(long taskId);

    @Select("SELECT " + ITEM_COLUMNS + ACTIVE_ITEMS + "AND i.id=#{id}")
    TaskCheckItemRecord findByTaskIdAndId(long taskId, long id);

    @Select("SELECT " + ITEM_COLUMNS + ITEM_SOURCE + "AND i.id=#{id}")
    TaskCheckItemRecord findSnapshot(long taskId, long id);

    @Select("SELECT " + ITEM_COLUMNS + ACTIVE_ITEMS + "AND i.check_scene=#{scene} ORDER BY i.sort_no, i.id")
    List<TaskCheckItemRecord> findByScene(long taskId, String scene);

    @Select("SELECT " + ITEM_COLUMNS + ACTIVE_ITEMS + "AND i.check_scene='EXPERT_REVIEW' AND t.review_type=#{checkType} ORDER BY i.sort_no, i.id")
    List<TaskCheckItemRecord> findExpertItems(long taskId, String checkType);

    @Select("SELECT " + ITEM_COLUMNS + ITEM_SOURCE + "AND i.check_scene=#{scene} AND i.delete_status=1 "
            + "AND (#{scene}<>'EXPERT_REVIEW' OR t.review_type=#{checkType}) ORDER BY i.sort_no, i.id")
    List<TaskCheckItemRecord> findArchivedItems(long taskId, String scene, String checkType);

    @Select("""
            SELECT EXISTS (SELECT 1 FROM task_check_item WHERE delete_status=0 AND task_id=#{taskId} AND parent_id=#{parentId})
                OR EXISTS (SELECT 1 FROM task_check_item parent JOIN check_item_template child ON child.parent_id=parent.item_id
                           WHERE parent.task_id=#{taskId} AND parent.id=#{parentId})
            """)
    boolean hasChildren(Long taskId, long parentId);

    @Select("""
            SELECT EXISTS (SELECT 1 FROM check_item_template leaf JOIN check_item_template category ON category.id=leaf.parent_id
                           WHERE leaf.id=#{itemId} AND category.parent_id IS NOT NULL)
            """)
    boolean hasParentTemplate(long itemId);

    @Update("UPDATE task_check_item SET check_result=#{checkResult}, check_comment=#{comment}, rich_text=#{richText}, check_status=#{status}, "
            + "updated_at=CURRENT_TIMESTAMP WHERE delete_status=0 AND id=#{id} AND task_id=#{taskId}")
    int submit(TaskCheckItemRecord record);
}
