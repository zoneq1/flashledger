package com.flashledger.settle.controller;

import com.flashledger.common.Result;
import com.flashledger.settle.dto.SettlementDailyVO;
import com.flashledger.settle.service.SettlementService;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;

/**
 * 商户日结单接口：查询与确认均仅管理员可用（角色在 Service 内校验）。
 */
@RestController
@RequestMapping("/api/v1/settlement")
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
     * 确认日结单：确认前同口径重算，一致才允许 0 草稿→1 已确认。
     */
    @PostMapping("/{id}/confirm")
    public Result<SettlementDailyVO> confirm(@PathVariable Long id) {
        return Result.ok(settlementService.confirm(id));
    }
}
