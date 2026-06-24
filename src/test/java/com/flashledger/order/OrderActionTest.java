package com.flashledger.order;

import com.fasterxml.jackson.databind.JsonNode;
import com.flashledger.infra.mq.OrderProducer;
import com.flashledger.infra.mq.TimeoutProducer;
import com.flashledger.order.service.TimeoutService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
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
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.verify;

/**
 * W2 订单动作集成测试：模拟支付、主动取消、幂等与并发裁决。
 */
@Testcontainers
@ActiveProfiles("test")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "management.prometheus.metrics.export.enabled=true")
class OrderActionTest {

    @Container
    static final MySQLContainer<?> MYSQL = new MySQLContainer<>(DockerImageName.parse("mysql:8.0"))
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
    private TestRestTemplate rest;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private StringRedisTemplate redis;
    @Autowired
    private TimeoutService timeoutService;

    @BeforeEach
    void prepare() {
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("DELETE FROM tb_voucher_order");
        jdbc.update("UPDATE tb_voucher SET begin_time = ?, end_time = ?, status = 1, type = 1 WHERE id = 1",
                now.minusHours(1), now.plusHours(2));
        jdbc.update("UPDATE tb_seckill_voucher SET begin_time = ?, end_time = ?, "
                        + "stock = 36, init_stock = 200, sold = 164 WHERE voucher_id = 1",
                now.minusHours(1), now.plusHours(2));

        redis.delete(List.of("seckill:stock:1", "seckill:order:1",
                "seckill:pend:1", "seckill:retry:1"));
        Set<String> metas = redis.keys("seckill:order:meta:*");
        if (metas != null && !metas.isEmpty()) {
            redis.delete(metas);
        }
        redis.opsForValue().set("seckill:stock:1", "36");
    }

    @Test
    void payAndCancelFlow() {
        Login alice = login("13900000021");
        Login bob = login("13900000022");

        insertOrder(9001L, alice.userId(), new BigDecimal("128.00"));
        ResponseEntity<JsonNode> paid = post(alice.token(), "/api/v1/order/9001/pay");
        assertEquals(HttpStatus.OK, paid.getStatusCode());
        assertEquals(0, paid.getBody().path("code").asInt());
        assertEquals("PAID", paid.getBody().path("data").path("status").asText());
        String verifyCode = paid.getBody().path("data").path("verifyCode").asText();
        assertTrue(verifyCode.matches("[A-Z0-9]{12}"));
        assertFalse(paid.getBody().path("data").path("payTime").asText().isBlank());

        assertEquals(2, orderStatus(9001L));
        assertEquals(verifyCode, jdbc.queryForObject(
                "SELECT verify_code FROM tb_voucher_order WHERE id = 9001", String.class));

        ResponseEntity<JsonNode> paidAgain = post(alice.token(), "/api/v1/order/9001/pay");
        assertEquals(HttpStatus.OK, paidAgain.getStatusCode());
        assertEquals(verifyCode, paidAgain.getBody().path("data").path("verifyCode").asText());

        ResponseEntity<JsonNode> cancelPaid = post(alice.token(), "/api/v1/order/9001/cancel");
        assertEquals(HttpStatus.CONFLICT, cancelPaid.getStatusCode());
        assertEquals(40903, cancelPaid.getBody().path("code").asInt());
        assertEquals(36, stock());

        ResponseEntity<JsonNode> otherPay = post(bob.token(), "/api/v1/order/9001/pay");
        assertEquals(HttpStatus.FORBIDDEN, otherPay.getStatusCode());
        assertEquals(40300, otherPay.getBody().path("code").asInt());

        ResponseEntity<JsonNode> missing = post(alice.token(), "/api/v1/order/999999/pay");
        assertEquals(HttpStatus.NOT_FOUND, missing.getStatusCode());
        assertEquals(40400, missing.getBody().path("code").asInt());
    }

