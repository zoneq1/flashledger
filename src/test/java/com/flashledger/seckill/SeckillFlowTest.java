package com.flashledger.seckill;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.flashledger.infra.mq.OrderProducer;
import com.flashledger.infra.mq.TimeoutProducer;
import com.flashledger.order.dto.OrderMessage;
import com.flashledger.order.listener.OrderConsumer;
import org.apache.rocketmq.client.consumer.listener.ConsumeConcurrentlyStatus;
import org.apache.rocketmq.common.message.MessageExt;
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

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * W2 秒杀主链路集成测试：真实 MySQL + Redis，MQ 生产者用 mock，消费端同步落库。
 */
@Testcontainers
@ActiveProfiles("test")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "management.prometheus.metrics.export.enabled=true")
class SeckillFlowTest {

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
    private TestRestTemplate rest;
    @Autowired
    private StringRedisTemplate redis;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private OrderConsumer orderConsumer;
    @Autowired
    private ObjectMapper objectMapper;

    @BeforeEach
    void prepare() {
        // 测试容器 MySQL 默认 UTC，这里用 Java 本地时间写入，避免与应用时区不一致
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("DELETE FROM tb_voucher_order");
        jdbc.update("UPDATE tb_voucher SET begin_time = ?, end_time = ?, status = 1, type = 1 WHERE id = 1",
                now.minusHours(1), now.plusHours(2));
        jdbc.update("UPDATE tb_seckill_voucher SET begin_time = ?, end_time = ?, "
                        + "stock = 37, init_stock = 200, sold = 163 WHERE voucher_id = 1",
                now.minusHours(1), now.plusHours(2));

        redis.delete(List.of("seckill:stock:1", "seckill:order:1",
                "seckill:pend:1", "seckill:retry:1"));
        Set<String> metas = redis.keys("seckill:order:meta:*");
        if (metas != null && !metas.isEmpty()) {
            redis.delete(metas);
        }
        Set<String> incrs = redis.keys("id:incr:*");
        if (incrs != null && !incrs.isEmpty()) {
            redis.delete(incrs);
        }
        redis.opsForValue().set("seckill:stock:1", "37");
        when(orderProducer.send(any())).thenReturn(true);
    }

