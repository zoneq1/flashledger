package com.flashledger.settle;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.flashledger.settle.listener.SettleConsumer;
import com.flashledger.settle.service.SettlementService;
import org.apache.rocketmq.client.consumer.listener.ConsumeOrderlyStatus;
import org.apache.rocketmq.common.message.MessageExt;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

/**
 * SETTLE 顺序消费者单元测试：按 useTime 归属日触发重算、毒消息跳过、异常重投。
 */
@ExtendWith(MockitoExtension.class)
class SettlementConsumerTest {

    @Mock
    private SettlementService settlementService;

    private SettleConsumer consumer;

    @BeforeEach
    void setUp() {
        consumer = new SettleConsumer(new ObjectMapper(), settlementService);
    }

    @Test
    void dispatchesByUseTimeDateNotNow() {
        MessageExt message = message("{\"orderId\":\"100\",\"shopId\":2,"
                + "\"useTime\":\"2026-12-16 23:59:59\"}");

        ConsumeOrderlyStatus status = consumer.consumeMessage(List.of(message), null);

        assertEquals(ConsumeOrderlyStatus.SUCCESS, status);
        verify(settlementService).rebuildDaily(2L, LocalDate.of(2026, 12, 16));
    }

    @Test
    void midnightUseTimeBelongsToNextDay() {
        MessageExt message = message("{\"orderId\":\"101\",\"shopId\":1,"
                + "\"useTime\":\"2026-12-17 00:00:00\"}");

        ConsumeOrderlyStatus status = consumer.consumeMessage(List.of(message), null);

        assertEquals(ConsumeOrderlyStatus.SUCCESS, status);
        verify(settlementService).rebuildDaily(1L, LocalDate.of(2026, 12, 17));
    }

    @Test
    void malformedJsonIsSkippedWithoutRetry() {
        MessageExt message = message("{not-json");

        ConsumeOrderlyStatus status = consumer.consumeMessage(List.of(message), null);

        assertEquals(ConsumeOrderlyStatus.SUCCESS, status);
        verifyNoInteractions(settlementService);
    }

    @Test
    void missingShopIdOrUseTimeIsSkippedWithoutRetry() {
        MessageExt noShop = message("{\"useTime\":\"2026-12-16 10:00:00\"}");
        MessageExt noTime = message("{\"shopId\":1}");

        ConsumeOrderlyStatus status = consumer.consumeMessage(List.of(noShop, noTime), null);

        assertEquals(ConsumeOrderlyStatus.SUCCESS, status);
        verifyNoInteractions(settlementService);
    }

    @Test
    void rebuildFailureAsksBrokerToRetry() {
        MessageExt message = message("{\"orderId\":\"102\",\"shopId\":1,"
                + "\"useTime\":\"2026-12-16 10:00:00\"}");
        doThrow(new RuntimeException("db down")).when(settlementService)
                .rebuildDaily(anyLong(), any(LocalDate.class));

        ConsumeOrderlyStatus status = consumer.consumeMessage(List.of(message), null);

        assertEquals(ConsumeOrderlyStatus.SUSPEND_CURRENT_QUEUE_A_MOMENT, status);
    }

    private MessageExt message(String body) {
        MessageExt message = new MessageExt();
        message.setBody(body.getBytes(StandardCharsets.UTF_8));
        return message;
    }
}