    @Test
    void cancelPendingAndIdempotent() {
        Login alice = login("13900000023");
        Login bob = login("13900000024");
        insertOrder(9002L, alice.userId(), new BigDecimal("128.00"));
        redis.opsForZSet().add("seckill:pend:1", "9002", System.currentTimeMillis() - 1000);

        ResponseEntity<JsonNode> canceled = post(alice.token(), "/api/v1/order/9002/cancel");
        assertEquals(HttpStatus.OK, canceled.getStatusCode());
        assertEquals(0, canceled.getBody().path("code").asInt());
        assertEquals("CANCELLED", canceled.getBody().path("data").path("status").asText());
        assertEquals(4, orderStatus(9002L));
        assertNotNull(jdbc.queryForObject(
                "SELECT cancel_time FROM tb_voucher_order WHERE id = 9002", LocalDateTime.class));
        assertEquals(37, stock());
        assertEquals(163, sold());
        assertEquals(0L, redis.opsForZSet().zCard("seckill:pend:1"));

        ResponseEntity<JsonNode> canceledAgain = post(alice.token(), "/api/v1/order/9002/cancel");
        assertEquals(HttpStatus.OK, canceledAgain.getStatusCode());
        assertEquals(0, canceledAgain.getBody().path("code").asInt());
        assertEquals(37, stock());

        ResponseEntity<JsonNode> payCanceled = post(alice.token(), "/api/v1/order/9002/pay");
        assertEquals(HttpStatus.CONFLICT, payCanceled.getStatusCode());
        assertEquals(40903, payCanceled.getBody().path("code").asInt());

        ResponseEntity<JsonNode> otherCancel = post(bob.token(), "/api/v1/order/9002/cancel");
        assertEquals(HttpStatus.FORBIDDEN, otherCancel.getStatusCode());
        assertEquals(40300, otherCancel.getBody().path("code").asInt());
    }

    @Test
    void ordinaryVoucherOrderFlow() throws Exception {
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("UPDATE tb_voucher SET stock = 100, sold = 12, status = 1, type = 0, "
                        + "begin_time = ?, end_time = ? WHERE id = 5",
                now.minusHours(1), now.plusDays(1));

        Login alice = login("13900000031");
        ResponseEntity<JsonNode> created = postJson(alice.token(), "/api/v1/order",
                Map.of("voucherId", 5));
        assertEquals(HttpStatus.OK, created.getStatusCode());
        assertEquals(0, created.getBody().path("code").asInt());
        String orderId = created.getBody().path("data").path("orderId").asText();
        assertFalse(orderId.isBlank());
        assertFalse(created.getBody().path("data").path("duplicated").asBoolean());
        assertEquals(99, ordinaryStock(5));
        assertEquals(13, ordinarySold(5));

        verify(timeoutProducer).send(Long.valueOf(orderId));

        ResponseEntity<JsonNode> again = postJson(alice.token(), "/api/v1/order",
                Map.of("voucherId", 5));
        assertEquals(HttpStatus.OK, again.getStatusCode());
        assertEquals(orderId, again.getBody().path("data").path("orderId").asText());
        assertTrue(again.getBody().path("data").path("duplicated").asBoolean());
        assertEquals(99, ordinaryStock(5));
        assertEquals(13, ordinarySold(5));

        ResponseEntity<JsonNode> detail = rest.exchange(
                "/api/v1/order/" + orderId, HttpMethod.GET,
                new HttpEntity<>(bearer(alice.token())), JsonNode.class);
        assertEquals("PENDING", detail.getBody().path("data").path("status").asText());

        ResponseEntity<JsonNode> canceled = post(alice.token(), "/api/v1/order/" + orderId + "/cancel");
        assertEquals(HttpStatus.OK, canceled.getStatusCode());
        assertEquals("CANCELLED", canceled.getBody().path("data").path("status").asText());
        assertEquals(100, ordinaryStock(5));
        assertEquals(12, ordinarySold(5));

        // 秒杀券不能走普通下单
        ResponseEntity<JsonNode> wrongType = postJson(alice.token(), "/api/v1/order",
                Map.of("voucherId", 1));
        assertEquals(HttpStatus.CONFLICT, wrongType.getStatusCode());
        assertEquals(40903, wrongType.getBody().path("code").asInt());

        // 库存不足
        jdbc.update("UPDATE tb_voucher SET stock = 0, sold = 112 WHERE id = 5");
        Login bob = login("13900000032");
        ResponseEntity<JsonNode> soldOut = postJson(bob.token(), "/api/v1/order",
                Map.of("voucherId", 5));
        assertEquals(HttpStatus.CONFLICT, soldOut.getStatusCode());
        assertEquals(40902, soldOut.getBody().path("code").asInt());

        // 超时关单：直接调用 TimeoutService，验证普通券库存回补
        jdbc.update("UPDATE tb_voucher SET stock = 100, sold = 12 WHERE id = 5");
        ResponseEntity<JsonNode> pending = postJson(bob.token(), "/api/v1/order",
                Map.of("voucherId", 5));
        Long timeoutOrderId = Long.valueOf(pending.getBody().path("data").path("orderId").asText());
        timeoutService.cancel(timeoutOrderId);
        assertEquals(4, orderStatus(timeoutOrderId));
        assertEquals(100, ordinaryStock(5));
        assertEquals(12, ordinarySold(5));
    }

