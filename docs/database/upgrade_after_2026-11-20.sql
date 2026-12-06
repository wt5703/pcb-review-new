-- 2026-11-20 之后的全部增量升级 SQL，按时间和依赖顺序排列。
-- 执行前请确认对应历史升级尚未执行，避免重复执行 ALTER TABLE。
-- 2026-12-03：本版新建/首次升级不再创建 review_opinion.review_stage。
-- 已执行此前版本升级、且 review_opinion 已存在 review_stage 的环境：仅执行下面这一条，不要重跑本文件已执行的历史段。
-- ALTER TABLE review_opinion DROP COLUMN review_stage;
-- review_submission.review_stage 仍用于区分各流程节点的完成记录，必须保留。

CREATE TABLE review_submission (
                                   id BIGINT AUTO_INCREMENT PRIMARY KEY,
                                   task_id BIGINT NOT NULL COMMENT '评审任务 ID',
                                   delete_status TINYINT NOT NULL DEFAULT 0 COMMENT '逻辑删除状态：0未删除，1已删除；普通业务更新不得修改',
                                   source_type VARCHAR(64) NOT NULL COMMENT '评审来源；互检统一使用 MUTUAL_CHECK_ITEM',
                                   reviewer_employee_no VARCHAR(64) NOT NULL COMMENT '点击评审完成的人员工号',
                                   submitted_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '点击评审完成的时间',
                                   active_source_type VARCHAR(64) GENERATED ALWAYS AS (CASE WHEN delete_status=0 THEN source_type ELSE NULL END),
                                   UNIQUE KEY uk_review_submission_active(task_id, active_source_type, reviewer_employee_no)
) COMMENT='评审完成记录；重新开启阶段时逻辑删除旧记录，重新完成时新增';


ALTER TABLE task_flow_record
    ADD COLUMN from_status VARCHAR(64),
    ADD COLUMN to_status VARCHAR(64),
    ADD COLUMN next_operator_employee_nos TEXT,
    ADD COLUMN approval_role VARCHAR(64),
    ADD COLUMN delete_status TINYINT NOT NULL DEFAULT 0 COMMENT '逻辑删除状态：0未删除，1已删除';

ALTER TABLE check_item_template
    MODIFY COLUMN item_name TEXT,
    ADD COLUMN delete_status TINYINT NOT NULL DEFAULT 0 COMMENT '逻辑删除状态：0未删除，1已删除';

ALTER TABLE review_task
    MODIFY COLUMN id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    ADD COLUMN delete_status TINYINT NOT NULL DEFAULT 0 COMMENT '逻辑删除状态：0未删除，1已删除';

ALTER TABLE outbox_event
    ADD INDEX idx_outbox_event_aggregate (aggregate_type, aggregate_id),
    ADD COLUMN delete_status TINYINT NOT NULL DEFAULT 0 COMMENT '逻辑删除状态：0未删除，1已删除';

-- 2. 仅约束有效互检快照；逻辑删除后可新增快照，原记录保留。
ALTER TABLE task_check_item
    ADD COLUMN delete_status TINYINT NOT NULL DEFAULT 0 COMMENT '逻辑删除状态：0未删除，1已删除',
DROP INDEX uk_task_check_item,
    ADD COLUMN active_item_id BIGINT GENERATED ALWAYS AS (CASE WHEN delete_status=0 THEN item_id ELSE NULL END),
    ADD UNIQUE KEY uk_task_check_item (task_id, active_item_id);

-- 3. 其余业务表统一增加逻辑删除标记，普通业务更新不得修改。
ALTER TABLE review_opinion ADD COLUMN delete_status TINYINT NOT NULL DEFAULT 0 COMMENT '逻辑删除状态：0未删除，1已删除';
ALTER TABLE review_file ADD COLUMN delete_status TINYINT NOT NULL DEFAULT 0 COMMENT '逻辑删除状态：0未删除，1已删除';
ALTER TABLE opinion_reply ADD COLUMN delete_status TINYINT NOT NULL DEFAULT 0 COMMENT '逻辑删除状态：0未删除，1已删除';
ALTER TABLE opinion_confirmation ADD COLUMN delete_status TINYINT NOT NULL DEFAULT 0 COMMENT '逻辑删除状态：0未删除，1已删除';
ALTER TABLE notification_send_record ADD COLUMN delete_status TINYINT NOT NULL DEFAULT 0 COMMENT '逻辑删除状态：0未删除，1已删除';
ALTER TABLE task_archive_snapshot ADD COLUMN delete_status TINYINT NOT NULL DEFAULT 0 COMMENT '逻辑删除状态：0未删除，1已删除';
ALTER TABLE reviewer_whitelist ADD COLUMN delete_status TINYINT NOT NULL DEFAULT 0 COMMENT '逻辑删除状态：0未删除，1已删除';
ALTER TABLE reviewer_whitelist_role ADD COLUMN delete_status TINYINT NOT NULL DEFAULT 0 COMMENT '逻辑删除状态：0未删除，1已删除';
UPDATE reviewer_whitelist SET delete_status=1 WHERE deleted=TRUE;
UPDATE reviewer_whitelist_role SET delete_status=1 WHERE deleted=TRUE;

