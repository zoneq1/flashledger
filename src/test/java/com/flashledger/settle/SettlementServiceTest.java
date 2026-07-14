package com.flashledger.settle;

import com.flashledger.common.BizException;
import com.flashledger.common.ResultCode;
import com.flashledger.infra.web.AuthContext;
import com.flashledger.order.mapper.VoucherOrderMapper;
import com.flashledger.settle.domain.SettlementDaily;
import com.flashledger.settle.dto.SettlementDailyVO;
import com.flashledger.settle.mapper.SettlementDailyMapper;
import com.flashledger.settle.service.SettlementService;
import com.flashledger.user.domain.User;
import com.flashledger.user.mapper.UserMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 日结单服务单元测试：聚合口径、草稿覆盖、已确认锁定与确认重算比对。
 */
@ExtendWith(MockitoExtension.class)
class SettlementServiceTest {

    private static final LocalDate DATE = LocalDate.of(2026, 12, 16);
    private static final LocalDateTime START = DATE.atStartOfDay();
    private static final LocalDateTime END = DATE.plusDays(1).atStartOfDay();

    @Mock
    private SettlementDailyMapper settlementDailyMapper;
    @Mock
    private VoucherOrderMapper voucherOrderMapper;
    @Mock
    private UserMapper userMapper;

    private SettlementService service;

    @BeforeEach
    void setUp() {
        service = new SettlementService(settlementDailyMapper, voucherOrderMapper, userMapper);
        AuthContext.setUserId(1L);
    }

    @AfterEach
    void tearDown() {
        AuthContext.clear();
    }

    @Test
    void rebuildDailyAggregatesUsedAndRefund() {
        when(settlementDailyMapper.countUsed(1L, START, END)).thenReturn(3);
        when(settlementDailyMapper.sumUsedAmount(1L, START, END)).thenReturn(new BigDecimal("300.00"));
        when(settlementDailyMapper.sumRefundAmount(1L, START, END)).thenReturn(new BigDecimal("50.00"));

        service.rebuildDaily(1L, DATE);

        SettlementDaily saved = captureUpsert();
        assertEquals(1L, saved.getShopId());
        assertEquals(DATE, saved.getStatDate());
        assertEquals(3, saved.getOrderCount());
        assertEquals(0, new BigDecimal("300.00").compareTo(saved.getUsedAmount()));
        assertEquals(0, new BigDecimal("50.00").compareTo(saved.getRefundAmount()));
        assertEquals(0, new BigDecimal("250.00").compareTo(saved.getNetAmount()));
        assertEquals(0, saved.getStatus());
    }

    @Test
    void rebuildDailyAllowsNegativeNet() {
        when(settlementDailyMapper.countUsed(1L, START, END)).thenReturn(1);
        when(settlementDailyMapper.sumUsedAmount(1L, START, END)).thenReturn(new BigDecimal("10.00"));
        when(settlementDailyMapper.sumRefundAmount(1L, START, END)).thenReturn(new BigDecimal("30.00"));

        service.rebuildDaily(1L, DATE);

        SettlementDaily saved = captureUpsert();
        assertEquals(0, new BigDecimal("-20.00").compareTo(saved.getNetAmount()));
    }

    @Test
    void rebuildDailyTreatsEmptyAggregateAsZero() {
        when(settlementDailyMapper.countUsed(1L, START, END)).thenReturn(0);
        when(settlementDailyMapper.sumUsedAmount(1L, START, END)).thenReturn(null);
        when(settlementDailyMapper.sumRefundAmount(1L, START, END)).thenReturn(null);

        service.rebuildDaily(1L, DATE);

        SettlementDaily saved = captureUpsert();
        assertEquals(0, BigDecimal.ZERO.compareTo(saved.getUsedAmount()));
        assertEquals(0, BigDecimal.ZERO.compareTo(saved.getRefundAmount()));
        assertEquals(0, BigDecimal.ZERO.compareTo(saved.getNetAmount()));
    }

    @Test
    void rebuildAllRebuildsActiveShops() {
        when(settlementDailyMapper.selectActiveShopIds(START, END)).thenReturn(List.of(1L, 2L));
        when(settlementDailyMapper.countUsed(anyLong(), eq(START), eq(END))).thenReturn(0);
        when(settlementDailyMapper.sumUsedAmount(anyLong(), eq(START), eq(END))).thenReturn(BigDecimal.ZERO);
        when(settlementDailyMapper.sumRefundAmount(anyLong(), eq(START), eq(END))).thenReturn(BigDecimal.ZERO);

        int shops = service.rebuildAll(DATE);

        assertEquals(2, shops);
        verify(settlementDailyMapper, times(2)).upsertDraft(any());
    }

    @Test
    void getDailyReturnsRowForAdmin() {
        stubMediatesAdmin();
        SettlementDaily row = daily(10L, 1L, DATE, 2, "120.00", "50.00", 0);
        when(settlementDailyMapper.selectByShopAndDate(1L, DATE)).thenReturn(row);

        SettlementDailyVO vo = service.getDaily(1L, DATE);

        assertEquals(10L, vo.id());
        assertEquals(1L, vo.shopId());
        assertEquals(DATE, vo.date());
        assertEquals(2, vo.orderCount());
        assertEquals(0, new BigDecimal("70.00").compareTo(vo.netAmount()));
        assertEquals(0, vo.status());
    }

    @Test
    void getDailyMissingRowReturnsNotFound() {
        stubMediatesAdmin();
        when(settlementDailyMapper.selectByShopAndDate(1L, DATE)).thenReturn(null);

        BizException ex = assertThrows(BizException.class, () -> service.getDaily(1L, DATE));

        assertEquals(ResultCode.NOT_FOUND, ex.getResultCode());
    }