    @Test
    void refundPaidSeckillOrderAndAllowReorder() {
        Login alice = login("13900000041");
        Login bob = login("13900000042");
        insertOrder(9003L, alice.userId(), new BigDecimal("128.00"));
        markPaid(9003L);
        redis.opsForHash().put("seckill:order:1", String.valueOf(alice.userId()), "9003");
        redis.opsForHash().put("seckill:order:meta:9003", "userId", String.valueOf(alice.userId()));

        ResponseEntity<JsonNode> refund = post(alice.token(), "/api/v1/order/9003/refund");
        assertEquals(HttpStatus.OK, refund.getStatusCode());
        assertEquals(0, refund.getBody().path("code").asInt());
        assertEquals("REFUNDED", refund.getBody().path("data").path("status").asText());
        assertEquals(6, orderStatus(9003L));
        assertNotNull(jdbc.queryForObject(
                "SELECT refund_time FROM tb_voucher_order WHERE id = 9003", LocalDateTime.class));
        assertNull(jdbc.queryForObject(
                "SELECT active_key FROM tb_voucher_order WHERE id = 9003", String.class));
        assertEquals(37, stock());
        assertEquals(163, sold());
        assertFalse(redis.opsForHash().hasKey("seckill:order:1", String.valueOf(alice.userId())));

        ResponseEntity<JsonNode> again = post(alice.token(), "/api/v1/order/9003/refund");
        assertEquals(HttpStatus.OK, again.getStatusCode());
        assertEquals("REFUNDED", again.getBody().path("data").path("status").asText());
        assertEquals(37, stock());
        assertEquals(163, sold());

        ResponseEntity<JsonNode> other = post(bob.token(), "/api/v1/order/9003/refund");
        assertEquals(HttpStatus.FORBIDDEN, other.getStatusCode());
        assertEquals(40300, other.getBody().path("code").asInt());

        ResponseEntity<JsonNode> reorder = post(alice.token(), "/api/v1/seckill/1");
        assertEquals(HttpStatus.OK, reorder.getStatusCode());
        assertEquals(0, reorder.getBody().path("code").asInt());
        assertNotEquals("9003", reorder.getBody().path("data").path("orderId").asText());
        assertEquals(36, stock());
    }

