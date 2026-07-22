package com.flashledger.order;

import com.fasterxml.jackson.databind.JsonNode;
import com.flashledger.infra.mq.OrderProducer;
import com.flashledger.infra.mq.TimeoutProducer;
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
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * 购买资格限制集成测试：商户与管理员账号均不能普通下单、秒杀或支付，普通用户不受影响。
 */
@Testcontainers
@ActiveProfiles("test")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class MerchantPurchaseBlockApiTest {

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
    private JdbcTemplate jdbc;
    @Autowired
    private StringRedisTemplate redis;

    @BeforeEach
    void prepare() {
        jdbc.update("DELETE FROM tb_voucher_order WHERE voucher_id IN (9701, 9702)");
        jdbc.update("DELETE FROM tb_seckill_voucher WHERE voucher_id IN (9701, 9702)");
        jdbc.update("DELETE FROM tb_voucher WHERE id IN (9701, 9702)");
        jdbc.update("UPDATE tb_user SET role = 2, shop_id = 1, status = 1 WHERE phone = '13700000000'");
        jdbc.update("UPDATE tb_user SET role = 1, shop_id = NULL, status = 1 WHERE phone = '13900000000'");

        DateTimeFormatter formatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("INSERT INTO tb_voucher "
                        + "(id, shop_id, title, sub_title, rules, pay_value, actual_value, type, status, stock, sold, begin_time, end_time) "
                        + "VALUES (9701, 1, '购买限制普通券', '测试', '测试', 9.90, 20.00, 0, 1, 5, 0, ?, ?)",
                now.minusHours(1).format(formatter), now.plusDays(1).format(formatter));
        jdbc.update("INSERT INTO tb_voucher "
                        + "(id, shop_id, title, sub_title, rules, pay_value, actual_value, type, status, stock, sold, begin_time, end_time) "
                        + "VALUES (9702, 1, '购买限制秒杀券', '测试', '测试', 9.90, 20.00, 1, 1, 0, 0, ?, ?)",
                now.minusHours(1).format(formatter), now.plusDays(1).format(formatter));
        jdbc.update("INSERT INTO tb_seckill_voucher (voucher_id, stock, init_stock, sold, begin_time, end_time) "
                        + "VALUES (9702, 5, 5, 0, ?, ?)",
                now.minusHours(1).format(formatter), now.plusDays(1).format(formatter));

        redis.delete(List.of("seckill:order:9702", "seckill:pend:9702", "seckill:retry:9702"));
        redis.opsForValue().set("seckill:stock:9702", "5");
    }

    @Test
    void merchantCannotCreateOrdinaryOrder() {
        String token = login("13700000000");

        ResponseEntity<JsonNode> response = post(token, "/api/v1/order", Map.of("voucherId", 9701));

        assertEquals(HttpStatus.FORBIDDEN, response.getStatusCode());
        assertEquals(40300, response.getBody().path("code").asInt());
        assertEquals(0, orderCount(9701));
        assertEquals(5, voucherStock(9701));
    }

    @Test
    void merchantCannotSeckill() {
        String token = login("13700000000");

        ResponseEntity<JsonNode> response = post(token, "/api/v1/seckill/9702", Map.of());

        assertEquals(HttpStatus.FORBIDDEN, response.getStatusCode());
        assertEquals(40300, response.getBody().path("code").asInt());
        assertEquals(0, orderCount(9702));
        assertEquals("5", redis.opsForValue().get("seckill:stock:9702"));
        assertEquals(0, redis.opsForZSet().zCard("seckill:pend:9702"));
    }

    @Test
    void merchantCannotPayExistingPendingOrderAndCanCancel() {
        String token = login("13700000000");
        Long merchantId = jdbc.queryForObject(
                "SELECT id FROM tb_user WHERE phone = '13700000000'", Long.class);
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("UPDATE tb_voucher SET stock = stock - 1, sold = sold + 1 WHERE id = 9701");
        jdbc.update("INSERT INTO tb_voucher_order "
                        + "(id, user_id, voucher_id, amount, status, create_time) VALUES (9703, ?, 9701, 9.90, 1, ?)",
                merchantId, now);

        ResponseEntity<JsonNode> pay = post(token, "/api/v1/order/9703/pay", Map.of());
        assertEquals(HttpStatus.FORBIDDEN, pay.getStatusCode());
        assertEquals(40300, pay.getBody().path("code").asInt());
        assertEquals(1, jdbc.queryForObject(
                "SELECT status FROM tb_voucher_order WHERE id = 9703", Integer.class));

        ResponseEntity<JsonNode> cancel = post(token, "/api/v1/order/9703/cancel", Map.of());
        assertEquals(HttpStatus.OK, cancel.getStatusCode());
        assertEquals(4, jdbc.queryForObject(
                "SELECT status FROM tb_voucher_order WHERE id = 9703", Integer.class));
    }

    @Test
    void adminCannotCreateOrdinaryOrder() {
        String token = login("13900000000");

        ResponseEntity<JsonNode> response = post(token, "/api/v1/order", Map.of("voucherId", 9701));

        assertEquals(HttpStatus.FORBIDDEN, response.getStatusCode());
        assertEquals(40300, response.getBody().path("code").asInt());
        assertEquals("管理员账号不能购买券", response.getBody().path("msg").asText());
        assertEquals(0, orderCount(9701));
        assertEquals(5, voucherStock(9701));
    }

    @Test
    void adminCannotSeckill() {
        String token = login("13900000000");

        ResponseEntity<JsonNode> response = post(token, "/api/v1/seckill/9702", Map.of());

        assertEquals(HttpStatus.FORBIDDEN, response.getStatusCode());
        assertEquals(40300, response.getBody().path("code").asInt());
        assertEquals("管理员账号不能购买券", response.getBody().path("msg").asText());
        assertEquals(0, orderCount(9702));
        assertEquals("5", redis.opsForValue().get("seckill:stock:9702"));
        assertEquals(0, redis.opsForZSet().zCard("seckill:pend:9702"));
    }

    @Test
    void adminCannotPayExistingPendingOrder() {
        String token = login("13900000000");
        Long adminId = jdbc.queryForObject(
                "SELECT id FROM tb_user WHERE phone = '13900000000'", Long.class);
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("UPDATE tb_voucher SET stock = stock - 1, sold = sold + 1 WHERE id = 9701");
        jdbc.update("INSERT INTO tb_voucher_order "
                        + "(id, user_id, voucher_id, amount, status, create_time) VALUES (9704, ?, 9701, 9.90, 1, ?)",
                adminId, now);

        ResponseEntity<JsonNode> pay = post(token, "/api/v1/order/9704/pay", Map.of());
        assertEquals(HttpStatus.FORBIDDEN, pay.getStatusCode());
        assertEquals(40300, pay.getBody().path("code").asInt());
        assertEquals("管理员账号不能购买券", pay.getBody().path("msg").asText());
        assertEquals(1, jdbc.queryForObject(
                "SELECT status FROM tb_voucher_order WHERE id = 9704", Integer.class));
    }

    @Test
    void ordinaryUserCanStillBuyOrdinaryAndSeckill() {
        String token = login("13800000000");

        ResponseEntity<JsonNode> order = post(token, "/api/v1/order", Map.of("voucherId", 9701));
        assertEquals(HttpStatus.OK, order.getStatusCode());
        assertEquals(0, order.getBody().path("code").asInt());
        assertEquals(1, orderCount(9701));
        assertEquals(4, voucherStock(9701));

        ResponseEntity<JsonNode> seckill = post(token, "/api/v1/seckill/9702", Map.of());
        assertEquals(HttpStatus.OK, seckill.getStatusCode());
        assertEquals(0, seckill.getBody().path("code").asInt());
        assertEquals("4", redis.opsForValue().get("seckill:stock:9702"));
    }

    private int orderCount(long voucherId) {
        return jdbc.queryForObject(
                "SELECT COUNT(*) FROM tb_voucher_order WHERE voucher_id = ?", Integer.class, voucherId);
    }

    private int voucherStock(long voucherId) {
        return jdbc.queryForObject(
                "SELECT stock FROM tb_voucher WHERE id = ?", Integer.class, voucherId);
    }

    private ResponseEntity<JsonNode> post(String token, String path, Object body) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.setBearerAuth(token);
        return rest.exchange(path, HttpMethod.POST, new HttpEntity<>(body, headers), JsonNode.class);
    }

    private String login(String phone) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        HttpEntity<Map<String, String>> request = new HttpEntity<>(
                Map.of("phone", phone, "code", "123456"), headers);
        ResponseEntity<JsonNode> response = rest.postForEntity(
                "/api/v1/auth/login", request, JsonNode.class);
        assertEquals(HttpStatus.OK, response.getStatusCode());
        return response.getBody().path("data").path("token").asText();
    }
}
