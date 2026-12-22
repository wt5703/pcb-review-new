-- PCB 评审平台增量升级。基线为本次提供的原始建表 SQL + delete_status / review_submission 补丁。
-- 使用 MySQL 8.0+、InnoDB、utf8mb4。备份并停止应用、定时任务的写入后，在目标库的同一连接中整份执行。
-- mysql --default-character-set=utf8mb4 数据库名 < upgrade_release_20261221.sql
-- 禁用遇错继续（不要使用 --force）。脚本是一次性增量；DDL 会隐式提交。DDL 开始后失败请从备份恢复再跑。
-- 预检失败可按输出的 ID 核实数据后重新连接执行。无需执行此前的 upgrade 系列。
SET NAMES utf8mb4;

-- 基线检查。目标字段已存在说明基线有偏差或已经执行过，请先核对，避免部分重复执行。
SELECT DATABASE() AS target_database, VERSION() AS mysql_version;
SET @baseline_mismatch=(
 (SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND column_name='delete_status'
 AND table_name IN ('review_task','review_opinion','review_submission','review_file','opinion_reply','opinion_confirmation',
 'check_item_template','task_check_item','task_flow_record','outbox_event','notification_send_record','task_archive_snapshot',
 'reviewer_whitelist','reviewer_whitelist_role')) <> 14
 OR EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND
 ((table_name='review_task' AND column_name IN ('cc_employee_nos','ecn_review_type','change_reason','optional_workflow_version'))
 OR (table_name='review_opinion' AND column_name IN ('opinion_type','review_role'))
 OR (table_name='review_submission' AND column_name IN ('review_role','review_stage','active_review_stage'))
 OR (table_name='task_check_item' AND column_name='check_scene')
 OR (table_name='task_flow_record' AND column_name IN ('from_status_name','target_nodes'))
 OR (table_name='review_file' AND column_name IN ('branch_step','branch_round'))
 OR table_name='pcb_review_branch'))
 OR (SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='task_flow_record'
 AND column_name IN ('from_status','to_status','next_operator_employee_nos','approval_role'))<>4
 OR NOT EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='review_task'
 AND column_name='id' AND extra LIKE '%auto_increment%')
 OR NOT EXISTS (SELECT 1 FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='outbox_event'
 AND index_name='idx_outbox_event_aggregate')
 OR NOT EXISTS (SELECT 1 FROM information_schema.statistics WHERE table_schema=DATABASE()
 AND table_name='task_check_item' AND index_name='uk_task_check_item'
 GROUP BY index_name HAVING MAX(non_unique)=0 AND GROUP_CONCAT(column_name ORDER BY seq_in_index)='task_id,active_item_id')
 OR NOT EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE()
 AND table_name='review_submission' AND column_name='active_source_type'));
-- 检查失败时标量子查询返回两行，使批处理立即停止。
SELECT (SELECT ok FROM (SELECT 1 AS ok UNION ALL SELECT 0 WHERE @baseline_mismatch) AS gate) AS baseline_ok;

-- 仅按已核实的原始记录填写人工修正，kind 为 O（意见）或 S（完成）。同一记录只填一次。
-- 例：[{"kind":"O","id":123,"role":"EMC","type":"REVIEW"}]；检查项例：[{"id":456,"scene":"PCB"}]。
SET @class_fixes='[]', @item_fixes='[]';

