package com.flashledger.reconcile.controller;

import com.flashledger.common.Result;
import com.flashledger.reconcile.dto.ReconcileDiffVO;
import com.flashledger.reconcile.service.ReconcileService;
import com.flashledger.user.service.MerchantGuard;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 商户端对账差异查询：仅可查看绑定店铺券的最新快照差异。
 */
@RestController
@RequestMapping("/api/v1/merchant/reconcile")
public class MerchantReconcileController {

    private final MerchantGuard merchantGuard;
    private final ReconcileService reconcileService;

    public MerchantReconcileController(MerchantGuard merchantGuard,
                                       ReconcileService reconcileService) {
        this.merchantGuard = merchantGuard;
        this.reconcileService = reconcileService;
    }

    @GetMapping("/diff")
    public Result<ReconcileDiffVO> diff(@RequestParam("voucherId") Long voucherId) {
        Long shopId = merchantGuard.requireShopId();
        return Result.ok(reconcileService.diffForShop(voucherId, shopId));
    }
}
