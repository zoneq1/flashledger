package com.flashledger.seckill.controller;

import com.flashledger.common.Result;
import com.flashledger.seckill.dto.WaitlistVO;
import com.flashledger.seckill.service.WaitlistService;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 秒杀候补接口：入队、查询状态、退出候补。
 */
@RestController
@RequestMapping("/api/v1/seckill")
public class WaitlistController {

    private final WaitlistService waitlistService;

    public WaitlistController(WaitlistService waitlistService) {
        this.waitlistService = waitlistService;
    }

    @PostMapping("/{voucherId}/waitlist")
    public Result<WaitlistVO> join(@PathVariable Long voucherId) {
        return Result.ok(waitlistService.join(voucherId));
    }

    @GetMapping("/{voucherId}/waitlist")
    public Result<WaitlistVO> status(@PathVariable Long voucherId) {
        return Result.ok(waitlistService.status(voucherId));
    }

    @DeleteMapping("/{voucherId}/waitlist")
    public Result<WaitlistVO> leave(@PathVariable Long voucherId) {
        return Result.ok(waitlistService.leave(voucherId));
    }
}