WITH release_tasks AS (
SELECT id, review_type,
       REGEXP_REPLACE(review_roles,'(^|,)(HARDWARE|EMC|PCB|PROCESS|STRUCTURE)_EXPERT(?=,|$)','$1$2',1,0,'c') roles_new,
       REGEXP_REPLACE(reviewer_assignments,'(^|;)(HARDWARE|EMC|PCB|PROCESS|STRUCTURE)_EXPERT(?=:)','$1$2',1,0,'c') assignments_new
FROM review_task
), sources AS (
SELECT 'O' kind,id,task_id,source_type,raised_by_employee_no employee_no FROM review_opinion
UNION ALL
SELECT 'S',id,task_id,source_type,reviewer_employee_no FROM review_submission
), release_expert_roles AS (
 SELECT 'HARDWARE' role_code UNION ALL SELECT 'EMC' UNION ALL SELECT 'PCB'
), matches_by_reviewer AS (
SELECT c.kind,c.id,MIN(r.role_code) role_code
FROM sources c JOIN release_tasks t ON t.id=c.task_id CROSS JOIN release_expert_roles r
WHERE c.source_type IN ('PCB_REVIEW','SCHEMATIC_REVIEW')
 AND t.review_type=CASE c.source_type WHEN 'PCB_REVIEW' THEN 'PCB' ELSE 'SCHEMATIC' END
 AND (t.review_type='PCB' OR r.role_code<>'PCB')
 AND LOCATE(CONCAT(';',r.role_code,':'),CONCAT(';',t.assignments_new))>0
 AND FIND_IN_SET(c.employee_no,SUBSTRING_INDEX(SUBSTRING_INDEX(CONCAT(';',t.assignments_new),CONCAT(';',r.role_code,':'),-1),';',1))>0
GROUP BY c.kind,c.id HAVING COUNT(*)=1
), inferred AS (
 SELECT c.*, CASE
 WHEN c.source_type='PCB_PROCESS_REVIEW' AND t.review_type='PCB' THEN 'PROCESS'
 WHEN c.source_type='PCB_STRUCTURE_REVIEW' AND t.review_type='PCB' THEN 'STRUCTURE'
 WHEN c.source_type IN ('MUTUAL_CHECK_ITEM','MUTUAL_EXTRA') THEN CASE t.review_type WHEN 'PCB' THEN 'PCB' WHEN 'SCHEMATIC' THEN 'HARDWARE' END
 ELSE m.role_code END AS role_code,
 CASE c.source_type WHEN 'PCB_PROCESS_REVIEW' THEN 'PCB_PROCESS_STRUCTURE_REVIEWING'
 WHEN 'PCB_STRUCTURE_REVIEW' THEN 'PCB_PROCESS_STRUCTURE_REVIEWING' WHEN 'PCB_REVIEW' THEN 'PCB_EXPERT_REVIEWING'
 WHEN 'SCHEMATIC_REVIEW' THEN 'SCHEMATIC_REVIEWING' WHEN 'MUTUAL_CHECK_ITEM' THEN 'MUTUAL_CHECK_REVIEWING'
 WHEN 'MUTUAL_EXTRA' THEN 'MUTUAL_CHECK_REVIEWING' END AS stage,
 CASE WHEN c.source_type='MUTUAL_EXTRA' THEN 'EXTRA' WHEN c.source_type='MUTUAL_CHECK_ITEM' THEN 'MUTUAL_CHECK_ITEM'
 WHEN c.source_type IN ('PCB_PROCESS_REVIEW','PCB_STRUCTURE_REVIEW','PCB_REVIEW','SCHEMATIC_REVIEW') THEN 'REVIEW' END AS opinion_kind
 FROM sources c LEFT JOIN release_tasks t ON t.id=c.task_id
 LEFT JOIN matches_by_reviewer m ON m.kind=c.kind AND m.id=c.id
), classified AS (
 SELECT c.kind,c.id,c.task_id,c.source_type,c.employee_no,
        COALESCE(f.role_code,c.role_code) AS role_code, COALESCE(f.stage,c.stage) AS stage,
        COALESCE(f.opinion_kind,c.opinion_kind) AS opinion_kind
 FROM inferred c LEFT JOIN JSON_TABLE(@class_fixes,'$[*]' COLUMNS (
   kind CHAR(1) PATH '$.kind', id BIGINT PATH '$.id', role_code VARCHAR(32) PATH '$.role',
   stage VARCHAR(64) PATH '$.stage', opinion_kind VARCHAR(32) PATH '$.type'
 )) f ON f.kind=c.kind AND f.id=c.id
), release_items AS (
SELECT i.id,i.task_id,i.item_id,COALESCE(f.scene,CASE WHEN t.review_type='HARDWARE' THEN 'SCHEMATIC'
 WHEN t.review_type IN ('PCB','SCHEMATIC','EMC','PROCESS','STRUCTURE','STRUCTURE_SELF') THEN t.review_type END) scene
FROM task_check_item i LEFT JOIN check_item_template t ON t.id=i.item_id
LEFT JOIN JSON_TABLE(@item_fixes,'$[*]' COLUMNS (id BIGINT PATH '$.id',scene VARCHAR(32) PATH '$.scene')) f ON f.id=i.id
), issues(problem, record_id, detail) AS (
SELECT CONCAT('无法确定分类：',kind),id,CONCAT_WS(' / ',task_id,source_type,employee_no) FROM classified
WHERE role_code IS NULL OR role_code NOT IN ('PCB','HARDWARE','EMC','PROCESS','STRUCTURE')
 OR (kind='S' AND (stage IS NULL OR stage NOT IN ('SCHEMATIC_REVIEWING','MUTUAL_CHECK_REVIEWING','PCB_PROCESS_STRUCTURE_REVIEWING','PCB_EXPERT_REVIEWING') OR TRIM(employee_no)=''))
 OR (kind='O' AND (opinion_kind IS NULL OR opinion_kind NOT IN ('REVIEW','EXTRA','MUTUAL_CHECK_ITEM')))
UNION ALL
SELECT '检查项类型待核对',id,CONCAT_WS(' / ',task_id,item_id) FROM release_items
WHERE scene IS NULL OR scene NOT IN ('PCB','SCHEMATIC','EMC','PROCESS','STRUCTURE','STRUCTURE_SELF')
UNION ALL
SELECT '模板名称为空或类型无效',id,review_type FROM check_item_template
WHERE item_name IS NULL OR review_type NOT IN ('PCB','HARDWARE','SCHEMATIC','EMC','PROCESS','STRUCTURE','STRUCTURE_SELF')
UNION ALL
SELECT '流程类型待核对',id,review_type FROM review_task WHERE review_type NOT IN ('PCB','SCHEMATIC')
UNION ALL
SELECT '存在未结束的旧任务，请核对进度与人员后单独迁移',id,task_status FROM review_task
WHERE delete_status=0 AND task_status NOT IN ('FINISHED','TERMINATED')
UNION ALL
SELECT '文件类别或结构上传人待核对',f.id,f.file_category FROM review_file f LEFT JOIN review_task t ON t.id=f.task_id
WHERE f.file_category NOT IN ('PCB','HARDWARE','PROCESS','STRUCTURE','STRUCTURE_EXPERT','PCB_REVIEW','SCHEMATIC_REVIEW','PCB_PROCESS_REVIEW','PCB_STRUCTURE_DESIGNER_REVIEW','PCB_STRUCTURE_REVIEW')
 OR (f.file_category='PCB_STRUCTURE_REVIEW' AND (t.id IS NULL OR TRIM(t.designer_employee_no)='' OR TRIM(f.uploaded_by_employee_no)=''))
UNION ALL
SELECT '有效白名单角色未知',id,review_role FROM reviewer_whitelist_role WHERE delete_status=0 AND review_role NOT IN
 ('PCB','HARDWARE','EMC','PROCESS','STRUCTURE','PCB_EXPERT','HARDWARE_EXPERT','EMC_EXPERT','PROCESS_EXPERT','STRUCTURE_EXPERT',
 'PCB_MUTUAL_CHECK','SCHEMATIC_MUTUAL_CHECK','PLANNING','RND','SCRAP_PROCESS','QUALITY','WAREHOUSE')
UNION ALL
SELECT '任务角色格式待核对',id,roles_new FROM release_tasks WHERE roles_new<>''
 AND NOT REGEXP_LIKE(roles_new,'^(HARDWARE|PCB|EMC|STRUCTURE|PROCESS)(,(HARDWARE|PCB|EMC|STRUCTURE|PROCESS))*$','c')
UNION ALL
SELECT '任务专家分配格式待核对',id,assignments_new FROM release_tasks WHERE assignments_new<>''
 AND NOT REGEXP_LIKE(assignments_new,'^(HARDWARE|PCB|EMC|STRUCTURE|PROCESS):[^;:]*(;(HARDWARE|PCB|EMC|STRUCTURE|PROCESS):[^;:]*)*$','c')
UNION ALL
SELECT '人工意见或完成记录修正重复',id,kind FROM JSON_TABLE(@class_fixes,'$[*]' COLUMNS (
 kind CHAR(1) PATH '$.kind', id BIGINT PATH '$.id')) f GROUP BY kind,id HAVING COUNT(*)>1
UNION ALL
SELECT '人工检查项修正重复',id,'' FROM JSON_TABLE(@item_fixes,'$[*]' COLUMNS (
 id BIGINT PATH '$.id')) f GROUP BY id HAVING COUNT(*)>1
)
SELECT problem,record_id,detail FROM issues ORDER BY problem,record_id;
-- 紧接上一条无限行数的 SELECT，用其实际返回行数决定是否继续。
SET @issue_count=FOUND_ROWS();
-- 检查失败时标量子查询返回两行，使批处理立即停止。
SELECT (SELECT ok FROM (SELECT 1 AS ok UNION ALL SELECT 0 WHERE @issue_count>0) AS gate) AS data_ok;

