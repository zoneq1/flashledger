package com.flashledger.refund.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.flashledger.refund.domain.RefundOrder;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;

/**
 * 退款单 Mapper：状态流转全部走条件更新，回补由 stock_backed 幂等位控制。
 */
@Mapper
public interface RefundOrderMapper extends BaseMapper<RefundOrder> {

    /**
     * 按订单号查退款单，uk_order 保证唯一。
     */
    @Select("SELECT id, order_id, user_id, amount, status, reason, retry_count, next_retry_time, "
            + "stock_backed, create_time, finish_time "
            + "FROM tb_refund_order WHERE order_id = #{orderId}")
    RefundOrder selectByOrderId(@Param("orderId") Long orderId);

    /**
     * 回补幂等占位：仅待执行且未回补的退款单可以进入成功终态。
     */
    @Update("UPDATE tb_refund_order "
            + "SET stock_backed = 1, status = 1, finish_time = #{finishTime} "
            + "WHERE id = #{id} AND stock_backed = 0 AND status = 0")
    int markBacked(@Param("id") Long id, @Param("finishTime") LocalDateTime finishTime);

    /**
     * 重试耗尽：退款单置失败待人工并记录失败原因。
     */
    @Update("UPDATE tb_refund_order "
            + "SET status = 2, reason = #{reason}, finish_time = #{finishTime}, "
            + "retry_count = retry_count + 1 "
            + "WHERE id = #{id} AND stock_backed = 0 AND status = 0")
    int markFailed(@Param("id") Long id,
                   @Param("reason") String reason,
                   @Param("finishTime") LocalDateTime finishTime);

    /**
     * 人工放弃退款：仅失败待人工且未回补的退款单可以记录放弃原因与完成时间。
     */
    @Update("UPDATE tb_refund_order "
            + "SET reason = #{reason}, finish_time = #{finishTime} "
            + "WHERE id = #{id} AND status = 2 AND stock_backed = 0")
    int markAbandoned(@Param("id") Long id,
                      @Param("reason") String reason,
                      @Param("finishTime") LocalDateTime finishTime);

    /**
     * 消费失败等待 MQ 重投时累计重试次数。
     */
    @Update("UPDATE tb_refund_order SET retry_count = retry_count + 1 "
            + "WHERE id = #{id} AND status = 0")
    int incrementRetryCount(@Param("id") Long id);

    /**
     * 积压退款数：待执行（status=0）的退款单条数。
     */
    @Select("SELECT COUNT(*) FROM tb_refund_order WHERE status = 0")
    long countPending();
}
