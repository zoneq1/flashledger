package com.flashledger.reconcile.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.flashledger.reconcile.domain.ReconcileSnapshot;
import org.apache.ibatis.annotations.Mapper;

/**
 * 对账快照 Mapper。
 */
@Mapper
public interface ReconcileSnapshotMapper extends BaseMapper<ReconcileSnapshot> {
}