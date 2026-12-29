UPDATE review_task SET review_roles=REGEXP_REPLACE(review_roles,'(^|,)(HARDWARE|EMC|PCB|PROCESS|STRUCTURE)_EXPERT(?=,|$)','$1$2',1,0,'c'),
                       reviewer_assignments=REGEXP_REPLACE(reviewer_assignments,'(^|;)(HARDWARE|EMC|PCB|PROCESS|STRUCTURE)_EXPERT(?=:)','$1$2',1,0,'c')
WHERE review_roles LIKE '%EXPERT%' OR reviewer_assignments LIKE '%EXPERT%';

UPDATE review_task SET pcb_type=CASE pcb_type WHEN 'BMU板' THEN 'BMU' WHEN 'BSU板' THEN 'BSU' WHEN '分流器板' THEN 'FSU'
                                              WHEN '高压板' THEN 'SMU' WHEN '储能板' THEN 'PSU' WHEN '其他' THEN 'OTHER' WHEN '转接板' THEN 'ABU' END
WHERE pcb_type IN ('BMU板','BSU板','分流器板','高压板','储能板','其他','转接板');

CREATE TABLE opinion_legacy_source (
                                       id BIGINT PRIMARY KEY,
                                       source_type VARCHAR(64)
) COMMENT='Temporary staging of review_opinion legacy source_type for classification backfill; dropped at end of upgrade';

INSERT INTO opinion_legacy_source SELECT id, source_type FROM review_opinion;

CREATE TABLE submission_legacy_source (
                                          id BIGINT PRIMARY KEY,
                                          source_type VARCHAR(64)
) COMMENT='Temporary staging of review_submission legacy source_type for classification backfill; dropped at end of upgrade';

INSERT INTO submission_legacy_source SELECT id, source_type FROM review_submission;

ALTER TABLE review_task
    ADD COLUMN ecn_review_type VARCHAR(32) AFTER review_description,
    ADD COLUMN change_reason TEXT AFTER ecn_review_type,
    ADD COLUMN cc_employee_nos TEXT AFTER change_reason,
    MODIFY COLUMN review_description MEDIUMTEXT;

ALTER TABLE review_file
    ADD COLUMN branch_round INT NOT NULL DEFAULT 0 AFTER uploaded_stage,
    ADD COLUMN branch_step VARCHAR(40) AFTER branch_round,
    MODIFY COLUMN uploaded_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6);

ALTER TABLE task_flow_record
    ADD COLUMN from_status_name VARCHAR(128) AFTER from_status,
    ADD COLUMN target_nodes TEXT AFTER to_status,
    MODIFY COLUMN create_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6);

ALTER TABLE task_check_item
    ADD COLUMN check_scene VARCHAR(32) NOT NULL DEFAULT '' AFTER sort_no,
DROP INDEX uk_task_check_item,
    ADD UNIQUE INDEX uk_task_check_item_scene (task_id, check_scene, active_item_id);

ALTER TABLE review_opinion
DROP COLUMN source_type,
    ADD COLUMN review_role VARCHAR(32) NOT NULL DEFAULT '' AFTER task_id,
    ADD COLUMN opinion_type VARCHAR(32) NOT NULL DEFAULT '' AFTER review_role,
    ADD INDEX idx_review_opinion_classification (task_id, review_role, opinion_type);

ALTER TABLE review_submission
DROP COLUMN active_source_type,
    DROP COLUMN source_type,
    ADD COLUMN review_stage VARCHAR(64) NOT NULL DEFAULT '' AFTER task_id,
    ADD COLUMN review_role VARCHAR(32) NOT NULL DEFAULT '' AFTER review_stage,
    ADD COLUMN active_review_stage VARCHAR(64) GENERATED ALWAYS AS (CASE WHEN delete_status=0 AND review_stage<>'' THEN review_stage ELSE NULL END) AFTER review_role,
    ADD UNIQUE INDEX uk_review_submission_active (task_id, active_review_stage, review_role, reviewer_employee_no);