SELECT COUNT(*) INTO @old_submissions FROM review_submission;
SELECT COUNT(*) INTO @old_opinions FROM review_opinion;

ALTER TABLE review_task ADD ecn_review_type VARCHAR(32), ADD change_reason TEXT, ADD cc_employee_nos TEXT,
 MODIFY review_description MEDIUMTEXT;
ALTER TABLE check_item_template MODIFY item_name TEXT NOT NULL;
ALTER TABLE review_file ADD branch_round INT NOT NULL DEFAULT 0, ADD branch_step VARCHAR(40),
 MODIFY uploaded_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6);
ALTER TABLE task_flow_record ADD from_status_name VARCHAR(128), ADD target_nodes TEXT,
 MODIFY create_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6);
ALTER TABLE task_check_item ADD check_scene VARCHAR(32);
ALTER TABLE review_opinion MODIFY source_type VARCHAR(64) NULL, ADD review_role VARCHAR(32), ADD opinion_type VARCHAR(32);
-- 线上第二份 SQL 未建完成记录的唯一索引。也支持已补上旧 uk_review_submission_active 的情况。
SET @drop_old_index=IF(EXISTS(SELECT 1 FROM information_schema.statistics WHERE table_schema=DATABASE()
 AND table_name='review_submission' AND index_name='uk_review_submission_active'),'DROP INDEX uk_review_submission_active, ','');