    @Test
    void seckillFlow() throws Exception {
        String token1 = login("13900000001");
        String token2 = login("13900000002");

        JsonNode first = seckill(token1, 1);
        assertEquals(0, first.path("code").asInt());
        String orderId1 = first.path("data").path("orderId").asText();
        assertFalse(orderId1.isBlank());
        assertFalse(first.path("data").path("duplicated").asBoolean());
        assertEquals(36, stock());
        assertEquals(1L, redis.opsForHash().size("seckill:order:1"));

        JsonNode again = seckill(token1, 1);
        assertEquals(0, again.path("code").asInt());
        assertEquals(orderId1, again.path("data").path("orderId").asText());
        assertTrue(again.path("data").path("duplicated").asBoolean());
        assertEquals(36, stock());

        JsonNode second = seckill(token2, 1);
        assertEquals(0, second.path("code").asInt());
        String orderId2 = second.path("data").path("orderId").asText();
        assertNotEquals(orderId1, orderId2);
        assertEquals(35, stock());

        // 未落库时通过 meta 返回 PENDING
        JsonNode pending = order(token1, orderId1);
        assertEquals(0, pending.path("code").asInt());
        assertEquals("PENDING", pending.path("data").path("status").asText());

        ResponseEntity<JsonNode> forbidden = exchangeOrder(token2, orderId1);
        assertEquals(HttpStatus.FORBIDDEN, forbidden.getStatusCode());
        assertEquals(40300, forbidden.getBody().path("code").asInt());

        ArgumentCaptor<OrderMessage> captor = ArgumentCaptor.forClass(OrderMessage.class);
        verify(orderProducer, times(2)).send(captor.capture());
        List<OrderMessage> messages = captor.getAllValues();

        assertEquals(ConsumeConcurrentlyStatus.CONSUME_SUCCESS, consume(messages));

        assertEquals(2, countOrders());
        assertEquals(35, stock());
        assertEquals(165, sold());
        assertEquals(0L, redis.opsForZSet().zCard("seckill:pend:1"));
        assertEquals(2L, redis.opsForHash().size("seckill:order:1"));

        JsonNode stored = order(token1, orderId1);
        assertEquals(0, stored.path("code").asInt());
        assertEquals("PENDING", stored.path("data").path("status").asText());

        // 重复消息不重复落单、不重复扣库存
        assertEquals(ConsumeConcurrentlyStatus.CONSUME_SUCCESS,
                consume(List.of(messages.get(0))));
        assertEquals(2, countOrders());
        assertEquals(35, stock());

        // DB 库存不足：Redis 预扣成功但落库失败，消费者 ACK 并补偿 Redis
        jdbc.update("UPDATE tb_seckill_voucher SET stock = 0 WHERE voucher_id = 1");
        redis.opsForValue().set("seckill:stock:1", "1");
        String token3 = login("13900000003");
        JsonNode third = seckill(token3, 1);
        assertEquals(0, third.path("code").asInt());
        ArgumentCaptor<OrderMessage> thirdCaptor = ArgumentCaptor.forClass(OrderMessage.class);
        verify(orderProducer, times(3)).send(thirdCaptor.capture());
        assertEquals(ConsumeConcurrentlyStatus.CONSUME_SUCCESS,
                consume(List.of(thirdCaptor.getAllValues().get(2))));
        assertEquals(2, countOrders());
        assertEquals(1, stock());
        assertEquals(165, sold());
        assertEquals(0L, redis.opsForZSet().zCard("seckill:pend:1"));
        assertEquals(2L, redis.opsForHash().size("seckill:order:1"));

        // Redis 库存清零后，新用户被拦截
        redis.opsForValue().set("seckill:stock:1", "0");
        String token4 = login("13900000004");
        ResponseEntity<JsonNode> soldOut = postSeckill(token4, 1);
        assertEquals(HttpStatus.CONFLICT, soldOut.getStatusCode());
        assertEquals(40902, soldOut.getBody().path("code").asInt());

        ResponseEntity<JsonNode> missing = exchangeOrder(token1, "999999999999999999");
        assertEquals(HttpStatus.NOT_FOUND, missing.getStatusCode());
        assertEquals(40400, missing.getBody().path("code").asInt());

        // Prometheus 端点已暴露，秒杀计数与耗时可见
        String prometheus = rest.getForObject("/actuator/prometheus", String.class);
        assertNotNull(prometheus);
        assertTrue(prometheus.contains("fl_order_requests_total"));
        assertTrue(prometheus.contains("result=\"ok\""));
        assertTrue(prometheus.contains("fl_order_latency_seconds"));
    }

