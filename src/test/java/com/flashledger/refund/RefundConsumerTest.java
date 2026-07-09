package com.flashledger.refund;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.flashledger.refund.dto.RefundMessage;
import com.flashledger.refund.listener.RefundConsumer;
import com.flashledger.refund.service.RefundExecuteService;
import org.apache.rocketmq.client.consumer.listener.ConsumeConcurrentlyStatus;
import org.apache.rocketmq.common.message.MessageExt;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

/**
 * 退款消费者单测：成功 ACK、失败重投并记次数、最后一次重投失败转失败待人工、坏消息丢弃。
 */
class RefundConsumerTest {

    private static final String VALID_BODY = "{\"refundId\":5001,\"orderId\":9003,\"userId\":10,"
            + "\"voucherId\":1,\"amount\":128.00,\"reason\":null}";

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final RefundExecuteService executeService = mock(RefundExecuteService.class);
    private final RefundConsumer consumer = new RefundConsumer(objectMapper, executeService, 5);

    @Test
    void successReturnsConsumeSuccess() {
        ConsumeConcurrentlyStatus status = consumer.consumeMessage(
                List.of(message(VALID_BODY, 0)), null);

        assertEquals(ConsumeConcurrentlyStatus.CONSUME_SUCCESS, status);
        verify(executeService).execute(new RefundMessage(5001L, 9003L, 10L, 1L,
                new java.math.BigDecimal("128.00"), null));
    }

    @Test
    void failureReturnsReconsumeLaterAndCountsRetry() {
        doThrow(new RuntimeException("网关超时")).when(executeService).execute(any());

        ConsumeConcurrentlyStatus status = consumer.consumeMessage(
                List.of(message(VALID_BODY, 0)), null);

        assertEquals(ConsumeConcurrentlyStatus.RECONSUME_LATER, status);
        verify(executeService).recordFailure(5001L, "网关超时", false);
    }

    @Test
    void lastReconsumeFailureMarksTerminal() {
        doThrow(new RuntimeException("网关超时")).when(executeService).execute(any());

        ConsumeConcurrentlyStatus status = consumer.consumeMessage(
                List.of(message(VALID_BODY, 5)), null);

        assertEquals(ConsumeConcurrentlyStatus.RECONSUME_LATER, status);
        verify(executeService).recordFailure(5001L, "网关超时", true);
    }

    @Test
    void invalidPayloadIsAckedWithoutExecute() {
        ConsumeConcurrentlyStatus status = consumer.consumeMessage(
                List.of(message("not-json", 0)), null);

        assertEquals(ConsumeConcurrentlyStatus.CONSUME_SUCCESS, status);
        verifyNoInteractions(executeService);
    }

    @Test
    void missingRefundIdIsAckedWithoutExecute() {
        ConsumeConcurrentlyStatus status = consumer.consumeMessage(
                List.of(message("{\"orderId\":9003}", 0)), null);

        assertEquals(ConsumeConcurrentlyStatus.CONSUME_SUCCESS, status);
        verifyNoInteractions(executeService);
    }

    private MessageExt message(String body, int reconsumeTimes) {
        MessageExt message = new MessageExt();
        message.setMsgId("test");
        message.setReconsumeTimes(reconsumeTimes);
        message.setBody(body.getBytes(StandardCharsets.UTF_8));
        return message;
    }
}