CREATE TABLE pcb_review_branch (
                                   id BIGINT AUTO_INCREMENT PRIMARY KEY,
                                   delete_status TINYINT NOT NULL DEFAULT 0,
                                   task_id BIGINT NOT NULL,
                                   branch_type VARCHAR(16) NOT NULL,
                                   round_no INT NOT NULL DEFAULT 1,
                                   branch_status VARCHAR(40) NOT NULL,
                                   engineer_employee_no VARCHAR(64),
                                   leader_employee_no VARCHAR(64),
                                   reviewer_employee_no VARCHAR(64),
                                   initial_files_uploaded BOOLEAN NOT NULL DEFAULT FALSE,
                                   updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
                                   UNIQUE KEY uk_pcb_review_branch(task_id, branch_type)
) COMMENT='PCB process/structure branch current progress';

UPDATE /*+ NO_MERGE(k) */ reviewer_whitelist_role w JOIN (
    SELECT a.employee_no,a.new_role,COALESCE(MAX(target.id),MIN(a.id)) AS keep_id
    FROM (
    SELECT w.id,w.employee_no,CASE w.review_role WHEN 'PCB_MUTUAL_CHECK' THEN 'PCB' WHEN 'SCHEMATIC_MUTUAL_CHECK' THEN 'HARDWARE' ELSE SUBSTRING_INDEX(w.review_role,'_',1) END AS new_role
    FROM reviewer_whitelist_role w WHERE w.delete_status=0 AND w.review_role IN ('PCB_EXPERT','PCB_MUTUAL_CHECK','HARDWARE_EXPERT','SCHEMATIC_MUTUAL_CHECK','PROCESS_EXPERT','EMC_EXPERT','STRUCTURE_EXPERT')
    ) a LEFT JOIN reviewer_whitelist_role target ON target.employee_no=a.employee_no AND target.review_role=a.new_role
    GROUP BY a.employee_no,a.new_role
    ) k ON k.keep_id=w.id
    SET w.review_role=k.new_role,w.delete_status=0,w.deleted=FALSE,w.deleted_at=NULL,w.deleted_by_employee_no=NULL
WHERE w.id>0;
UPDATE reviewer_whitelist_role w SET w.delete_status=1,w.deleted=TRUE,w.deleted_at=CURRENT_TIMESTAMP
WHERE w.delete_status=0 AND w.review_role IN ('PCB_EXPERT','PCB_MUTUAL_CHECK','HARDWARE_EXPERT','SCHEMATIC_MUTUAL_CHECK','PROCESS_EXPERT','EMC_EXPERT','STRUCTURE_EXPERT');
UPDATE reviewer_whitelist SET deleted=(delete_status<>0) WHERE deleted<>(delete_status<>0);
UPDATE reviewer_whitelist_role SET deleted=(delete_status<>0) WHERE deleted<>(delete_status<>0);
UPDATE task_check_item i LEFT JOIN check_item_template t ON t.id=i.item_id
    SET i.check_scene=CASE WHEN t.review_type IN ('PCB','SCHEMATIC','EMC','PROCESS','STRUCTURE','STRUCTURE_SELF') THEN t.review_type END
WHERE i.id>0;

