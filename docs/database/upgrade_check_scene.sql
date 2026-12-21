-- MySQL 8：在停止应用写入后执行。保留任务检查项主键和关联意见。
CREATE TEMPORARY TABLE check_scene_conversion (
    id BIGINT PRIMARY KEY,
    scene VARCHAR(32) NOT NULL CHECK (scene IN ('PCB','SCHEMATIC','EMC','PROCESS','STRUCTURE','STRUCTURE_SELF')),
    position_in_scene BIGINT NOT NULL
);

START TRANSACTION;
INSERT INTO check_scene_conversion (id, scene, position_in_scene)
SELECT id, scene, ROW_NUMBER() OVER (
    PARTITION BY task_id, scene, item_id, delete_status
    ORDER BY (check_result IS NOT NULL) DESC, id DESC
)
FROM (
    SELECT i.id, i.task_id, i.item_id, i.delete_status, i.check_result,
           CASE i.check_scene
               WHEN 'MAIN' THEN COALESCE(r.ecn_review_type, r.review_type)
               WHEN 'EXPERT_REVIEW' THEN t.review_type
               WHEN 'PROCESS_SELF' THEN 'PROCESS'
               WHEN 'STRUCTURE_MUTUAL' THEN 'STRUCTURE'
               WHEN 'HARDWARE' THEN 'SCHEMATIC'
               ELSE i.check_scene
           END AS scene
    FROM task_check_item i
    LEFT JOIN review_task r ON r.id = i.task_id
    LEFT JOIN check_item_template t ON t.id = i.item_id
) mapped;

-- 同一模板项在旧的主单和专家单都有记录时，优先保留有结论的行，再按较大主键取一行。
UPDATE task_check_item i JOIN check_scene_conversion c ON c.id=i.id
SET i.delete_status=1 WHERE i.delete_status=0 AND c.position_in_scene>1;
UPDATE task_check_item i JOIN check_scene_conversion c ON c.id=i.id
SET i.check_scene=c.scene WHERE i.check_scene<>c.scene;
COMMIT;
DROP TEMPORARY TABLE check_scene_conversion;
ALTER TABLE task_check_item ALTER COLUMN check_scene DROP DEFAULT;
