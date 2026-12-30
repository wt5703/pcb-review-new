-- PCB 报废模块独立建表脚本，适用于已有评审平台的新装报废模块。
-- 不扩展 review_task。建表和索引放在同一条 CREATE TABLE 中。
-- 如果曾将报废单保存到 review_task：停服备份后，先执行本文件，
-- 再执行 migrate_scrap_tasks_from_review_task.sql，完成存量数据及外键切换后启动新版应用。

CREATE TABLE IF NOT EXISTS scrap_task (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    delete_status TINYINT NOT NULL DEFAULT 0 COMMENT '逻辑删除：0未删除，1已删除',
    pcb_name VARCHAR(200) NOT NULL COMMENT 'PCB名称',
    board_position VARCHAR(128) NOT NULL COMMENT '板位',
    scrap_reason TEXT NOT NULL COMMENT '报废原因，支持富文本',
    inventory_quantity INT NOT NULL COMMENT '库存数量，非负整数',
    storage_location VARCHAR(128) NOT NULL COMMENT '存放库位',
    project_no VARCHAR(100) NOT NULL DEFAULT '' COMMENT '项目编号',
    project_name VARCHAR(200) NOT NULL COMMENT '项目名称',
    substrate_version VARCHAR(128) NOT NULL COMMENT '基板版本',
    substrate_supplier VARCHAR(200) NOT NULL COMMENT '基板供应商',
    processing_method_code VARCHAR(64) NOT NULL COMMENT '处理方式字典编码',
    pcb_type VARCHAR(64) NOT NULL COMMENT 'PCB板类型',
    task_status VARCHAR(64) NOT NULL COMMENT '报废流程状态',
    warehouse_result VARCHAR(32) COMMENT '仓库处理结果',
    creator_employee_no VARCHAR(64) NOT NULL COMMENT '发起人员工工号',
    creator_name VARCHAR(100) NOT NULL DEFAULT '' COMMENT '发起人姓名',
    assigned_employee_nos TEXT NOT NULL COMMENT '当前节点处理人员工工号，逗号分隔',
    version BIGINT NOT NULL DEFAULT 0 COMMENT '表单并发修改版本号',
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    INDEX idx_scrap_task_status_creator (task_status, creator_employee_no),
    INDEX idx_scrap_task_project_no (project_no),
    INDEX idx_scrap_task_project_name (project_name)
) COMMENT='PCB报废单主表，独立于评审任务';

CREATE TABLE IF NOT EXISTS scrap_task_flow_record (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    delete_status TINYINT NOT NULL DEFAULT 0,
    task_id BIGINT NOT NULL,
    action_code VARCHAR(64) NOT NULL,
    operate_employee_no VARCHAR(64) NOT NULL,
    flow_comment VARCHAR(2000),
    from_status VARCHAR(64),
    to_status VARCHAR(64) NOT NULL,
    next_operator_employee_nos TEXT NOT NULL,
    warehouse_result VARCHAR(32),
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    INDEX idx_scrap_task_flow_task (task_id, id),
    CONSTRAINT fk_scrap_task_flow_task FOREIGN KEY (task_id) REFERENCES scrap_task(id)
) COMMENT='PCB 报废流程日志';

CREATE TABLE IF NOT EXISTS scrap_task_attachment (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    delete_status TINYINT NOT NULL DEFAULT 0,
    task_id BIGINT NOT NULL,
    file_category VARCHAR(32) NOT NULL,
    file_id VARCHAR(64) NOT NULL UNIQUE,
    file_name VARCHAR(512) NOT NULL,
    file_size BIGINT NOT NULL,
    resource_path VARCHAR(1024) NOT NULL,
    uploaded_by_employee_no VARCHAR(64) NOT NULL,
    uploaded_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    INDEX idx_scrap_task_attachment_task (task_id, id),
    CONSTRAINT fk_scrap_task_attachment_task FOREIGN KEY (task_id) REFERENCES scrap_task(id)
) COMMENT='PCB 报废任务附件';
