package com.flashledger.order;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.flashledger.order.dto.TimeoutMessage;
import com.flashledger.order.listener.TimeoutConsumer;
import com.flashledger.order.service.TimeoutService;
import org.apache.rocketmq.client.consumer.listener.ConsumeConcurrentlyStatus;
import org.apache.rocketmq.common.message.MessageExt;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 超时取消消费者状态映射单测。
 */
class TimeoutConsumerTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void mapsCanceledToSuccess() throws Exception {
        TimeoutService service = mock(TimeoutService.class);
        when(service.cancel(1L)).thenReturn(TimeoutService.CancelOutcome.CANCELED);
        TimeoutConsumer consumer = new TimeoutConsumer(objectMapper, service);

        assertEquals(ConsumeConcurrentlyStatus.CONSUME_SUCCESS,
                consumer.consumeMessage(List.of(message(1L)), null));
    }

    @Test
    void mapsMissingToRetry() throws Exception {
        TimeoutService service = mock(TimeoutService.class);
        when(service.cancel(2L)).thenReturn(TimeoutService.CancelOutcome.MISSING);
        TimeoutConsumer consumer = new TimeoutConsumer(objectMapper, service);

        assertEquals(ConsumeConcurrentlyStatus.RECONSUME_LATER,
                consumer.consumeMessage(List.of(message(2L)), null));
    }

    @Test
    void mapsNotCancelableToSuccess() throws Exception {
        TimeoutService service = mock(TimeoutService.class);
        when(service.cancel(3L)).thenReturn(TimeoutService.CancelOutcome.NOT_CANCELABLE);
        TimeoutConsumer consumer = new TimeoutConsumer(objectMapper, service);

        assertEquals(ConsumeConcurrentlyStatus.CONSUME_SUCCESS,
                consumer.consumeMessage(List.of(message(3L)), null));
    }

    private MessageExt message(Long orderId) throws Exception {
        MessageExt message = new MessageExt();
        message.setBody(objectMapper.writeValueAsBytes(new TimeoutMessage(orderId)));
        return message;
    }
}