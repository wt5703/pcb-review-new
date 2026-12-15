-- 用途：修复旧任务导出 Excel 时出现的“意见未记录评审角色”。
-- 导出按 review_opinion.review_role 归类。旧意见可能只记录了 source_type（意见来源），
-- 升级后新增的 review_role（评审角色）和 opinion_type（意见类型）仍为空。
--
-- 适用条件：MySQL 数据库。review_opinion 已有 review_role、opinion_type，
-- 并且仍保留旧列 source_type。若旧列已删除，需从升级前的备份或原评审记录找回分类依据。
--
-- 修改范围：仅处理已结束、未删除任务中的正式有效意见，且只填写空白的分类字段。
-- 意见正文、答复、状态和已有分类保持原值。脚本只回填数据，无建表、加列或删列操作。
-- 整份脚本会检查所有已结束任务。若只修复指定任务，请在下面四处关联 review_task 的
-- 条件中都加上 AND t.id = 实际任务ID（前三处是更新，最后一处是查询）。
START TRANSACTION;

-- 第 1 步：回填可按旧来源直接识别的评审角色。
-- PCB_PROCESS_REVIEW 归为 PROCESS，PCB_STRUCTURE_REVIEW 归为 STRUCTURE。
-- MUTUAL_CHECK_ITEM 和 MUTUAL_EXTRA 按任务的实际流程划分：
-- PCB 流程归为 PCB，原理图流程归为 HARDWARE。ECN 以 ecn_review_type 为准。
UPDATE review_opinion o
JOIN review_task t ON t.id=o.task_id AND t.delete_status=0 AND t.task_status='FINISHED'
SET o.review_role=CASE
    WHEN o.source_type='PCB_PROCESS_REVIEW' THEN 'PROCESS'
    WHEN o.source_type='PCB_STRUCTURE_REVIEW' THEN 'STRUCTURE'
    WHEN (CASE WHEN t.review_type='ECN' THEN t.ecn_review_type ELSE t.review_type END)='PCB' THEN 'PCB'
    ELSE 'HARDWARE'
END
WHERE o.delete_status=0 AND o.is_draft=0
  AND (o.review_role IS NULL OR o.review_role='')
  AND (o.source_type IN ('PCB_PROCESS_REVIEW','PCB_STRUCTURE_REVIEW')
       OR (o.source_type IN ('MUTUAL_CHECK_ITEM','MUTUAL_EXTRA')
           AND (CASE WHEN t.review_type='ECN' THEN t.ecn_review_type ELSE t.review_type END) IN ('PCB','SCHEMATIC')));

-- 第 2 步：根据旧专家分配回填 PCB_REVIEW 和 SCHEMATIC_REVIEW 的评审角色。
-- 这两个旧来源可能对应 PCB、EMC 或 HARDWARE。用意见提出人的工号匹配任务的
-- reviewer_assignments，例如 HARDWARE:BMS001,BMS002;EMC_EXPERT:BMS003。
-- 同时识别旧的 _EXPERT 编码。仅当提出人唯一匹配一个角色时才回填；
-- 未找到分配或匹配到多个角色的意见留给人工确认。
UPDATE review_opinion o
JOIN (
    SELECT old.id, MIN(candidate.role_code) AS role_code
    FROM review_opinion old
    JOIN review_task t ON t.id=old.task_id AND t.delete_status=0 AND t.task_status='FINISHED'
    CROSS JOIN (
        SELECT 'PCB' AS role_code UNION ALL SELECT 'EMC' UNION ALL SELECT 'HARDWARE'
    ) candidate
    WHERE old.delete_status=0 AND old.is_draft=0
      AND (old.review_role IS NULL OR old.review_role='')
      AND old.source_type IN ('PCB_REVIEW','SCHEMATIC_REVIEW')
      AND (LOCATE(CONCAT(';', candidate.role_code, ':'), CONCAT(';', COALESCE(t.reviewer_assignments,'')))>0
           AND FIND_IN_SET(old.raised_by_employee_no, SUBSTRING_INDEX(SUBSTRING_INDEX(
                   CONCAT(';', t.reviewer_assignments), CONCAT(';', candidate.role_code, ':'), -1), ';', 1))>0
           OR LOCATE(CONCAT(';', candidate.role_code, '_EXPERT:'), CONCAT(';', COALESCE(t.reviewer_assignments,'')))>0
           AND FIND_IN_SET(old.raised_by_employee_no, SUBSTRING_INDEX(SUBSTRING_INDEX(
                   CONCAT(';', t.reviewer_assignments), CONCAT(';', candidate.role_code, '_EXPERT:'), -1), ';', 1))>0)
    GROUP BY old.id
    HAVING COUNT(*)=1
) matched ON matched.id=o.id
SET o.review_role=matched.role_code
WHERE o.review_role IS NULL OR o.review_role='';

-- 第 3 步：回填缺失的意见类型。
-- MUTUAL_CHECK_ITEM 对应互检单意见，MUTUAL_EXTRA 对应 EXTRA（额外意见）。
-- 上面四种已识别的评审来源对应 REVIEW（评审意见）。
UPDATE review_opinion o
JOIN review_task t ON t.id=o.task_id AND t.delete_status=0 AND t.task_status='FINISHED'
SET o.opinion_type=CASE o.source_type
    WHEN 'MUTUAL_CHECK_ITEM' THEN 'MUTUAL_CHECK_ITEM'
    WHEN 'MUTUAL_EXTRA' THEN 'EXTRA'
    ELSE 'REVIEW'
END
WHERE o.delete_status=0 AND o.is_draft=0
  AND (o.opinion_type IS NULL OR o.opinion_type='')
  AND o.source_type IN ('PCB_PROCESS_REVIEW','PCB_STRUCTURE_REVIEW','PCB_REVIEW','SCHEMATIC_REVIEW','MUTUAL_CHECK_ITEM','MUTUAL_EXTRA');

-- 第 4 步：列出回填后仍缺少评审角色的意见。这些意见仍可能导致导出报错。
-- 查询结果包含意见 ID、任务 ID、旧来源、提出人和任务分配。
-- 请根据原始分配或评审记录确认角色后，再按意见 ID 单独修复。
SELECT o.id, o.task_id, o.source_type, o.raised_by_employee_no, t.review_roles, t.reviewer_assignments
FROM review_opinion o
JOIN review_task t ON t.id=o.task_id AND t.delete_status=0 AND t.task_status='FINISHED'
WHERE o.delete_status=0 AND o.is_draft=0 AND (o.review_role IS NULL OR o.review_role='')
ORDER BY o.task_id, o.id;

COMMIT;
