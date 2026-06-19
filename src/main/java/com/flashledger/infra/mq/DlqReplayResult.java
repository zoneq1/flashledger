package com.flashledger.infra.mq;

/**
 * 死信重放结果，管理端用于确认本轮扫描与重放数量。
 */
public record DlqReplayResult(
        String topic,
        int scanned,
        int replayed,
        int skipped,
        int failed,
        int invalid
) {
}