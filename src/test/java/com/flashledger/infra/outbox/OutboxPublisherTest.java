package com.flashledger.infra.outbox;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.flashledger.infra.mq.RefundProducer;
import com.flashledger.infra.mq.SettleProducer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Duration;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 本地消息投递单元测试：成功标记、失败退避、达到上限转失败、REFUND 投递、未知类型跳过。
 */
@ExtendWith(MockitoExtension.class)
class OutboxPublisherTest {

    @Mock
    private OutboxMessageMapper outboxMessageMapper;
    @Mock
    private SettleProducer settleProducer;
    @Mock
    private RefundProducer refundProducer;

    private OutboxPublisher publisher;

    @BeforeEach
    void setUp() {
        publisher = new OutboxPublisher(outboxMessageMapper, settleProducer, refundProducer,
                new ObjectMapper());
    }

    @Test
    void settleSentMarksSent() {
        OutboxMessage message = message(1L, "SETTLE", "9001", "{\"shopId\":1}", 0);
        when(outboxMessageMapper.selectDue(any(), eq(100))).thenReturn(List.of(message));
        when(settleProducer.send(1L, 9001L, message.getPayload())).thenReturn(true);

        publisher.flushOnce();

        verify(outboxMessageMapper).markSent(1L);
        verify(outboxMessageMapper, never()).markRetry(anyLong(), anyInt(), any(), anyInt());
    }

    @Test
    void settleFailureBacksOffOneSecond() {
        OutboxMessage message = message(2L, "SETTLE", "9002", "{\"shopId\":1}", 0);
        when(outboxMessageMapper.selectDue(any(), eq(100))).thenReturn(List.of(message));
        when(settleProducer.send(1L, 9002L, message.getPayload())).thenReturn(false);

        LocalDateTime before = LocalDateTime.now();
        publisher.flushOnce();

        verify(outboxMessageMapper).markRetry(eq(2L), eq(1), argThat(time ->
                !time.isBefore(before.plusSeconds(1).minus(500, ChronoUnit.MILLIS))
                        && !time.isAfter(LocalDateTime.now().plusSeconds(1).plus(500, ChronoUnit.MILLIS))), eq(0));
        verify(outboxMessageMapper, never()).markSent(anyLong());
    }

    @Test
    void fifthFailureMarksDead() {
        OutboxMessage message = message(3L, "SETTLE", "9003", "{\"shopId\":1}", 4);
        when(outboxMessageMapper.selectDue(any(), eq(100))).thenReturn(List.of(message));
        when(settleProducer.send(1L, 9003L, message.getPayload())).thenReturn(false);

        publisher.flushOnce();

        verify(outboxMessageMapper).markRetry(eq(3L), eq(5), any(), eq(2));
    }

    @Test
    void missingShopIdCountsAsFailure() {
        OutboxMessage message = message(4L, "SETTLE", "9004", "{}", 0);
        when(outboxMessageMapper.selectDue(any(), eq(100))).thenReturn(List.of(message));

        publisher.flushOnce();

        verifyNoInteractions(settleProducer);
        verify(outboxMessageMapper).markRetry(eq(4L), eq(1), any(), eq(0));
    }

    @Test
    void refundSentMarksSent() {
        OutboxMessage message = message(6L, "REFUND", "7005", "{\"refundId\":7005}", 0);
        when(outboxMessageMapper.selectDue(any(), eq(100))).thenReturn(List.of(message));
        when(refundProducer.send(7005L, message.getPayload())).thenReturn(true);

        publisher.flushOnce();

        verifyNoInteractions(settleProducer);
        verify(refundProducer).send(7005L, message.getPayload());
        verify(outboxMessageMapper).markSent(6L);
        verify(outboxMessageMapper, never()).markRetry(anyLong(), anyInt(), any(), anyInt());
    }

    @Test
    void refundFailureBacksOff() {
        OutboxMessage message = message(7L, "REFUND", "7006", "{}", 0);
        when(outboxMessageMapper.selectDue(any(), eq(100))).thenReturn(List.of(message));
        when(refundProducer.send(7006L, message.getPayload())).thenReturn(false);

        publisher.flushOnce();

        verify(outboxMessageMapper).markRetry(eq(7L), eq(1), any(), eq(0));
        verify(outboxMessageMapper, never()).markSent(anyLong());
    }

    @Test
    void refundInvalidBizIdCountsAsFailure() {
        OutboxMessage message = message(8L, "REFUND", "not-a-number", "{}", 0);
        when(outboxMessageMapper.selectDue(any(), eq(100))).thenReturn(List.of(message));

        publisher.flushOnce();

        verifyNoInteractions(refundProducer);
        verify(outboxMessageMapper).markRetry(eq(8L), eq(1), any(), eq(0));
    }

    @Test
    void unknownBizTypeIsSkipped() {
        OutboxMessage message = message(5L, "STOCK_BACK", "7007", "{}", 0);
        when(outboxMessageMapper.selectDue(any(), eq(100))).thenReturn(List.of(message));

        publisher.flushOnce();

        verifyNoInteractions(settleProducer, refundProducer);
        verify(outboxMessageMapper, never()).markSent(anyLong());
        verify(outboxMessageMapper, never()).markRetry(anyLong(), anyInt(), any(), anyInt());
    }

    private OutboxMessage message(Long id, String bizType, String bizId, String payload, int retryCount) {
        OutboxMessage message = new OutboxMessage();
        message.setId(id);
        message.setBizType(bizType);
        message.setBizId(bizId);
        message.setPayload(payload);
        message.setStatus(0);
        message.setRetryCount(retryCount);
        message.setNextRetryTime(LocalDateTime.now().minusSeconds(1));
        return message;
    }
}
