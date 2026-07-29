package com.flashledger.refund.mapper;

import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.time.LocalDateTime;

/**
 * 退款失败人工放弃审计 Mapper：只追加，不提供修改与删除。
 */
@Mapper
public interface RefundAbandonAuditMapper {

    /**
     * 写入一条人工放弃审计记录。
     */
    @Insert("INSERT INTO tb_refund_abandon_audit "
            + "(order_id, refund_id, operator_id, reason, restored_status, create_time) "
            + "VALUES (#{orderId}, #{refundId}, #{operatorId}, #{reason}, "
            + "#{restoredStatus}, #{createTime})")
    int insert(@Param("orderId") Long orderId,
               @Param("refundId") Long refundId,
               @Param("operatorId") Long operatorId,
               @Param("reason") String reason,
               @Param("restoredStatus") int restoredStatus,
               @Param("createTime") LocalDateTime createTime);
}
