package com.flashledger.order;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.flashledger.infra.metrics.OrderMetrics;
import com.flashledger.order.dto.OrderMessage;
import com.flashledger.order.exception.TransientOrderException;
import com.flashledger.order.listener.OrderConsumer;
import com.flashledger.order.service.OrderBatchWriter;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.apache.rocketmq.client.consumer.listener.ConsumeConcurrentlyStatus;
import org.apache.rocketmq.common.message.MessageExt;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/**
 * 消费状态单测：只有瞬时故障才返回重投，坏消息与业务失败不重投。
 */
class OrderConsumerTest {

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final OrderBatchWriter batchWriter = mock(OrderBatchWriter.class);
    private final OrderMetrics metrics = new OrderMetrics(new SimpleMeterRegistry());
    private final OrderConsumer consumer = new OrderConsumer(
            objectMapper, batchWriter, metrics, "fl-order-topic");

    @Test
    void transientFailureReturnsReconsumeLater() throws Exception {
        doThrow(new TransientOrderException("db down", new RuntimeException("boom")))
                .when(batchWriter).writeBatch(anyList());

        ConsumeConcurrentlyStatus status = consumer.consumeMessage(
                List.of(message("{\"orderId\":1,\"userId\":1,\"voucherId\":1,\"amount\":1,\"createTime\":1}")),
                null);

        assertEquals(ConsumeConcurrentlyStatus.RECONSUME_LATER, status);
    }

    @Test
    void successReturnsConsumeSuccess() throws Exception {
        ConsumeConcurrentlyStatus status = consumer.consumeMessage(
                List.of(message("{\"orderId\":1,\"userId\":1,\"voucherId\":1,\"amount\":1,\"createTime\":1}")),
                null);

        assertEquals(ConsumeConcurrentlyStatus.CONSUME_SUCCESS, status);
        verify(batchWriter).writeBatch(anyList());
    }

    @Test
    void invalidPayloadIsAckedWithoutWrite() {
        ConsumeConcurrentlyStatus status = consumer.consumeMessage(
                List.of(message("not-json")), null);

        assertEquals(ConsumeConcurrentlyStatus.CONSUME_SUCCESS, status);
        verify(batchWriter, never()).writeBatch(anyList());
    }

    private MessageExt message(String body) {
        MessageExt message = new MessageExt();
        message.setMsgId("test");
        message.setBody(body.getBytes(StandardCharsets.UTF_8));
        return message;
    }
}