package com.flashledger.reconcile.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.flashledger.reconcile.domain.ReconcileSnapshot;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/**
 * 对账快照 Mapper。
 */
@Mapper
public interface ReconcileSnapshotMapper extends BaseMapper<ReconcileSnapshot> {

    /**
     * 取单券最近一次快照，供指标采样读取库存差。
     */
    @Select("SELECT * FROM tb_reconcile_snapshot WHERE voucher_id = #{voucherId} "
            + "ORDER BY id DESC LIMIT 1")
    ReconcileSnapshot selectLatest(@Param("voucherId") Long voucherId);
}