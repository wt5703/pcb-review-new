-- MySQL。按现有库结构选择适用部分。已有目标索引时跳过公共步骤。
-- 创建索引前，不能存在同一 task_id、check_scene、active_item_id 的重复有效项。
-- 公共步骤：先建立新的唯一索引。如果失败，先处理重复项，再继续。
ALTER TABLE task_check_item
    ADD UNIQUE KEY uk_task_check_item_scene (task_id, check_scene, active_item_id);

-- [A] 旧库仍有 checker_employee_no、branch_round、review_role 时执行。
ALTER TABLE task_check_item DROP INDEX uk_task_check_item;
ALTER TABLE task_check_item DROP COLUMN checker_employee_no;
ALTER TABLE task_check_item DROP COLUMN branch_round;
ALTER TABLE task_check_item DROP COLUMN review_role;

-- [B] 旧库已部署 task_check_sheet 及 check_sheet_id 时执行。
ALTER TABLE task_check_item DROP INDEX uk_task_check_item_sheet;
ALTER TABLE task_check_item DROP COLUMN check_sheet_id;
DROP TABLE task_check_sheet;

-- [C] review_task 仍有 optional_workflow_version 时执行。
ALTER TABLE review_task DROP COLUMN optional_workflow_version;
