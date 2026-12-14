-- PCB / 原理图评审平台 DDL。请先执行本文件，再执行 init.sql。
-- 每张表的索引均内嵌在对应 CREATE TABLE 语句中，避免将建表和索引拆成独立 SQL 块。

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

CREATE TABLE review_task (
    optional_workflow_version INT NOT NULL DEFAULT 1 COMMENT '1历史流程，2独立工艺结构分支',
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    delete_status TINYINT NOT NULL DEFAULT 0 COMMENT '逻辑删除状态：0未删除，1已删除；普通业务更新不得修改',
    review_type VARCHAR(32) NOT NULL,
    ecn_review_type VARCHAR(32) COMMENT 'ECN 变更实际复用的评审流程：PCB 或 SCHEMATIC；普通任务为空',
    change_reason TEXT COMMENT 'ECN 单选变更原因，提交 ECN 任务时必填；选项尚未固定',
    cc_employee_nos TEXT COMMENT '任务邮件抄送人员，格式为 CATEGORY:employeeNo;CATEGORY:employeeNo，类别与人员统一保存',
    task_name VARCHAR(200) NOT NULL,
    project_no VARCHAR(100) NOT NULL DEFAULT '',
    project_name VARCHAR(200) NOT NULL,
    designer_employee_no VARCHAR(64) NOT NULL,
    designer_name VARCHAR(100) NOT NULL DEFAULT '',
    design_name VARCHAR(200) NOT NULL,
    pcb_type VARCHAR(64),
    task_status VARCHAR(64) NOT NULL,
    initial_file_ids VARCHAR(1000) NOT NULL,
    expected_completed_date DATE,
    expert_leader_employee_no VARCHAR(64),
    expert_leader_name VARCHAR(100),
    review_roles VARCHAR(500) NOT NULL DEFAULT '',
    reviewer_assignments VARCHAR(4000) NOT NULL DEFAULT '',
    assigned_reviewer_employee_nos VARCHAR(2000) NOT NULL DEFAULT '',
    mutual_check_reviewer_employee_nos VARCHAR(2000) NOT NULL DEFAULT '',
    review_description MEDIUMTEXT COMMENT '评审描述，可为空；保存 HTML 富文本字符串',
    version BIGINT NOT NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    INDEX idx_review_task_query (review_type, task_status, designer_employee_no),
    INDEX idx_review_task_project_no (project_no),
    INDEX idx_review_task_designer_name (designer_name)
) COMMENT='评审任务主表';

CREATE TABLE review_opinion (
    id BIGINT PRIMARY KEY,
    delete_status TINYINT NOT NULL DEFAULT 0 COMMENT '逻辑删除状态：0未删除，1已删除；普通业务更新不得修改',
    task_id BIGINT NOT NULL,
    review_role VARCHAR(32) NOT NULL COMMENT '意见专业：EMC/HARDWARE/STRUCTURE/PROCESS/PCB_EXPERT',
    opinion_type VARCHAR(32) NOT NULL COMMENT 'REVIEW评审意见，MUTUAL_CHECK_ITEM互检单意见，EXTRA额外意见',
    source_item_id BIGINT,
    severity VARCHAR(32) NOT NULL,
    is_no_opinion BOOLEAN NOT NULL DEFAULT FALSE,
    is_draft BOOLEAN NOT NULL DEFAULT FALSE,
    opinion_comment LONGTEXT,
    rich_text_content LONGTEXT,
    raised_by_employee_no VARCHAR(64) NOT NULL,
    raised_by_name VARCHAR(100) NOT NULL,
    opinion_status VARCHAR(64) NOT NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    INDEX idx_review_opinion_task_status (task_id, opinion_status, raised_by_employee_no),
    INDEX idx_review_opinion_task_draft (task_id, is_draft),
    INDEX idx_review_opinion_classification (task_id, review_role, opinion_type)
) COMMENT='评审意见表';

CREATE TABLE review_submission (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    task_id BIGINT NOT NULL COMMENT '评审任务 ID',
    delete_status TINYINT NOT NULL DEFAULT 0 COMMENT '逻辑删除状态：0未删除，1已删除；普通业务更新不得修改',
    review_stage VARCHAR(64) NOT NULL COMMENT '本次评审完成对应的流程阶段',
    review_role VARCHAR(32) NOT NULL COMMENT '本次完成的评审专业，同一角色的三种意见合并完成',
    reviewer_employee_no VARCHAR(64) NOT NULL COMMENT '点击评审完成的人员工号',
    submitted_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '点击评审完成的时间',
    active_review_stage VARCHAR(64) GENERATED ALWAYS AS (CASE WHEN delete_status=0 THEN review_stage ELSE NULL END),
    UNIQUE KEY uk_review_submission_active (task_id, active_review_stage, review_role, reviewer_employee_no)
) COMMENT='评审完成记录；重新开启阶段时逻辑删除旧记录，重新完成时新增';

