package com.flashledger.settle.controller;

import com.flashledger.common.Result;
import com.flashledger.settle.dto.OrderFlowPageVO;
import com.flashledger.settle.dto.SettlementDailyVO;
import com.flashledger.settle.service.SettlementService;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;

/**
 * 商户日结单与流水接口：查询管理员或绑定商户可用，确认仅管理员。
 * <p>方法级规则由 Spring Security 校验，Service 内仍保留角色与店铺归属校验。</p>
 */
@RestController
@RequestMapping("/api/v1/settlement")
@PreAuthorize("hasAnyRole('ADMIN', 'MERCHANT')")
public class SettlementController {

    private final SettlementService settlementService;

    public SettlementController(SettlementService settlementService) {
        this.settlementService = settlementService;
    }

    /**
     * 查询日结单，date 格式 yyyy-MM-dd。
     */
    @GetMapping("/daily")
    public Result<SettlementDailyVO> daily(
            @RequestParam Long shopId,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date) {
        return Result.ok(settlementService.getDaily(shopId, date));
    }

    /**
     * 商户流水分页：date 可选，按订单下单时间自然日筛选，date 格式 yyyy-MM-dd。
     */
    @GetMapping("/orders")
    public Result<OrderFlowPageVO> orders(
            @RequestParam Long shopId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date,
            @RequestParam(required = false) Integer status,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return Result.ok(settlementService.orders(shopId, date, status, page, size));
    }

    /**
     * 确认日结单：确认前同口径重算，一致才允许 0 草稿→1 已确认。
     */
    @PostMapping("/{id}/confirm")
    @PreAuthorize("hasRole('ADMIN')")
    public Result<SettlementDailyVO> confirm(@PathVariable Long id) {
        return Result.ok(settlementService.confirm(id));
    }
}
