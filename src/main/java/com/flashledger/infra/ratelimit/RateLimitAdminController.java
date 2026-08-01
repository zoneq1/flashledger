package com.flashledger.infra.ratelimit;

import com.flashledger.common.Result;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 限流开关管理端；路径在 Spring Security 管理员角色保护下。
 */
@RestController
@RequestMapping("/api/v1/admin/ratelimit")
public class RateLimitAdminController {

    private final RateLimitService rateLimitService;

    public RateLimitAdminController(RateLimitService rateLimitService) {
        this.rateLimitService = rateLimitService;
    }

    @PostMapping("/switch")
    public Result<Boolean> switchLimit(@RequestBody @Valid SwitchRequest request) {
        rateLimitService.setEnabled(request.enabled());
        return Result.ok(request.enabled());
    }

    /**
     * 开关请求体。
     */
    public record SwitchRequest(@NotNull(message = "enabled 不能为空") Boolean enabled) {
    }
}
