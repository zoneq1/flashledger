package com.flashledger.wallet.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.flashledger.common.BizException;
import com.flashledger.common.ResultCode;
import com.flashledger.shop.domain.Shop;
import com.flashledger.shop.mapper.ShopMapper;
import com.flashledger.user.domain.User;
import com.flashledger.user.service.MerchantGuard;
import com.flashledger.wallet.domain.MerchantWallet;
import com.flashledger.wallet.domain.WalletLedger;
import com.flashledger.wallet.domain.Withdrawal;
import com.flashledger.wallet.dto.WalletLedgerPageVO;
import com.flashledger.wallet.dto.WalletLedgerVO;
import com.flashledger.wallet.dto.WalletVO;
import com.flashledger.wallet.dto.WithdrawRequest;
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
import java.util.List;

/**
 * 商户钱包服务：钱包查询、资金流水、提现申请，以及日结确认时的入账记账。
 * <p>钱包按店铺一店一账；所有余额变更在事务内锁定钱包行串行执行。</p>
 */
@Service
public class MerchantWalletService {

    private static final Logger log = LoggerFactory.getLogger(MerchantWalletService.class);

    private static final DateTimeFormatter FORMATTER =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final MerchantWalletMapper walletMapper;
    private final WalletLedgerMapper ledgerMapper;
    private final WithdrawalMapper withdrawalMapper;
    private final ShopMapper shopMapper;
    private final MerchantGuard merchantGuard;
    private final TransactionTemplate transactionTemplate;

    public MerchantWalletService(MerchantWalletMapper walletMapper,
                                 WalletLedgerMapper ledgerMapper,
                                 WithdrawalMapper withdrawalMapper,
                                 ShopMapper shopMapper,
                                 MerchantGuard merchantGuard,
                                 TransactionTemplate transactionTemplate) {
        this.walletMapper = walletMapper;
        this.ledgerMapper = ledgerMapper;
        this.withdrawalMapper = withdrawalMapper;
        this.shopMapper = shopMapper;
        this.merchantGuard = merchantGuard;
        this.transactionTemplate = transactionTemplate;
    }

    /**
     * 当前商户的钱包概览；钱包尚未开户时返回零余额。
     */
    public WalletVO getWallet() {
        User merchant = merchantGuard.requireMerchant();
        return toWalletVO(merchant.getShopId());
    }

    /**
     * 当前商户的钱包流水分页，按发生时间倒序。
     */
    public WalletLedgerPageVO ledger(int pageNo, int size) {
        User merchant = merchantGuard.requireMerchant();
        int safePage = Math.max(pageNo, 1);
        int safeSize = Math.min(Math.max(size, 1), 100);
        Page<WalletLedger> page = ledgerMapper.selectPage(new Page<>(safePage, safeSize),
                new LambdaQueryWrapper<WalletLedger>()
                        .eq(WalletLedger::getShopId, merchant.getShopId())
                        .orderByDesc(WalletLedger::getCreateTime)
                        .orderByDesc(WalletLedger::getId));
        List<WalletLedgerVO> records = new ArrayList<>(page.getRecords().size());
        for (WalletLedger ledger : page.getRecords()) {
            records.add(new WalletLedgerVO(
                    ledger.getId(),
                    ledger.getBizType(),
                    ledger.getBizId(),
                    ledger.getAmount(),
                    ledger.getBalanceAfter(),
                    ledger.getRemark(),
                    format(ledger.getCreateTime())));
        }
        return new WalletLedgerPageVO(records, page.getTotal(), safePage, safeSize);
    }

    /**
     * 当前商户的提现申请分页，可按状态过滤。
     */
    public WithdrawalPageVO pageWithdrawals(Integer status, int pageNo, int size) {
        User merchant = merchantGuard.requireMerchant();
        requireValidStatus(status);
        int safePage = Math.max(pageNo, 1);
        int safeSize = Math.min(Math.max(size, 1), 100);
        Page<Withdrawal> page = withdrawalMapper.selectPage(new Page<>(safePage, safeSize),
                new LambdaQueryWrapper<Withdrawal>()
                        .eq(Withdrawal::getShopId, merchant.getShopId())
                        .eq(status != null, Withdrawal::getStatus, status)
                        .orderByDesc(Withdrawal::getApplyTime)
                        .orderByDesc(Withdrawal::getId));
        Shop shop = shopMapper.selectById(merchant.getShopId());
        List<WithdrawalVO> records = new ArrayList<>(page.getRecords().size());
        for (Withdrawal withdrawal : page.getRecords()) {
            records.add(toWithdrawalVO(withdrawal, shop));
        }
        return new WithdrawalPageVO(records, page.getTotal(), safePage, safeSize);
    }