CREATE TABLE review_file (
    branch_round INT NOT NULL DEFAULT 0 COMMENT '结构分支轮次，非分支文件为0',
    branch_step VARCHAR(40) COMMENT 'SELF_CHECK初始结构文件，PENDING_DESIGNER_FILE设计者终版，PENDING_ENGINEER_FILE工程师终版',
    id BIGINT PRIMARY KEY,
    delete_status TINYINT NOT NULL DEFAULT 0 COMMENT '逻辑删除状态：0未删除，1已删除；普通业务更新不得修改',
    file_id VARCHAR(64) NOT NULL UNIQUE,
    task_id BIGINT,
    file_category VARCHAR(32) NOT NULL,
    file_name VARCHAR(512) NOT NULL,
    file_format VARCHAR(32) NOT NULL,
    file_size BIGINT NOT NULL,
    md5 VARCHAR(64) NOT NULL,
    resource_path VARCHAR(1024) NOT NULL,
    is_latest BOOLEAN NOT NULL,
    uploaded_stage VARCHAR(64),
    uploaded_by_employee_no VARCHAR(64) NOT NULL,
    uploaded_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    INDEX idx_review_file_latest (task_id, file_category, is_latest),
    INDEX idx_review_file_owner (uploaded_by_employee_no, uploaded_at)
) COMMENT='评审文件表';

CREATE TABLE opinion_reply (
    id BIGINT PRIMARY KEY,
    delete_status TINYINT NOT NULL DEFAULT 0 COMMENT '逻辑删除状态：0未删除，1已删除；普通业务更新不得修改',
    opinion_id BIGINT NOT NULL,
    reply_type VARCHAR(32) NOT NULL,
    reason VARCHAR(2000),
    replied_by_employee_no VARCHAR(64) NOT NULL,
    reply_no INTEGER NOT NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE KEY uk_opinion_reply_no (opinion_id, reply_no),
    INDEX idx_opinion_reply_opinion (opinion_id, reply_no)
) COMMENT='意见答复表';

CREATE TABLE opinion_confirmation (
    id BIGINT PRIMARY KEY,
    delete_status TINYINT NOT NULL DEFAULT 0 COMMENT '逻辑删除状态：0未删除，1已删除；普通业务更新不得修改',
    opinion_id BIGINT NOT NULL,
    reply_id BIGINT NOT NULL,
    passed BOOLEAN NOT NULL,
    confirmation_comment VARCHAR(2000),
    confirmed_by_employee_no VARCHAR(64) NOT NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    INDEX idx_opinion_confirmation_opinion (opinion_id, created_at)
) COMMENT='意见确认表';

CREATE TABLE check_item_template (
    id BIGINT PRIMARY KEY,
    delete_status TINYINT NOT NULL DEFAULT 0 COMMENT '逻辑删除状态：0未删除，1已删除；普通业务更新不得修改',
    review_type VARCHAR(32) NOT NULL,
    parent_id BIGINT,
    item_name TEXT NOT NULL,
    item_rich_text MEDIUMTEXT,
    sort_no INTEGER NOT NULL DEFAULT 1,
    enabled BOOLEAN NOT NULL DEFAULT TRUE,
    version BIGINT NOT NULL DEFAULT 0,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    INDEX idx_check_template_type_enabled (review_type, enabled, sort_no),
    INDEX idx_check_template_parent (parent_id, sort_no)
) COMMENT='检查项模板表';

CREATE TABLE task_check_item (
    review_role VARCHAR(32) COMMENT '检查单所属专业，专家场景按角色隔离',
    check_scene VARCHAR(32) NOT NULL DEFAULT 'MAIN',
    checker_employee_no VARCHAR(64) NOT NULL DEFAULT '',
    branch_round INT NOT NULL DEFAULT 0,
    id BIGINT PRIMARY KEY,
    delete_status TINYINT NOT NULL DEFAULT 0 COMMENT '逻辑删除状态：0未删除，1已删除；普通业务更新不得修改',
    task_id BIGINT NOT NULL,
    item_id BIGINT NOT NULL,
    parent_id BIGINT,
    sort_no INTEGER NOT NULL DEFAULT 0,
    check_result VARCHAR(32),
    check_comment VARCHAR(2000),
    rich_text LONGTEXT,
    check_status VARCHAR(32) NOT NULL DEFAULT 'PENDING',
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    active_item_id BIGINT GENERATED ALWAYS AS (CASE WHEN delete_status=0 THEN item_id ELSE NULL END),
    UNIQUE KEY uk_task_check_item (task_id, check_scene, checker_employee_no, branch_round, active_item_id),
    INDEX idx_task_check_item_task (task_id, sort_no),
    INDEX idx_task_check_item_parent (task_id, parent_id, sort_no)
) COMMENT='任务检查项实例表';