    @Test
    void nonAdminCannotQueryOrConfirm() {
        User user = new User();
        user.setRole(0);
        when(userMapper.selectById(1L)).thenReturn(user);

        BizException query = assertThrows(BizException.class, () -> service.getDaily(1L, DATE));
        BizException confirm = assertThrows(BizException.class, () -> service.confirm(10L));

        assertEquals(ResultCode.FORBIDDEN, query.getResultCode());
        assertEquals(ResultCode.FORBIDDEN, confirm.getResultCode());
        verifyNoInteractions(settlementDailyMapper);
    }

    @Test
    void confirmDraftWithMatchingRecalcLocksIt() {
        stubMediatesAdmin();
        SettlementDaily draft = daily(10L, 1L, DATE, 2, "120.00", "50.00", 0);
        SettlementDaily locked = daily(10L, 1L, DATE, 2, "120.00", "50.00", 1);
        when(settlementDailyMapper.selectById(10L)).thenReturn(draft, locked);
        stubRecalc("2", "120.00", "50.00");
        when(settlementDailyMapper.confirmIfDraft(10L)).thenReturn(1);

        SettlementDailyVO vo = service.confirm(10L);

        assertEquals(1, vo.status());
        verify(settlementDailyMapper).confirmIfDraft(10L);
        verify(settlementDailyMapper, never()).upsertDraft(any());
    }

    @Test
    void confirmAlreadyConfirmedWithMatchingRecalcIsIdempotent() {
        stubMediatesAdmin();
        SettlementDaily locked = daily(10L, 1L, DATE, 2, "120.00", "50.00", 1);
        when(settlementDailyMapper.selectById(10L)).thenReturn(locked);
        stubRecalc("2", "120.00", "50.00");

        SettlementDailyVO vo = service.confirm(10L);

        assertEquals(1, vo.status());
        verify(settlementDailyMapper, never()).confirmIfDraft(anyLong());
        verify(settlementDailyMapper, never()).upsertDraft(any());
    }

    @Test
    void confirmDraftWithMismatchRefreshesDraftAndRejects() {
        stubMediatesAdmin();
        SettlementDaily stale = daily(10L, 1L, DATE, 1, "100.00", "0.00", 0);
        when(settlementDailyMapper.selectById(10L)).thenReturn(stale);
        stubRecalc("2", "120.00", "50.00");

        BizException ex = assertThrows(BizException.class, () -> service.confirm(10L));

        assertEquals(ResultCode.STATUS_NOT_ALLOWED, ex.getResultCode());
        SettlementDaily refreshed = captureUpsert();
        assertEquals(2, refreshed.getOrderCount());
        assertEquals(0, new BigDecimal("120.00").compareTo(refreshed.getUsedAmount()));
        assertEquals(0, new BigDecimal("70.00").compareTo(refreshed.getNetAmount()));
        assertEquals(0, refreshed.getStatus());
        verify(settlementDailyMapper, never()).confirmIfDraft(anyLong());
    }

    @Test
    void confirmConfirmedWithMismatchNeverOverwritesAndRejects() {
        stubMediatesAdmin();
        SettlementDaily locked = daily(10L, 1L, DATE, 1, "100.00", "0.00", 1);
        when(settlementDailyMapper.selectById(10L)).thenReturn(locked);
        stubRecalc("2", "120.00", "50.00");

        BizException ex = assertThrows(BizException.class, () -> service.confirm(10L));

        assertEquals(ResultCode.STATUS_NOT_ALLOWED, ex.getResultCode());
        verify(settlementDailyMapper, never()).upsertDraft(any());
        verify(settlementDailyMapper, never()).confirmIfDraft(anyLong());
    }

    @Test
    void confirmUnknownIdReturnsNotFound() {
        stubMediatesAdmin();
        when(settlementDailyMapper.selectById(99L)).thenReturn(null);

        BizException ex = assertThrows(BizException.class, () -> service.confirm(99L));

        assertEquals(ResultCode.NOT_FOUND, ex.getResultCode());
    }

    private void stubMediatesAdmin() {
        User user = new User();
        user.setRole(1);
        when(userMapper.selectById(1L)).thenReturn(user);
    }

    private void stubRecalc(String count, String used, String refund) {
        when(settlementDailyMapper.countUsed(1L, START, END)).thenReturn(Integer.parseInt(count));
        when(settlementDailyMapper.sumUsedAmount(1L, START, END)).thenReturn(new BigDecimal(used));
        when(settlementDailyMapper.sumRefundAmount(1L, START, END)).thenReturn(new BigDecimal(refund));
    }

    private SettlementDaily captureUpsert() {
        ArgumentCaptor<SettlementDaily> captor = ArgumentCaptor.forClass(SettlementDaily.class);
        verify(settlementDailyMapper).upsertDraft(captor.capture());
        return captor.getValue();
    }

    private SettlementDaily daily(Long id, Long shopId, LocalDate date,
                                  int count, String used, String refund, int status) {
        SettlementDaily row = new SettlementDaily();
        row.setId(id);
        row.setShopId(shopId);
        row.setStatDate(date);
        row.setOrderCount(count);
        row.setUsedAmount(new BigDecimal(used));
        row.setRefundAmount(new BigDecimal(refund));
        row.setNetAmount(new BigDecimal(used).subtract(new BigDecimal(refund)));
        row.setStatus(status);
        return row;
    }
}