SET @ddl=CONCAT('ALTER TABLE review_submission ',@drop_old_index,'DROP COLUMN active_source_type, MODIFY source_type VARCHAR(64) NULL, ADD review_stage VARCHAR(64), ADD review_role VARCHAR(32)');
PREPARE release_stmt FROM @ddl;
EXECUTE release_stmt;
DEALLOCATE PREPARE release_stmt;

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

START TRANSACTION;
-- 按完整角色编码清洗，不改工号。
UPDATE review_task SET review_roles=REGEXP_REPLACE(review_roles,'(^|,)(HARDWARE|EMC|PCB|PROCESS|STRUCTURE)_EXPERT(?=,|$)','$1$2',1,0,'c'),
 reviewer_assignments=REGEXP_REPLACE(reviewer_assignments,'(^|;)(HARDWARE|EMC|PCB|PROCESS|STRUCTURE)_EXPERT(?=:)','$1$2',1,0,'c')
WHERE review_roles LIKE '%EXPERT%' OR reviewer_assignments LIKE '%EXPERT%';

-- 目标角色已存在时沿用其 ID；否则从有效旧行选最小 ID 改名。
WITH legacy AS (
 SELECT w.id,w.employee_no,CASE w.review_role WHEN 'PCB_MUTUAL_CHECK' THEN 'PCB' WHEN 'SCHEMATIC_MUTUAL_CHECK' THEN 'HARDWARE' ELSE SUBSTRING_INDEX(w.review_role,'_',1) END AS new_role
 FROM reviewer_whitelist_role w WHERE w.delete_status=0 AND w.review_role IN ('PCB_EXPERT','PCB_MUTUAL_CHECK','HARDWARE_EXPERT','SCHEMATIC_MUTUAL_CHECK','PROCESS_EXPERT','EMC_EXPERT','STRUCTURE_EXPERT')
), keepers AS (
 SELECT a.employee_no,a.new_role,COALESCE(MAX(target.id),MIN(a.id)) AS keep_id
 FROM legacy a LEFT JOIN reviewer_whitelist_role target ON target.employee_no=a.employee_no AND target.review_role=a.new_role
 GROUP BY a.employee_no,a.new_role
)
UPDATE reviewer_whitelist_role w JOIN keepers k ON k.keep_id=w.id
SET w.review_role=k.new_role,w.delete_status=0,w.deleted=FALSE,w.deleted_at=NULL,w.deleted_by_employee_no=NULL;
-- 每个有有效旧行的分组此时已有有效目标行。
UPDATE reviewer_whitelist_role w SET w.delete_status=1,w.deleted=TRUE,w.deleted_at=CURRENT_TIMESTAMP
WHERE w.delete_status=0 AND w.review_role IN ('PCB_EXPERT','PCB_MUTUAL_CHECK','HARDWARE_EXPERT','SCHEMATIC_MUTUAL_CHECK','PROCESS_EXPERT','EMC_EXPERT','STRUCTURE_EXPERT');
-- delete_status 是现行逻辑删除标志。同步兼容旧字段。
UPDATE reviewer_whitelist SET deleted=(delete_status<>0) WHERE deleted<>(delete_status<>0);
UPDATE reviewer_whitelist_role SET deleted=(delete_status<>0) WHERE deleted<>(delete_status<>0);
UPDATE check_item_template SET review_type='SCHEMATIC' WHERE review_type='HARDWARE';
WITH release_items AS (
SELECT i.id,i.task_id,i.item_id,COALESCE(f.scene,CASE WHEN t.review_type='HARDWARE' THEN 'SCHEMATIC'
 WHEN t.review_type IN ('PCB','SCHEMATIC','EMC','PROCESS','STRUCTURE','STRUCTURE_SELF') THEN t.review_type END) scene
FROM task_check_item i LEFT JOIN check_item_template t ON t.id=i.item_id
LEFT JOIN JSON_TABLE(@item_fixes,'$[*]' COLUMNS (id BIGINT PATH '$.id',scene VARCHAR(32) PATH '$.scene')) f ON f.id=i.id
)
UPDATE /*+ NO_MERGE(r) */ task_check_item i JOIN release_items r ON r.id=i.id SET i.check_scene=r.scene;