UPDATE  review_opinion o LEFT JOIN review_task t ON t.id=o.task_id
    LEFT JOIN opinion_legacy_source ls ON ls.id=o.id
    LEFT JOIN (
    SELECT c.id,MIN(r.role_code) role_code
    FROM opinion_legacy_source c
    JOIN review_opinion o2 ON o2.id=c.id
    JOIN review_task t2 ON t2.id=o2.task_id
    CROSS JOIN (SELECT 'HARDWARE' role_code UNION ALL SELECT 'EMC' UNION ALL SELECT 'PCB') r
    WHERE c.source_type IN ('PCB_REVIEW','SCHEMATIC_REVIEW')
    AND t2.review_type=CASE c.source_type WHEN 'PCB_REVIEW' THEN 'PCB' ELSE 'SCHEMATIC' END
    AND (t2.review_type='PCB' OR r.role_code<>'PCB')
    AND LOCATE(CONCAT(';',r.role_code,':'),CONCAT(';',t2.reviewer_assignments))>0
    AND FIND_IN_SET(o2.raised_by_employee_no,SUBSTRING_INDEX(SUBSTRING_INDEX(CONCAT(';',t2.reviewer_assignments),CONCAT(';',r.role_code,':'),-1),';',1))>0
    GROUP BY c.id HAVING COUNT(*)=1
    ) m ON m.id=o.id
    SET o.review_role=CASE
        WHEN ls.source_type='PCB_PROCESS_REVIEW' AND t.review_type='PCB' THEN 'PROCESS'
        WHEN ls.source_type='PCB_STRUCTURE_REVIEW' AND t.review_type='PCB' THEN 'STRUCTURE'
        WHEN ls.source_type IN ('MUTUAL_CHECK_ITEM','MUTUAL_EXTRA') THEN CASE t.review_type WHEN 'PCB' THEN 'PCB' WHEN 'SCHEMATIC' THEN 'HARDWARE' END
 ELSE m.role_code END,
 o.opinion_type=CASE WHEN ls.source_type='MUTUAL_EXTRA' THEN 'EXTRA' WHEN ls.source_type='MUTUAL_CHECK_ITEM' THEN 'MUTUAL_CHECK_ITEM'
 WHEN ls.source_type IN ('PCB_PROCESS_REVIEW','PCB_STRUCTURE_REVIEW','PCB_REVIEW','SCHEMATIC_REVIEW') THEN 'REVIEW' END
WHERE o.id>0;

UPDATE /*+ NO_MERGE(m) */ review_submission s LEFT JOIN review_task t ON t.id=s.task_id
    LEFT JOIN submission_legacy_source ls ON ls.id=s.id
    LEFT JOIN (
    SELECT c.id,MIN(r.role_code) role_code
    FROM submission_legacy_source c
    JOIN review_submission s2 ON s2.id=c.id
    JOIN review_task t2 ON t2.id=s2.task_id
    CROSS JOIN (SELECT 'HARDWARE' role_code UNION ALL SELECT 'EMC' UNION ALL SELECT 'PCB') r
    WHERE c.source_type IN ('PCB_REVIEW','SCHEMATIC_REVIEW')
    AND t2.review_type=CASE c.source_type WHEN 'PCB_REVIEW' THEN 'PCB' ELSE 'SCHEMATIC' END
    AND (t2.review_type='PCB' OR r.role_code<>'PCB')
    AND LOCATE(CONCAT(';',r.role_code,':'),CONCAT(';',t2.reviewer_assignments))>0
    AND FIND_IN_SET(s2.reviewer_employee_no,SUBSTRING_INDEX(SUBSTRING_INDEX(CONCAT(';',t2.reviewer_assignments),CONCAT(';',r.role_code,':'),-1),';',1))>0
    GROUP BY c.id HAVING COUNT(*)=1
    ) m ON m.id=s.id
    SET s.review_role=CASE
        WHEN ls.source_type='PCB_PROCESS_REVIEW' AND t.review_type='PCB' THEN 'PROCESS'
        WHEN ls.source_type='PCB_STRUCTURE_REVIEW' AND t.review_type='PCB' THEN 'STRUCTURE'
        WHEN ls.source_type IN ('MUTUAL_CHECK_ITEM','MUTUAL_EXTRA') THEN CASE t.review_type WHEN 'PCB' THEN 'PCB' WHEN 'SCHEMATIC' THEN 'HARDWARE' END
 ELSE m.role_code END
WHERE s.id>0;

