package com.flashledger.seckill;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.connection.RedisConnection;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * 秒杀 Lua 脚本单测：真实 Redis 容器，覆盖成功、重复、售罄、库存未初始化。
 */
@Testcontainers
class SeckillLuaTest {

    @Container
    static final GenericContainer<?> REDIS = new GenericContainer<>(DockerImageName.parse("redis:7-alpine"))
            .withExposedPorts(6379);

    private static LettuceConnectionFactory factory;
    private static StringRedisTemplate redis;
    private static DefaultRedisScript<List> script;

    @BeforeAll
    static void beforeAll() {
        factory = new LettuceConnectionFactory(REDIS.getHost(), REDIS.getMappedPort(6379));
        factory.afterPropertiesSet();
        redis = new StringRedisTemplate(factory);
        redis.afterPropertiesSet();

        script = new DefaultRedisScript<>();
        script.setLocation(new ClassPathResource("lua/seckill.lua"));
        script.setResultType(List.class);
    }

    @AfterAll
    static void afterAll() {
        if (factory != null) {
            factory.destroy();
        }
    }

    @BeforeEach
    void clean() {
        try (RedisConnection connection = redis.getConnectionFactory().getConnection()) {
            connection.serverCommands().flushAll();
        }
    }

    @Test
    void deductsStockAndWritesOrderLedger() {
        redis.opsForValue().set("seckill:stock:1", "2");

        List<?> result = execute("100", "9001");

        assertEquals(0, code(result));
        assertEquals("9001", text(result.get(1)));
        assertEquals("1", redis.opsForValue().get("seckill:stock:1"));
        assertEquals("9001", redis.opsForHash().get("seckill:order:1", "100"));
        assertEquals(1L, redis.opsForZSet().zCard("seckill:pend:1"));
        assertEquals("100", redis.opsForHash().get("seckill:order:meta:9001", "userId"));
        assertEquals("9.90", redis.opsForHash().get("seckill:order:meta:9001", "amount"));
    }

    @Test
    void duplicateUserGetsOriginalOrderWithoutSecondDeduction() {
        redis.opsForValue().set("seckill:stock:1", "2");

        List<?> first = execute("100", "9001");
        List<?> second = execute("100", "9002");

        assertEquals(0, code(first));
        assertEquals(-2, code(second));
        assertEquals("9001", text(second.get(1)));
        assertEquals("1", redis.opsForValue().get("seckill:stock:1"));
        assertEquals(1L, redis.opsForHash().size("seckill:order:1"));
    }

    @Test
    void soldOutReturnsMinusOne() {
        redis.opsForValue().set("seckill:stock:1", "0");

        List<?> result = execute("100", "9001");

        assertEquals(-1, code(result));
        assertEquals(0L, redis.opsForHash().size("seckill:order:1"));
    }

    @Test
    void missingStockKeyReturnsMinusThree() {
        List<?> result = execute("100", "9001");

        assertEquals(-3, code(result));
        assertEquals(0L, redis.opsForHash().size("seckill:order:1"));
    }

    private List<?> execute(String userId, String orderId) {
        return redis.execute(
                script,
                List.of(
                        "seckill:stock:1",
                        "seckill:order:1",
                        "seckill:pend:1",
                        "seckill:order:meta:" + orderId),
                userId,
                orderId,
                String.valueOf(System.currentTimeMillis()),
                "1",
                "9.90",
                "3600");
    }

    private int code(List<?> result) {
        return ((Number) result.get(0)).intValue();
    }

    private String text(Object value) {
        return String.valueOf(value);
    }
}