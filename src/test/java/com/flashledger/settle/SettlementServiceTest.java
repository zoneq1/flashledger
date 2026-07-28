package com.flashledger.settle;

import com.flashledger.common.BizException;
import com.flashledger.common.ResultCode;
import com.flashledger.infra.web.AuthContext;
import com.flashledger.order.mapper.VoucherOrderMapper;
import com.flashledger.settle.domain.SettlementDaily;
import com.flashledger.settle.dto.SettlementDailyVO;
import com.flashledger.settle.mapper.SettlementDailyMapper;
import com.flashledger.settle.service.SettlementService;
import com.flashledger.shop.domain.Shop;
import com.flashledger.shop.mapper.ShopMapper;
import com.flashledger.user.domain.User;
import com.flashledger.user.mapper.UserMapper;
import com.flashledger.wallet.service.MerchantWalletService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 日结单服务单元测试：聚合口径、抽佣计算、草稿覆盖、已确认锁定与确认重算比对。
 */
@ExtendWith(MockitoExtension.class)
class SettlementServiceTest {

    private static final LocalDate DATE = LocalDate.of(2026, 12, 16);
    private static final LocalDateTime START = DATE.atStartOfDay();
    private static final LocalDateTime END = DATE.plusDays(1).atStartOfDay();
    private static final BigDecimal DEFAULT_RATE = new BigDecimal("0.0500");
    private static final BigDecimal HIGH_RATE = new BigDecimal("0.0800");

    @Mock
    private SettlementDailyMapper settlementDailyMapper;
    @Mock
    private VoucherOrderMapper voucherOrderMapper;
    @Mock
    private UserMapper userMapper;
    @Mock
    private ShopMapper shopMapper;
    @Mock
    private TransactionTemplate transactionTemplate;
    @Mock
    private MerchantWalletService merchantWalletService;

    private SettlementService service;

    @BeforeEach
    void setUp() {
        service = new SettlementService(settlementDailyMapper, voucherOrderMapper, userMapper, shopMapper,
                transactionTemplate, merchantWalletService);
        lenient().when(transactionTemplate.execute(any())).thenAnswer(invocation -> {
            TransactionCallback<?> callback = invocation.getArgument(0);
            return callback.doInTransaction(null);
        });
        AuthContext.setUserId(1L);
    }

    @AfterEach
    void tearDown() {
        AuthContext.clear();
    }

    @Test
    void rebuildDailyAggregatesUsedRefundAndCommission() {
        stubShop(DEFAULT_RATE);
        when(settlementDailyMapper.countUsed(1L, START, END)).thenReturn(3);
        when(settlementDailyMapper.sumUsedAmount(1L, START, END)).thenReturn(new BigDecimal("300.00"));
        when(settlementDailyMapper.sumRefundAmount(1L, START, END)).thenReturn(new BigDecimal("50.00"));

        service.rebuildDaily(1L, DATE);

        SettlementDaily saved = captureUpsert();
        assertEquals(1L, saved.getShopId());
        assertEquals(DATE, saved.getStatDate());
        assertEquals(3, saved.getOrderCount());
        assertAmount("300.00", saved.getUsedAmount());
        assertAmount("50.00", saved.getRefundAmount());
        assertAmount("250.00", saved.getNetAmount());
        assertAmount("0.0500", saved.getCommissionRate());
        assertAmount("12.50", saved.getPlatformFee());
        assertAmount("237.50", saved.getMerchantAmount());
        assertEquals(0, saved.getStatus());
    }

    @Test
    void rebuildDailyUsesShopCustomCommissionRate() {
        stubShop(HIGH_RATE);
        when(settlementDailyMapper.countUsed(1L, START, END)).thenReturn(1);
        when(settlementDailyMapper.sumUsedAmount(1L, START, END)).thenReturn(new BigDecimal("100.00"));
        when(settlementDailyMapper.sumRefundAmount(1L, START, END)).thenReturn(BigDecimal.ZERO);

        service.rebuildDaily(1L, DATE);

        SettlementDaily saved = captureUpsert();
        assertAmount("100.00", saved.getNetAmount());
        assertAmount("0.0800", saved.getCommissionRate());
        assertAmount("8.00", saved.getPlatformFee());
        assertAmount("92.00", saved.getMerchantAmount());
    }

    @Test
    void rebuildDailyRoundsCommissionHalfUp() {
        stubShop(new BigDecimal("0.0750"));
        when(settlementDailyMapper.countUsed(1L, START, END)).thenReturn(1);
        when(settlementDailyMapper.sumUsedAmount(1L, START, END)).thenReturn(new BigDecimal("10.01"));
        when(settlementDailyMapper.sumRefundAmount(1L, START, END)).thenReturn(BigDecimal.ZERO);

        service.rebuildDaily(1L, DATE);

        SettlementDaily saved = captureUpsert();
        assertAmount("0.75", saved.getPlatformFee());
        assertAmount("9.26", saved.getMerchantAmount());
    }

