package com.flashledger.refund;

import com.flashledger.infra.mq.OrderProducer;
import com.flashledger.infra.mq.TimeoutProducer;
import com.flashledger.refund.service.RefundExpireService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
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
import java.time.LocalDateTime;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 过期券自动退款集成测试：过期扫描筛选、幂等、已有退款单跳过与本地消息落库。
 */
@Testcontainers
@ActiveProfiles("test")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@SpringBootTest
class RefundExpireTest {

    @Container
    static final MySQLContainer<?> MYSQL = new MySQLContainer<>(DockerImageName.parse("mysql:8.0"))
            .withEnv("TZ", "Asia/Shanghai")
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
    private RefundExpireService refundExpireService;
    @Autowired
    private JdbcTemplate jdbc;

    @BeforeEach
    void prepare() {
        jdbc.update("DELETE FROM tb_local_message WHERE biz_type = 'REFUND'");
        jdbc.update("DELETE FROM tb_refund_order");
        jdbc.update("DELETE FROM tb_voucher_order");
        jdbc.update("DELETE FROM tb_voucher WHERE id IN (9501, 9502, 9503)");
    }

    @Test
    void expiresOrdinaryAndSeckillOrdersButSkipsOthers() {
        LocalDateTime now = LocalDateTime.now();
        insertVoucher(9501L, 0, now.minusHours(1));
        insertVoucher(9502L, 1, now.minusHours(1));
        insertVoucher(9503L, 0, now.plusHours(1));

        insertOrder(9401L, 10L, 9501L, 2, null, "EXPIRE9401");
        insertOrder(9402L, 11L, 9502L, 2, null, "EXPIRE9402");
        insertOrder(9403L, 12L, 9503L, 2, null, "EXPIRE9403");
        insertOrder(9404L, 13L, 9501L, 3, now, "EXPIRE9404");
        insertOrder(9405L, 14L, 9501L, 2, null, "EXPIRE9405");
        jdbc.update("INSERT INTO tb_refund_order "
                        + "(id, order_id, user_id, amount, status, reason, retry_count, stock_backed, "
                        + "create_time, finish_time) VALUES (6405, 9405, 14, 10.00, 2, '人工放弃', 5, 0, ?, ?)",
                now, now);
        insertOrder(9406L, 15L, 9501L, 1, null, null);
        insertOrder(9407L, 16L, 9501L, 6, null, "EXPIRE9407");

        int processed = refundExpireService.expireRefund();

        assertEquals(2, processed);
        assertEquals(5, orderStatus(9401L));
        assertEquals(5, orderStatus(9402L));
        assertEquals(1, refundCount(9401L));
        Map<String, Object> refund = jdbc.queryForMap(
                "SELECT user_id, amount, status, stock_backed FROM tb_refund_order WHERE order_id = 9401");
        assertEquals(10L, ((Number) refund.get("user_id")).longValue());
        assertEquals(0, new BigDecimal("10.00").compareTo((BigDecimal) refund.get("amount")));
        assertEquals(0, ((Number) refund.get("status")).intValue());
        assertEquals(0, ((Number) refund.get("stock_backed")).intValue());
        assertEquals(1, refundCount(9402L));
        Long refundId = jdbc.queryForObject(
                "SELECT id FROM tb_refund_order WHERE order_id = 9401", Long.class);
        assertNotNull(refundId);
        assertEquals(1, outboxCount(refundId));
        String payload = jdbc.queryForObject(
                "SELECT payload FROM tb_local_message WHERE biz_type = 'REFUND' AND biz_id = ?",
                String.class, String.valueOf(refundId));
        assertNotNull(payload);
        assertTrue(payload.contains("券已过期自动退款"));

        assertEquals(2, orderStatus(9403L));
        assertEquals(3, orderStatus(9404L));
        assertEquals(2, orderStatus(9405L));
        assertEquals(1, orderStatus(9406L));
        assertEquals(6, orderStatus(9407L));
        assertEquals(0, refundCount(9403L));
        assertEquals(0, refundCount(9404L));
        assertEquals(1, refundCount(9405L));
        assertEquals(0, refundCount(9406L));
        assertEquals(0, refundCount(9407L));

        // 再次扫描：退款中订单不再命中，不重复创建退款单或消息
        assertEquals(0, refundExpireService.expireRefund());
    }

    @Test
    void expiredPaidOrderWithExistingFailedRefundIsSkipped() {
        LocalDateTime now = LocalDateTime.now();
        insertVoucher(9501L, 0, now.minusHours(1));
        insertOrder(9411L, 20L, 9501L, 2, null, "EXPIRE9411");
        jdbc.update("INSERT INTO tb_refund_order "
                        + "(id, order_id, user_id, amount, status, reason, retry_count, stock_backed, "
                        + "create_time, finish_time) VALUES (6411, 9411, 20, 10.00, 2, '网关超时', 5, 0, ?, ?)",
                now, now);

        assertEquals(0, refundExpireService.expireRefund());
        assertEquals(2, orderStatus(9411L));
        assertEquals(1, refundCount(9411L));
    }

    private void insertVoucher(Long id, int type, LocalDateTime endTime) {
        jdbc.update("INSERT INTO tb_voucher "
                        + "(id, shop_id, title, pay_value, actual_value, type, status, stock, begin_time, end_time) "
                        + "VALUES (?, 1, ?, ?, ?, ?, 1, 10, ?, ?)",
                id, "过期测试券" + id, new BigDecimal("10.00"), new BigDecimal("10.00"), type,
                LocalDateTime.now().minusDays(1), endTime);
    }

    private void insertOrder(Long orderId, Long userId, Long voucherId, int status,
                             LocalDateTime useTime, String verifyCode) {
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("INSERT INTO tb_voucher_order "
                        + "(id, user_id, voucher_id, amount, status, verify_code, create_time, pay_time, use_time) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
                orderId, userId, voucherId, new BigDecimal("10.00"), status, verifyCode,
                now, now, useTime);
    }

    private int orderStatus(Long orderId) {
        Integer status = jdbc.queryForObject(
                "SELECT status FROM tb_voucher_order WHERE id = ?", Integer.class, orderId);
        return status == null ? -1 : status;
    }

    private int refundCount(Long orderId) {
        Integer count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM tb_refund_order WHERE order_id = ?", Integer.class, orderId);
        return count == null ? 0 : count;
    }

    private int outboxCount(Long refundId) {
        Integer count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM tb_local_message WHERE biz_type = 'REFUND' AND biz_id = ?",
                Integer.class, String.valueOf(refundId));
        return count == null ? 0 : count;
    }
}