    @Test
    void refundPaidOrdinaryOrderAndAllowReorder() {
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("UPDATE tb_voucher SET stock = 100, sold = 12, status = 1, type = 0, "
                        + "begin_time = ?, end_time = ? WHERE id = 5",
                now.minusHours(1), now.plusDays(1));

        Login alice = login("13900000043");
        ResponseEntity<JsonNode> created = postJson(alice.token(), "/api/v1/order",
                Map.of("voucherId", 5));
        String orderId = created.getBody().path("data").path("orderId").asText();
        post(alice.token(), "/api/v1/order/" + orderId + "/pay");

        ResponseEntity<JsonNode> refund = post(alice.token(), "/api/v1/order/" + orderId + "/refund");
        assertEquals(HttpStatus.OK, refund.getStatusCode());
        assertEquals("REFUNDED", refund.getBody().path("data").path("status").asText());
        assertEquals(6, orderStatus(Long.valueOf(orderId)));
        assertEquals(100, ordinaryStock(5));
        assertEquals(12, ordinarySold(5));

        ResponseEntity<JsonNode> reorder = postJson(alice.token(), "/api/v1/order",
                Map.of("voucherId", 5));
        assertEquals(HttpStatus.OK, reorder.getStatusCode());
        assertNotEquals(orderId, reorder.getBody().path("data").path("orderId").asText());
        assertEquals(99, ordinaryStock(5));
        assertEquals(13, ordinarySold(5));

        // 未支付订单不能退款
        insertOrder(9004L, alice.userId(), new BigDecimal("128.00"));
        ResponseEntity<JsonNode> pending = post(alice.token(), "/api/v1/order/9004/refund");
        assertEquals(HttpStatus.CONFLICT, pending.getStatusCode());
        assertEquals(40903, pending.getBody().path("code").asInt());
    }

    private HttpHeaders bearer(String token) {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(token);
        return headers;
    }

    private ResponseEntity<JsonNode> postJson(String token, String path, Object body) {
        HttpHeaders headers = bearer(token);
        headers.setContentType(org.springframework.http.MediaType.APPLICATION_JSON);
        return rest.exchange(path, HttpMethod.POST, new HttpEntity<>(body, headers), JsonNode.class);
    }

    private int ordinaryStock(long voucherId) {
        Integer value = jdbc.queryForObject(
                "SELECT stock FROM tb_voucher WHERE id = ?", Integer.class, voucherId);
        return value == null ? -1 : value;
    }

    private int ordinarySold(long voucherId) {
        Integer value = jdbc.queryForObject(
                "SELECT sold FROM tb_voucher WHERE id = ?", Integer.class, voucherId);
        return value == null ? -1 : value;
    }

    private void markPaid(Long orderId) {
        jdbc.update("UPDATE tb_voucher_order SET status = 2, pay_time = ?, verify_code = ? "
                        + "WHERE id = ?",
                LocalDateTime.now(), "TEST" + orderId, orderId);
    }

    private void insertOrder(Long orderId, Long userId, BigDecimal amount) {
        jdbc.update("INSERT INTO tb_voucher_order "
                        + "(id, user_id, voucher_id, amount, status, create_time) "
                        + "VALUES (?, ?, 1, ?, 1, ?)",
                orderId, userId, amount, LocalDateTime.now());
    }

    private int orderStatus(Long orderId) {
        Integer status = jdbc.queryForObject(
                "SELECT status FROM tb_voucher_order WHERE id = ?", Integer.class, orderId);
        return status == null ? -1 : status;
    }

    private int stock() {
        String value = redis.opsForValue().get("seckill:stock:1");
        return value == null ? -1 : Integer.parseInt(value);
    }

    private int sold() {
        Integer value = jdbc.queryForObject(
                "SELECT sold FROM tb_seckill_voucher WHERE voucher_id = 1", Integer.class);
        return value == null ? -1 : value;
    }

    private ResponseEntity<JsonNode> post(String token, String path) {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(token);
        return rest.exchange(path, HttpMethod.POST, new HttpEntity<>(headers), JsonNode.class);
    }

    private Login login(String phone) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(org.springframework.http.MediaType.APPLICATION_JSON);
        HttpEntity<Map<String, String>> request = new HttpEntity<>(
                Map.of("phone", phone, "code", "123456"), headers);
        ResponseEntity<JsonNode> response = rest.postForEntity(
                "/api/v1/auth/login", request, JsonNode.class);
        assertEquals(HttpStatus.OK, response.getStatusCode());
        String token = response.getBody().path("data").path("token").asText();
        Long userId = response.getBody().path("data").path("user").path("id").asLong();
        assertNotNull(token);
        return new Login(token, userId);
    }

    private record Login(String token, Long userId) {
    }
}