package com.flashledger.refund;

import com.flashledger.common.BizException;
import com.flashledger.common.ResultCode;
import com.flashledger.infra.outbox.OutboxService;
import com.flashledger.infra.redis.RedisIdWorker;
import com.flashledger.infra.web.AuthContext;
import com.flashledger.order.domain.VoucherOrder;
import com.flashledger.order.mapper.VoucherOrderMapper;
import com.flashledger.refund.domain.RefundOrder;
import com.flashledger.refund.dto.RefundCreateVO;
import com.flashledger.refund.dto.RefundMessage;
import com.flashledger.refund.mapper.RefundOrderMapper;
import com.flashledger.refund.service.RefundExecuteService;
import com.flashledger.refund.service.RefundGateway;
import com.flashledger.refund.service.RefundService;
import com.flashledger.seckill.service.WaitlistService;
import com.flashledger.voucher.domain.SeckillVoucher;
import com.flashledger.voucher.domain.Voucher;
import com.flashledger.voucher.mapper.SeckillVoucherMapper;
import com.flashledger.voucher.mapper.VoucherMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 退款流程单元测试：申请幂等、状态 CAS、消费执行、幂等回补与活动结束落 STOCK_BACK。
 */
@ExtendWith(MockitoExtension.class)
class RefundFlowTest {

    @Mock
    private VoucherOrderMapper orderMapper;
    @Mock
    private RefundOrderMapper refundOrderMapper;
    @Mock
    private RedisIdWorker idWorker;
    @Mock
    private OutboxService outboxService;
    @Mock
    private TransactionTemplate transactionTemplate;
    @Mock
    private VoucherMapper voucherMapper;
    @Mock
    private SeckillVoucherMapper seckillVoucherMapper;
    @Mock
    private RefundGateway refundGateway;
    @Mock
    private StringRedisTemplate redis;
    @Mock
    private WaitlistService waitlistService;

    private RefundService refundService;
    private RefundExecuteService executeService;

    @BeforeEach
    void setUp() {
        refundService = new RefundService(orderMapper, refundOrderMapper, idWorker,
                outboxService, transactionTemplate);
        executeService = new RefundExecuteService(refundOrderMapper, orderMapper, voucherMapper,
                seckillVoucherMapper, refundGateway, outboxService, redis, transactionTemplate,
                waitlistService);
        lenient().when(transactionTemplate.execute(any())).thenAnswer(invocation -> {
            TransactionCallback<?> callback = invocation.getArgument(0);
            return callback.doInTransaction(null);
        });
    }

    @AfterEach
    void tearDown() {
        AuthContext.clear();
    }

    @Test
    void applyRefundCreatesRefundOrderAndOutbox() {
        AuthContext.setUserId(10L);
        when(orderMapper.selectById(9003L)).thenReturn(order(9003L, 10L, 1L, 2));
        when(refundOrderMapper.selectByOrderId(9003L)).thenReturn(null);
        when(idWorker.nextId()).thenReturn(5001L);
        when(orderMapper.markRefunding(9003L, 10L)).thenReturn(1);

        RefundCreateVO vo = refundService.refund(9003L, " 不想要了 ");

        assertEquals(5001L, vo.refundId());
        assertEquals("PROCESSING", vo.status());
        ArgumentCaptor<RefundOrder> refundCaptor = ArgumentCaptor.forClass(RefundOrder.class);
        verify(refundOrderMapper).insert(refundCaptor.capture());
        RefundOrder saved = refundCaptor.getValue();
        assertEquals(5001L, saved.getId());
        assertEquals(9003L, saved.getOrderId());
        assertEquals(10L, saved.getUserId());
        assertEquals(new BigDecimal("128.00"), saved.getAmount());
        assertEquals(0, saved.getStatus());
        assertEquals(0, saved.getStockBacked());
        assertEquals(0, saved.getRetryCount());
        assertNotNull(saved.getCreateTime());
        ArgumentCaptor<Object> messageCaptor = ArgumentCaptor.forClass(Object.class);
        verify(outboxService).save(eq("REFUND"), eq("5001"), messageCaptor.capture());
        RefundMessage message = (RefundMessage) messageCaptor.getValue();
        assertEquals(5001L, message.refundId());
        assertEquals(9003L, message.orderId());
        assertEquals(10L, message.userId());
        assertEquals(1L, message.voucherId());
        assertEquals("不想要了", message.reason());
        verify(orderMapper).markRefunding(9003L, 10L);
    }

