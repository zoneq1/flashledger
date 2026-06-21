package com.flashledger.reconcile.domain;

/**
 * 对账结果汇总，供手动触发接口返回。
 */
public record ReconcileSummary(int scanned,
                               int consistent,
                               int repaired,
                               int drifted,
                               int frozen,
                               int lingering,
                               int inFlight,
                               int skipped,
                               int failed) {
}