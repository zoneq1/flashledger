package com.flashledger.infra.security;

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

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Spring Security 迁移后的认证与授权接口集成测试：401/403 响应、角色矩阵、方法级权限与即时生效。
 */
@Testcontainers
@ActiveProfiles("test")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class SecurityAccessApiTest {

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

    @BeforeEach
    void prepareMerchant() {
        jdbc.update("UPDATE tb_user SET role = 2, shop_id = 1, status = 1 WHERE phone = '13700000000'");
    }

    @Test
    void anonymousAndInvalidTokenReturn40100Json() {
        ResponseEntity<JsonNode> anonymous = getJson(null, "/api/v1/order/page");
        assertEquals(HttpStatus.UNAUTHORIZED, anonymous.getStatusCode());
        assertEquals(40100, anonymous.getBody().path("code").asInt());

        ResponseEntity<JsonNode> invalid = getJson("not-a-jwt", "/api/v1/merchant/wallet");
        assertEquals(HttpStatus.UNAUTHORIZED, invalid.getStatusCode());
        assertEquals(40100, invalid.getBody().path("code").asInt());

        ResponseEntity<JsonNode> anonymousWrite = postJson(null, "/api/v1/verify",
                Map.of("verifyCode", "NO_SUCH_CODE", "shopId", 1));
        assertEquals(HttpStatus.UNAUTHORIZED, anonymousWrite.getStatusCode());
        assertEquals(40100, anonymousWrite.getBody().path("code").asInt());
    }

    @Test
    void roleMatrixProtectsAdminAndMerchantPaths() {
        String admin = login("13900000000").token();
        String merchant = login("13700000000").token();
        String ordinary = login("13955550011").token();

        assertStatus(admin, HttpMethod.GET, "/api/v1/admin/merchant/list", null, HttpStatus.OK);
        assertStatus(merchant, HttpMethod.GET, "/api/v1/admin/merchant/list", null, HttpStatus.FORBIDDEN);
        assertStatus(ordinary, HttpMethod.GET, "/api/v1/admin/merchant/list", null, HttpStatus.FORBIDDEN);

        assertStatus(merchant, HttpMethod.GET, "/api/v1/merchant/wallet", null, HttpStatus.OK);
        assertStatus(admin, HttpMethod.GET, "/api/v1/merchant/wallet", null, HttpStatus.FORBIDDEN);
        assertStatus(ordinary, HttpMethod.GET, "/api/v1/merchant/wallet", null, HttpStatus.FORBIDDEN);

        ResponseEntity<JsonNode> forbidden = getJson(ordinary, "/api/v1/admin/merchant/list");
        assertEquals(40300, forbidden.getBody().path("code").asInt());
    }

    @Test
    void sharedEndpointsEnforceMethodSecurity() {
        String ordinary = login("13955550012").token();
        String merchant = login("13700000000").token();

        ResponseEntity<JsonNode> verify = postJson(ordinary, "/api/v1/verify",
                Map.of("verifyCode", "NO_SUCH_CODE", "shopId", 1));
        assertEquals(HttpStatus.FORBIDDEN, verify.getStatusCode());
        assertEquals(40300, verify.getBody().path("code").asInt());

        ResponseEntity<JsonNode> confirmByUser = postJson(ordinary,
                "/api/v1/settlement/1/confirm", null);
        assertEquals(HttpStatus.FORBIDDEN, confirmByUser.getStatusCode());
        assertEquals(40300, confirmByUser.getBody().path("code").asInt());

        ResponseEntity<JsonNode> confirmByMerchant = postJson(merchant,
                "/api/v1/settlement/1/confirm", null);
        assertEquals(HttpStatus.FORBIDDEN, confirmByMerchant.getStatusCode());
        assertEquals(40300, confirmByMerchant.getBody().path("code").asInt());
    }

    @Test
    void roleAndStatusChangesTakeEffectWithoutRelogin() {
        String phone = "13955550013";
        String token = login(phone).token();

        ResponseEntity<JsonNode> before = getJson(token, "/api/v1/admin/merchant/list");
        assertEquals(HttpStatus.FORBIDDEN, before.getStatusCode());

        jdbc.update("UPDATE tb_user SET role = 1 WHERE phone = ?", phone);
        ResponseEntity<JsonNode> promoted = getJson(token, "/api/v1/admin/merchant/list");
        assertEquals(HttpStatus.OK, promoted.getStatusCode());

        jdbc.update("UPDATE tb_user SET status = 0 WHERE phone = ?", phone);
        ResponseEntity<JsonNode> disabled = getJson(token, "/api/v1/admin/merchant/list");
        assertEquals(HttpStatus.UNAUTHORIZED, disabled.getStatusCode());
        assertEquals(40100, disabled.getBody().path("code").asInt());
    }

    @Test
    void logoutRevokesAccessTokenImmediately() {
        Login login = login("13955550014");
        ResponseEntity<JsonNode> before = getJson(login.token(), "/api/v1/order/page");
        assertEquals(HttpStatus.OK, before.getStatusCode());

        ResponseEntity<JsonNode> logout = postLogout(login.token());
        assertEquals(HttpStatus.OK, logout.getStatusCode());

        ResponseEntity<JsonNode> after = getJson(login.token(), "/api/v1/order/page");
        assertEquals(HttpStatus.UNAUTHORIZED, after.getStatusCode());
        assertEquals(40100, after.getBody().path("code").asInt());

        ResponseEntity<JsonNode> refresh = postJson(null, "/api/v1/auth/refresh",
                Map.of("refreshToken", login.refreshToken()));
        assertEquals(HttpStatus.UNAUTHORIZED, refresh.getStatusCode());
        assertEquals(40100, refresh.getBody().path("code").asInt());
    }

    @Test
    void loginAndRefreshRemainAnonymous() {
        Login login = login("13955550015");
        ResponseEntity<JsonNode> refresh = postJson(null, "/api/v1/auth/refresh",
                Map.of("refreshToken", login.refreshToken()));
        assertEquals(HttpStatus.OK, refresh.getStatusCode());
        assertEquals(0, refresh.getBody().path("code").asInt());
    }

    private void assertStatus(String token, HttpMethod method, String path, Object body, HttpStatus expected) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        if (token != null) {
            headers.setBearerAuth(token);
        }
        ResponseEntity<JsonNode> response = rest.exchange(path, method,
                new HttpEntity<>(body, headers), JsonNode.class);
        assertEquals(expected, response.getStatusCode());
    }

    private Login login(String phone) {
        ResponseEntity<JsonNode> response = postJson(null, "/api/v1/auth/login",
                Map.of("phone", phone, "code", "123456"));
        assertEquals(HttpStatus.OK, response.getStatusCode());
        JsonNode data = response.getBody().path("data");
        return new Login(data.path("token").asText(), data.path("refreshToken").asText());
    }

    private ResponseEntity<JsonNode> postLogout(String accessToken) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.setBearerAuth(accessToken);
        return rest.exchange("/api/v1/auth/logout", HttpMethod.POST,
                new HttpEntity<>(null, headers), JsonNode.class);
    }

    private ResponseEntity<JsonNode> postJson(String token, String path, Object body) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        if (token != null) {
            headers.setBearerAuth(token);
        }
        return rest.exchange(path, HttpMethod.POST, new HttpEntity<>(body, headers), JsonNode.class);
    }

    private ResponseEntity<JsonNode> getJson(String token, String path) {
        HttpHeaders headers = new HttpHeaders();
        if (token != null) {
            headers.setBearerAuth(token);
        }
        return rest.exchange(path, HttpMethod.GET, new HttpEntity<>(headers), JsonNode.class);
    }

    private record Login(String token, String refreshToken) {
    }
}
