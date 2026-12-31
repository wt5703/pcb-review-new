-- 适用于已有 scrap_task 主表且尚无 status_code 列的 MySQL 数据库，部署新版应用前执行一次。
-- 新装报废模块使用 upgrade_pcb_scrap.sql，不重复执行本文件。
-- 历史状态编码没有来源，保留NULL；新增、修改表单时提交真实的状态字典编码。
ALTER TABLE scrap_task
    MODIFY COLUMN project_name VARCHAR(200) NULL COMMENT '项目名称，非必填',
    ADD COLUMN status_code VARCHAR(64) NULL COMMENT '状态字典编码，与流程状态task_status独立；历史未维护时为空' AFTER substrate_version;
