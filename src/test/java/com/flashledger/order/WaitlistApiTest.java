package com.flashledger.order;

import com.fasterxml.jackson.databind.JsonNode;
import com.flashledger.infra.mq.OrderProducer;
import com.flashledger.infra.mq.TimeoutProducer;
import com.flashledger.order.dto.OrderMessage;
import com.flashledger.order.service.TimeoutService;
import com.flashledger.refund.dto.RefundMessage;
import com.flashledger.refund.service.RefundExecuteService;
import com.flashledger.seckill.service.WaitlistService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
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
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 秒杀候补队列集成测试：入队校验、排队名次、退出/重建、超时与退款递补、过期清理。
 */
@Testcontainers
@ActiveProfiles("test")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class WaitlistApiTest {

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
    private TestRestTemplate rest;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private StringRedisTemplate redis;
    @Autowired
    private TimeoutService timeoutService;
    @Autowired
    private RefundExecuteService refundExecuteService;
    @Autowired
    private WaitlistService waitlistService;

    @BeforeEach
    void prepare() {
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("DELETE FROM tb_voucher_waitlist");
        jdbc.update("DELETE FROM tb_refund_order");
        jdbc.update("DELETE FROM tb_local_message");
        jdbc.update("DELETE FROM tb_voucher_order");
        jdbc.update("UPDATE tb_voucher SET begin_time = ?, end_time = ?, status = 1, type = 1 WHERE id = 1",
                now.minusHours(1), now.plusHours(2));
        jdbc.update("UPDATE tb_seckill_voucher SET begin_time = ?, end_time = ?, "
                        + "stock = 163, init_stock = 200, sold = 37 WHERE voucher_id = 1",
                now.minusHours(1), now.plusHours(2));
        jdbc.update("UPDATE tb_voucher SET stock = 100, sold = 12, status = 1, type = 0, "
                        + "begin_time = ?, end_time = ? WHERE id = 5",
                now.minusHours(1), now.plusDays(1));

        redis.delete(List.of("seckill:stock:1", "seckill:order:1", "seckill:pend:1",
                "seckill:retry:1", "seckill:wait:1", "lock:waitlist:1"));
        Set<String> metas = redis.keys("seckill:order:meta:*");
        if (metas != null && !metas.isEmpty()) {
            redis.delete(metas);
        }
        when(orderProducer.send(any())).thenReturn(true);
        when(timeoutProducer.send(any())).thenReturn(true);
    }

    @Test
    void joinRequiresSoldOutAndNormalUserAndNotPurchased() {
        redis.opsForValue().set("seckill:stock:1", "5");
        Login user = login("13900000101");
        ResponseEntity<JsonNode> hasStock = postJson(user.token(), "/api/v1/seckill/1/waitlist", Map.of());
        assertEquals(40903, hasStock.getBody().path("code").asInt());

        redis.opsForValue().set("seckill:stock:1", "0");
        Login admin = login("13900000000");
        ResponseEntity<JsonNode> adminResponse = postJson(admin.token(), "/api/v1/seckill/1/waitlist", Map.of());
        assertEquals(40300, adminResponse.getBody().path("code").asInt());

        Login merchant = login("13700000000");
        ResponseEntity<JsonNode> merchantResponse = postJson(merchant.token(), "/api/v1/seckill/1/waitlist", Map.of());
        assertEquals(40300, merchantResponse.getBody().path("code").asInt());

        ResponseEntity<JsonNode> anonymous = rest.exchange("/api/v1/seckill/1/waitlist", HttpMethod.POST,
                new HttpEntity<>(Map.of()), JsonNode.class);
        assertEquals(40100, anonymous.getBody().path("code").asInt());

        jdbc.update("INSERT INTO tb_voucher_order "
                        + "(id, user_id, voucher_id, buyer_key, amount, status, create_time) "
                        + "VALUES (9201, ?, 1, ?, 128.00, 4, ?)",
                user.userId(), user.userId() + ":1", LocalDateTime.now().minusMinutes(10));
        ResponseEntity<JsonNode> bought = postJson(user.token(), "/api/v1/seckill/1/waitlist", Map.of());
        assertEquals(40903, bought.getBody().path("code").asInt());

        jdbc.update("UPDATE tb_voucher SET end_time = ? WHERE id = 1", LocalDateTime.now().minusMinutes(1));
        Login other = login("13900000102");
        ResponseEntity<JsonNode> ended = postJson(other.token(), "/api/v1/seckill/1/waitlist", Map.of());
        assertEquals(40902, ended.getBody().path("code").asInt());

        Login ordinaryUser = login("13900000103");
        ResponseEntity<JsonNode> ordinary = postJson(ordinaryUser.token(), "/api/v1/seckill/5/waitlist", Map.of());
        assertEquals(40400, ordinary.getBody().path("code").asInt());
    }

    @Test
    void queuePositionLeaveRejoinAndQueueRebuild() {
        redis.opsForValue().set("seckill:stock:1", "0");
        Login alice = login("13900000111");
        Login bob = login("13900000112");

        ResponseEntity<JsonNode> joinedA = postJson(alice.token(), "/api/v1/seckill/1/waitlist", Map.of());
        assertEquals(HttpStatus.OK, joinedA.getStatusCode());
        assertEquals("WAITING", joinedA.getBody().path("data").path("state").asText());
        assertEquals(1, joinedA.getBody().path("data").path("position").asLong());
        assertEquals(1, joinedA.getBody().path("data").path("waitingCount").asLong());

        ResponseEntity<JsonNode> againA = postJson(alice.token(), "/api/v1/seckill/1/waitlist", Map.of());
        assertEquals(1, againA.getBody().path("data").path("position").asLong());
        assertEquals(1, againA.getBody().path("data").path("waitingCount").asLong());
        assertEquals(1, jdbc.queryForObject(
                "SELECT COUNT(*) FROM tb_voucher_waitlist WHERE voucher_id = 1", Integer.class));

        ResponseEntity<JsonNode> joinedB = postJson(bob.token(), "/api/v1/seckill/1/waitlist", Map.of());
        assertEquals(2, joinedB.getBody().path("data").path("position").asLong());
        assertEquals(2, joinedB.getBody().path("data").path("waitingCount").asLong());

        ResponseEntity<JsonNode> leftA = deleteJson(alice.token(), "/api/v1/seckill/1/waitlist");
        assertEquals("CANCELLED", leftA.getBody().path("data").path("state").asText());
        assertEquals(1, leftA.getBody().path("data").path("waitingCount").asLong());

        ResponseEntity<JsonNode> statusB = getJson(bob.token(), "/api/v1/seckill/1/waitlist");
        assertEquals("WAITING", statusB.getBody().path("data").path("state").asText());
        assertEquals(1, statusB.getBody().path("data").path("position").asLong());

        ResponseEntity<JsonNode> leftB = deleteJson(bob.token(), "/api/v1/seckill/1/waitlist");
        assertEquals("CANCELLED", leftB.getBody().path("data").path("state").asText());
        assertEquals(0, jdbc.queryForObject(
                "SELECT COUNT(*) FROM tb_voucher_waitlist WHERE status = 0", Integer.class));

        ResponseEntity<JsonNode> rejoinA = postJson(alice.token(), "/api/v1/seckill/1/waitlist", Map.of());
        assertEquals("WAITING", rejoinA.getBody().path("data").path("state").asText());
        assertEquals(1, rejoinA.getBody().path("data").path("position").asLong());

        redis.delete("seckill:wait:1");
        ResponseEntity<JsonNode> rebuilt = getJson(alice.token(), "/api/v1/seckill/1/waitlist");
        assertEquals("WAITING", rebuilt.getBody().path("data").path("state").asText());
        assertEquals(1, rebuilt.getBody().path("data").path("position").asLong());
        assertEquals(1, rebuilt.getBody().path("data").path("waitingCount").asLong());
    }

    @Test
    void timeoutCancelTriggersPromotionAndMqOrder() {
        redis.opsForValue().set("seckill:stock:1", "1");
        Login alice = login("13900000121");
        Login bob = login("13900000122");
        Login carol = login("13900000123");

        ResponseEntity<JsonNode> seckill = postJson(alice.token(), "/api/v1/seckill/1", Map.of());
        assertEquals(0, seckill.getBody().path("code").asInt());
        String aliceOrderId = seckill.getBody().path("data").path("orderId").asText();
        assertEquals("0", redis.opsForValue().get("seckill:stock:1"));
        jdbc.update("INSERT INTO tb_voucher_order "
                        + "(id, user_id, voucher_id, buyer_key, amount, status, create_time) "
                        + "VALUES (?, ?, 1, ?, 128.00, 1, ?)",
                Long.valueOf(aliceOrderId), alice.userId(), alice.userId() + ":1", LocalDateTime.now());

        ResponseEntity<JsonNode> joinedB = postJson(bob.token(), "/api/v1/seckill/1/waitlist", Map.of());
        assertEquals(1, joinedB.getBody().path("data").path("position").asLong());
        ResponseEntity<JsonNode> joinedC = postJson(carol.token(), "/api/v1/seckill/1/waitlist", Map.of());
        assertEquals(2, joinedC.getBody().path("data").path("position").asLong());

        clearInvocations(orderProducer);
        TimeoutService.CancelOutcome outcome = timeoutService.cancel(Long.valueOf(aliceOrderId));
        assertEquals(TimeoutService.CancelOutcome.CANCELED, outcome);
        assertEquals(4, jdbc.queryForObject(
                "SELECT status FROM tb_voucher_order WHERE id = ?", Integer.class,
                Long.valueOf(aliceOrderId)));

        ArgumentCaptor<OrderMessage> captor = ArgumentCaptor.forClass(OrderMessage.class);
        verify(orderProducer).send(captor.capture());
        OrderMessage promoted = captor.getValue();
        assertEquals(bob.userId(), promoted.userId());

        ResponseEntity<JsonNode> statusB = getJson(bob.token(), "/api/v1/seckill/1/waitlist");
        assertEquals("CONVERTED", statusB.getBody().path("data").path("state").asText());
        assertEquals(String.valueOf(promoted.orderId()),
                statusB.getBody().path("data").path("orderId").asText());
        assertEquals(1, jdbc.queryForObject(
                "SELECT status FROM tb_voucher_waitlist WHERE voucher_id = 1 AND user_id = ?",
                Integer.class, bob.userId()));
        assertEquals(String.valueOf(promoted.orderId()), jdbc.queryForObject(
                "SELECT CAST(order_id AS CHAR) FROM tb_voucher_waitlist WHERE voucher_id = 1 AND user_id = ?",
                String.class, bob.userId()));
        assertEquals("0", redis.opsForValue().get("seckill:stock:1"));

        ResponseEntity<JsonNode> statusC = getJson(carol.token(), "/api/v1/seckill/1/waitlist");
        assertEquals("WAITING", statusC.getBody().path("data").path("state").asText());
        assertEquals(1, statusC.getBody().path("data").path("position").asLong());

        ResponseEntity<JsonNode> leaveB = deleteJson(bob.token(), "/api/v1/seckill/1/waitlist");
        assertEquals("CONVERTED", leaveB.getBody().path("data").path("state").asText());
        assertEquals(String.valueOf(promoted.orderId()), leaveB.getBody().path("data").path("orderId").asText());
        assertNotEquals(promoted.orderId(), Long.valueOf(aliceOrderId));
    }

    @Test
    void refundReleaseTriggersPromotion() {
        redis.opsForValue().set("seckill:stock:1", "0");
        Login alice = login("13900000131");
        Login bob = login("13900000132");
        jdbc.update("INSERT INTO tb_voucher_order "
                        + "(id, user_id, voucher_id, buyer_key, amount, status, create_time, pay_time) "
                        + "VALUES (9301, ?, 1, ?, 128.00, 2, ?, ?)",
                alice.userId(), alice.userId() + ":1",
                LocalDateTime.now().minusMinutes(10), LocalDateTime.now().minusMinutes(5));

        ResponseEntity<JsonNode> joinedB = postJson(bob.token(), "/api/v1/seckill/1/waitlist", Map.of());
        assertEquals("WAITING", joinedB.getBody().path("data").path("state").asText());

        ResponseEntity<JsonNode> refund = postJson(alice.token(), "/api/v1/order/9301/refund",
                Map.of("reason", "测试退款递补"));
        assertEquals(0, refund.getBody().path("code").asInt());
        long refundId = refund.getBody().path("data").path("refundId").asLong();

        clearInvocations(orderProducer);
        refundExecuteService.execute(new RefundMessage(refundId, 9301L, alice.userId(), 1L,
                new BigDecimal("128.00"), "测试退款递补"));

        ArgumentCaptor<OrderMessage> captor = ArgumentCaptor.forClass(OrderMessage.class);
        verify(orderProducer).send(captor.capture());
        OrderMessage promoted = captor.getValue();
        assertEquals(bob.userId(), promoted.userId());
        assertEquals(6, jdbc.queryForObject(
                "SELECT status FROM tb_voucher_order WHERE id = 9301", Integer.class));
        ResponseEntity<JsonNode> statusB = getJson(bob.token(), "/api/v1/seckill/1/waitlist");
        assertEquals("CONVERTED", statusB.getBody().path("data").path("state").asText());
        assertEquals(String.valueOf(promoted.orderId()),
                statusB.getBody().path("data").path("orderId").asText());
        assertEquals("0", redis.opsForValue().get("seckill:stock:1"));
    }

    @Test
    void expiredVoucherExpiresWaitlist() {
        redis.opsForValue().set("seckill:stock:1", "0");
        Login alice = login("13900000141");
        ResponseEntity<JsonNode> joined = postJson(alice.token(), "/api/v1/seckill/1/waitlist", Map.of());
        assertEquals("WAITING", joined.getBody().path("data").path("state").asText());

        jdbc.update("UPDATE tb_voucher SET end_time = ? WHERE id = 1",
                LocalDateTime.now().minusMinutes(1));
        redis.opsForValue().set("seckill:stock:1", "1");
        assertEquals(0, waitlistService.promote(1L));
        assertEquals(3, jdbc.queryForObject(
                "SELECT status FROM tb_voucher_waitlist WHERE voucher_id = 1 AND user_id = ?",
                Integer.class, alice.userId()));
        ResponseEntity<JsonNode> status = getJson(alice.token(), "/api/v1/seckill/1/waitlist");
        assertEquals("EXPIRED", status.getBody().path("data").path("state").asText());
        assertEquals(0L, redis.opsForZSet().zCard("seckill:wait:1"));
    }

    private Login login(String phone) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        HttpEntity<Map<String, String>> request = new HttpEntity<>(
                Map.of("phone", phone, "code", "123456"), headers);
        ResponseEntity<JsonNode> response = rest.postForEntity(
                "/api/v1/auth/login", request, JsonNode.class);
        assertEquals(HttpStatus.OK, response.getStatusCode());
        String token = response.getBody().path("data").path("token").asText();
        Long userId = response.getBody().path("data").path("user").path("id").asLong();
        return new Login(token, userId);
    }

    private ResponseEntity<JsonNode> postJson(String token, String path, Map<String, Object> body) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.setBearerAuth(token);
        return rest.exchange(path, HttpMethod.POST,
                new HttpEntity<>(body, headers), JsonNode.class);
    }

    private ResponseEntity<JsonNode> getJson(String token, String path) {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(token);
        return rest.exchange(path, HttpMethod.GET,
                new HttpEntity<>(headers), JsonNode.class);
    }

    private ResponseEntity<JsonNode> deleteJson(String token, String path) {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(token);
        return rest.exchange(path, HttpMethod.DELETE,
                new HttpEntity<>(headers), JsonNode.class);
    }

    private record Login(String token, Long userId) {
    }
}