    @Test
    void rebuildDailyAllowsNegativeNetAndNegativeFee() {
        stubShop(DEFAULT_RATE);
        when(settlementDailyMapper.countUsed(1L, START, END)).thenReturn(1);
        when(settlementDailyMapper.sumUsedAmount(1L, START, END)).thenReturn(new BigDecimal("10.00"));
        when(settlementDailyMapper.sumRefundAmount(1L, START, END)).thenReturn(new BigDecimal("30.00"));

        service.rebuildDaily(1L, DATE);

        SettlementDaily saved = captureUpsert();
        assertAmount("-20.00", saved.getNetAmount());
        assertAmount("-1.00", saved.getPlatformFee());
        assertAmount("-19.00", saved.getMerchantAmount());
    }

    @Test
    void rebuildDailyTreatsEmptyAggregateAsZero() {
        stubShop(DEFAULT_RATE);
        when(settlementDailyMapper.countUsed(1L, START, END)).thenReturn(0);
        when(settlementDailyMapper.sumUsedAmount(1L, START, END)).thenReturn(null);
        when(settlementDailyMapper.sumRefundAmount(1L, START, END)).thenReturn(null);

        service.rebuildDaily(1L, DATE);

        SettlementDaily saved = captureUpsert();
        assertAmount("0", saved.getUsedAmount());
        assertAmount("0", saved.getRefundAmount());
        assertAmount("0", saved.getNetAmount());
        assertAmount("0", saved.getPlatformFee());
        assertAmount("0", saved.getMerchantAmount());
    }

    @Test
    void rebuildAllRebuildsActiveShops() {
        when(settlementDailyMapper.selectActiveShopIds(START, END)).thenReturn(List.of(1L, 2L));
        when(shopMapper.selectById(anyLong())).thenReturn(shop(DEFAULT_RATE));
        when(settlementDailyMapper.countUsed(anyLong(), eq(START), eq(END))).thenReturn(0);
        when(settlementDailyMapper.sumUsedAmount(anyLong(), eq(START), eq(END))).thenReturn(BigDecimal.ZERO);
        when(settlementDailyMapper.sumRefundAmount(anyLong(), eq(START), eq(END))).thenReturn(BigDecimal.ZERO);

        int shops = service.rebuildAll(DATE);

        assertEquals(2, shops);
        verify(settlementDailyMapper, times(2)).upsertDraft(any());
    }

    @Test
    void rebuildDailyMissingShopReturnsNotFound() {
        when(shopMapper.selectById(1L)).thenReturn(null);

        BizException ex = assertThrows(BizException.class, () -> service.rebuildDaily(1L, DATE));

        assertEquals(ResultCode.NOT_FOUND, ex.getResultCode());
        verifyNoInteractions(settlementDailyMapper);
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
        assertAmount("70.00", vo.netAmount());
        assertAmount("0.0500", vo.commissionRate());
        assertAmount("3.50", vo.platformFee());
        assertAmount("66.50", vo.merchantAmount());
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
        stubShop(DEFAULT_RATE);
        SettlementDaily draft = daily(10L, 1L, DATE, 2, "120.00", "50.00", 0);
        SettlementDaily locked = daily(10L, 1L, DATE, 2, "120.00", "50.00", 1);
        when(settlementDailyMapper.selectById(10L)).thenReturn(draft, locked);
        stubRecalc("2", "120.00", "50.00");
        when(settlementDailyMapper.confirmIfDraft(any(SettlementDaily.class))).thenReturn(1);

        SettlementDailyVO vo = service.confirm(10L);

        assertEquals(1, vo.status());
        verify(settlementDailyMapper).confirmIfDraft(draft);
        verify(settlementDailyMapper, never()).upsertDraft(any());
    }

    @Test
    void confirmDraftCasConflictRejectsWithoutCrediting() {
        stubMediatesAdmin();
        stubShop(DEFAULT_RATE);
        SettlementDaily draft = daily(10L, 1L, DATE, 2, "120.00", "50.00", 0);
        when(settlementDailyMapper.selectById(10L)).thenReturn(draft, draft);
        stubRecalc("2", "120.00", "50.00");
        when(settlementDailyMapper.confirmIfDraft(any(SettlementDaily.class))).thenReturn(0);

        BizException ex = assertThrows(BizException.class, () -> service.confirm(10L));

        assertEquals(ResultCode.STATUS_NOT_ALLOWED, ex.getResultCode());
        verifyNoInteractions(merchantWalletService);
    }

