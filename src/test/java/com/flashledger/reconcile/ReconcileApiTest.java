package com.flashledger.reconcile;

import com.fasterxml.jackson.databind.JsonNode;
import com.flashledger.infra.mq.OrderProducer;
import com.flashledger.infra.mq.TimeoutProducer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.boot.test.web.client.TestRestTemplate;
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
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * 对账接口集成测试：手动对账新旧路径、差异明细查询、管理员校验。
 */
@Testcontainers
@ActiveProfiles("test")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ReconcileApiTest {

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

    @BeforeEach
    void prepare() {
        jdbc.update("DELETE FROM tb_reconcile_snapshot");
    }

    @Test
    void diffReturnsLatestSnapshotWithParsedDetails() {
        jdbc.update("INSERT INTO tb_reconcile_snapshot "
                        + "(voucher_id, stat_time, init_stock, db_sold, redis_stock, in_flight, diff, diff_type, detail) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
                5L, LocalDateTime.of(2026, 12, 17, 10, 0), 100, 30, 69, 1, 0, null, null);
        jdbc.update("INSERT INTO tb_reconcile_snapshot "
                        + "(voucher_id, stat_time, init_stock, db_sold, redis_stock, in_flight, diff, diff_type, detail) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
                5L, LocalDateTime.of(2026, 12, 17, 11, 0), 100, 30, 68, 2, 0,
                "MISSING_ORDER",
                "[{\"reason\":\"STALE_PENDING\",\"orderId\":888888888888888889,\"userId\":13900000099}]");

        Login admin = login("13900000000");
        ResponseEntity<JsonNode> response = diff(admin.token(), 5L);

        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertEquals(0, response.getBody().path("code").asInt());
        JsonNode data = response.getBody().path("data");
        assertEquals(5L, data.path("voucherId").asLong());
        assertEquals(100, data.path("initStock").asInt());
        assertEquals(30, data.path("dbSold").asInt());
        assertEquals(68, data.path("redisStock").asInt());
        assertEquals(2, data.path("inFlight").asInt());
        assertEquals(0, data.path("diff").asInt());
        assertEquals("MISSING_ORDER", data.path("diffType").asText());
        assertEquals("2026-12-17T11:00:00", data.path("statTime").asText());
        assertEquals(1, data.path("details").size());
        assertEquals("STALE_PENDING", data.path("details").get(0).path("reason").asText());
        assertEquals(888888888888888889L, data.path("details").get(0).path("orderId").asLong());
        assertEquals(13900000099L, data.path("details").get(0).path("userId").asLong());
    }

    @Test
    void diffReturnsNotFoundWithoutSnapshot() {
        Login admin = login("13900000000");
        ResponseEntity<JsonNode> response = diff(admin.token(), 999L);

        assertEquals(HttpStatus.NOT_FOUND, response.getStatusCode());
        assertEquals(40400, response.getBody().path("code").asInt());
    }

    @Test
    void adminOnlyForReconcileEndpoints() {
        Login user = login("13900000051");

        ResponseEntity<JsonNode> diff = diff(user.token(), 5L);
        assertEquals(HttpStatus.FORBIDDEN, diff.getStatusCode());
        assertEquals(40300, diff.getBody().path("code").asInt());

        ResponseEntity<JsonNode> run = run(user.token(), "/api/v1/admin/reconcile/run", 999999L);
        assertEquals(HttpStatus.FORBIDDEN, run.getStatusCode());
        assertEquals(40300, run.getBody().path("code").asInt());

        ResponseEntity<JsonNode> noToken = rest.exchange(
                "/api/v1/admin/reconcile/diff?voucherId=5", HttpMethod.GET,
                new HttpEntity<>(new HttpHeaders()), JsonNode.class);
        assertEquals(HttpStatus.UNAUTHORIZED, noToken.getStatusCode());
        assertEquals(40100, noToken.getBody().path("code").asInt());
    }

    @Test
    void runSupportsDocumentedAndLegacyPath() {
        Login admin = login("13900000000");

        ResponseEntity<JsonNode> documented = run(admin.token(), "/api/v1/admin/reconcile/run", 999999L);
        assertEquals(HttpStatus.OK, documented.getStatusCode());
        assertEquals(0, documented.getBody().path("code").asInt());
        assertEquals(1, documented.getBody().path("data").path("scanned").asInt());
        assertEquals(1, documented.getBody().path("data").path("failed").asInt());

        ResponseEntity<JsonNode> legacy = run(admin.token(), "/api/v1/admin/reconcile", 999999L);
        assertEquals(HttpStatus.OK, legacy.getStatusCode());
        assertEquals(0, legacy.getBody().path("code").asInt());
        assertEquals(1, legacy.getBody().path("data").path("failed").asInt());
    }

    private ResponseEntity<JsonNode> diff(String token, Long voucherId) {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(token);
        return rest.exchange("/api/v1/admin/reconcile/diff?voucherId=" + voucherId, HttpMethod.GET,
                new HttpEntity<>(headers), JsonNode.class);
    }

    private ResponseEntity<JsonNode> run(String token, String path, Long voucherId) {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(token);
        return rest.exchange(path + "?voucherId=" + voucherId, HttpMethod.POST,
                new HttpEntity<>(headers), JsonNode.class);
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
        return new Login(token);
    }

    private record Login(String token) {
    }
}