CREATE TABLE task_flow_record (
    id BIGINT PRIMARY KEY,
    delete_status TINYINT NOT NULL DEFAULT 0 COMMENT '逻辑删除状态：0未删除，1已删除；普通业务更新不得修改',
    task_id BIGINT NOT NULL,
    action_code VARCHAR(64) NOT NULL,
    action_name VARCHAR(100) NOT NULL,
    operate_employee_no VARCHAR(64) NOT NULL,
    flow_comment VARCHAR(2000),
    from_status VARCHAR(64),
    to_status VARCHAR(64),
    next_operator_employee_nos TEXT,
    approval_role VARCHAR(64),
    create_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    INDEX idx_task_flow_record_task (task_id, create_at)
) COMMENT='任务流程流转记录表';

CREATE TABLE outbox_event (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    delete_status TINYINT NOT NULL DEFAULT 0 COMMENT '逻辑删除状态：0未删除，1已删除；普通业务更新不得修改',
    event_type VARCHAR(64) NOT NULL,
    aggregate_type VARCHAR(64) NOT NULL,
    aggregate_id BIGINT NOT NULL,
    payload VARCHAR(4000) NOT NULL,
    event_status VARCHAR(32) NOT NULL,
    retry_count INT NOT NULL DEFAULT 0,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    published_at TIMESTAMP NULL,
    INDEX idx_outbox_event_status_created (event_status, created_at),
    INDEX idx_outbox_event_aggregate (aggregate_type, aggregate_id)
) COMMENT='本地Outbox事件表';

CREATE TABLE notification_send_record (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    delete_status TINYINT NOT NULL DEFAULT 0 COMMENT '逻辑删除状态：0未删除，1已删除；普通业务更新不得修改',
    outbox_event_id BIGINT NOT NULL,
    task_id BIGINT,
    event_type VARCHAR(64) NOT NULL,
    recipient TEXT,
    carbon_copies TEXT,
    attachments TEXT,
    mail_subject VARCHAR(500),
    template_code VARCHAR(128) NOT NULL,
    delivery_status VARCHAR(32) NOT NULL,
    failure_reason VARCHAR(2000),
    attempted_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    INDEX idx_notification_send_record_outbox (outbox_event_id, attempted_at),
    INDEX idx_notification_send_record_task (task_id, attempted_at)
) COMMENT='通知发送记录表';

CREATE TABLE task_archive_snapshot (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    delete_status TINYINT NOT NULL DEFAULT 0 COMMENT '逻辑删除状态：0未删除，1已删除；普通业务更新不得修改',
    task_id BIGINT NOT NULL UNIQUE,
    file_snapshot TEXT,
    flow_snapshot TEXT,
    notification_snapshot TEXT,
    archived_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
) COMMENT='任务归档快照表';

CREATE TABLE reviewer_whitelist (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    delete_status TINYINT NOT NULL DEFAULT 0 COMMENT '逻辑删除状态：0未删除，1已删除；普通业务更新不得修改',
    employee_no VARCHAR(64) NOT NULL,
    display_name VARCHAR(100),
    email VARCHAR(200),
    mobile VARCHAR(32),
    department_name VARCHAR(100),
    `roles` VARCHAR(500),
    created_by_employee_no VARCHAR(64) NOT NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    deleted BOOLEAN NOT NULL DEFAULT FALSE,
    deleted_by_employee_no VARCHAR(64),
    deleted_at TIMESTAMP,
    UNIQUE KEY uk_reviewer_whitelist_employee (employee_no)
) COMMENT='评审人员白名单表';

CREATE TABLE reviewer_whitelist_role (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    delete_status TINYINT NOT NULL DEFAULT 0 COMMENT '逻辑删除状态：0未删除，1已删除；普通业务更新不得修改',
    employee_no VARCHAR(64) NOT NULL,
    review_role VARCHAR(64) NOT NULL,
    created_by_employee_no VARCHAR(64) NOT NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    deleted BOOLEAN NOT NULL DEFAULT FALSE,
    deleted_by_employee_no VARCHAR(64),
    deleted_at TIMESTAMP,
    UNIQUE KEY uk_whitelist_role_employee (employee_no, review_role),
    INDEX idx_whitelist_role_role_employee (review_role, employee_no)
) COMMENT='白名单人员评审角色表';

CREATE TABLE pcb_review_branch (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    delete_status TINYINT NOT NULL DEFAULT 0 COMMENT '逻辑删除：0未删除，1已删除',
    task_id BIGINT NOT NULL,
    branch_type VARCHAR(16) NOT NULL COMMENT 'PROCESS 工艺，STRUCTURE 结构',
    round_no INT NOT NULL DEFAULT 1 COMMENT '退回后重新评审的轮次',
    branch_status VARCHAR(40) NOT NULL,
    engineer_employee_no VARCHAR(64),
    leader_employee_no VARCHAR(64),
    reviewer_employee_no VARCHAR(64),
    initial_files_uploaded BOOLEAN NOT NULL DEFAULT FALSE,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE KEY uk_pcb_review_branch(task_id, branch_type)
) COMMENT='PCB工艺结构分支当前进度';
