package com.flashledger.verify;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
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

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * W4-A 核销集成测试：权限、归属、状态裁决、预占与并发。
 */
@Testcontainers
@ActiveProfiles("test")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class VerifyServiceTest {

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
        jdbc.update("DELETE FROM tb_voucher_order");
        jdbc.update("DELETE FROM tb_local_message");
        Set<String> keys = redis.keys("seckill:verify:used:*");
        if (keys != null && !keys.isEmpty()) {
            redis.delete(keys);
        }
    }

    @Test
    void verifySuccessAndDuplicate() throws Exception {
        Login admin = login("13900000000");
        insertPaidOrder(9101L, 1L, "VERIFY9101AB");

        ResponseEntity<JsonNode> ok = postVerify(admin.token(), "VERIFY9101AB", 1L);
        assertEquals(HttpStatus.OK, ok.getStatusCode());
        assertEquals(0, ok.getBody().path("code").asInt());
        assertEquals("9101", ok.getBody().path("data").path("orderId").asText());
        assertEquals(3, ok.getBody().path("data").path("status").asInt());
        assertFalse(ok.getBody().path("data").path("useTime").asText().isBlank());

        assertEquals(3, orderStatus(9101L));
        assertNotNull(jdbc.queryForObject(
                "SELECT use_time FROM tb_voucher_order WHERE id = 9101", LocalDateTime.class));
        assertEquals(1, outboxCount("SETTLE", "9101"));
        String payload = jdbc.queryForObject(
                "SELECT payload FROM tb_local_message WHERE biz_type = 'SETTLE' AND biz_id = '9101'",
                String.class);
        assertEquals(1L, new ObjectMapper().readTree(payload).path("shopId").asLong());

        ResponseEntity<JsonNode> again = postVerify(admin.token(), "VERIFY9101AB", 1L);
        assertEquals(HttpStatus.CONFLICT, again.getStatusCode());
        assertEquals(40904, again.getBody().path("code").asInt());
        assertEquals(1, outboxCount("SETTLE", "9101"));
    }

    @Test
    void nonAdminForbidden() {
        Login user = login("13900000051");
        insertPaidOrder(9102L, user.userId(), "VERIFY9102AB");

        ResponseEntity<JsonNode> response = postVerify(user.token(), "VERIFY9102AB", 1L);
        assertEquals(HttpStatus.FORBIDDEN, response.getStatusCode());
        assertEquals(40300, response.getBody().path("code").asInt());
        assertEquals(2, orderStatus(9102L));
        assertEquals(0, outboxCount("SETTLE", "9102"));
        assertFalse(Boolean.TRUE.equals(redis.hasKey("seckill:verify:used:VERIFY9102AB")));
    }

    @Test
    void voucherNotOwnedByShop() {
        Login admin = login("13900000000");
        insertPaidOrder(9103L, 1L, "VERIFY9103AB");

        ResponseEntity<JsonNode> response = postVerify(admin.token(), "VERIFY9103AB", 2L);
        assertEquals(HttpStatus.FORBIDDEN, response.getStatusCode());
        assertEquals(40303, response.getBody().path("code").asInt());
        assertEquals(2, orderStatus(9103L));
        assertEquals(0, outboxCount("SETTLE", "9103"));
    }

    @Test
    void nonPaidStatusesRejected() {
        Login admin = login("13900000000");
        insertOrder(9104L, 1, "VERIFY9104AB");
        insertOrder(9105L, 4, "VERIFY9105AB");
        insertOrder(9106L, 5, "VERIFY9106AB");

        for (long id : new long[]{9104L, 9105L, 9106L}) {
            String code = "VERIFY" + id + "AB";
            ResponseEntity<JsonNode> response = postVerify(admin.token(), code, 1L);
            assertEquals(HttpStatus.CONFLICT, response.getStatusCode());
            assertEquals(40903, response.getBody().path("code").asInt());
            assertEquals(0, outboxCount("SETTLE", String.valueOf(id)));
        }
        assertEquals(1, orderStatus(9104L));
        assertEquals(4, orderStatus(9105L));
        assertEquals(5, orderStatus(9106L));
    }

    @Test
    void preemptedCodeReturnsProcessing() {
        Login admin = login("13900000000");
        insertPaidOrder(9107L, 1L, "VERIFY9107AB");
        redis.opsForValue().set("seckill:verify:used:VERIFY9107AB", "9107",
                java.time.Duration.ofSeconds(60));

        ResponseEntity<JsonNode> response = postVerify(admin.token(), "VERIFY9107AB", 1L);
        assertEquals(HttpStatus.CONFLICT, response.getStatusCode());
        assertEquals(40905, response.getBody().path("code").asInt());
        assertEquals(2, orderStatus(9107L));
        assertEquals(0, outboxCount("SETTLE", "9107"));
    }

    @Test
    void unknownVerifyCodeNotFound() {
        Login admin = login("13900000000");
        ResponseEntity<JsonNode> response = postVerify(admin.token(), "NO_SUCH_CODE", 1L);
        assertEquals(HttpStatus.NOT_FOUND, response.getStatusCode());
        assertEquals(40400, response.getBody().path("code").asInt());
    }

    @Test
    void concurrentVerifyOnlyOneSucceeds() throws Exception {
        Login admin = login("13900000000");
        insertPaidOrder(9108L, 1L, "VERIFY9108AB");

        int threads = 10;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<ResponseEntity<JsonNode>>> futures = new ArrayList<>();
        try {
            for (int i = 0; i < threads; i++) {
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    start.await(5, TimeUnit.SECONDS);
                    return postVerify(admin.token(), "VERIFY9108AB", 1L);
                }));
            }
            ready.await(5, TimeUnit.SECONDS);
            start.countDown();
            int success = 0;
            int conflict = 0;
            for (Future<ResponseEntity<JsonNode>> future : futures) {
                ResponseEntity<JsonNode> response = future.get(15, TimeUnit.SECONDS);
                int code = response.getBody().path("code").asInt();
                if (code == 0) {
                    success++;
                } else if (code == 40904 || code == 40905) {
                    conflict++;
                }
            }
            assertEquals(1, success);
            assertEquals(threads - 1, conflict);
        } finally {
            pool.shutdownNow();
        }
        assertEquals(3, orderStatus(9108L));
        assertEquals(1, outboxCount("SETTLE", "9108"));
    }

    private void insertPaidOrder(Long orderId, Long userId, String verifyCode) {
        insertOrder(orderId, 2, verifyCode);
        jdbc.update("UPDATE tb_voucher_order SET pay_time = ? WHERE id = ?",
                LocalDateTime.now(), orderId);
        // 用例不依赖 created 用户，仅将订单归属到当前登录用户
        jdbc.update("UPDATE tb_voucher_order SET user_id = ? WHERE id = ?", userId, orderId);
    }

    private void insertOrder(Long orderId, int status, String verifyCode) {
        // 每条订单使用独立的 user_id，避免命中活跃订单唯一键 uk_active_user_voucher
        jdbc.update("INSERT INTO tb_voucher_order "
                        + "(id, user_id, voucher_id, amount, status, verify_code, create_time) "
                        + "VALUES (?, ?, 1, ?, ?, ?, ?)",
                orderId, orderId, new BigDecimal("128.00"), status, verifyCode, LocalDateTime.now());
    }

    private int orderStatus(Long orderId) {
        Integer status = jdbc.queryForObject(
                "SELECT status FROM tb_voucher_order WHERE id = ?", Integer.class, orderId);
        return status == null ? -1 : status;
    }

    private int outboxCount(String bizType, String bizId) {
        Integer count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM tb_local_message WHERE biz_type = ? AND biz_id = ?",
                Integer.class, bizType, bizId);
        return count == null ? 0 : count;
    }

    private ResponseEntity<JsonNode> postVerify(String token, String verifyCode, Long shopId) {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(token);
        headers.setContentType(MediaType.APPLICATION_JSON);
        return rest.exchange("/api/v1/verify", HttpMethod.POST,
                new HttpEntity<>(Map.of("verifyCode", verifyCode, "shopId", shopId), headers),
                JsonNode.class);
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
        assertNotNull(token);
        return new Login(token, userId);
    }

    private record Login(String token, Long userId) {
    }
}
