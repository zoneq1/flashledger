package com.flashledger.wallet.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.flashledger.common.BizException;
import com.flashledger.common.ResultCode;
import com.flashledger.infra.web.AuthContext;
import com.flashledger.shop.domain.Shop;
import com.flashledger.shop.mapper.ShopMapper;
import com.flashledger.wallet.domain.MerchantWallet;
import com.flashledger.wallet.domain.WalletLedger;
import com.flashledger.wallet.domain.Withdrawal;
import com.flashledger.wallet.dto.WithdrawalPageVO;
import com.flashledger.wallet.dto.WithdrawalVO;
import com.flashledger.wallet.mapper.MerchantWalletMapper;
import com.flashledger.wallet.mapper.WalletLedgerMapper;
import com.flashledger.wallet.mapper.WithdrawalMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * 管理端提现审核服务：分页查询、通过打款、驳回退回余额。
 */
@Service
public class AdminWithdrawalService {

    private static final Logger log = LoggerFactory.getLogger(AdminWithdrawalService.class);

    private static final DateTimeFormatter FORMATTER =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final WithdrawalMapper withdrawalMapper;
    private final MerchantWalletMapper walletMapper;
    private final WalletLedgerMapper ledgerMapper;
    private final ShopMapper shopMapper;
    private final TransactionTemplate transactionTemplate;

    public AdminWithdrawalService(WithdrawalMapper withdrawalMapper,
                                  MerchantWalletMapper walletMapper,
                                  WalletLedgerMapper ledgerMapper,
                                  ShopMapper shopMapper,
                                  TransactionTemplate transactionTemplate) {
        this.withdrawalMapper = withdrawalMapper;
        this.walletMapper = walletMapper;
        this.ledgerMapper = ledgerMapper;
        this.shopMapper = shopMapper;
        this.transactionTemplate = transactionTemplate;
    }

    /**
     * 管理端提现申请分页，支持按店铺与状态筛选。
     */
    public WithdrawalPageVO page(Long shopId, Integer status, int pageNo, int size) {
        if (status != null && (status < 0 || status > 2)) {
            throw new BizException(ResultCode.PARAM_INVALID, "status 仅支持 0/1/2");
        }
        int safePage = Math.max(pageNo, 1);
        int safeSize = Math.min(Math.max(size, 1), 100);
        Page<Withdrawal> page = withdrawalMapper.selectPage(new Page<>(safePage, safeSize),
                new LambdaQueryWrapper<Withdrawal>()
                        .eq(shopId != null, Withdrawal::getShopId, shopId)
                        .eq(status != null, Withdrawal::getStatus, status)
                        .orderByDesc(Withdrawal::getApplyTime)
                        .orderByDesc(Withdrawal::getId));
        Map<Long, Shop> shopMap = loadShops(page.getRecords());
        List<WithdrawalVO> records = new ArrayList<>(page.getRecords().size());
        for (Withdrawal withdrawal : page.getRecords()) {
            records.add(toVO(withdrawal, shopMap.get(withdrawal.getShopId())));
        }
        return new WithdrawalPageVO(records, page.getTotal(), safePage, safeSize);
    }

    /**
     * 审核通过：冻结余额转为累计已打款，写打款流水；重复审核幂等返回已打款单。
     */
    public WithdrawalVO approve(Long id) {
        Long auditorId = AuthContext.getUserId();
        Withdrawal result = transactionTemplate.execute(status -> {
            Withdrawal withdrawal = withdrawalMapper.selectForUpdate(id);
            if (withdrawal == null) {
                throw new BizException(ResultCode.NOT_FOUND);
            }
            if (Integer.valueOf(Withdrawal.STATUS_PAID).equals(withdrawal.getStatus())) {
                return withdrawal;
            }
            if (Integer.valueOf(Withdrawal.STATUS_REJECTED).equals(withdrawal.getStatus())) {
                throw new BizException(ResultCode.STATUS_NOT_ALLOWED, "提现单已驳回");
            }
            if (!Integer.valueOf(Withdrawal.STATUS_PENDING).equals(withdrawal.getStatus())) {
                throw new BizException(ResultCode.STATUS_NOT_ALLOWED, "提现单状态不允许审核");
            }
            walletMapper.insertIfAbsent(withdrawal.getShopId());
            MerchantWallet wallet = walletMapper.selectForUpdate(withdrawal.getShopId());
            if (wallet == null) {
                throw new BizException(ResultCode.SYSTEM_ERROR, "钱包账户不存在");
            }
            BigDecimal frozen = nullToZero(wallet.getFrozenBalance());
            if (frozen.compareTo(withdrawal.getAmount()) < 0) {
                throw new BizException(ResultCode.SYSTEM_ERROR, "钱包冻结余额不足");
            }
            LocalDateTime now = LocalDateTime.now();
            int changed = withdrawalMapper.markPaid(id, auditorId, now);
            if (changed == 0) {
                throw new BizException(ResultCode.STATUS_NOT_ALLOWED, "提现单状态已变化");
            }
            BigDecimal newFrozen = frozen.subtract(withdrawal.getAmount());
            BigDecimal totalAfter = nullToZero(wallet.getAvailableBalance()).add(newFrozen);
            WalletLedger ledger = new WalletLedger();
            ledger.setShopId(withdrawal.getShopId());
            ledger.setBizType(WalletLedger.BIZ_WITHDRAWAL_PAID);
            ledger.setBizId(String.valueOf(id));
            ledger.setAmount(withdrawal.getAmount().negate());
            ledger.setBalanceAfter(totalAfter);
            ledger.setRemark("提现打款");
            ledger.setCreateTime(now);
            ledgerMapper.insert(ledger);
            int updated = walletMapper.approveWithdrawal(withdrawal.getShopId(), withdrawal.getAmount());
            if (updated == 0) {
                throw new BizException(ResultCode.SYSTEM_ERROR, "提现打款记账失败");
            }
            withdrawal.setStatus(Withdrawal.STATUS_PAID);
            withdrawal.setAuditTime(now);
            withdrawal.setAuditorId(auditorId);
            return withdrawal;
        });
        if (result == null) {
            throw new BizException(ResultCode.SYSTEM_ERROR, "提现审核失败");
        }
        log.info("提现审核通过 id={} shopId={} amount={}", id, result.getShopId(), result.getAmount());
        return toVO(result, shopMapper.selectById(result.getShopId()));
    }

