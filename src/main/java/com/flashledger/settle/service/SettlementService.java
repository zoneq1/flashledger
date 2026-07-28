package com.flashledger.settle.service;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.flashledger.common.BizException;
import com.flashledger.common.ResultCode;
import com.flashledger.infra.web.AuthContext;
import com.flashledger.order.dto.OrderFlowRow;
import com.flashledger.order.mapper.VoucherOrderMapper;
import com.flashledger.settle.domain.SettlementDaily;
import com.flashledger.settle.dto.OrderFlowPageVO;
import com.flashledger.settle.dto.OrderFlowVO;
import com.flashledger.settle.dto.SettlementDailyVO;
import com.flashledger.settle.mapper.SettlementDailyMapper;
import com.flashledger.shop.domain.Shop;
import com.flashledger.shop.mapper.ShopMapper;
import com.flashledger.user.domain.User;
import com.flashledger.user.mapper.UserMapper;
import com.flashledger.wallet.service.MerchantWalletService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;

/**
 * 商户日结单服务：按 §6.7 口径从订单明细重算，草稿幂等覆盖、已确认锁定。
 */
@Service
public class SettlementService {

    private static final Logger log = LoggerFactory.getLogger(SettlementService.class);

    private static final int ADMIN_ROLE = 1;
    private static final int MERCHANT_ROLE = 2;
    private static final DateTimeFormatter FORMATTER =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final BigDecimal DEFAULT_COMMISSION_RATE = new BigDecimal("0.0500");

    private final SettlementDailyMapper settlementDailyMapper;
    private final VoucherOrderMapper voucherOrderMapper;
    private final UserMapper userMapper;
    private final ShopMapper shopMapper;
    private final TransactionTemplate transactionTemplate;
    private final MerchantWalletService merchantWalletService;

    public SettlementService(SettlementDailyMapper settlementDailyMapper,
                             VoucherOrderMapper voucherOrderMapper,
                             UserMapper userMapper,
                             ShopMapper shopMapper,
                             TransactionTemplate transactionTemplate,
                             MerchantWalletService merchantWalletService) {
        this.settlementDailyMapper = settlementDailyMapper;
        this.voucherOrderMapper = voucherOrderMapper;
        this.userMapper = userMapper;
        this.shopMapper = shopMapper;
        this.transactionTemplate = transactionTemplate;
        this.merchantWalletService = merchantWalletService;
    }

    /**
     * 查询指定商户某日的日结单：管理员可查任意店铺，商户仅可查绑定店铺；无记录返回 40400。
     */
    public SettlementDailyVO getDaily(Long shopId, LocalDate date) {
        requireShopAccess(shopId);
        if (shopId == null || date == null) {
            throw new BizException(ResultCode.PARAM_INVALID, "shopId 与 date 不能为空");
        }
        SettlementDaily daily = settlementDailyMapper.selectByShopAndDate(shopId, date);
        if (daily == null) {
            throw new BizException(ResultCode.NOT_FOUND);
        }
        return SettlementDailyVO.from(daily);
    }

    /**
     * 按同口径重算某商户某日草稿并幂等写入；已确认行不会被覆盖。
     */
    public void rebuildDaily(Long shopId, LocalDate date) {
        LocalDateTime start = date.atStartOfDay();
        LocalDateTime end = date.plusDays(1).atStartOfDay();
        SettlementDaily daily = computeDaily(shopId, date, start, end);
        settlementDailyMapper.upsertDraft(daily);
    }

    /**
     * 全量重算某日有核销或退款活动的商户草稿，返回商户数。
     */
    public int rebuildAll(LocalDate date) {
        LocalDateTime start = date.atStartOfDay();
        LocalDateTime end = date.plusDays(1).atStartOfDay();
        List<Long> shopIds = settlementDailyMapper.selectActiveShopIds(start, end);
        for (Long shopId : shopIds) {
            rebuildDaily(shopId, date);
        }
        return shopIds.size();
    }

