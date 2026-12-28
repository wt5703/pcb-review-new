-- 对已安装 PCB 评审系统的数据库执行一次。新库直接使用 ddl.sql。
ALTER TABLE review_task ADD COLUMN scrap_board_position VARCHAR(128);
ALTER TABLE review_task ADD COLUMN scrap_reason TEXT;
ALTER TABLE review_task ADD COLUMN scrap_inventory_quantity INT;
ALTER TABLE review_task ADD COLUMN scrap_storage_location VARCHAR(128);
ALTER TABLE review_task ADD COLUMN scrap_substrate_version VARCHAR(128);
ALTER TABLE review_task ADD COLUMN scrap_substrate_supplier VARCHAR(200);
ALTER TABLE review_task ADD COLUMN scrap_processing_method VARCHAR(64);
ALTER TABLE review_task ADD COLUMN scrap_warehouse_result VARCHAR(32);

CREATE TABLE scrap_task_flow_record (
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
    CONSTRAINT fk_scrap_task_flow_task FOREIGN KEY (task_id) REFERENCES review_task(id)
) COMMENT='PCB 报废流程日志';

CREATE TABLE scrap_task_attachment (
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
    CONSTRAINT fk_scrap_task_attachment_task FOREIGN KEY (task_id) REFERENCES review_task(id)
) COMMENT='PCB 报废任务附件';