    @Test
    void applyRefundOnUsedOrderAllowed() {
        AuthContext.setUserId(10L);
        when(orderMapper.selectById(9003L)).thenReturn(order(9003L, 10L, 1L, 3));
        when(refundOrderMapper.selectByOrderId(9003L)).thenReturn(null);
        when(idWorker.nextId()).thenReturn(5002L);
        when(orderMapper.markRefunding(9003L, 10L)).thenReturn(1);

        RefundCreateVO vo = refundService.refund(9003L, null);

        assertEquals(5002L, vo.refundId());
        assertEquals("PROCESSING", vo.status());
        verify(outboxService).save(eq("REFUND"), eq("5002"), any(RefundMessage.class));
    }

    @Test
    void existingRefundReturnsSameRefundId() {
        AuthContext.setUserId(10L);
        when(orderMapper.selectById(9003L)).thenReturn(order(9003L, 10L, 1L, 5));
        when(refundOrderMapper.selectByOrderId(9003L))
                .thenReturn(refund(5001L, 9003L, 0, 0));

        RefundCreateVO vo = refundService.refund(9003L, null);

        assertEquals(5001L, vo.refundId());
        assertEquals("PROCESSING", vo.status());
        verifyNoInteractions(idWorker, outboxService);
        verify(orderMapper, never()).markRefunding(anyLong(), anyLong());
        verify(refundOrderMapper, never()).insert(any(RefundOrder.class));
    }

    @Test
    void existingFinishedRefundReturnsRefunded() {
        AuthContext.setUserId(10L);
        when(orderMapper.selectById(9003L)).thenReturn(order(9003L, 10L, 1L, 6));
        when(refundOrderMapper.selectByOrderId(9003L))
                .thenReturn(refund(5001L, 9003L, 1, 1));

        RefundCreateVO vo = refundService.refund(9003L, null);

        assertEquals(5001L, vo.refundId());
        assertEquals("REFUNDED", vo.status());
        verifyNoInteractions(idWorker, outboxService);
    }

    @Test
    void applyRefundRejectsPendingOrder() {
        AuthContext.setUserId(10L);
        when(orderMapper.selectById(9003L)).thenReturn(order(9003L, 10L, 1L, 1));
        when(refundOrderMapper.selectByOrderId(9003L)).thenReturn(null);

        BizException ex = assertThrows(BizException.class, () -> refundService.refund(9003L, null));

        assertEquals(ResultCode.STATUS_NOT_ALLOWED, ex.getResultCode());
        verify(refundOrderMapper, never()).insert(any(RefundOrder.class));
        verifyNoInteractions(outboxService, idWorker);
    }

    @Test
    void applyRefundRejectsOtherUsersOrder() {
        AuthContext.setUserId(11L);
        when(orderMapper.selectById(9003L)).thenReturn(order(9003L, 10L, 1L, 2));

        BizException ex = assertThrows(BizException.class, () -> refundService.refund(9003L, null));

        assertEquals(ResultCode.FORBIDDEN, ex.getResultCode());
        verifyNoInteractions(refundOrderMapper, outboxService, idWorker);
    }

    @Test
    void applyRefundCasFailureRejects() {
        AuthContext.setUserId(10L);
        when(orderMapper.selectById(9003L)).thenReturn(order(9003L, 10L, 1L, 2));
        when(refundOrderMapper.selectByOrderId(9003L)).thenReturn(null);
        when(idWorker.nextId()).thenReturn(5003L);
        when(orderMapper.markRefunding(9003L, 10L)).thenReturn(0);

        BizException ex = assertThrows(BizException.class, () -> refundService.refund(9003L, null));

        assertEquals(ResultCode.STATUS_NOT_ALLOWED, ex.getResultCode());
        verify(outboxService, never()).save(anyString(), anyString(), any());
    }

