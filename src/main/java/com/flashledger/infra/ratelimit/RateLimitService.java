package com.flashledger.infra.ratelimit;

import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.UUID;

/**
 * 滑动窗口限流：用户维度为主、IP 维度为辅，一次 Lua 原子完成。
 */
@Service
public class RateLimitService {

    private static final DefaultRedisScript<Long> SCRIPT = new DefaultRedisScript<>();

    static {
        SCRIPT.setLocation(new ClassPathResource("lua/ratelimit.lua"));
        SCRIPT.setResultType(Long.class);
    }

    private final StringRedisTemplate redis;
    private final RateLimitProperties properties;

    public RateLimitService(StringRedisTemplate redis, RateLimitProperties properties) {
        this.redis = redis;
        this.properties = properties;
    }

    /**
     * @return 0 放行；1 用户超限；2 IP 超限；-1 管理端已关闭
     */
    public int acquire(Long userId, String ip, String scene) {
        long now = System.currentTimeMillis();
        String member = now + ":" + UUID.randomUUID();
        List<String> keys = List.of(
                "rl:" + scene + ":user:" + userId,
                "rl:" + scene + ":ip:" + ip,
                properties.getEnabledKey()
        );
        Long result = redis.execute(SCRIPT, keys,
                String.valueOf(now),
                String.valueOf(properties.getWindowMs()),
                String.valueOf(properties.getQpsPerUser()),
                String.valueOf(properties.getQpsPerIp()),
                member,
                properties.isEnabled() ? "1" : "0");
        return result == null ? 0 : result.intValue();
    }

    /**
     * 管理端开关；写 Redis 供多实例共享。
     */
    public void setEnabled(boolean enabled) {
        redis.opsForValue().set(properties.getEnabledKey(), enabled ? "1" : "0");
    }
}