    @Test
    void confirmAlreadyConfirmedWithMatchingRecalcIsIdempotent() {
        stubMediatesAdmin();
        stubShop(DEFAULT_RATE);
        SettlementDaily locked = daily(10L, 1L, DATE, 2, "120.00", "50.00", 1);
        when(settlementDailyMapper.selectById(10L)).thenReturn(locked);
        stubRecalc("2", "120.00", "50.00");

        SettlementDailyVO vo = service.confirm(10L);

        assertEquals(1, vo.status());
        verify(settlementDailyMapper, never()).confirmIfDraft(any(SettlementDaily.class));
        verify(settlementDailyMapper, never()).upsertDraft(any());
    }

    @Test
    void confirmDraftWithMismatchRefreshesDraftAndRejects() {
        stubMediatesAdmin();
        stubShop(DEFAULT_RATE);
        SettlementDaily stale = daily(10L, 1L, DATE, 1, "100.00", "0.00", 0);
        when(settlementDailyMapper.selectById(10L)).thenReturn(stale);
        stubRecalc("2", "120.00", "50.00");

        BizException ex = assertThrows(BizException.class, () -> service.confirm(10L));

        assertEquals(ResultCode.STATUS_NOT_ALLOWED, ex.getResultCode());
        SettlementDaily refreshed = captureUpsert();
        assertEquals(2, refreshed.getOrderCount());
        assertAmount("120.00", refreshed.getUsedAmount());
        assertAmount("70.00", refreshed.getNetAmount());
        assertAmount("0.0500", refreshed.getCommissionRate());
        assertAmount("3.50", refreshed.getPlatformFee());
        assertAmount("66.50", refreshed.getMerchantAmount());
        assertEquals(0, refreshed.getStatus());
        verify(settlementDailyMapper, never()).confirmIfDraft(any(SettlementDaily.class));
    }

    @Test
    void confirmDraftWithRateChangeRefreshesDraftWithNewRate() {
        stubMediatesAdmin();
        stubShop(HIGH_RATE);
        SettlementDaily stale = daily(10L, 1L, DATE, 2, "120.00", "50.00", 0);
        when(settlementDailyMapper.selectById(10L)).thenReturn(stale);
        stubRecalc("2", "120.00", "50.00");

        BizException ex = assertThrows(BizException.class, () -> service.confirm(10L));

        assertEquals(ResultCode.STATUS_NOT_ALLOWED, ex.getResultCode());
        SettlementDaily refreshed = captureUpsert();
        assertAmount("0.0800", refreshed.getCommissionRate());
        assertAmount("5.60", refreshed.getPlatformFee());
        assertAmount("64.40", refreshed.getMerchantAmount());
    }

    @Test
    void confirmConfirmedWithMismatchNeverOverwritesAndRejects() {
        stubMediatesAdmin();
        stubShop(DEFAULT_RATE);
        SettlementDaily locked = daily(10L, 1L, DATE, 1, "100.00", "0.00", 1);
        when(settlementDailyMapper.selectById(10L)).thenReturn(locked);
        stubRecalc("2", "120.00", "50.00");

        BizException ex = assertThrows(BizException.class, () -> service.confirm(10L));

        assertEquals(ResultCode.STATUS_NOT_ALLOWED, ex.getResultCode());
        verify(settlementDailyMapper, never()).upsertDraft(any());
        verify(settlementDailyMapper, never()).confirmIfDraft(any(SettlementDaily.class));
    }

    @Test
    void confirmConfirmedWithRateChangeNeverOverwritesRateSnapshot() {
        stubMediatesAdmin();
        stubShop(HIGH_RATE);
        SettlementDaily locked = daily(10L, 1L, DATE, 2, "120.00", "50.00", 1);
        when(settlementDailyMapper.selectById(10L)).thenReturn(locked);
        stubRecalc("2", "120.00", "50.00");

        BizException ex = assertThrows(BizException.class, () -> service.confirm(10L));

        assertEquals(ResultCode.STATUS_NOT_ALLOWED, ex.getResultCode());
        verify(settlementDailyMapper, never()).upsertDraft(any());
        verify(settlementDailyMapper, never()).confirmIfDraft(any(SettlementDaily.class));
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

    private void stubShop(BigDecimal rate) {
        when(shopMapper.selectById(1L)).thenReturn(shop(rate));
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

    private Shop shop(BigDecimal rate) {
        Shop shop = new Shop();
        shop.setId(1L);
        shop.setCommissionRate(rate);
        return shop;
    }

    private void assertAmount(String expected, BigDecimal actual) {
        assertEquals(0, new BigDecimal(expected).compareTo(actual),
                "expected " + expected + " but was " + actual);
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
        BigDecimal net = new BigDecimal(used).subtract(new BigDecimal(refund));
        BigDecimal fee = net.multiply(DEFAULT_RATE).setScale(2, RoundingMode.HALF_UP);
        row.setNetAmount(net);
        row.setCommissionRate(DEFAULT_RATE);
        row.setPlatformFee(fee);
        row.setMerchantAmount(net.subtract(fee));
        row.setStatus(status);
        return row;
    }
}
