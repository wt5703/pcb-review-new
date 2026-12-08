ALTER TABLE review_task
    MODIFY COLUMN review_description MEDIUMTEXT COMMENT '评审描述，可为空；保存 HTML 富文本字符串',
    ADD COLUMN ecn_review_type VARCHAR(32) COMMENT 'ECN 具体流程：PCB 或 SCHEMATIC',
    ADD COLUMN change_reason TEXT COMMENT 'ECN 单选变更原因，提交时必填',
    ADD COLUMN cc_employee_nos TEXT COMMENT '任务邮件抄送人员，格式为 CATEGORY:employeeNo;CATEGORY:employeeNo，类别与人员统一保存',
    ADD COLUMN optional_workflow_version INT NOT NULL DEFAULT 1 COMMENT '1历史流程，2独立工艺结构分支';

-- 2026-11-21：PCB 工艺、结构独立分支，唯一键扩展为 任务+场景+检查人+轮次+有效检查项。
-- 已合并 2026-11-30 的 review_role：检查单所属专业，专家场景按角色隔离。
ALTER TABLE task_check_item
    ADD COLUMN check_scene VARCHAR(32) NOT NULL DEFAULT 'MAIN',
    ADD COLUMN checker_employee_no VARCHAR(64) NOT NULL DEFAULT '',
    ADD COLUMN branch_round INT NOT NULL DEFAULT 0,
    ADD COLUMN review_role VARCHAR(32) COMMENT '检查单所属专业，专家场景按角色隔离',
DROP INDEX uk_task_check_item,
    ADD UNIQUE KEY uk_task_check_item(task_id, check_scene, checker_employee_no, branch_round, active_item_id);

-- 已合并 2026-12-02 的微秒上传时间：流程重入后的文件新旧校验需要微秒时间，避免同秒上传或退回混淆。
ALTER TABLE review_file
    ADD COLUMN branch_round INT NOT NULL DEFAULT 0 COMMENT '结构分支轮次，非分支文件为0',
    ADD COLUMN branch_step VARCHAR(40) COMMENT '上传时结构分支步骤',
    MODIFY COLUMN uploaded_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6);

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

-- 流程重入后的文件新旧校验需要微秒时间，避免同秒上传或退回混淆（review_file.uploaded_at 已并入上方合并 ALTER）。
ALTER TABLE task_flow_record MODIFY COLUMN create_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6);

-- 2026-12-02：互检候选人统一使用专家白名单；保留旧人员，不产生重复角色。
-- 目标专家角色记录已存在（含逻辑删除）时，直接恢复该记录；子查询用派生表规避 MySQL 同表更新限制。
UPDATE reviewer_whitelist_role e
SET delete_status=0, deleted_at=NULL, deleted_by_employee_no=NULL
WHERE review_role IN ('PCB_EXPERT','HARDWARE_EXPERT')
  AND EXISTS (SELECT 1 FROM (SELECT DISTINCT employee_no, review_role FROM reviewer_whitelist_role
                             WHERE delete_status=0 AND review_role IN ('PCB_MUTUAL_CHECK','SCHEMATIC_MUTUAL_CHECK')) m
              WHERE m.employee_no=e.employee_no
                AND m.review_role=CASE e.review_role WHEN 'PCB_EXPERT' THEN 'PCB_MUTUAL_CHECK' ELSE 'SCHEMATIC_MUTUAL_CHECK' END);

-- 目标专家角色记录不存在时，直接将互检角色行改名为专家角色。
UPDATE reviewer_whitelist_role m
SET review_role = CASE review_role WHEN 'PCB_MUTUAL_CHECK' THEN 'PCB_EXPERT' ELSE 'HARDWARE_EXPERT' END
WHERE delete_status=0 AND review_role IN ('PCB_MUTUAL_CHECK','SCHEMATIC_MUTUAL_CHECK')
  AND NOT EXISTS (SELECT 1 FROM (SELECT DISTINCT employee_no, review_role FROM reviewer_whitelist_role) e
                  WHERE e.employee_no=m.employee_no
                    AND e.review_role=CASE m.review_role WHEN 'PCB_MUTUAL_CHECK' THEN 'PCB_EXPERT' ELSE 'HARDWARE_EXPERT' END);

-- 目标角色已存在的剩余互检角色行逻辑删除。
UPDATE reviewer_whitelist_role SET delete_status=1
WHERE delete_status=0 AND review_role IN ('PCB_MUTUAL_CHECK','SCHEMATIC_MUTUAL_CHECK');

-- 2026-12-07：将有效白名单角色改为统一评审角色编码；恢复已存在的目标编码记录，不复活已删除的旧角色。
START TRANSACTION;

-- 只有有效旧角色对应的已删除目标记录需要恢复。
UPDATE reviewer_whitelist_role e
SET delete_status=0, deleted_at=NULL, deleted_by_employee_no=NULL
WHERE e.delete_status=1 AND e.review_role IN ('HARDWARE','EMC','PCB','PROCESS','STRUCTURE')
  AND EXISTS (SELECT 1 FROM (SELECT DISTINCT employee_no, review_role FROM reviewer_whitelist_role WHERE delete_status=0) x
              WHERE x.employee_no=e.employee_no AND x.review_role=CONCAT(e.review_role, '_EXPERT'));

-- 目标编码记录不存在时，直接将专家角色行改名为统一编码。
UPDATE reviewer_whitelist_role x
SET review_role = CASE review_role WHEN 'HARDWARE_EXPERT' THEN 'HARDWARE' WHEN 'EMC_EXPERT' THEN 'EMC' WHEN 'PCB_EXPERT' THEN 'PCB' WHEN 'PROCESS_EXPERT' THEN 'PROCESS' ELSE 'STRUCTURE' END
WHERE delete_status=0 AND review_role IN ('HARDWARE_EXPERT','EMC_EXPERT','PCB_EXPERT','PROCESS_EXPERT','STRUCTURE_EXPERT')
  AND NOT EXISTS (SELECT 1 FROM (SELECT DISTINCT employee_no, review_role FROM reviewer_whitelist_role) e
                  WHERE e.employee_no=x.employee_no
                    AND e.review_role=CASE x.review_role WHEN 'HARDWARE_EXPERT' THEN 'HARDWARE' WHEN 'EMC_EXPERT' THEN 'EMC' WHEN 'PCB_EXPERT' THEN 'PCB' WHEN 'PROCESS_EXPERT' THEN 'PROCESS' ELSE 'STRUCTURE' END);

-- 新旧编码并存时保留目标行，旧行逻辑删除以保留历史。
UPDATE reviewer_whitelist_role x
SET delete_status=1, deleted_at=CURRENT_TIMESTAMP
WHERE x.delete_status=0 AND x.review_role IN ('HARDWARE_EXPERT','EMC_EXPERT','PCB_EXPERT','PROCESS_EXPERT','STRUCTURE_EXPERT')
  AND EXISTS (SELECT 1 FROM (SELECT DISTINCT employee_no, review_role FROM reviewer_whitelist_role WHERE delete_status=0) e
              WHERE e.employee_no=x.employee_no AND x.review_role=CONCAT(e.review_role, '_EXPERT'));

COMMIT;
