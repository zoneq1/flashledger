package com.flashledger.infra.ratelimit;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * 限流 Lua 的边界测试：用户维度、IP 维度、管理端开关。
 */
@Testcontainers
class RateLimitLuaTest {

    @Container
    static final GenericContainer<?> REDIS =
            new GenericContainer<>(DockerImageName.parse("redis:7-alpine")).withExposedPorts(6379);

    static LettuceConnectionFactory factory;
    static StringRedisTemplate redis;
    static RateLimitService service;

    @BeforeAll
    static void beforeAll() {
        factory = new LettuceConnectionFactory(REDIS.getHost(), REDIS.getMappedPort(6379));
        factory.afterPropertiesSet();
        redis = new StringRedisTemplate(factory);
        redis.afterPropertiesSet();

        RateLimitProperties properties = new RateLimitProperties();
        properties.setQpsPerUser(5);
        properties.setQpsPerIp(20);
        properties.setWindowMs(1000);
        properties.setEnabledKey("test:ratelimit:enabled");
        service = new RateLimitService(redis, properties);
    }

    @AfterAll
    static void afterAll() {
        if (factory != null) {
            factory.destroy();
        }
    }

    @BeforeEach
    void clean() {
        redis.execute((RedisCallback<Object>) connection -> {
            connection.serverCommands().flushAll();
            return null;
        });
        service.setEnabled(true);
    }

    @Test
    void userWindowRejectsSixthRequest() {
        for (int i = 0; i < 5; i++) {
            assertEquals(0, service.acquire(1L, "10.0.0.1", "test"));
        }
        assertEquals(1, service.acquire(1L, "10.0.0.1", "test"));
    }

    @Test
    void ipWindowRejectsTwentyFirstRequestFromDifferentUsers() {
        for (int i = 0; i < 20; i++) {
            assertEquals(0, service.acquire(100L + i, "10.0.0.2", "test"));
        }
        assertEquals(2, service.acquire(200L, "10.0.0.2", "test"));
    }

    @Test
    void switchOffBypassesLimit() {
        service.setEnabled(false);
        for (int i = 0; i < 30; i++) {
            assertEquals(-1, service.acquire(9L, "10.0.0.3", "test"));
        }
        service.setEnabled(true);
        assertEquals(0, service.acquire(9L, "10.0.0.3", "test"));
    }
}