    @Test
    void systemRefundPaidExpiredOrderCreatesRefund() {
        when(orderMapper.selectById(9004L)).thenReturn(order(9004L, 10L, 1L, 2));
        when(refundOrderMapper.selectByOrderId(9004L)).thenReturn(null);
        when(idWorker.nextId()).thenReturn(5004L);
        when(orderMapper.markExpiredRefunding(9004L, 10L)).thenReturn(1);

        RefundCreateVO vo = refundService.refundBySystem(9004L, "券已过期自动退款");

        assertEquals(5004L, vo.refundId());
        assertEquals("PROCESSING", vo.status());
        verify(refundOrderMapper).insert(any(RefundOrder.class));
        verify(orderMapper).markExpiredRefunding(9004L, 10L);
        verify(orderMapper, never()).markRefunding(anyLong(), anyLong());
        ArgumentCaptor<Object> messageCaptor = ArgumentCaptor.forClass(Object.class);
        verify(outboxService).save(eq("REFUND"), eq("5004"), messageCaptor.capture());
        assertEquals("券已过期自动退款", ((RefundMessage) messageCaptor.getValue()).reason());
    }

    @Test
    void systemRefundRejectsUsedOrder() {
        when(orderMapper.selectById(9005L)).thenReturn(order(9005L, 10L, 1L, 3));
        when(refundOrderMapper.selectByOrderId(9005L)).thenReturn(null);

        BizException ex = assertThrows(BizException.class, () -> refundService.refundBySystem(9005L, null));

        assertEquals(ResultCode.STATUS_NOT_ALLOWED, ex.getResultCode());
        verify(refundOrderMapper, never()).insert(any(RefundOrder.class));
        verifyNoInteractions(outboxService, idWorker);
    }

    @Test
    void systemRefundCasFailureRejects() {
        when(orderMapper.selectById(9006L)).thenReturn(order(9006L, 10L, 1L, 2));
        when(refundOrderMapper.selectByOrderId(9006L)).thenReturn(null);
        when(idWorker.nextId()).thenReturn(5006L);
        when(orderMapper.markExpiredRefunding(9006L, 10L)).thenReturn(0);

        BizException ex = assertThrows(BizException.class, () -> refundService.refundBySystem(9006L, null));

        assertEquals(ResultCode.STATUS_NOT_ALLOWED, ex.getResultCode());
        verify(outboxService, never()).save(anyString(), anyString(), any());
    }

    @Test
    void systemRefundExistingFailedReturnsProcessing() {
        when(orderMapper.selectById(9007L)).thenReturn(order(9007L, 10L, 1L, 2));
        when(refundOrderMapper.selectByOrderId(9007L)).thenReturn(refund(5007L, 9007L, 2, 0));

        RefundCreateVO vo = refundService.refundBySystem(9007L, null);

        assertEquals(5007L, vo.refundId());
        assertEquals("PROCESSING", vo.status());
        verify(refundOrderMapper, never()).insert(any(RefundOrder.class));
        verifyNoInteractions(idWorker, outboxService);
    }

    @Test
    void executeOrdinaryRefundRestoresStock() {
        RefundMessage message = message(5001L, 9003L, 10L, 5L);
        when(refundOrderMapper.selectById(5001L)).thenReturn(refund(5001L, 9003L, 0, 0));
        when(voucherMapper.selectById(5L)).thenReturn(voucher(5L, 0));
        when(refundOrderMapper.markBacked(eq(5001L), any())).thenReturn(1);
        when(orderMapper.markRefunded(eq(9003L), any())).thenReturn(1);
        when(voucherMapper.restoreStock(5L)).thenReturn(1);

        executeService.execute(message);

        verify(refundGateway).refund(message);
        verify(refundOrderMapper).markBacked(eq(5001L), any());
        verify(orderMapper).markRefunded(eq(9003L), any());
        verify(voucherMapper).restoreStock(5L);
        verify(seckillVoucherMapper, never()).restoreStock(anyLong());
        verify(outboxService, never()).save(anyString(), anyString(), any());
        verifyNoInteractions(redis);
    }

