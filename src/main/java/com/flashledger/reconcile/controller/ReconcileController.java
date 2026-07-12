package com.flashledger.reconcile.controller;

import com.flashledger.common.Result;
import com.flashledger.reconcile.domain.ReconcileSummary;
import com.flashledger.reconcile.dto.ReconcileDiffVO;
import com.flashledger.reconcile.service.ReconcileService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 管理端手动触发对账与差异明细查询；路径由 AdminInterceptor 做角色校验。
 */
@RestController
@RequestMapping("/api/v1/admin/reconcile")
public class ReconcileController {

    private final ReconcileService reconcileService;

    public ReconcileController(ReconcileService reconcileService) {
        this.reconcileService = reconcileService;
    }

    /**
     * 手动对账，路径与设计文档一致；空路径保留兼容旧调用方。
     */
    @PostMapping({"", "/run"})
    public Result<ReconcileSummary> run(@RequestParam(value = "voucherId", required = false) Long voucherId) {
        return Result.ok(reconcileService.reconcile(voucherId));
    }

    /**
     * 查询单券最近一次对账快照及差异明细。
     */
    @GetMapping("/diff")
    public Result<ReconcileDiffVO> diff(@RequestParam("voucherId") Long voucherId) {
        return Result.ok(reconcileService.diff(voucherId));
    }
}