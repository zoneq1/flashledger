package com.flashledger.user;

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
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * 管理端商户管理接口集成测试：列表、创建、改绑、启停与约束校验。
 */
@Testcontainers
@ActiveProfiles("test")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class AdminMerchantApiTest {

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

    private static final Long TEST_SHOP_ID = 9001L;

    @BeforeEach
    void prepare() {
        jdbc.update("DELETE FROM tb_user WHERE phone LIKE '1392222%'");
        jdbc.update("DELETE FROM tb_shop WHERE id = ?", TEST_SHOP_ID);
        jdbc.update("INSERT INTO tb_shop (id, name, type_id, images, area, address, x, y, "
                + "sold, comments, score) VALUES (?, '测试店铺三', 1, '', '', '', 0, 0, 0, 0, 0)",
                TEST_SHOP_ID);
        jdbc.update("UPDATE tb_user SET role = 2, shop_id = 1, status = 1 WHERE phone = '13700000000'");
    }

    @Test
    void adminOnlyForMerchantAdminEndpoints() {
        Login merchant = login("13700000000");
        ResponseEntity<JsonNode> byMerchant = getJson(merchant.token(), "/api/v1/admin/merchant/list");
        assertEquals(HttpStatus.FORBIDDEN, byMerchant.getStatusCode());
        assertEquals(40300, byMerchant.getBody().path("code").asInt());

        Login ordinary = login("13922229999");
        ResponseEntity<JsonNode> byOrdinary = getJson(ordinary.token(), "/api/v1/admin/merchant/list");
        assertEquals(HttpStatus.FORBIDDEN, byOrdinary.getStatusCode());

        ResponseEntity<JsonNode> noToken = getJson(null, "/api/v1/admin/merchant/list");
        assertEquals(HttpStatus.UNAUTHORIZED, noToken.getStatusCode());
        assertEquals(40100, noToken.getBody().path("code").asInt());
    }

    @Test
    void createMerchantAndManageBindingAndStatus() {
        Login admin = login("13900000000");
        ResponseEntity<JsonNode> created = postJson(admin.token(), "/api/v1/admin/merchant",
                Map.of("phone", "13922220001", "shopId", 2));
        assertEquals(HttpStatus.OK, created.getStatusCode());
        JsonNode data = created.getBody().path("data");
        long id = data.path("id").asLong();
        assertEquals("13922220001", data.path("phone").asText());
        assertEquals(2L, data.path("shopId").asLong());
        assertEquals("西湖夜游·画舫", data.path("shopName").asText());
        assertEquals(1, data.path("status").asInt());

        Login merchant = login("13922220001");
        assertEquals(2, merchant.role());
        assertEquals(2L, merchant.shopId());

        ResponseEntity<JsonNode> list = getJson(admin.token(), "/api/v1/admin/merchant/list");
        assertEquals(HttpStatus.OK, list.getStatusCode());
        assertEquals(true, containsPhone(list.getBody().path("data"), "13922220001"));

        ResponseEntity<JsonNode> moved = postJson(admin.token(), "/api/v1/admin/merchant/" + id + "/shop",
                Map.of("shopId", TEST_SHOP_ID));
        assertEquals(HttpStatus.OK, moved.getStatusCode());
        assertEquals(TEST_SHOP_ID.longValue(), moved.getBody().path("data").path("shopId").asLong());
        assertEquals("测试店铺三", moved.getBody().path("data").path("shopName").asText());

        ResponseEntity<JsonNode> disabled = postJson(admin.token(), "/api/v1/admin/merchant/" + id + "/status",
                Map.of("status", 0));
        assertEquals(HttpStatus.OK, disabled.getStatusCode());
        assertEquals(0, disabled.getBody().path("data").path("status").asInt());
        assertEquals(TEST_SHOP_ID.longValue(), disabled.getBody().path("data").path("shopId").asLong());

        ResponseEntity<JsonNode> disabledLogin = postLogin("13922220001");
        assertEquals(HttpStatus.FORBIDDEN, disabledLogin.getStatusCode());
        assertEquals(40300, disabledLogin.getBody().path("code").asInt());

        ResponseEntity<JsonNode> enabled = postJson(admin.token(), "/api/v1/admin/merchant/" + id + "/status",
                Map.of("status", 1));
        assertEquals(HttpStatus.OK, enabled.getStatusCode());
        assertEquals(1, enabled.getBody().path("data").path("status").asInt());
        assertEquals(2, login("13922220001").role());
    }

    @Test
    void rejectsDuplicatePhoneAndBoundShopAndBadInput() {
        Login admin = login("13900000000");
        ResponseEntity<JsonNode> duplicatePhone = postJson(admin.token(), "/api/v1/admin/merchant",
                Map.of("phone", "13700000000", "shopId", 2));
        assertEquals(HttpStatus.CONFLICT, duplicatePhone.getStatusCode());
        assertEquals(40903, duplicatePhone.getBody().path("code").asInt());

        ResponseEntity<JsonNode> boundShop = postJson(admin.token(), "/api/v1/admin/merchant",
                Map.of("phone", "13922220002", "shopId", 1));
        assertEquals(HttpStatus.CONFLICT, boundShop.getStatusCode());
        assertEquals(40903, boundShop.getBody().path("code").asInt());

        ResponseEntity<JsonNode> unknownShop = postJson(admin.token(), "/api/v1/admin/merchant",
                Map.of("phone", "13922220003", "shopId", 9999));
        assertEquals(HttpStatus.NOT_FOUND, unknownShop.getStatusCode());
        assertEquals(40400, unknownShop.getBody().path("code").asInt());

        ResponseEntity<JsonNode> badPhone = postJson(admin.token(), "/api/v1/admin/merchant",
                Map.of("phone", "123", "shopId", 2));
        assertEquals(HttpStatus.BAD_REQUEST, badPhone.getStatusCode());
        assertEquals(40001, badPhone.getBody().path("code").asInt());

        ResponseEntity<JsonNode> created = postJson(admin.token(), "/api/v1/admin/merchant",
                Map.of("phone", "13922220004", "shopId", 2));
        long id = created.getBody().path("data").path("id").asLong();

        ResponseEntity<JsonNode> conflictShop = postJson(admin.token(), "/api/v1/admin/merchant/" + id + "/shop",
                Map.of("shopId", 1));
        assertEquals(HttpStatus.CONFLICT, conflictShop.getStatusCode());
        assertEquals(40903, conflictShop.getBody().path("code").asInt());

        ResponseEntity<JsonNode> badStatus = postJson(admin.token(), "/api/v1/admin/merchant/" + id + "/status",
                Map.of("status", 2));
        assertEquals(HttpStatus.BAD_REQUEST, badStatus.getStatusCode());
        assertEquals(40001, badStatus.getBody().path("code").asInt());

        ResponseEntity<JsonNode> missingMerchant = postJson(admin.token(), "/api/v1/admin/merchant/999999/status",
                Map.of("status", 0));
        assertEquals(HttpStatus.NOT_FOUND, missingMerchant.getStatusCode());
        assertEquals(40400, missingMerchant.getBody().path("code").asInt());
    }

    private boolean containsPhone(JsonNode list, String phone) {
        for (JsonNode item : list) {
            if (phone.equals(item.path("phone").asText())) {
                return true;
            }
        }
        return false;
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

    private ResponseEntity<JsonNode> postLogin(String phone) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        HttpEntity<Map<String, String>> request = new HttpEntity<>(
                Map.of("phone", phone, "code", "123456"), headers);
        return rest.postForEntity("/api/v1/auth/login", request, JsonNode.class);
    }

    private Login login(String phone) {
        ResponseEntity<JsonNode> response = postLogin(phone);
        assertEquals(HttpStatus.OK, response.getStatusCode());
        JsonNode data = response.getBody().path("data");
        String token = data.path("token").asText();
        assertNotNull(token);
        JsonNode user = data.path("user");
        Long shopId = user.path("shopId").isNull() ? null : user.path("shopId").asLong();
        return new Login(token, user.path("role").asInt(), shopId);
    }

    private record Login(String token, int role, Long shopId) {
    }
}
