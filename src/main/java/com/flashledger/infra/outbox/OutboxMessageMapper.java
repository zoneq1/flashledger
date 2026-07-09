package com.flashledger.infra.outbox;

import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 本地消息表 Mapper：写入依赖 uk_biz 幂等，投递状态全部走条件更新。
 */
@Mapper
public interface OutboxMessageMapper {

    /**
     * 同一业务键重复写入时忽略，返回 0 不影响主业务事务。
     */
    @Insert("INSERT IGNORE INTO tb_local_message "
            + "(biz_type, biz_id, payload, status, next_retry_time) "
            + "VALUES (#{bizType}, #{bizId}, #{payload}, 0, #{now})")
    int insertIgnore(@Param("bizType") String bizType,
                     @Param("bizId") String bizId,
                     @Param("payload") String payload,
                     @Param("now") LocalDateTime now);

    /**
     * 查询到期的待投递消息，按主键顺序处理；STOCK_BACK 仅供运营核对，不参与投递。
     */
    @Select("SELECT id, biz_type, biz_id, payload, status, retry_count, next_retry_time "
            + "FROM tb_local_message "
            + "WHERE status = 0 AND next_retry_time <= #{now} AND biz_type <> 'STOCK_BACK' "
            + "ORDER BY id LIMIT #{limit}")
    List<OutboxMessage> selectDue(@Param("now") LocalDateTime now, @Param("limit") int limit);

    /**
     * 投递成功：只有待投递状态才能置为已投递。
     */
    @Update("UPDATE tb_local_message SET status = 1 "
            + "WHERE id = #{id} AND status = 0")
    int markSent(@Param("id") Long id);

    /**
     * 投递失败：记录重试次数与下次重试时间，状态由调用方决定 0 或 2。
     */
    @Update("UPDATE tb_local_message SET retry_count = #{retryCount}, "
            + "next_retry_time = #{nextRetryTime}, status = #{status} "
            + "WHERE id = #{id} AND status = 0")
    int markRetry(@Param("id") Long id,
                  @Param("retryCount") int retryCount,
                  @Param("nextRetryTime") LocalDateTime nextRetryTime,
                  @Param("status") int status);
}