    /**
     * 审核驳回：冻结余额退回可用余额，不写钱包资金流水；重复驳回幂等返回已驳回单。
     */
    public WithdrawalVO reject(Long id, String reason) {
        if (reason == null || reason.isBlank() || reason.length() > 200) {
            throw new BizException(ResultCode.PARAM_INVALID, "驳回原因不能为空且不超过 200 字");
        }
        String trimmedReason = reason.trim();
        Long auditorId = AuthContext.getUserId();
        Withdrawal result = transactionTemplate.execute(status -> {
            Withdrawal withdrawal = withdrawalMapper.selectForUpdate(id);
            if (withdrawal == null) {
                throw new BizException(ResultCode.NOT_FOUND);
            }
            if (Integer.valueOf(Withdrawal.STATUS_REJECTED).equals(withdrawal.getStatus())) {
                return withdrawal;
            }
            if (Integer.valueOf(Withdrawal.STATUS_PAID).equals(withdrawal.getStatus())) {
                throw new BizException(ResultCode.STATUS_NOT_ALLOWED, "提现单已打款，不能驳回");
            }
            if (!Integer.valueOf(Withdrawal.STATUS_PENDING).equals(withdrawal.getStatus())) {
                throw new BizException(ResultCode.STATUS_NOT_ALLOWED, "提现单状态不允许审核");
            }
            walletMapper.insertIfAbsent(withdrawal.getShopId());
            MerchantWallet wallet = walletMapper.selectForUpdate(withdrawal.getShopId());
            if (wallet == null) {
                throw new BizException(ResultCode.SYSTEM_ERROR, "钱包账户不存在");
            }
            if (nullToZero(wallet.getFrozenBalance()).compareTo(withdrawal.getAmount()) < 0) {
                throw new BizException(ResultCode.SYSTEM_ERROR, "钱包冻结余额不足");
            }
            LocalDateTime now = LocalDateTime.now();
            int changed = withdrawalMapper.markRejected(id, auditorId, now, trimmedReason);
            if (changed == 0) {
                throw new BizException(ResultCode.STATUS_NOT_ALLOWED, "提现单状态已变化");
            }
            int updated = walletMapper.rejectWithdrawal(withdrawal.getShopId(), withdrawal.getAmount());
            if (updated == 0) {
                throw new BizException(ResultCode.SYSTEM_ERROR, "提现驳回记账失败");
            }
            withdrawal.setStatus(Withdrawal.STATUS_REJECTED);
            withdrawal.setAuditTime(now);
            withdrawal.setAuditorId(auditorId);
            withdrawal.setRejectReason(trimmedReason);
            return withdrawal;
        });
        if (result == null) {
            throw new BizException(ResultCode.SYSTEM_ERROR, "提现驳回失败");
        }
        log.info("提现审核驳回 id={} shopId={} amount={}", id, result.getShopId(), result.getAmount());
        return toVO(result, shopMapper.selectById(result.getShopId()));
    }

    private Map<Long, Shop> loadShops(List<Withdrawal> withdrawals) {
        List<Long> shopIds = withdrawals.stream()
                .map(Withdrawal::getShopId)
                .filter(shopId -> shopId != null)
                .distinct()
                .collect(Collectors.toList());
        if (shopIds.isEmpty()) {
            return Map.of();
        }
        Map<Long, Shop> result = new HashMap<>();
        for (Shop shop : shopMapper.selectBatchIds(shopIds)) {
            result.put(shop.getId(), shop);
        }
        return result;
    }

    private WithdrawalVO toVO(Withdrawal withdrawal, Shop shop) {
        return new WithdrawalVO(
                withdrawal.getId(),
                withdrawal.getShopId(),
                shop == null ? "" : shop.getName(),
                withdrawal.getAmount(),
                withdrawal.getStatus(),
                format(withdrawal.getApplyTime()),
                format(withdrawal.getAuditTime()),
                withdrawal.getRejectReason());
    }

    private BigDecimal nullToZero(BigDecimal value) {
        return value == null ? BigDecimal.ZERO : value;
    }

    private String format(LocalDateTime time) {
        return time == null ? null : time.format(FORMATTER);
    }
}
