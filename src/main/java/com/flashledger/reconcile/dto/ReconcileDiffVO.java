package com.flashledger.reconcile.dto;

import com.flashledger.reconcile.domain.DiffItem;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 对账差异明细响应：最近一次快照的库存数据与解析后的差异条目。
 */
public record ReconcileDiffVO(Long voucherId,
                              LocalDateTime statTime,
                              Integer initStock,
                              Integer dbSold,
                              Integer redisStock,
                              Integer inFlight,
                              Integer diff,
                              String diffType,
                              List<DiffItem> details) {
}
