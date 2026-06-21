package com.flashledger.reconcile.controller;

import com.flashledger.common.Result;
import com.flashledger.reconcile.domain.ReconcileSummary;
import com.flashledger.reconcile.service.ReconcileService;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 管理端手动触发对账；路径由 AdminInterceptor 做角色校验。
 */
@RestController
@RequestMapping("/api/v1/admin/reconcile")
public class ReconcileController {

    private final ReconcileService reconcileService;

    public ReconcileController(ReconcileService reconcileService) {
        this.reconcileService = reconcileService;
    }

    @PostMapping
    public Result<ReconcileSummary> run(@RequestParam(value = "voucherId", required = false) Long voucherId) {
        return Result.ok(reconcileService.reconcile(voucherId));
    }
}