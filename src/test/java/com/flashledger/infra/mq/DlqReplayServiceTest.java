package com.flashledger.infra.mq;

import com.flashledger.order.domain.VoucherOrder;
import com.flashledger.order.dto.OrderMessage;
import com.flashledger.order.mapper.VoucherOrderMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 死信重放单条策略：已入库跳过、未入库重发、发送失败不推进。
 */
@ExtendWith(MockitoExtension.class)
class DlqReplayServiceTest {

    @Mock
    private VoucherOrderMapper orderMapper;

    @Mock
    private OrderProducer orderProducer;

    @InjectMocks
    private DlqReplayService service;

    private final OrderMessage message = new OrderMessage(
            9L, 1L, 1L, new BigDecimal("128.00"), 1_700_000_000_000L);

    @Test
    void skipsOrderAlreadyInDatabase() {
        when(orderMapper.selectById(9L)).thenReturn(new VoucherOrder());

        assertThat(service.replay(message)).isEqualTo(DlqReplayService.Outcome.SKIPPED);
        verify(orderProducer, never()).send(any());
    }

    @Test
    void replaysOrderNotInDatabase() {
        when(orderMapper.selectById(9L)).thenReturn(null);
        when(orderProducer.send(message)).thenReturn(true);

        assertThat(service.replay(message)).isEqualTo(DlqReplayService.Outcome.REPLAYED);
    }

    @Test
    void failedSendIsNotTreatedAsReplayed() {
        when(orderMapper.selectById(9L)).thenReturn(null);
        when(orderProducer.send(message)).thenReturn(false);

        assertThat(service.replay(message)).isEqualTo(DlqReplayService.Outcome.FAILED);
    }

    @Test
    void nullOrderIdIsFailed() {
        assertThat(service.replay(null)).isEqualTo(DlqReplayService.Outcome.FAILED);
    }
}