    /**
     * 商户申请提现：校验可用余额后把金额从可用余额转入冻结余额，生成待审核提现单。
     */
    public WithdrawalVO applyWithdrawal(WithdrawRequest request) {
        User merchant = merchantGuard.requireMerchant();
        Long shopId = merchant.getShopId();
        BigDecimal amount = request.amount();
        if (amount == null || amount.signum() <= 0 || amount.scale() > 2) {
            throw new BizException(ResultCode.PARAM_INVALID, "提现金额必须大于 0 且最多两位小数");
        }
        Withdrawal withdrawal = transactionTemplate.execute(status -> {
            walletMapper.insertIfAbsent(shopId);
            MerchantWallet wallet = walletMapper.selectForUpdate(shopId);
            if (wallet == null) {
                throw new BizException(ResultCode.SYSTEM_ERROR, "钱包账户不存在");
            }
            if (nullToZero(wallet.getAvailableBalance()).compareTo(amount) < 0) {
                throw new BizException(ResultCode.STATUS_NOT_ALLOWED, "可用余额不足");
            }
            int frozen = walletMapper.freeze(shopId, amount);
            if (frozen == 0) {
                throw new BizException(ResultCode.STATUS_NOT_ALLOWED, "可用余额不足");
            }
            Withdrawal entity = new Withdrawal();
            entity.setShopId(shopId);
            entity.setMerchantUserId(merchant.getId());
            entity.setAmount(amount);
            entity.setStatus(Withdrawal.STATUS_PENDING);
            entity.setApplyTime(LocalDateTime.now());
            withdrawalMapper.insert(entity);
            return entity;
        });
        if (withdrawal == null) {
            throw new BizException(ResultCode.SYSTEM_ERROR, "提现申请失败");
        }
        log.info("商户提现申请创建 id={} shopId={} amount={}", withdrawal.getId(), shopId, amount);
        return toWithdrawalVO(withdrawal, shopMapper.selectById(shopId));
    }

    /**
     * 日结单确认入账：在调用方事务内锁定钱包，先写唯一键流水再增加可用余额；
     * 金额为 0 时不产生钱包变动与流水。允许商户应结为负，形成负余额待后续抵扣。
     */
    public void creditSettlement(Long shopId, Long settlementId, BigDecimal merchantAmount) {
        if (merchantAmount == null || merchantAmount.signum() == 0) {
            return;
        }
        walletMapper.insertIfAbsent(shopId);
        MerchantWallet wallet = walletMapper.selectForUpdate(shopId);
        if (wallet == null) {
            throw new BizException(ResultCode.SYSTEM_ERROR, "钱包账户不存在");
        }
        BigDecimal newAvailable = nullToZero(wallet.getAvailableBalance()).add(merchantAmount);
        BigDecimal totalAfter = newAvailable.add(nullToZero(wallet.getFrozenBalance()));
        LocalDateTime now = LocalDateTime.now();
        WalletLedger ledger = new WalletLedger();
        ledger.setShopId(shopId);
        ledger.setBizType(WalletLedger.BIZ_SETTLEMENT);
        ledger.setBizId(String.valueOf(settlementId));
        ledger.setAmount(merchantAmount);
        ledger.setBalanceAfter(totalAfter);
        ledger.setRemark("日结单确认入账");
        ledger.setCreateTime(now);
        // 唯一键 uk_wallet_biz 先落流水，重复确认会在改余额前被挡住
        ledgerMapper.insert(ledger);
        int updated = walletMapper.addAvailable(shopId, merchantAmount);
        if (updated == 0) {
            throw new BizException(ResultCode.SYSTEM_ERROR, "钱包入账失败");
        }
        log.info("日结单入账 wallet shopId={} settlementId={} amount={} balanceAfter={}",
                shopId, settlementId, merchantAmount, totalAfter);
    }

    private WalletVO toWalletVO(Long shopId) {
        MerchantWallet wallet = walletMapper.selectById(shopId);
        Shop shop = shopMapper.selectById(shopId);
        BigDecimal available = wallet == null ? BigDecimal.ZERO : nullToZero(wallet.getAvailableBalance());
        BigDecimal frozen = wallet == null ? BigDecimal.ZERO : nullToZero(wallet.getFrozenBalance());
        BigDecimal withdrawn = wallet == null ? BigDecimal.ZERO : nullToZero(wallet.getTotalWithdrawn());
        return new WalletVO(
                shopId,
                shop == null ? "" : shop.getName(),
                available,
                frozen,
                withdrawn,
                available.add(frozen),
                wallet == null ? null : format(wallet.getUpdateTime()));
    }

    private WithdrawalVO toWithdrawalVO(Withdrawal withdrawal, Shop shop) {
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

    private void requireValidStatus(Integer status) {
        if (status != null && (status < 0 || status > 2)) {
            throw new BizException(ResultCode.PARAM_INVALID, "status 仅支持 0/1/2");
        }
    }

    private BigDecimal nullToZero(BigDecimal value) {
        return value == null ? BigDecimal.ZERO : value;
    }

    private String format(LocalDateTime time) {
        return time == null ? null : time.format(FORMATTER);
    }
}