-- sources 使用 UNION ALL，按表和主键区分同 ID 的意见与完成记录。只更新已有记录。
WITH release_tasks AS (
SELECT id, review_type,
       REGEXP_REPLACE(review_roles,'(^|,)(HARDWARE|EMC|PCB|PROCESS|STRUCTURE)_EXPERT(?=,|$)','$1$2',1,0,'c') roles_new,
       REGEXP_REPLACE(reviewer_assignments,'(^|;)(HARDWARE|EMC|PCB|PROCESS|STRUCTURE)_EXPERT(?=:)','$1$2',1,0,'c') assignments_new
FROM review_task
), sources AS (
SELECT 'O' kind,id,task_id,source_type,raised_by_employee_no employee_no FROM review_opinion
UNION ALL
SELECT 'S',id,task_id,source_type,reviewer_employee_no FROM review_submission
), release_expert_roles AS (
 SELECT 'HARDWARE' role_code UNION ALL SELECT 'EMC' UNION ALL SELECT 'PCB'
), matches_by_reviewer AS (
SELECT c.kind,c.id,MIN(r.role_code) role_code
FROM sources c JOIN release_tasks t ON t.id=c.task_id CROSS JOIN release_expert_roles r
WHERE c.source_type IN ('PCB_REVIEW','SCHEMATIC_REVIEW')
 AND t.review_type=CASE c.source_type WHEN 'PCB_REVIEW' THEN 'PCB' ELSE 'SCHEMATIC' END
 AND (t.review_type='PCB' OR r.role_code<>'PCB')
 AND LOCATE(CONCAT(';',r.role_code,':'),CONCAT(';',t.assignments_new))>0
 AND FIND_IN_SET(c.employee_no,SUBSTRING_INDEX(SUBSTRING_INDEX(CONCAT(';',t.assignments_new),CONCAT(';',r.role_code,':'),-1),';',1))>0
GROUP BY c.kind,c.id HAVING COUNT(*)=1
), inferred AS (
 SELECT c.*, CASE
 WHEN c.source_type='PCB_PROCESS_REVIEW' AND t.review_type='PCB' THEN 'PROCESS'
 WHEN c.source_type='PCB_STRUCTURE_REVIEW' AND t.review_type='PCB' THEN 'STRUCTURE'
 WHEN c.source_type IN ('MUTUAL_CHECK_ITEM','MUTUAL_EXTRA') THEN CASE t.review_type WHEN 'PCB' THEN 'PCB' WHEN 'SCHEMATIC' THEN 'HARDWARE' END
 ELSE m.role_code END AS role_code,
 CASE c.source_type WHEN 'PCB_PROCESS_REVIEW' THEN 'PCB_PROCESS_STRUCTURE_REVIEWING'
 WHEN 'PCB_STRUCTURE_REVIEW' THEN 'PCB_PROCESS_STRUCTURE_REVIEWING' WHEN 'PCB_REVIEW' THEN 'PCB_EXPERT_REVIEWING'
 WHEN 'SCHEMATIC_REVIEW' THEN 'SCHEMATIC_REVIEWING' WHEN 'MUTUAL_CHECK_ITEM' THEN 'MUTUAL_CHECK_REVIEWING'
 WHEN 'MUTUAL_EXTRA' THEN 'MUTUAL_CHECK_REVIEWING' END AS stage,
 CASE WHEN c.source_type='MUTUAL_EXTRA' THEN 'EXTRA' WHEN c.source_type='MUTUAL_CHECK_ITEM' THEN 'MUTUAL_CHECK_ITEM'
 WHEN c.source_type IN ('PCB_PROCESS_REVIEW','PCB_STRUCTURE_REVIEW','PCB_REVIEW','SCHEMATIC_REVIEW') THEN 'REVIEW' END AS opinion_kind
 FROM sources c LEFT JOIN release_tasks t ON t.id=c.task_id
 LEFT JOIN matches_by_reviewer m ON m.kind=c.kind AND m.id=c.id
), classified AS (
 SELECT c.kind,c.id,c.task_id,c.source_type,c.employee_no,
        COALESCE(f.role_code,c.role_code) AS role_code, COALESCE(f.stage,c.stage) AS stage,
        COALESCE(f.opinion_kind,c.opinion_kind) AS opinion_kind
 FROM inferred c LEFT JOIN JSON_TABLE(@class_fixes,'$[*]' COLUMNS (
   kind CHAR(1) PATH '$.kind', id BIGINT PATH '$.id', role_code VARCHAR(32) PATH '$.role',
   stage VARCHAR(64) PATH '$.stage', opinion_kind VARCHAR(32) PATH '$.type'
 )) f ON f.kind=c.kind AND f.id=c.id
)
UPDATE classified c LEFT JOIN review_opinion o ON c.kind='O' AND o.id=c.id
LEFT JOIN review_submission s ON c.kind='S' AND s.id=c.id
SET o.review_role=c.role_code,o.opinion_type=c.opinion_kind,s.review_stage=c.stage,s.review_role=c.role_code;

