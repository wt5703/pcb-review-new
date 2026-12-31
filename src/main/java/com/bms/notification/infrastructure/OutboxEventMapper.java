package com.bms.notification.infrastructure;

import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;

/**
 * @author 王涛
 * @date 2026-09-18
 * @description 定义本地 Outbox 事件的持久化接口，保障任务提交等业务变更与后续通知投递意图处于同一数据库事务。
 */
@Mapper
public interface OutboxEventMapper {
    @Insert("INSERT INTO outbox_event (event_type, aggregate_type, aggregate_id, payload, event_status) "
            + "VALUES (#{eventType}, #{aggregateType}, #{aggregateId}, #{payload}, #{status})")
    int insert(OutboxEventRecord record);

    @Select("<script>SELECT id, event_type AS eventType, aggregate_type AS aggregateType, aggregate_id AS aggregateId, payload, event_status AS status, retry_count AS retryCount "
            + "FROM outbox_event WHERE delete_status=0 AND (event_status='PENDING' OR (event_status='FAILED' AND retry_count &lt; #{maxRetries})) "
            + "<if test='!mailEnabled'>AND event_type != 'REVIEW_MAIL' </if>ORDER BY id LIMIT #{limit}</script>")
    List<OutboxEventEntity> findDispatchable(int limit, int maxRetries, boolean mailEnabled);

    @Update("UPDATE outbox_event SET event_status='PROCESSING' WHERE delete_status=0 AND id=#{id} "
            + "AND event_status IN ('PENDING', 'FAILED') AND retry_count=#{retryCount}")
    int claimForDispatch(long id, int retryCount);

    @Update("UPDATE outbox_event SET event_status='PUBLISHED', published_at=CURRENT_TIMESTAMP WHERE delete_status=0 AND id=#{id} AND event_status='PROCESSING'")
    int markPublished(long id);

    @Update("UPDATE outbox_event SET event_status='FAILED', retry_count=retry_count+1 WHERE delete_status=0 AND id=#{id} AND event_status='PROCESSING'")
    int markFailed(long id);

    @Update("UPDATE outbox_event SET payload=#{payload}, event_status='PENDING', retry_count=retry_count+1 "
            + "WHERE delete_status=0 AND id=#{id} AND event_status='PROCESSING'")
    int queueDownloadRetry(long id, String payload);

    @Select("SELECT id, event_type AS eventType, aggregate_type AS aggregateType, aggregate_id AS aggregateId, payload, event_status AS status, retry_count AS retryCount "
            + "FROM outbox_event WHERE delete_status=0 AND aggregate_type=#{aggregateType} AND aggregate_id=#{aggregateId} ORDER BY id")
    List<OutboxEventEntity> findByAggregate(String aggregateType, long aggregateId);

    /** 撤回后取消尚未投递的流程通知，保留已投递与正在投递的历史。 */
    @Update("UPDATE outbox_event SET delete_status=1 WHERE delete_status=0 AND aggregate_type=#{aggregateType} "
            + "AND aggregate_id=#{aggregateId} AND event_type='REVIEW_MAIL' AND event_status IN ('PENDING','FAILED')")
    int cancelPendingMail(String aggregateType, long aggregateId);
}
