package com.flashledger.seckill;

import com.flashledger.infra.mq.OrderProducer;
import com.flashledger.infra.mq.TimeoutProducer;
import com.flashledger.order.domain.VoucherOrder;
import com.flashledger.order.dto.OrderMessage;
import com.flashledger.order.mapper.VoucherOrderMapper;
import com.flashledger.seckill.job.PendRetryJob;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 发送失败补发任务测试：真实 MySQL + Redis，生产者用 mock 控制成功/失败。
 */
@Testcontainers
@ActiveProfiles("test")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@SpringBootTest
class PendRetryJobTest {

    private static final long ORDER_ID = 900_000_000_000_000_001L;
    private static final long USER_ID = 9_999L;
    private static final String PEND_KEY = "seckill:pend:1";
    private static final String RETRY_KEY = "seckill:retry:1";
    private static final String META_KEY = "seckill:order:meta:" + ORDER_ID;
    private static final String MEMBER = USER_ID + ":" + ORDER_ID;

    @Container
    static final MySQLContainer<?> MYSQL = new MySQLContainer<>(DockerImageName.parse("mysql:8.0")).withEnv("TZ", "Asia/Shanghai")
            .withDatabaseName("flashledger")
            .withUsername("test")
            .withPassword("test")
            .withUrlParam("allowPublicKeyRetrieval", "true");

    @Container
    static final GenericContainer<?> REDIS = new GenericContainer<>(DockerImageName.parse("redis:7-alpine"))
            .withExposedPorts(6379);

    @DynamicPropertySource
    static void registerProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> MYSQL.getJdbcUrl()
                + "?useUnicode=true&characterEncoding=utf8&serverTimezone=Asia/Shanghai"
                + "&allowPublicKeyRetrieval=true&useSSL=false");
        registry.add("spring.datasource.username", MYSQL::getUsername);
        registry.add("spring.datasource.password", MYSQL::getPassword);
        registry.add("spring.data.redis.host", REDIS::getHost);
        registry.add("spring.data.redis.port", () -> REDIS.getMappedPort(6379));
    }

    @MockBean
    private OrderProducer orderProducer;
    @MockBean
    private TimeoutProducer timeoutProducer;

    @Autowired
    private PendRetryJob pendRetryJob;
    @Autowired
    private StringRedisTemplate redis;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private VoucherOrderMapper voucherOrderMapper;

    @BeforeEach
    void prepare() {
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("DELETE FROM tb_voucher_order WHERE id = ?", ORDER_ID);
        jdbc.update("UPDATE tb_seckill_voucher SET begin_time = ?, end_time = ?, "
                        + "stock = 37, init_stock = 200, sold = 163 WHERE voucher_id = 1",
                now.minusHours(1), now.plusHours(2));

        redis.delete(List.of(PEND_KEY, RETRY_KEY, META_KEY));
        when(orderProducer.send(any())).thenReturn(true);
    }

    @Test
    void sendFailureSchedulesRetry() {
        when(orderProducer.send(any())).thenReturn(false);
        injectPend(true);
        long before = System.currentTimeMillis();

        pendRetryJob.retryOnce();

        ArgumentCaptor<OrderMessage> captor = ArgumentCaptor.forClass(OrderMessage.class);
        verify(orderProducer).send(captor.capture());
        OrderMessage message = captor.getValue();
        assertEquals(ORDER_ID, message.orderId());
        assertEquals(USER_ID, message.userId());
        assertEquals(1L, message.voucherId());
        assertEquals(0, new BigDecimal("1.00").compareTo(message.amount()));

        assertNotNull(redis.opsForZSet().score(PEND_KEY, MEMBER));
        assertEquals(1, retryCount());
        assertTrue(retryNextAt() >= before + 4_000);
    }

    @Test
    void dbOrderRemovesPendWithoutSending() {
        insertOrder();
        injectPend(true);

        pendRetryJob.retryOnce();

        verify(orderProducer, never()).send(any());
        assertNull(redis.opsForZSet().score(PEND_KEY, MEMBER));
        assertNull(redis.opsForHash().get(RETRY_KEY, String.valueOf(ORDER_ID)));
    }

    @Test
    void maxRetryStopsSending() {
        injectPend(true);
        redis.opsForHash().put(RETRY_KEY, String.valueOf(ORDER_ID), "3:0");
        long before = System.currentTimeMillis();

        pendRetryJob.retryOnce();

        verify(orderProducer, never()).send(any());
        assertEquals(3, retryCount());
        assertTrue(retryNextAt() >= before + 30 * 60 * 1000L);
        assertNotNull(redis.opsForZSet().score(PEND_KEY, MEMBER));
    }

    @Test
    void missingMetaDoesNotSend() {
        injectPend(false);
        long before = System.currentTimeMillis();

        pendRetryJob.retryOnce();

        verify(orderProducer, never()).send(any());
        assertEquals(0, retryCount());
        assertTrue(retryNextAt() >= before + 30 * 60 * 1000L);
        assertNotNull(redis.opsForZSet().score(PEND_KEY, MEMBER));
    }

    private void injectPend(boolean withMeta) {
        long score = System.currentTimeMillis() - 6_000;
        redis.opsForZSet().add(PEND_KEY, MEMBER, score);
        if (withMeta) {
            redis.opsForHash().putAll(META_KEY, Map.of(
                    "userId", String.valueOf(USER_ID),
                    "voucherId", "1",
                    "amount", "1.00",
                    "createTime", String.valueOf(score)));
            redis.expire(META_KEY, Duration.ofDays(1));
        }
    }

    private void insertOrder() {
        VoucherOrder order = new VoucherOrder();
        order.setId(ORDER_ID);
        order.setUserId(USER_ID);
        order.setVoucherId(1L);
        order.setAmount(new BigDecimal("1.00"));
        order.setStatus(1);
        order.setCreateTime(LocalDateTime.now());
        voucherOrderMapper.insert(order);
    }

    private int retryCount() {
        String value = (String) redis.opsForHash().get(RETRY_KEY, String.valueOf(ORDER_ID));
        assertNotNull(value);
        return Integer.parseInt(value.split(":", 2)[0]);
    }

    private long retryNextAt() {
        String value = (String) redis.opsForHash().get(RETRY_KEY, String.valueOf(ORDER_ID));
        assertNotNull(value);
        return Long.parseLong(value.split(":", 2)[1]);
    }
}