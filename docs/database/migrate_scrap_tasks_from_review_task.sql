-- 仅用于已部署旧版报废模块、review_task 中存在 PCB_SCRAP 记录的 MySQL 数据库。
-- 新装报废模块不执行本文件。
-- 执行顺序：停服并备份 -> upgrade_pcb_scrap.sql -> 本文件（一次） -> 启动新版应用。
-- MySQL DDL 会隐式提交，请逐段执行并检查结果；任一步报错就停止，不要跳过错误继续。
-- 保留原 task_id，既有附件、流程日志、Outbox 和邮件发送记录无需改 ID。

-- 1. 复制全部旧记录（包括已逻辑删除记录），保留业务信息、状态、处理人、版本和时间。
-- 不使用 INSERT IGNORE；如有 ID 冲突或源数据缺失，必须先核对，避免静默丢失数据。
START TRANSACTION;
INSERT INTO scrap_task (
    id, delete_status, pcb_name, board_position, scrap_reason, inventory_quantity, storage_location,
    project_no, project_name, substrate_version, substrate_supplier, processing_method_code, pcb_type,
    task_status, warehouse_result, creator_employee_no, creator_name, assigned_employee_nos,
    version, created_at, updated_at
)
SELECT id, delete_status, task_name, scrap_board_position, scrap_reason, scrap_inventory_quantity,
       scrap_storage_location, project_no, project_name, scrap_substrate_version, scrap_substrate_supplier,
       scrap_processing_method, pcb_type, task_status, scrap_warehouse_result, designer_employee_no,
       designer_name, assigned_reviewer_employee_nos, version, created_at, updated_at
FROM review_task
WHERE review_type='PCB_SCRAP';
COMMIT;

-- 2. 切换两个子表外键；外键建立时数据库会验证所有附件、日志均存在对应报废单。
ALTER TABLE scrap_task_flow_record
    DROP FOREIGN KEY fk_scrap_task_flow_task,
    ADD CONSTRAINT fk_scrap_task_flow_task FOREIGN KEY (task_id) REFERENCES scrap_task(id);
ALTER TABLE scrap_task_attachment
    DROP FOREIGN KEY fk_scrap_task_attachment_task,
    ADD CONSTRAINT fk_scrap_task_attachment_task FOREIGN KEY (task_id) REFERENCES scrap_task(id);

-- 3. 仅将复制成功的旧报废记录逻辑删除，防止其混入评审任务查询；原始数据和旧字段保留备查。
UPDATE review_task
SET delete_status=1
WHERE review_type='PCB_SCRAP' AND EXISTS (SELECT 1 FROM scrap_task WHERE scrap_task.id=review_task.id);

-- 4. 验收：两者应为 0，迁移后的 scrap_task 明细应与备份核对一致。
SELECT COUNT(*) AS uncopied_scrap_tasks
FROM review_task old_task LEFT JOIN scrap_task new_task ON new_task.id=old_task.id
WHERE old_task.review_type='PCB_SCRAP' AND new_task.id IS NULL;
SELECT COUNT(*) AS active_legacy_scrap_tasks FROM review_task WHERE review_type='PCB_SCRAP' AND delete_status=0;