-- 2026-11-20：评审描述支持 HTML 富文本；已执行前述升级的数据库只需执行此语句。
ALTER TABLE review_task MODIFY COLUMN review_description MEDIUMTEXT COMMENT '评审描述，可为空；保存 HTML 富文本字符串';


-- 2026-11-20：ECN 复用具体流程，工艺和结构评审保存用户指定的抄送名单。
ALTER TABLE review_task ADD COLUMN ecn_review_type VARCHAR(32) COMMENT 'ECN 具体流程：PCB 或 SCHEMATIC';
ALTER TABLE review_task ADD COLUMN change_reason TEXT COMMENT 'ECN 单选变更原因，提交时必填';
ALTER TABLE review_task ADD COLUMN cc_employee_nos TEXT COMMENT '任务邮件抄送人员，格式为 CATEGORY:employeeNo;CATEGORY:employeeNo，类别与人员统一保存';

-- 将旧版按工艺/结构拆分保存的抄送名单迁移到统一字段；后续应用只读写 cc_employee_nos。
UPDATE review_task
SET cc_employee_nos = CONCAT_WS(';',
    CASE WHEN process_cc_employee_nos IS NULL OR process_cc_employee_nos = '' THEN NULL
         ELSE CONCAT('PROCESS:', REPLACE(process_cc_employee_nos, ',', ';PROCESS:')) END,
    CASE WHEN structure_cc_employee_nos IS NULL OR structure_cc_employee_nos = '' THEN NULL
         ELSE CONCAT('STRUCTURE:', REPLACE(structure_cc_employee_nos, ',', ';STRUCTURE:')) END)
WHERE (cc_employee_nos IS NULL OR cc_employee_nos = '')
  AND (COALESCE(process_cc_employee_nos, '') <> '' OR COALESCE(structure_cc_employee_nos, '') <> '');

-- 2026-11-21：PCB 工艺、结构独立分支。历史任务保留版本1，新建任务由应用写入版本2。
ALTER TABLE review_task ADD COLUMN optional_workflow_version INT NOT NULL DEFAULT 1 COMMENT '1历史流程，2独立工艺结构分支';
ALTER TABLE task_check_item ADD COLUMN check_scene VARCHAR(32) NOT NULL DEFAULT 'MAIN';
ALTER TABLE task_check_item ADD COLUMN checker_employee_no VARCHAR(64) NOT NULL DEFAULT '';
ALTER TABLE task_check_item ADD COLUMN branch_round INT NOT NULL DEFAULT 0;
ALTER TABLE task_check_item DROP INDEX uk_task_check_item;
ALTER TABLE task_check_item ADD UNIQUE KEY uk_task_check_item(task_id, check_scene, checker_employee_no, branch_round, active_item_id);

ALTER TABLE review_file ADD COLUMN branch_round INT NOT NULL DEFAULT 0 COMMENT '结构分支轮次，非分支文件为0';
ALTER TABLE review_file ADD COLUMN branch_step VARCHAR(40) COMMENT '上传时结构分支步骤';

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


-- 2026-11-30：意见分类改为 ReviewRole × OpinionType；本次不迁移或回填历史业务数据。
-- 旧 source_type 保留但不再读写，改为可空以允许新模型写入。新代码为所有新记录写入三个新字段。
ALTER TABLE review_opinion
    MODIFY COLUMN source_type VARCHAR(64) NULL COMMENT '历史来源，仅保留旧数据，不再由应用读写',
    ADD COLUMN review_role VARCHAR(32) COMMENT '意见专业：ReviewRole五种角色',
    ADD COLUMN opinion_type VARCHAR(32) COMMENT 'REVIEW评审意见（含额外意见），MUTUAL_CHECK_ITEM互检单意见',
    ADD INDEX idx_review_opinion_classification(task_id, review_role, opinion_type);

ALTER TABLE review_submission
    DROP INDEX uk_review_submission_active,
    DROP COLUMN active_source_type,
    MODIFY COLUMN source_type VARCHAR(64) NULL COMMENT '历史来源，保留旧数据，不再由应用读写',
    ADD COLUMN review_stage VARCHAR(64) COMMENT '完成对应的流程阶段',
    ADD COLUMN review_role VARCHAR(32) COMMENT '完成对应的评审专业，两种意见合并完成',
    ADD COLUMN active_review_stage VARCHAR(64) GENERATED ALWAYS AS (CASE WHEN delete_status=0 THEN review_stage ELSE NULL END),
    ADD UNIQUE KEY uk_review_submission_active(task_id, active_review_stage, review_role, reviewer_employee_no);

ALTER TABLE task_check_item ADD COLUMN review_role VARCHAR(32) COMMENT '检查单所属专业，专家场景按角色隔离';


