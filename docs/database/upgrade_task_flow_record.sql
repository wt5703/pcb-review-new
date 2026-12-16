-- 保存操作时的业务节点和各下一节点处理人，历史行允许为空。
ALTER TABLE task_flow_record ADD COLUMN from_status_name VARCHAR(128), ADD COLUMN target_nodes TEXT;