WITH ranked AS (
 SELECT id,ROW_NUMBER() OVER (PARTITION BY task_id,review_stage,review_role,reviewer_employee_no
 ORDER BY submitted_at DESC,id DESC) AS rn FROM review_submission WHERE delete_status=0
)
UPDATE review_submission s JOIN ranked r ON r.id=s.id SET s.delete_status=1 WHERE r.rn>1;
SET @merged_submissions=ROW_COUNT();
UPDATE review_file f LEFT JOIN review_task t ON t.id=f.task_id
SET f.file_category=CASE f.file_category WHEN 'PCB_REVIEW' THEN 'PCB' WHEN 'SCHEMATIC_REVIEW' THEN 'HARDWARE'
 WHEN 'PCB_PROCESS_REVIEW' THEN 'PROCESS' WHEN 'PCB_STRUCTURE_DESIGNER_REVIEW' THEN 'STRUCTURE'
 WHEN 'PCB_STRUCTURE_REVIEW' THEN IF(f.uploaded_by_employee_no=t.designer_employee_no,'STRUCTURE','STRUCTURE_EXPERT') END
WHERE f.file_category IN ('PCB_REVIEW','SCHEMATIC_REVIEW','PCB_PROCESS_REVIEW','PCB_STRUCTURE_DESIGNER_REVIEW','PCB_STRUCTURE_REVIEW');
COMMIT;

