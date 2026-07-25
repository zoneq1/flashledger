package com.flashledger.catalog;

import com.fasterxml.jackson.databind.JsonNode;
import com.flashledger.infra.mq.OrderProducer;
import com.flashledger.infra.mq.TimeoutProducer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * W2-A 接口集成测试：真实 MySQL + Redis 容器，覆盖登录、鉴权、店铺/券读取、缓存与 404。
 */
@Testcontainers
@ActiveProfiles("test")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class CatalogApiTest {

    @MockBean
    private OrderProducer orderProducer;
    @MockBean
    private TimeoutProducer timeoutProducer;

    @Container
    static final MySQLContainer<?> MYSQL = new MySQLContainer<>(DockerImageName.parse("mysql:8.0")).withEnv("TZ", "Asia/Shanghai")
            .withDatabaseName("flashledger")
            .withUsername("test")
            .withPassword("test");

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

    @Autowired
    private TestRestTemplate rest;

    @Autowired
    private StringRedisTemplate redis;

    @Autowired
    private JdbcTemplate jdbc;

    @Test
    void loginThenReadShopsAndVouchers() {
        String token = login();

        JsonNode shops = get("/api/v1/shop/list", token);
        assertEquals(2, shops.path("data").size());
        assertEquals("西溪湿地·摇橹船", shops.path("data").get(0).path("name").asText());

        JsonNode vouchers = get("/api/v1/voucher/list?shopId=1", token);
        assertEquals(4, vouchers.path("data").size());
        assertEquals("限时秒杀", vouchers.path("data").get(0).path("tag").asText());
        assertEquals(1, vouchers.path("data").get(0).path("type").asInt());
        assertEquals("cover-1", vouchers.path("data").get(0).path("cover").asText());

        JsonNode detail = get("/api/v1/voucher/1", token);
        assertEquals("西溪湿地摇橹船双人票", detail.path("data").path("title").asText());
        assertEquals(37, detail.path("data").path("stock").asInt());
        assertEquals(200, detail.path("data").path("total").asInt());
        assertEquals(163, detail.path("data").path("sold").asInt());

        assertTrue(redis.hasKey("cache:voucher:1"), "券详情应写入 Redis 缓存");
        JsonNode cached = get("/api/v1/voucher/1", token);
        assertEquals("西溪湿地摇橹船双人票", cached.path("data").path("title").asText());

        ResponseEntity<JsonNode> missing = exchange("/api/v1/voucher/999", token);
        assertEquals(HttpStatus.NOT_FOUND, missing.getStatusCode());
        assertEquals(40400, missing.getBody().path("code").asInt());
    }

    @Test
    void seckillDetailReadsLiveRedisStockOverStaleCache() {
        String token = login();
        JsonNode before = get("/api/v1/voucher/1", token);
        int total = before.path("data").path("total").asInt();
        assertTrue(redis.hasKey("cache:voucher:1"), "券详情应写入 Redis 缓存");

        String stockKey = "seckill:stock:1";
        String original = redis.opsForValue().get(stockKey);
        try {
            redis.opsForValue().set(stockKey, "0");
            JsonNode soldOut = get("/api/v1/voucher/1", token);
            assertEquals(0, soldOut.path("data").path("stock").asInt());
            assertEquals(total, soldOut.path("data").path("sold").asInt());
            assertTrue(redis.hasKey("cache:voucher:1"), "详情缓存仍然保留");
        } finally {
            if (original == null) {
                redis.delete(stockKey);
            } else {
                redis.opsForValue().set(stockKey, original);
            }
        }
    }

    @Test
    void firstLoginCreatesUser() {
        String token = login("13900000001");
        JsonNode shops = get("/api/v1/shop/list", token);
        assertEquals(2, shops.path("data").size());
    }

    @Test
    void protectedApiWithoutTokenReturns401() {
        ResponseEntity<JsonNode> response = rest.getForEntity("/api/v1/shop/list", JsonNode.class);
        assertEquals(HttpStatus.UNAUTHORIZED, response.getStatusCode());
        assertEquals(40100, response.getBody().path("code").asInt());
    }

    @Test
    void missingShopIdReturns400() {
        String token = login();
        ResponseEntity<JsonNode> response = exchange("/api/v1/voucher/list", token);
        assertEquals(HttpStatus.BAD_REQUEST, response.getStatusCode());
        assertEquals(40001, response.getBody().path("code").asInt());
    }

    @Test
    void orderQueryExposesFrontendFields() {
        String token = login();
        Long userId = jdbc.queryForObject(
                "SELECT id FROM tb_user WHERE phone = ?", Long.class, "13800000000");
        long orderId = 1899999999999999001L;
        jdbc.update("DELETE FROM tb_voucher_order WHERE id = ?", orderId);
        jdbc.update("""
                INSERT INTO tb_voucher_order (id, user_id, voucher_id, amount, status, create_time)
                VALUES (?, ?, ?, ?, ?, NOW(3))
                """, orderId, userId, 1L, 128.00, 1);

        JsonNode page = get("/api/v1/order/page?page=1&size=20&status=1", token);
        assertEquals(1, page.path("data").path("total").asInt());

        JsonNode row = page.path("data").path("records").get(0);
        assertEquals(String.valueOf(orderId), row.path("orderId").asText());
        assertEquals("西溪湿地摇橹船双人票", row.path("voucherTitle").asText());
        assertEquals("西溪湿地·摇橹船", row.path("shopName").asText());
        assertEquals("PENDING", row.path("status").asText());

        JsonNode detail = get("/api/v1/order/" + orderId, token);
        assertEquals("西溪湿地摇橹船双人票", detail.path("data").path("voucherTitle").asText());
        assertEquals("西溪湿地·摇橹船", detail.path("data").path("shopName").asText());
        assertTrue(detail.path("data").path("payTime").isNull());

        jdbc.update("DELETE FROM tb_voucher_order WHERE id = ?", orderId);
    }

    private String login() {
        return login("13800000000");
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
        assertFalse(token.isBlank());
        return token;
    }

    private JsonNode get(String path, String token) {
        ResponseEntity<JsonNode> response = exchange(path, token);
        assertEquals(HttpStatus.OK, response.getStatusCode(), path);
        return response.getBody();
    }

    private ResponseEntity<JsonNode> exchange(String path, String token) {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(token);
        return rest.exchange(path, HttpMethod.GET, new HttpEntity<>(headers), JsonNode.class);
    }
}