UPDATE review_submission s
    JOIN submission_legacy_source ls ON ls.id=s.id
    JOIN review_submission newer
    ON newer.task_id=s.task_id AND newer.review_role<=>s.review_role AND newer.reviewer_employee_no<=>s.reviewer_employee_no
    AND newer.delete_status=0
    JOIN submission_legacy_source lsn ON lsn.id=newer.id
    AND (CASE lsn.source_type WHEN 'PCB_PROCESS_REVIEW' THEN 'PCB_PROCESS_STRUCTURE_REVIEWING'
    WHEN 'PCB_STRUCTURE_REVIEW' THEN 'PCB_PROCESS_STRUCTURE_REVIEWING' WHEN 'PCB_REVIEW' THEN 'PCB_EXPERT_REVIEWING'
    WHEN 'SCHEMATIC_REVIEW' THEN 'SCHEMATIC_REVIEWING' WHEN 'MUTUAL_CHECK_ITEM' THEN 'MUTUAL_CHECK_REVIEWING'
    WHEN 'MUTUAL_EXTRA' THEN 'MUTUAL_CHECK_REVIEWING' END)
    <=> (CASE ls.source_type WHEN 'PCB_PROCESS_REVIEW' THEN 'PCB_PROCESS_STRUCTURE_REVIEWING'
    WHEN 'PCB_STRUCTURE_REVIEW' THEN 'PCB_PROCESS_STRUCTURE_REVIEWING' WHEN 'PCB_REVIEW' THEN 'PCB_EXPERT_REVIEWING'
    WHEN 'SCHEMATIC_REVIEW' THEN 'SCHEMATIC_REVIEWING' WHEN 'MUTUAL_CHECK_ITEM' THEN 'MUTUAL_CHECK_REVIEWING'
    WHEN 'MUTUAL_EXTRA' THEN 'MUTUAL_CHECK_REVIEWING' END)
    AND (newer.submitted_at>s.submitted_at OR (newer.submitted_at<=>s.submitted_at AND newer.id>s.id))
    SET s.delete_status=1 WHERE s.delete_status=0;

UPDATE review_submission s JOIN submission_legacy_source ls ON ls.id=s.id
    SET s.review_stage=CASE ls.source_type WHEN 'PCB_PROCESS_REVIEW' THEN 'PCB_PROCESS_STRUCTURE_REVIEWING'
        WHEN 'PCB_STRUCTURE_REVIEW' THEN 'PCB_PROCESS_STRUCTURE_REVIEWING' WHEN 'PCB_REVIEW' THEN 'PCB_EXPERT_REVIEWING'
        WHEN 'SCHEMATIC_REVIEW' THEN 'SCHEMATIC_REVIEWING' WHEN 'MUTUAL_CHECK_ITEM' THEN 'MUTUAL_CHECK_REVIEWING'
        WHEN 'MUTUAL_EXTRA' THEN 'MUTUAL_CHECK_REVIEWING' END
WHERE s.id>0;

UPDATE review_file f LEFT JOIN review_task t ON t.id=f.task_id
    SET f.file_category=CASE f.file_category WHEN 'PCB_REVIEW' THEN 'PCB' WHEN 'SCHEMATIC_REVIEW' THEN 'HARDWARE'
        WHEN 'PCB_PROCESS_REVIEW' THEN 'PROCESS' WHEN 'PCB_STRUCTURE_DESIGNER_REVIEW' THEN 'STRUCTURE'
        WHEN 'PCB_STRUCTURE_REVIEW' THEN IF(f.uploaded_by_employee_no=t.designer_employee_no,'STRUCTURE','STRUCTURE_EXPERT') END
WHERE f.file_category IN ('PCB_REVIEW','SCHEMATIC_REVIEW','PCB_PROCESS_REVIEW','PCB_STRUCTURE_DESIGNER_REVIEW','PCB_STRUCTURE_REVIEW');

DROP TABLE opinion_legacy_source;

DROP TABLE submission_legacy_source;