    /**
     * 商户流水查询：管理员可查任意店铺，商户仅可查绑定店铺；
     * date 按订单 create_time 自然日筛选，缺省表示不限日期，按下单时间倒序分页。
     */
    public OrderFlowPageVO orders(Long shopId, LocalDate date, Integer status, int pageNo, int size) {
        requireShopAccess(shopId);
        if (shopId == null) {
            throw new BizException(ResultCode.PARAM_INVALID, "shopId 不能为空");
        }
        if (status != null && (status < 1 || status > 6)) {
            throw new BizException(ResultCode.PARAM_INVALID, "status 取值 1-6");
        }
        int safePage = Math.max(pageNo, 1);
        int safeSize = Math.min(Math.max(size, 1), 100);
        LocalDateTime start = date == null ? null : date.atStartOfDay();
        LocalDateTime end = date == null ? null : date.plusDays(1).atStartOfDay();
        Page<OrderFlowRow> page = voucherOrderMapper.selectFlowPage(
                new Page<>(safePage, safeSize), shopId, start, end, status);
        List<OrderFlowVO> records = new ArrayList<>(page.getRecords().size());
        for (OrderFlowRow row : page.getRecords()) {
            records.add(new OrderFlowVO(
                    String.valueOf(row.getOrderId()),
                    row.getVoucherId(),
                    row.getVoucherTitle(),
                    row.getAmount(),
                    row.getStatus(),
                    format(row.getCreateTime()),
                    format(row.getPayTime()),
                    format(row.getUseTime()),
                    format(row.getRefundTime())));
        }
        return new OrderFlowPageVO(records, page.getTotal(), safePage, safeSize);
    }

    /**
     * 确认日结单（仅管理员）：确认前同口径重算比对；
     * 草稿不一致则刷新草稿并拒绝，已确认不一致则不覆盖、告警并拒绝；一致则 CAS 0→1。
     */
    public SettlementDailyVO confirm(Long id) {
        requireAdmin();
        SettlementDaily daily = settlementDailyMapper.selectById(id);
        if (daily == null) {
            throw new BizException(ResultCode.NOT_FOUND);
        }
        SettlementDaily fresh = computeDaily(daily.getShopId(), daily.getStatDate(),
                daily.getStatDate().atStartOfDay(), daily.getStatDate().plusDays(1).atStartOfDay());
        boolean same = sameAmounts(daily, fresh);
        boolean confirmed = Integer.valueOf(1).equals(daily.getStatus());

        if (!same) {
            if (confirmed) {
                log.error("已确认日结单与同口径重算不一致，禁止再次确认并告警 id={} shopId={} statDate={} "
                                + "db=[count={}, used={}, refund={}, net={}, rate={}, fee={}, merchant={}] "
                                + "fresh=[count={}, used={}, refund={}, net={}, rate={}, fee={}, merchant={}]",
                        id, daily.getShopId(), daily.getStatDate(),
                        daily.getOrderCount(), daily.getUsedAmount(), daily.getRefundAmount(), daily.getNetAmount(),
                        daily.getCommissionRate(), daily.getPlatformFee(), daily.getMerchantAmount(),
                        fresh.getOrderCount(), fresh.getUsedAmount(), fresh.getRefundAmount(), fresh.getNetAmount(),
                        fresh.getCommissionRate(), fresh.getPlatformFee(), fresh.getMerchantAmount());
                throw new BizException(ResultCode.STATUS_NOT_ALLOWED, "已确认日结单与重算值不一致，禁止确认");
            }
            // 草稿口径已过期：用重算值刷新草稿，等待下一次确认
            settlementDailyMapper.upsertDraft(fresh);
            log.error("日结单草稿与同口径重算不一致，已刷新草稿并告警 id={} shopId={} statDate={} "
                            + "db=[count={}, used={}, refund={}, net={}, rate={}, fee={}, merchant={}] "
                            + "fresh=[count={}, used={}, refund={}, net={}, rate={}, fee={}, merchant={}]",
                    id, daily.getShopId(), daily.getStatDate(),
                    daily.getOrderCount(), daily.getUsedAmount(), daily.getRefundAmount(), daily.getNetAmount(),
                    daily.getCommissionRate(), daily.getPlatformFee(), daily.getMerchantAmount(),
                    fresh.getOrderCount(), fresh.getUsedAmount(), fresh.getRefundAmount(), fresh.getNetAmount(),
                    fresh.getCommissionRate(), fresh.getPlatformFee(), fresh.getMerchantAmount());
            throw new BizException(ResultCode.STATUS_NOT_ALLOWED, "日结单与重算值不一致，已刷新草稿，请重新确认");
        }

        if (confirmed) {
            return SettlementDailyVO.from(daily);
        }
        Integer affected = transactionTemplate.execute(status -> {
            // 金额条件 CAS：若期间草稿被撤销核销等操作刷新，则确认失败，避免按旧金额入账
            int rows = settlementDailyMapper.confirmIfDraft(daily);
            if (rows == 0) {
                return 0;
            }
            // 日结确认与钱包入账同一事务：钱包流水唯一键兜底，失败则整体回滚
            merchantWalletService.creditSettlement(daily.getShopId(), id, daily.getMerchantAmount());
            return rows;
        });
        if (affected == null || affected == 0) {
            SettlementDaily latest = settlementDailyMapper.selectById(id);
            if (latest != null && Integer.valueOf(1).equals(latest.getStatus())) {
                return SettlementDailyVO.from(latest);
            }
            throw new BizException(ResultCode.STATUS_NOT_ALLOWED, "日结单已变化，请重新确认");
        }
        SettlementDaily latest = settlementDailyMapper.selectById(id);
        log.info("日结单确认成功并入账 id={} shopId={} statDate={}", id, daily.getShopId(), daily.getStatDate());
        return SettlementDailyVO.from(latest == null ? daily : latest);
    }