    @Test
    void reorderAfterCancel() throws Exception {
        String phone = "13900000005";
        String token = login(phone);
        Long userId = jdbc.queryForObject(
                "SELECT id FROM tb_user WHERE phone = ?", Long.class, phone);

        JsonNode first = seckill(token, 1);
        assertEquals(0, first.path("code").asInt());
        String order1 = first.path("data").path("orderId").asText();
        assertFalse(order1.isBlank());

        ArgumentCaptor<OrderMessage> firstCaptor = ArgumentCaptor.forClass(OrderMessage.class);
        verify(orderProducer).send(firstCaptor.capture());
        assertEquals(ConsumeConcurrentlyStatus.CONSUME_SUCCESS,
                consume(List.of(firstCaptor.getValue())));
        assertEquals(1, countOrders());
        assertEquals(36, stock());
        assertEquals(164, sold());

        ResponseEntity<JsonNode> canceled = cancelOrder(token, order1);
        assertEquals(HttpStatus.OK, canceled.getStatusCode());
        assertEquals(0, canceled.getBody().path("code").asInt());
        assertEquals("CANCELLED", canceled.getBody().path("data").path("status").asText());
        assertEquals(37, stock());
        assertEquals(163, sold());
        assertEquals(0L, redis.opsForHash().size("seckill:order:1"));

        Map<String, Object> canceledRow = jdbc.queryForMap(
                "SELECT status, active_key FROM tb_voucher_order WHERE id = ?",
                Long.valueOf(order1));
        assertEquals(4, ((Number) canceledRow.get("status")).intValue());
        assertTrue(canceledRow.get("active_key") == null);

        // 取消后同一用户再次抢同一张券，得到新订单
        JsonNode second = seckill(token, 1);
        assertEquals(0, second.path("code").asInt());
        String order2 = second.path("data").path("orderId").asText();
        assertNotEquals(order1, order2);
        assertFalse(second.path("data").path("duplicated").asBoolean());

        ArgumentCaptor<OrderMessage> secondCaptor = ArgumentCaptor.forClass(OrderMessage.class);
        verify(orderProducer, times(2)).send(secondCaptor.capture());
        List<OrderMessage> messages = secondCaptor.getAllValues();
        assertEquals(ConsumeConcurrentlyStatus.CONSUME_SUCCESS,
                consume(List.of(messages.get(1))));

        assertEquals(2, countOrders());
        assertEquals(36, stock());
        assertEquals(164, sold());

        Map<String, Object> activeRow = jdbc.queryForMap(
                "SELECT status, active_key FROM tb_voucher_order WHERE id = ?",
                Long.valueOf(order2));
        assertEquals(1, ((Number) activeRow.get("status")).intValue());
        assertEquals(userId + ":1", activeRow.get("active_key"));

        JsonNode stored = order(token, order2);
        assertEquals(0, stored.path("code").asInt());
        assertEquals("PENDING", stored.path("data").path("status").asText());
    }

    private ResponseEntity<JsonNode> cancelOrder(String token, String orderId) {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(token);
        return rest.exchange(
                "/api/v1/order/" + orderId + "/cancel",
                HttpMethod.POST,
                new HttpEntity<>(headers),
                JsonNode.class);
    }

    private ConsumeConcurrentlyStatus consume(List<OrderMessage> messages) throws Exception {
        List<MessageExt> extensions = new ArrayList<>(messages.size());
        for (OrderMessage message : messages) {
            MessageExt extension = new MessageExt();
            extension.setMsgId("test-" + message.orderId());
            extension.setBody(objectMapper.writeValueAsBytes(message));
            extensions.add(extension);
        }
        return orderConsumer.consumeMessage(extensions, null);
    }

    private String login(String phone) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        HttpEntity<Map<String, String>> request = new HttpEntity<>(
                Map.of("phone", phone, "code", "123456"), headers);
        ResponseEntity<JsonNode> response = rest.postForEntity(
                "/api/v1/auth/login", request, JsonNode.class);
        assertEquals(HttpStatus.OK, response.getStatusCode());
        String token = response.getBody().path("data").path("token").asText();
        assertNotNull(token);
        return token;
    }

    private JsonNode seckill(String token, long voucherId) {
        ResponseEntity<JsonNode> response = postSeckill(token, voucherId);
        assertEquals(HttpStatus.OK, response.getStatusCode());
        return response.getBody();
    }

    private ResponseEntity<JsonNode> postSeckill(String token, long voucherId) {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(token);
        headers.setContentType(MediaType.APPLICATION_JSON);
        return rest.exchange(
                "/api/v1/seckill/" + voucherId,
                HttpMethod.POST,
                new HttpEntity<>(headers),
                JsonNode.class);
    }

    private JsonNode order(String token, String orderId) {
        ResponseEntity<JsonNode> response = exchangeOrder(token, orderId);
        assertEquals(HttpStatus.OK, response.getStatusCode());
        return response.getBody();
    }

    private ResponseEntity<JsonNode> exchangeOrder(String token, String orderId) {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(token);
        return rest.exchange(
                "/api/v1/order/" + orderId,
                HttpMethod.GET,
                new HttpEntity<>(headers),
                JsonNode.class);
    }

    private int countOrders() {
        Integer count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM tb_voucher_order WHERE voucher_id = 1", Integer.class);
        return count == null ? 0 : count;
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
}