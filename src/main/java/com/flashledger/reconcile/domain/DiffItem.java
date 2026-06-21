package com.flashledger.reconcile.domain;

/**
 * 快照 detail 中的单条差异，最多保留 100 条。
 */
public record DiffItem(String reason, Long orderId, Long userId) {
}