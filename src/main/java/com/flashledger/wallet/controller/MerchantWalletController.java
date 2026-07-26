package com.flashledger.wallet.controller;

import com.flashledger.common.Result;
import com.flashledger.wallet.dto.WalletLedgerPageVO;
import com.flashledger.wallet.dto.WalletVO;
import com.flashledger.wallet.dto.WithdrawRequest;
import com.flashledger.wallet.dto.WithdrawalPageVO;
import com.flashledger.wallet.dto.WithdrawalVO;
import com.flashledger.wallet.service.MerchantWalletService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 商户钱包接口：仅启用且绑定店铺的商户可访问，由服务层 MerchantGuard 校验。
 */
@RestController
@RequestMapping("/api/v1/merchant")
public class MerchantWalletController {

    private final MerchantWalletService merchantWalletService;

    public MerchantWalletController(MerchantWalletService merchantWalletService) {
        this.merchantWalletService = merchantWalletService;
    }

    @GetMapping("/wallet")
    public Result<WalletVO> wallet() {
        return Result.ok(merchantWalletService.getWallet());
    }

    @GetMapping("/wallet/ledger")
    public Result<WalletLedgerPageVO> ledger(@RequestParam(defaultValue = "1") int page,
                                             @RequestParam(defaultValue = "20") int size) {
        return Result.ok(merchantWalletService.ledger(page, size));
    }

    @PostMapping("/withdrawal")
    public Result<WithdrawalVO> withdraw(@Valid @RequestBody WithdrawRequest request) {
        return Result.ok(merchantWalletService.applyWithdrawal(request));
    }

    @GetMapping("/withdrawal/page")
    public Result<WithdrawalPageVO> withdrawals(@RequestParam(required = false) Integer status,
                                                @RequestParam(defaultValue = "1") int page,
                                                @RequestParam(defaultValue = "20") int size) {
        return Result.ok(merchantWalletService.pageWithdrawals(status, page, size));
    }
}