ALTER TABLE review_opinion MODIFY review_role VARCHAR(32) NOT NULL, MODIFY opinion_type VARCHAR(32) NOT NULL,
 ADD INDEX idx_review_opinion_classification(task_id,review_role,opinion_type);
ALTER TABLE task_check_item MODIFY check_scene VARCHAR(32) NOT NULL, DROP INDEX uk_task_check_item,
 ADD UNIQUE INDEX uk_task_check_item_scene(task_id,check_scene,active_item_id);
ALTER TABLE review_submission MODIFY review_stage VARCHAR(64) NOT NULL, MODIFY review_role VARCHAR(32) NOT NULL,
 ADD active_review_stage VARCHAR(64) GENERATED ALWAYS AS (CASE WHEN delete_status=0 THEN review_stage ELSE NULL END),
 ADD UNIQUE INDEX uk_review_submission_active(task_id,active_review_stage,review_role,reviewer_employee_no);

-- 验收计数；保留原意见与提交记录的 source_type 供追溯。存档快照、旧日志操作人和历史文件批次不重写。
SELECT @old_opinions AS old_opinions,
       (SELECT COUNT(*) FROM review_opinion) AS migrated_opinions,
       @old_submissions AS old_submissions,
       (SELECT COUNT(*) FROM review_submission) AS migrated_submissions,
       @merged_submissions AS merged_active_submissions,
       (SELECT COUNT(*) FROM task_check_item WHERE check_scene IS NULL) AS missing_check_scene,
       (SELECT COUNT(*) FROM reviewer_whitelist_role w
        WHERE w.delete_status=0 AND w.review_role IN ('PCB_EXPERT','PCB_MUTUAL_CHECK','HARDWARE_EXPERT','SCHEMATIC_MUTUAL_CHECK','PROCESS_EXPERT','EMC_EXPERT','STRUCTURE_EXPERT')) AS remaining_active_legacy_roles;
