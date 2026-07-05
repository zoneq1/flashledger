package com.flashledger.seckill.controller;

import com.flashledger.common.Result;
import com.flashledger.infra.ratelimit.RateLimit;
import com.flashledger.infra.web.AuthContext;
import com.flashledger.seckill.dto.SeckillResponse;
import com.flashledger.seckill.service.SeckillService;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 秒杀接口。
 */
@RestController
@RequestMapping("/api/v1/seckill")
public class SeckillController {

    private final SeckillService seckillService;

    public SeckillController(SeckillService seckillService) {
        this.seckillService = seckillService;
    }

    @RateLimit(scene = "seckill")
    @PostMapping("/{voucherId}")
    public Result<SeckillResponse> seckill(@PathVariable Long voucherId) {
        return Result.ok(seckillService.seckill(voucherId, AuthContext.getUserId()));
    }
}