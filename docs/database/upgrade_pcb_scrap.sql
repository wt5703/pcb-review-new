-- 新增 PCB 报废任务及流转记录。白名单角色继续保存在现有 review_role 列。
CREATE TABLE IF NOT EXISTS pcb_scrap_task (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    delete_status TINYINT NOT NULL DEFAULT 0,
    material_no VARCHAR(100) NOT NULL,
    board_position_no VARCHAR(100) NOT NULL,
    scrap_reason VARCHAR(2000) NOT NULL,
    stock_quantity BIGINT NOT NULL,
    storage_location VARCHAR(200) NOT NULL,
    project_name VARCHAR(200) NOT NULL,
    board_version VARCHAR(100) NOT NULL,
    material_status VARCHAR(100) NOT NULL,
    board_supplier VARCHAR(200) NOT NULL,
    handling_method VARCHAR(200) NOT NULL,
    scrap_type VARCHAR(100) NOT NULL,
    status VARCHAR(40) NOT NULL,
    creator_employee_no VARCHAR(64) NOT NULL,
    version BIGINT NOT NULL DEFAULT 0,
    return_slip_id VARCHAR(64),
    return_slip_name VARCHAR(255),
    return_slip_path VARCHAR(1000),
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    INDEX idx_pcb_scrap_creator (creator_employee_no, status, id),
    INDEX idx_pcb_scrap_status (status, id)
) COMMENT='PCB 报废任务';

CREATE TABLE IF NOT EXISTS pcb_scrap_flow (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    delete_status TINYINT NOT NULL DEFAULT 0,
    task_id BIGINT NOT NULL,
    action VARCHAR(40) NOT NULL,
    from_status VARCHAR(40),
    to_status VARCHAR(40) NOT NULL,
    operator_employee_no VARCHAR(64) NOT NULL,
    review_comment VARCHAR(2000),
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    INDEX idx_pcb_scrap_flow_task (task_id, id)
) COMMENT='PCB 报废流转记录';
