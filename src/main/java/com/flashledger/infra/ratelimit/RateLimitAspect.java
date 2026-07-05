package com.flashledger.infra.ratelimit;

import com.flashledger.common.BizException;
import com.flashledger.common.ResultCode;
import com.flashledger.infra.metrics.OrderMetrics;
import com.flashledger.infra.web.AuthContext;
import jakarta.servlet.http.HttpServletRequest;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/**
 * 秒杀限流切面：在控制器方法执行前扣滑动窗口。
 * <p>登录拦截器先执行，因此这里可以拿到 AuthContext 中的 userId。</p>
 */
@Aspect
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
public class RateLimitAspect {

    private final RateLimitService rateLimitService;
    private final RateLimitProperties properties;
    private final OrderMetrics metrics;

    public RateLimitAspect(RateLimitService rateLimitService,
                           RateLimitProperties properties,
                           OrderMetrics metrics) {
        this.rateLimitService = rateLimitService;
        this.properties = properties;
        this.metrics = metrics;
    }

    @Around("@annotation(rateLimit)")
    public Object around(ProceedingJoinPoint joinPoint, RateLimit rateLimit) throws Throwable {
        if (!properties.isEnabled()) {
            return joinPoint.proceed();
        }
        Long userId = AuthContext.getUserId();
        if (userId == null) {
            throw new BizException(ResultCode.UNAUTHORIZED);
        }
        int decision = rateLimitService.acquire(userId, resolveIp(), rateLimit.scene());
        if (decision == 1) {
            metrics.rateLimitRejected("user");
            metrics.rateLimitRequest("rejected");
            throw new BizException(ResultCode.RATE_LIMITED, "请求过于频繁，请稍后再试");
        }
        if (decision == 2) {
            metrics.rateLimitRejected("ip");
            metrics.rateLimitRequest("rejected");
            throw new BizException(ResultCode.RATE_LIMITED, "当前网络请求过于频繁，请稍后再试");
        }
        if (decision == 0) {
            metrics.rateLimitRequest("allowed");
        }
        return joinPoint.proceed();
    }

    private String resolveIp() {
        ServletRequestAttributes attributes =
                (ServletRequestAttributes) RequestContextHolder.getRequestAttributes();
        if (attributes == null) {
            return "unknown";
        }
        HttpServletRequest request = attributes.getRequest();
        String forwarded = request.getHeader("X-Forwarded-For");
        if (forwarded != null && !forwarded.isBlank()) {
            String first = forwarded.split(",")[0].trim();
            if (!first.isEmpty()) {
                return first;
            }
        }
        return request.getRemoteAddr();
    }
}
