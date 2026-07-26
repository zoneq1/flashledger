package com.flashledger.wallet.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.flashledger.wallet.domain.WalletLedger;
import org.apache.ibatis.annotations.Mapper;

/**
 * 钱包资金流水 Mapper：唯一键 uk_wallet_biz 兜底防止重复入账/重复打款流水。
 */
@Mapper
public interface WalletLedgerMapper extends BaseMapper<WalletLedger> {
}