    private SettlementDaily computeDaily(Long shopId, LocalDate date,
                                         LocalDateTime start, LocalDateTime end) {
        Shop shop = shopMapper.selectById(shopId);
        if (shop == null) {
            throw new BizException(ResultCode.NOT_FOUND, "店铺不存在");
        }
        int count = settlementDailyMapper.countUsed(shopId, start, end);
        BigDecimal used = nullToZero(settlementDailyMapper.sumUsedAmount(shopId, start, end));
        BigDecimal refund = nullToZero(settlementDailyMapper.sumRefundAmount(shopId, start, end));
        BigDecimal net = used.subtract(refund);
        BigDecimal rate = shop.getCommissionRate() == null
                ? DEFAULT_COMMISSION_RATE : shop.getCommissionRate();
        BigDecimal platformFee = net.multiply(rate).setScale(2, RoundingMode.HALF_UP);
        BigDecimal merchantAmount = net.subtract(platformFee).setScale(2, RoundingMode.HALF_UP);
        SettlementDaily daily = new SettlementDaily();
        daily.setShopId(shopId);
        daily.setStatDate(date);
        daily.setOrderCount(count);
        daily.setUsedAmount(used);
        daily.setRefundAmount(refund);
        daily.setNetAmount(net);
        daily.setCommissionRate(rate);
        daily.setPlatformFee(platformFee);
        daily.setMerchantAmount(merchantAmount);
        daily.setStatus(0);
        return daily;
    }

    private boolean sameAmounts(SettlementDaily left, SettlementDaily right) {
        return left.getOrderCount().equals(right.getOrderCount())
                && nullToZero(left.getUsedAmount()).compareTo(nullToZero(right.getUsedAmount())) == 0
                && nullToZero(left.getRefundAmount()).compareTo(nullToZero(right.getRefundAmount())) == 0
                && nullToZero(left.getNetAmount()).compareTo(nullToZero(right.getNetAmount())) == 0
                && nullToZero(left.getCommissionRate()).compareTo(nullToZero(right.getCommissionRate())) == 0
                && nullToZero(left.getPlatformFee()).compareTo(nullToZero(right.getPlatformFee())) == 0
                && nullToZero(left.getMerchantAmount()).compareTo(nullToZero(right.getMerchantAmount())) == 0;
    }

    private BigDecimal nullToZero(BigDecimal value) {
        return value == null ? BigDecimal.ZERO : value;
    }

    private void requireAdmin() {
        User user = requireLogin();
        if (!Integer.valueOf(ADMIN_ROLE).equals(user.getRole())) {
            throw new BizException(ResultCode.FORBIDDEN);
        }
    }

    /**
     * 管理员可访问任意店铺；商户仅可访问绑定的店铺；其他角色拒绝。
     */
    private void requireShopAccess(Long shopId) {
        User user = requireLogin();
        if (Integer.valueOf(ADMIN_ROLE).equals(user.getRole())) {
            return;
        }
        if (Integer.valueOf(MERCHANT_ROLE).equals(user.getRole())
                && Integer.valueOf(1).equals(user.getStatus())
                && user.getShopId() != null
                && user.getShopId().equals(shopId)) {
            return;
        }
        throw new BizException(ResultCode.FORBIDDEN);
    }

    private User requireLogin() {
        Long userId = AuthContext.getUserId();
        if (userId == null) {
            throw new BizException(ResultCode.UNAUTHORIZED);
        }
        User user = userMapper.selectById(userId);
        if (user == null) {
            throw new BizException(ResultCode.UNAUTHORIZED);
        }
        return user;
    }

    private String format(LocalDateTime time) {
        return time == null ? null : time.format(FORMATTER);
    }
}
