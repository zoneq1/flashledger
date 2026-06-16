package com.flashledger.infra.web;

import com.flashledger.common.BizException;
import com.flashledger.common.ResultCode;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.servlet.HandlerInterceptor;

import java.time.Duration;

/**
 * 登录拦截器：校验 Authorization token，刷新 Redis TTL，并把 userId 放入线程上下文。
 */
@Component
public class AuthInterceptor implements HandlerInterceptor {

    private static final String TOKEN_KEY_PREFIX = "login:token:";
    private static final String HEADER = "Authorization";

    private final StringRedisTemplate redis;
    private final long tokenTtlMinutes;

    public AuthInterceptor(StringRedisTemplate redis,
                           @Value("${flashledger.auth.token-ttl-minutes:30}") long tokenTtlMinutes) {
        this.redis = redis;
        this.tokenTtlMinutes = tokenTtlMinutes;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if ("OPTIONS".equalsIgnoreCase(request.getMethod())) {
            return true;
        }

        String token = request.getHeader(HEADER);
        if (!StringUtils.hasText(token)) {
            throw new BizException(ResultCode.UNAUTHORIZED);
        }
        if (token.startsWith("Bearer ")) {
            token = token.substring(7);
        }

        String key = TOKEN_KEY_PREFIX + token;
        String userId = redis.opsForValue().get(key);
        if (!StringUtils.hasText(userId)) {
            throw new BizException(ResultCode.UNAUTHORIZED);
        }

        AuthContext.setUserId(Long.valueOf(userId));
        // 滑动续期：活跃请求不断延长登录态
        redis.expire(key, Duration.ofMinutes(tokenTtlMinutes));
        return true;
    }

    @Override
    public void afterCompletion(HttpServletRequest request, HttpServletResponse response,
                                Object handler, Exception ex) {
        AuthContext.clear();
    }
}