-- 2026-12-02：统一评审角色及文件类型编码；仅重命名已有明确分类，不推断历史意见来源。白名单角色不变。
UPDATE review_opinion SET review_role = CASE review_role
    WHEN 'EMC_EXPERT' THEN 'EMC'
    WHEN 'HARDWARE_EXPERT' THEN 'HARDWARE'
    WHEN 'STRUCTURE_EXPERT' THEN 'STRUCTURE'
    WHEN 'PROCESS_EXPERT' THEN 'PROCESS'
    WHEN 'PCB_EXPERT' THEN 'PCB'
    ELSE review_role END WHERE review_role IN ('EMC_EXPERT','HARDWARE_EXPERT','STRUCTURE_EXPERT','PROCESS_EXPERT','PCB_EXPERT');

UPDATE review_submission SET review_role = CASE review_role
    WHEN 'EMC_EXPERT' THEN 'EMC'
    WHEN 'HARDWARE_EXPERT' THEN 'HARDWARE'
    WHEN 'STRUCTURE_EXPERT' THEN 'STRUCTURE'
    WHEN 'PROCESS_EXPERT' THEN 'PROCESS'
    WHEN 'PCB_EXPERT' THEN 'PCB'
    ELSE review_role END WHERE review_role IN ('EMC_EXPERT','HARDWARE_EXPERT','STRUCTURE_EXPERT','PROCESS_EXPERT','PCB_EXPERT');

UPDATE task_check_item SET review_role = CASE review_role
    WHEN 'EMC_EXPERT' THEN 'EMC'
    WHEN 'HARDWARE_EXPERT' THEN 'HARDWARE'
    WHEN 'STRUCTURE_EXPERT' THEN 'STRUCTURE'
    WHEN 'PROCESS_EXPERT' THEN 'PROCESS'
    WHEN 'PCB_EXPERT' THEN 'PCB'
    ELSE review_role END WHERE review_role IN ('EMC_EXPERT','HARDWARE_EXPERT','STRUCTURE_EXPERT','PROCESS_EXPERT','PCB_EXPERT');

UPDATE review_task SET review_roles = REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(review_roles, 'EMC_EXPERT', 'EMC'), 'HARDWARE_EXPERT', 'HARDWARE'), 'STRUCTURE_EXPERT', 'STRUCTURE'), 'PROCESS_EXPERT', 'PROCESS'), 'PCB_EXPERT', 'PCB'),
    reviewer_assignments = REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(reviewer_assignments, 'EMC_EXPERT', 'EMC'), 'HARDWARE_EXPERT', 'HARDWARE'), 'STRUCTURE_EXPERT', 'STRUCTURE'), 'PROCESS_EXPERT', 'PROCESS'), 'PCB_EXPERT', 'PCB');

UPDATE review_file
SET file_category = CASE file_category
    WHEN 'PCB_REVIEW' THEN 'PCB'
    WHEN 'SCHEMATIC_REVIEW' THEN 'HARDWARE'
    WHEN 'PCB_PROCESS_REVIEW' THEN 'PROCESS'
    WHEN 'PCB_STRUCTURE_DESIGNER_REVIEW' THEN 'STRUCTURE'
    WHEN 'PCB_STRUCTURE_REVIEW' THEN CASE WHEN uploaded_by_employee_no=(SELECT t.designer_employee_no FROM review_task t WHERE t.id=review_file.task_id) THEN 'STRUCTURE' ELSE 'STRUCTURE_EXPERT' END
    ELSE file_category END
WHERE file_category IN ('PCB_REVIEW','SCHEMATIC_REVIEW','PCB_PROCESS_REVIEW','PCB_STRUCTURE_DESIGNER_REVIEW','PCB_STRUCTURE_REVIEW');

-- 流程重入后的文件新旧校验需要微秒时间，避免同秒上传或退回混淆。
ALTER TABLE review_file MODIFY COLUMN uploaded_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6);
ALTER TABLE task_flow_record MODIFY COLUMN create_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6);

-- 2026-12-02：互检候选人统一使用专家白名单；保留旧人员，不产生重复角色。
INSERT INTO reviewer_whitelist_role (employee_no, review_role, created_by_employee_no)
SELECT employee_no,
       CASE review_role WHEN 'PCB_MUTUAL_CHECK' THEN 'PCB_EXPERT' ELSE 'HARDWARE_EXPERT' END,
       created_by_employee_no
FROM reviewer_whitelist_role
WHERE delete_status=0 AND review_role IN ('PCB_MUTUAL_CHECK','SCHEMATIC_MUTUAL_CHECK')
ON DUPLICATE KEY UPDATE delete_status=0, deleted_at=NULL, deleted_by_employee_no=NULL;
UPDATE reviewer_whitelist_role SET delete_status=1
WHERE delete_status=0 AND review_role IN ('PCB_MUTUAL_CHECK','SCHEMATIC_MUTUAL_CHECK');
