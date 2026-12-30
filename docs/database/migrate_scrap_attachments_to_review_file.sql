-- 仅用于存在旧 scrap_task_attachment 表的 MySQL 8 数据库，执行一次。
-- 先停服备份，确保报废单主数据已迁入 scrap_task，再执行本脚本。
-- 必须遇错停止（不要使用 mysql --force），任一步报错均不得继续执行后面的删除旧表步骤。
-- 文件 UUID、任务 ID、资源路径、上传时间、逻辑删除标记保持不变；文件主键重新分配以避开 review_file 现有 ID。
-- 旧附件表没有 MD5，迁入时 md5 留空，不伪造校验值；文件原始内容仍在公司资源服务中。

START TRANSACTION;
INSERT INTO review_file (
    id, delete_status, file_id, task_id, file_category, file_name, file_format, file_size, md5,
    resource_path, is_latest, uploaded_stage, uploaded_by_employee_no, uploaded_at, branch_round
)
SELECT existing.max_id + ROW_NUMBER() OVER (ORDER BY attachment.id),
       attachment.delete_status, attachment.file_id, attachment.task_id, attachment.file_category,
       attachment.file_name,
       CASE WHEN LOCATE('.', attachment.file_name)>0 THEN LOWER(SUBSTRING_INDEX(attachment.file_name, '.', -1)) ELSE '' END,
       attachment.file_size, '', attachment.resource_path,
       CASE WHEN attachment.delete_status=0 THEN TRUE ELSE FALSE END,
       'WAREHOUSE_PROCESSING', attachment.uploaded_by_employee_no, attachment.uploaded_at, 0
FROM scrap_task_attachment attachment
CROSS JOIN (SELECT COALESCE(MAX(id), 0) AS max_id FROM review_file) existing;
COMMIT;

-- 全量复制采用普通 INSERT；主键或 UUID 冲突均报错，不能静默忽略或覆盖既有文件。
-- 本查询应返回0，确认后执行最后的删除旧表语句。
SELECT COUNT(*) AS uncopied_scrap_attachments
FROM scrap_task_attachment old_file LEFT JOIN review_file new_file ON new_file.file_id=old_file.file_id
WHERE new_file.id IS NULL;

-- 所有历史记录已写入 review_file 后删除旧元数据表，不操作公司的原始文件。
DROP TABLE scrap_task_attachment;
