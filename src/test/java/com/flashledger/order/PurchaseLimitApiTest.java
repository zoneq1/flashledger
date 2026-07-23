package com.flashledger.order;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.flashledger.infra.mq.OrderProducer;
import com.flashledger.infra.mq.TimeoutProducer;
import com.flashledger.order.dto.OrderMessage;
import com.flashledger.order.listener.OrderConsumer;
import org.apache.rocketmq.common.message.MessageExt;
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

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 永久限购与普通券不限购集成测试。
 */
@Testcontainers
@ActiveProfiles("test")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class PurchaseLimitApiTest {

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
    private OrderConsumer orderConsumer;

    private final ObjectMapper objectMapper = new ObjectMapper();

    @BeforeEach
    void prepare() {
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("DELETE FROM tb_refund_order");
        jdbc.update("DELETE FROM tb_local_message");
        jdbc.update("DELETE FROM tb_voucher_order");
        jdbc.update("UPDATE tb_voucher SET begin_time = ?, end_time = ?, status = 1, type = 1 WHERE id = 1",
                now.minusHours(1), now.plusHours(2));
        jdbc.update("UPDATE tb_seckill_voucher SET begin_time = ?, end_time = ?, "
                        + "stock = 37, init_stock = 200, sold = 163 WHERE voucher_id = 1",
                now.minusHours(1), now.plusHours(2));
        jdbc.update("UPDATE tb_voucher SET stock = 100, sold = 12, status = 1, type = 0, "
                        + "begin_time = ?, end_time = ? WHERE id = 5",
                now.minusHours(1), now.plusDays(1));

        redis.delete(List.of("seckill:stock:1", "seckill:order:1",
                "seckill:pend:1", "seckill:retry:1"));
        Set<String> metas = redis.keys("seckill:order:meta:*");
        if (metas != null && !metas.isEmpty()) {
            redis.delete(metas);
        }
        redis.opsForValue().set("seckill:stock:1", "37");
        when(orderProducer.send(any())).thenReturn(true);
    }

    @Test
    void ordinaryVoucherAllowsMultipleActiveOrders() {
        Login user = login("13900000091");
        ResponseEntity<JsonNode> first = postJson(user.token(), "/api/v1/order", Map.of("voucherId", 5));
        assertEquals(HttpStatus.OK, first.getStatusCode());
        assertEquals(0, first.getBody().path("code").asInt());
        assertEquals(false, first.getBody().path("data").path("duplicated").asBoolean());
        String order1 = first.getBody().path("data").path("orderId").asText();

        ResponseEntity<JsonNode> second = postJson(user.token(), "/api/v1/order", Map.of("voucherId", 5));
        assertEquals(HttpStatus.OK, second.getStatusCode());
        assertEquals(0, second.getBody().path("code").asInt());
        assertEquals(false, second.getBody().path("data").path("duplicated").asBoolean());
        String order2 = second.getBody().path("data").path("orderId").asText();
        assertNotEquals(order1, order2);

        Integer count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM tb_voucher_order WHERE user_id = ? AND voucher_id = 5",
                Integer.class, user.userId());
        assertEquals(2, count);
        assertEquals(98, jdbc.queryForObject(
                "SELECT stock FROM tb_voucher WHERE id = 5", Integer.class));
        assertEquals(14, jdbc.queryForObject(
                "SELECT sold FROM tb_voucher WHERE id = 5", Integer.class));
    }

    @Test
    void redisHashLostStillBlockedByUniqueBuyerKey() throws Exception {
        Login user = login("13900000092");
        jdbc.update("INSERT INTO tb_voucher_order "
                        + "(id, user_id, voucher_id, buyer_key, amount, status, create_time) "
                        + "VALUES (9100, ?, 1, ?, 128.00, 4, ?)",
                user.userId(), user.userId() + ":1", LocalDateTime.now().minusMinutes(10));

        ResponseEntity<JsonNode> response = postJson(user.token(), "/api/v1/seckill/1",
                Map.of());
        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertEquals(0, response.getBody().path("code").asInt());
        String newOrderId = response.getBody().path("data").path("orderId").asText();
        assertNotEquals("9100", newOrderId);

        org.mockito.ArgumentCaptor<OrderMessage> captor =
                org.mockito.ArgumentCaptor.forClass(OrderMessage.class);
        verify(orderProducer).send(captor.capture());
        MessageExt extension = new MessageExt();
        extension.setMsgId("test-" + captor.getValue().orderId());
        extension.setBody(objectMapper.writeValueAsBytes(captor.getValue()));
        orderConsumer.consumeMessage(List.of(extension), null);

        Integer count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM tb_voucher_order WHERE user_id = ? AND voucher_id = 1",
                Integer.class, user.userId());
        assertEquals(1, count);
        assertEquals("37", redis.opsForValue().get("seckill:stock:1"));
        assertEquals("9100", redis.opsForHash().get("seckill:order:1", String.valueOf(user.userId())));
        assertEquals(0L, redis.opsForZSet().zCard("seckill:pend:1"));
        assertFalse(Boolean.TRUE.equals(redis.hasKey("seckill:order:meta:" + newOrderId)));
        assertTrue(jdbc.queryForObject(
                "SELECT COUNT(*) FROM tb_voucher_order WHERE id = ?",
                Integer.class, Long.valueOf(newOrderId)) == 0);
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

    private record Login(String token, Long userId) {
    }
}