    @Test
    void executeSeckillRefundInActiveActivityReleasesRedis() {
        RefundMessage message = message(5001L, 9003L, 10L, 1L);
        when(refundOrderMapper.selectById(5001L)).thenReturn(refund(5001L, 9003L, 0, 0));
        when(voucherMapper.selectById(1L)).thenReturn(voucher(1L, 1));
        when(seckillVoucherMapper.restoreStock(1L)).thenReturn(1);
        when(refundOrderMapper.markBacked(eq(5001L), any())).thenReturn(1);
        when(orderMapper.markRefunded(eq(9003L), any())).thenReturn(1);
        SeckillVoucher seckill = new SeckillVoucher();
        seckill.setVoucherId(1L);
        seckill.setEndTime(LocalDateTime.now().plusHours(1));
        when(seckillVoucherMapper.selectById(1L)).thenReturn(seckill);
        when(redis.execute(any(RedisScript.class), anyList(), any(), any(), any())).thenReturn(1L);

        executeService.execute(message);

        verify(refundGateway).refund(message);
        verify(seckillVoucherMapper).restoreStock(1L);
        verify(voucherMapper, never()).restoreStock(anyLong());
        verify(redis).execute(any(RedisScript.class),
                eq(List.of("seckill:stock:1", "seckill:pend:1", "seckill:retry:1",
                        "seckill:order:meta:9003", "seckill:order:1")),
                eq("10"), eq("9003"), eq("1"));
        verify(outboxService, never()).save(anyString(), anyString(), any());
    }

    @Test
    void executeSeckillRefundAfterActivityEndWritesStockBack() {
        RefundMessage message = message(5001L, 9003L, 10L, 1L);
        when(refundOrderMapper.selectById(5001L)).thenReturn(refund(5001L, 9003L, 0, 0));
        when(voucherMapper.selectById(1L)).thenReturn(voucher(1L, 1));
        when(seckillVoucherMapper.restoreStock(1L)).thenReturn(1);
        when(refundOrderMapper.markBacked(eq(5001L), any())).thenReturn(1);
        when(orderMapper.markRefunded(eq(9003L), any())).thenReturn(1);
        SeckillVoucher seckill = new SeckillVoucher();
        seckill.setVoucherId(1L);
        seckill.setEndTime(LocalDateTime.now().minusMinutes(1));
        when(seckillVoucherMapper.selectById(1L)).thenReturn(seckill);

        executeService.execute(message);

        ArgumentCaptor<Object> payloadCaptor = ArgumentCaptor.forClass(Object.class);
        verify(outboxService).save(eq("STOCK_BACK"), eq("5001"), payloadCaptor.capture());
        @SuppressWarnings("unchecked")
        Map<String, Object> payload = (Map<String, Object>) payloadCaptor.getValue();
        assertEquals("9003", payload.get("orderId"));
        assertEquals("5001", payload.get("refundId"));
        assertEquals(1L, payload.get("voucherId"));
        assertEquals("活动已结束", payload.get("reason"));
        assertEquals(new BigDecimal("128.00"), payload.get("amount"));
        verifyNoInteractions(redis);
    }

    @Test
    void executeAlreadyBackedIsSkipped() {
        RefundMessage message = message(5001L, 9003L, 10L, 5L);
        when(refundOrderMapper.selectById(5001L)).thenReturn(refund(5001L, 9003L, 0, 1));

        executeService.execute(message);

        verifyNoInteractions(refundGateway, orderMapper, voucherMapper, seckillVoucherMapper, outboxService);
    }

