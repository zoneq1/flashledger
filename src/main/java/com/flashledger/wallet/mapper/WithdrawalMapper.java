package com.flashledger.wallet.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.flashledger.wallet.domain.Withdrawal;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;

/**
 * 提现申请 Mapper：状态流转一律带 status 条件，保证审核幂等。
 */
@Mapper
public interface WithdrawalMapper extends BaseMapper<Withdrawal> {

    /**
     * 锁定提现单，避免同一申请并发审核。
     */
    @Select("SELECT * FROM tb_withdrawal WHERE id = #{id} FOR UPDATE")
    Withdrawal selectForUpdate(@Param("id") Long id);

    /**
     * 审核通过 CAS：仅待审核可改为已打款。
     */
    @Update("UPDATE tb_withdrawal SET status = 1, audit_time = #{auditTime}, auditor_id = #{auditorId} "
            + "WHERE id = #{id} AND status = 0")
    int markPaid(@Param("id") Long id,
                 @Param("auditorId") Long auditorId,
                 @Param("auditTime") LocalDateTime auditTime);

    /**
     * 审核驳回 CAS：仅待审核可改为已驳回。
     */
    @Update("UPDATE tb_withdrawal SET status = 2, audit_time = #{auditTime}, auditor_id = #{auditorId}, "
            + "reject_reason = #{reason} WHERE id = #{id} AND status = 0")
    int markRejected(@Param("id") Long id,
                     @Param("auditorId") Long auditorId,
                     @Param("auditTime") LocalDateTime auditTime,
                     @Param("reason") String reason);
}
