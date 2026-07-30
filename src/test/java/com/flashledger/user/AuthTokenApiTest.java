package com.flashledger.user;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.flashledger.infra.mq.OrderProducer;
import com.flashledger.infra.mq.TimeoutProducer;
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

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * JWT + Refresh Token 登录、刷新、登出、锁定与审计集成测试。
 */
@Testcontainers
@ActiveProfiles("test")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class AuthTokenApiTest {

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
    private ObjectMapper objectMapper;

    @Test
    void loginIssuesJwtWithExpectedClaimsAndAcceptsIt() throws Exception {
        String phone = "13933330001";
        ResponseEntity<JsonNode> response = postLogin(phone, "123456", null);
        assertEquals(HttpStatus.OK, response.getStatusCode());
        JsonNode data = response.getBody().path("data");
        String token = data.path("token").asText();
        String refreshToken = data.path("refreshToken").asText();
        assertNotNull(token);
        assertFalse(token.isBlank());
        assertFalse(refreshToken.isBlank());
        assertEquals(900L, data.path("expiresIn").asLong());
        assertEquals(phone, jdbc.queryForObject(
                "SELECT phone FROM tb_user WHERE phone = ?", String.class, phone));

        String[] segments = token.split("\\.");
        assertEquals(3, segments.length);
        byte[] payload = Base64.getUrlDecoder().decode(segments[1]);
        JsonNode claims = objectMapper.readTree(new String(payload, StandardCharsets.UTF_8));
        assertTrue(claims.has("sub"));
        assertTrue(claims.has("sid"));
        assertTrue(claims.has("jti"));
        assertTrue(claims.has("iat"));
        assertTrue(claims.has("exp"));
        assertFalse(claims.has("role"));
        assertFalse(claims.has("shopId"));

        // 普通用户带 JWT 能通过登录拦截器，再被管理员拦截器拒绝
        ResponseEntity<JsonNode> authorized = getJson(token, "/api/v1/admin/merchant/list", null);
        assertEquals(HttpStatus.FORBIDDEN, authorized.getStatusCode());

        // 篡改签名后必须按未登录处理
        String tampered = token.substring(0, token.length() - 1)
                + (token.endsWith("A") ? "B" : "A");
        ResponseEntity<JsonNode> rejected = getJson(tampered, "/api/v1/admin/merchant/list", null);
        assertEquals(HttpStatus.UNAUTHORIZED, rejected.getStatusCode());

        Integer auditCount = jdbc.queryForObject(
                "SELECT COUNT(*) FROM tb_auth_audit_log WHERE phone = ? AND action = 'LOGIN_SUCCESS'",
                Integer.class, "139****0001");
        assertTrue(auditCount != null && auditCount >= 1);
    }

    @Test
    void refreshRotatesTokenAndReuseRevokesSession() {
        String phone = "13933330002";
        ResponseEntity<JsonNode> login = postLogin(phone, "123456", null);
        assertEquals(HttpStatus.OK, login.getStatusCode());
        JsonNode first = login.getBody().path("data");
        String firstAccess = first.path("token").asText();
        String firstRefresh = first.path("refreshToken").asText();

        ResponseEntity<JsonNode> refreshed = postRefresh(firstRefresh);
        assertEquals(HttpStatus.OK, refreshed.getStatusCode());
        JsonNode second = refreshed.getBody().path("data");
        String secondAccess = second.path("token").asText();
        String secondRefresh = second.path("refreshToken").asText();
        assertNotEquals(firstAccess, secondAccess);
        assertNotEquals(firstRefresh, secondRefresh);

        // 旧 refresh token 重放：401 且整条会话被撤销
        ResponseEntity<JsonNode> reused = postRefresh(firstRefresh);
        assertEquals(HttpStatus.UNAUTHORIZED, reused.getStatusCode());
        assertEquals(40100, reused.getBody().path("code").asInt());

        ResponseEntity<JsonNode> byNewAccess = getJson(secondAccess, "/api/v1/admin/merchant/list", null);
        assertEquals(HttpStatus.UNAUTHORIZED, byNewAccess.getStatusCode());
        ResponseEntity<JsonNode> byNewRefresh = postRefresh(secondRefresh);
        assertEquals(HttpStatus.UNAUTHORIZED, byNewRefresh.getStatusCode());
    }

    @Test
    void logoutRevokesAccessAndRefresh() {
        String phone = "13933330003";
        JsonNode data = postLogin(phone, "123456", null).getBody().path("data");
        String access = data.path("token").asText();
        String refresh = data.path("refreshToken").asText();

        ResponseEntity<JsonNode> logout = postLogout(access);
        assertEquals(HttpStatus.OK, logout.getStatusCode());

        ResponseEntity<JsonNode> afterLogout = getJson(access, "/api/v1/admin/merchant/list", null);
        assertEquals(HttpStatus.UNAUTHORIZED, afterLogout.getStatusCode());
        ResponseEntity<JsonNode> refreshAfterLogout = postRefresh(refresh);
        assertEquals(HttpStatus.UNAUTHORIZED, refreshAfterLogout.getStatusCode());
    }

    @Test
    void loginFailureLocksPhoneAndMasksAuditPhone() {
        String phone = "13933330004";
        for (int i = 0; i < 5; i++) {
            ResponseEntity<JsonNode> failed = postLogin(phone, "000000", null);
            assertEquals(HttpStatus.BAD_REQUEST, failed.getStatusCode());
            assertEquals(40001, failed.getBody().path("code").asInt());
        }
        ResponseEntity<JsonNode> locked = postLogin(phone, "123456", null);
        assertEquals(HttpStatus.TOO_MANY_REQUESTS, locked.getStatusCode());
        assertEquals(42900, locked.getBody().path("code").asInt());

        Integer maskedCount = jdbc.queryForObject(
                "SELECT COUNT(*) FROM tb_auth_audit_log WHERE phone = ? AND action = 'LOGIN_FAIL'",
                Integer.class, "139****0004");
        Integer rawCount = jdbc.queryForObject(
                "SELECT COUNT(*) FROM tb_auth_audit_log WHERE phone = ?",
                Integer.class, phone);
        assertTrue(maskedCount != null && maskedCount >= 1);
        assertEquals(0, rawCount);
    }

    @Test
    void loginIpLimitReturnsTooManyRequests() {
        String forwardedIp = "10.9.9.9";
        HttpStatus lastStatus = null;
        int lastCode = 0;
        for (int i = 0; i < 61; i++) {
            String phone = "1393334" + String.format("%04d", i);
            ResponseEntity<JsonNode> response = postLogin(phone, "000000", forwardedIp);
            lastStatus = HttpStatus.valueOf(response.getStatusCode().value());
            lastCode = response.getBody().path("code").asInt();
        }
        assertEquals(HttpStatus.TOO_MANY_REQUESTS, lastStatus);
        assertEquals(42900, lastCode);
    }

    @Test
    void disablingMerchantRevokesExistingSession() {
        String adminPhone = "13900000000";
        JsonNode admin = postLogin(adminPhone, "123456", null).getBody().path("data");
        String adminToken = admin.path("token").asText();

        String merchantPhone = "13933330005";
        ResponseEntity<JsonNode> created = postJson(adminToken, "/api/v1/admin/merchant",
                Map.of("phone", merchantPhone, "shopId", 2), null);
        assertEquals(HttpStatus.OK, created.getStatusCode());
        long merchantId = created.getBody().path("data").path("id").asLong();

        JsonNode merchant = postLogin(merchantPhone, "123456", null).getBody().path("data");
        String merchantAccess = merchant.path("token").asText();
        String merchantRefresh = merchant.path("refreshToken").asText();
        ResponseEntity<JsonNode> beforeDisable = getJson(merchantAccess,
                "/api/v1/admin/merchant/list", null);
        assertEquals(HttpStatus.FORBIDDEN, beforeDisable.getStatusCode());

        ResponseEntity<JsonNode> disabled = postJson(adminToken,
                "/api/v1/admin/merchant/" + merchantId + "/status", Map.of("status", 0), null);
        assertEquals(HttpStatus.OK, disabled.getStatusCode());

        ResponseEntity<JsonNode> afterDisable = getJson(merchantAccess,
                "/api/v1/admin/merchant/list", null);
        assertEquals(HttpStatus.UNAUTHORIZED, afterDisable.getStatusCode());
        ResponseEntity<JsonNode> refreshAfterDisable = postRefresh(merchantRefresh);
        assertEquals(HttpStatus.UNAUTHORIZED, refreshAfterDisable.getStatusCode());
    }

    private ResponseEntity<JsonNode> postLogin(String phone, String code, String forwardedIp) {
        HttpHeaders headers = jsonHeaders(forwardedIp);
        HttpEntity<Map<String, String>> request = new HttpEntity<>(
                Map.of("phone", phone, "code", code), headers);
        return rest.postForEntity("/api/v1/auth/login", request, JsonNode.class);
    }

    private ResponseEntity<JsonNode> postRefresh(String refreshToken) {
        HttpHeaders headers = jsonHeaders(null);
        HttpEntity<Map<String, String>> request = new HttpEntity<>(
                Map.of("refreshToken", refreshToken), headers);
        return rest.postForEntity("/api/v1/auth/refresh", request, JsonNode.class);
    }

    private ResponseEntity<JsonNode> postLogout(String accessToken) {
        HttpHeaders headers = jsonHeaders(null);
        headers.setBearerAuth(accessToken);
        return rest.exchange("/api/v1/auth/logout", HttpMethod.POST,
                new HttpEntity<>(null, headers), JsonNode.class);
    }

    private ResponseEntity<JsonNode> postJson(String token, String path, Object body, String forwardedIp) {
        HttpHeaders headers = jsonHeaders(forwardedIp);
        if (token != null) {
            headers.setBearerAuth(token);
        }
        return rest.exchange(path, HttpMethod.POST, new HttpEntity<>(body, headers), JsonNode.class);
    }

    private ResponseEntity<JsonNode> getJson(String token, String path, String forwardedIp) {
        HttpHeaders headers = jsonHeaders(forwardedIp);
        if (token != null) {
            headers.setBearerAuth(token);
        }
        return rest.exchange(path, HttpMethod.GET, new HttpEntity<>(headers), JsonNode.class);
    }

    private HttpHeaders jsonHeaders(String forwardedIp) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        if (forwardedIp != null) {
            headers.add("X-Forwarded-For", forwardedIp);
        }
        return headers;
    }
}