    @Test
    void executeMarkBackedZeroSkipsRest() {
        RefundMessage message = message(5001L, 9003L, 10L, 5L);
        when(refundOrderMapper.selectById(5001L)).thenReturn(refund(5001L, 9003L, 0, 0));
        when(voucherMapper.selectById(5L)).thenReturn(voucher(5L, 0));
        when(refundOrderMapper.markBacked(eq(5001L), any())).thenReturn(0);

        executeService.execute(message);

        verify(refundGateway).refund(message);
        verify(orderMapper, never()).markRefunded(anyLong(), any());
        verify(voucherMapper, never()).restoreStock(anyLong());
        verifyNoInteractions(outboxService, redis);
    }

    @Test
    void executeGatewayFailurePropagatesWithoutDbChange() {
        RefundMessage message = message(5001L, 9003L, 10L, 5L);
        when(refundOrderMapper.selectById(5001L)).thenReturn(refund(5001L, 9003L, 0, 0));
        when(voucherMapper.selectById(5L)).thenReturn(voucher(5L, 0));
        doThrow(new RuntimeException("网关超时")).when(refundGateway).refund(message);

        RuntimeException ex = assertThrows(RuntimeException.class, () -> executeService.execute(message));

        assertEquals("网关超时", ex.getMessage());
        verify(refundOrderMapper, never()).markBacked(anyLong(), any());
        verify(orderMapper, never()).markRefunded(anyLong(), any());
        verify(voucherMapper, never()).restoreStock(anyLong());
        verifyNoInteractions(outboxService, redis);
    }

    @Test
    void executeStockRestoreFailureThrows() {
        RefundMessage message = message(5001L, 9003L, 10L, 5L);
        when(refundOrderMapper.selectById(5001L)).thenReturn(refund(5001L, 9003L, 0, 0));
        when(voucherMapper.selectById(5L)).thenReturn(voucher(5L, 0));
        when(refundOrderMapper.markBacked(eq(5001L), any())).thenReturn(1);
        when(orderMapper.markRefunded(eq(9003L), any())).thenReturn(1);
        when(voucherMapper.restoreStock(5L)).thenReturn(0);

        assertThrows(IllegalStateException.class, () -> executeService.execute(message));

        verifyNoInteractions(outboxService, redis);
    }

    @Test
    void recordFailureTerminalMarksFailed() {
        executeService.recordFailure(5001L, "网关超时", true);

        verify(refundOrderMapper).markFailed(eq(5001L), eq("网关超时"), any());
        verify(refundOrderMapper, never()).incrementRetryCount(anyLong());
    }

    @Test
    void recordFailureNonTerminalCountsRetry() {
        executeService.recordFailure(5001L, null, false);

        verify(refundOrderMapper).incrementRetryCount(5001L);
        verify(refundOrderMapper, never()).markFailed(anyLong(), anyString(), any());
    }

    private VoucherOrder order(Long id, Long userId, Long voucherId, int status) {
        VoucherOrder order = new VoucherOrder();
        order.setId(id);
        order.setUserId(userId);
        order.setVoucherId(voucherId);
        order.setAmount(new BigDecimal("128.00"));
        order.setStatus(status);
        return order;
    }

    private RefundOrder refund(Long id, Long orderId, int status, int stockBacked) {
        RefundOrder refund = new RefundOrder();
        refund.setId(id);
        refund.setOrderId(orderId);
        refund.setUserId(10L);
        refund.setAmount(new BigDecimal("128.00"));
        refund.setStatus(status);
        refund.setStockBacked(stockBacked);
        refund.setRetryCount(0);
        return refund;
    }

    private Voucher voucher(Long id, int type) {
        Voucher voucher = new Voucher();
        voucher.setId(id);
        voucher.setType(type);
        voucher.setShopId(1L);
        return voucher;
    }

    private RefundMessage message(Long refundId, Long orderId, Long userId, Long voucherId) {
        return new RefundMessage(refundId, orderId, userId, voucherId,
                new BigDecimal("128.00"), null);
    }
}
