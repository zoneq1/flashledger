package com.flashledger.voucher;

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
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 管理端券创建、列表与发布/下架接口集成测试。
 */
@Testcontainers
@ActiveProfiles("test")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class AdminVoucherApiTest {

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
        jdbc.update("DELETE FROM tb_seckill_voucher WHERE voucher_id > 7");
        jdbc.update("DELETE FROM tb_voucher WHERE id > 7");
        Set<String> keys = redis.keys("seckill:stock:*");
        if (keys != null && !keys.isEmpty()) {
            redis.delete(keys);
        }
    }

    @Test
    void createSeckillVoucherThenPublishAndUnpublish() {
        Login admin = login("13900000000");
        Map<String, Object> body = createBody(1L, 1, 10, "测试秒杀券A");

        ResponseEntity<JsonNode> created = postJson(admin.token(), "/api/v1/admin/voucher", body);
        assertEquals(HttpStatus.OK, created.getStatusCode());
        assertEquals(0, created.getBody().path("code").asInt());
        JsonNode data = created.getBody().path("data");
        long id = data.path("id").asLong();
        assertTrue(id > 7);
        assertEquals(2, data.path("status").asInt());
        assertEquals(1, data.path("type").asInt());
        assertEquals(10, data.path("stock").asInt());
        assertEquals(10, data.path("total").asInt());
        assertEquals(0, data.path("sold").asInt());

        Map<String, Object> stockRow = jdbc.queryForMap(
                "SELECT stock, init_stock, sold FROM tb_seckill_voucher WHERE voucher_id = ?", id);
        assertEquals(10, ((Number) stockRow.get("stock")).intValue());
        assertEquals(10, ((Number) stockRow.get("init_stock")).intValue());
        assertEquals(0, ((Number) stockRow.get("sold")).intValue());

        ResponseEntity<JsonNode> beforePublish = getJson(admin.token(), "/api/v1/voucher/list?shopId=1");
        assertFalse(containsVoucher(beforePublish.getBody().path("data"), id));

        ResponseEntity<JsonNode> published = publish(admin.token(), id, "PUBLISH");
        assertEquals(HttpStatus.OK, published.getStatusCode());
        assertEquals(1, published.getBody().path("data").path("status").asInt());
        assertEquals("10", redis.opsForValue().get("seckill:stock:" + id));

        ResponseEntity<JsonNode> detail = getJson(admin.token(), "/api/v1/voucher/" + id);
        assertEquals(HttpStatus.OK, detail.getStatusCode());
        assertEquals(0, detail.getBody().path("code").asInt());
        assertEquals(10, detail.getBody().path("data").path("stock").asInt());

        ResponseEntity<JsonNode> afterPublish = getJson(admin.token(), "/api/v1/voucher/list?shopId=1");
        assertTrue(containsVoucher(afterPublish.getBody().path("data"), id));

        ResponseEntity<JsonNode> publishedAgain = publish(admin.token(), id, "PUBLISH");
        assertEquals(HttpStatus.OK, publishedAgain.getStatusCode());
        assertEquals(1, publishedAgain.getBody().path("data").path("status").asInt());

        ResponseEntity<JsonNode> unpublished = publish(admin.token(), id, "UNPUBLISH");
        assertEquals(HttpStatus.OK, unpublished.getStatusCode());
        assertEquals(2, unpublished.getBody().path("data").path("status").asInt());
        assertEquals("10", redis.opsForValue().get("seckill:stock:" + id));

        ResponseEntity<JsonNode> afterUnpublish = getJson(admin.token(), "/api/v1/voucher/list?shopId=1");
        assertFalse(containsVoucher(afterUnpublish.getBody().path("data"), id));

        ResponseEntity<JsonNode> unpublishedAgain = publish(admin.token(), id, "UNPUBLISH");
        assertEquals(HttpStatus.OK, unpublishedAgain.getStatusCode());
        assertEquals(2, unpublishedAgain.getBody().path("data").path("status").asInt());
    }

    @Test
    void createOrdinaryVoucherUsesVoucherStock() {
        Login admin = login("13900000000");
        Map<String, Object> body = createBody(1L, 0, 5, "测试普通券A");

        ResponseEntity<JsonNode> created = postJson(admin.token(), "/api/v1/admin/voucher", body);
        assertEquals(HttpStatus.OK, created.getStatusCode());
        JsonNode data = created.getBody().path("data");
        long id = data.path("id").asLong();
        assertEquals(2, data.path("status").asInt());
        assertEquals(0, data.path("type").asInt());
        assertEquals(5, data.path("stock").asInt());
        assertEquals(5, data.path("total").asInt());
        assertEquals(0, data.path("sold").asInt());

        Map<String, Object> voucherRow = jdbc.queryForMap(
                "SELECT stock, sold FROM tb_voucher WHERE id = ?", id);
        assertEquals(5, ((Number) voucherRow.get("stock")).intValue());
        assertEquals(0, ((Number) voucherRow.get("sold")).intValue());
        Integer seckillRows = jdbc.queryForObject(
                "SELECT COUNT(*) FROM tb_seckill_voucher WHERE voucher_id = ?", Integer.class, id);
        assertEquals(0, seckillRows);

        ResponseEntity<JsonNode> published = publish(admin.token(), id, "PUBLISH");
        assertEquals(HttpStatus.OK, published.getStatusCode());
        assertEquals(1, published.getBody().path("data").path("status").asInt());

        ResponseEntity<JsonNode> list = getJson(admin.token(), "/api/v1/voucher/list?shopId=1");
        assertTrue(containsVoucher(list.getBody().path("data"), id));
    }

    @Test
    void listFiltersByShopAndIncludesOffline() {
        Login admin = login("13900000000");
        Map<String, Object> body = createBody(2L, 0, 3, "测试商户二券");
        long id = postJson(admin.token(), "/api/v1/admin/voucher", body)
                .getBody().path("data").path("id").asLong();

        ResponseEntity<JsonNode> shop2 = getJson(admin.token(), "/api/v1/admin/voucher/list?shopId=2");
        assertEquals(HttpStatus.OK, shop2.getStatusCode());
        assertTrue(containsVoucher(shop2.getBody().path("data"), id));
        for (JsonNode item : shop2.getBody().path("data")) {
            assertEquals(2L, item.path("shopId").asLong());
        }

        ResponseEntity<JsonNode> shop1 = getJson(admin.token(), "/api/v1/admin/voucher/list?shopId=1");
        assertFalse(containsVoucher(shop1.getBody().path("data"), id));
    }

    @Test
    void validationAndStateChecksRejectBadRequests() {
        Login admin = login("13900000000");
        LocalDateTime now = LocalDateTime.now();

        Map<String, Object> badWindow = createBody(1L, 1, 10, "时间倒置");
        badWindow.put("beginTime", now.plusDays(1).withNano(0).format(DateTimeFormatter.ISO_LOCAL_DATE_TIME));
        badWindow.put("endTime", now.minusMinutes(1).withNano(0).format(DateTimeFormatter.ISO_LOCAL_DATE_TIME));
        ResponseEntity<JsonNode> badWindowResponse = postJson(admin.token(), "/api/v1/admin/voucher", badWindow);
        assertEquals(HttpStatus.BAD_REQUEST, badWindowResponse.getStatusCode());
        assertEquals(40001, badWindowResponse.getBody().path("code").asInt());

        Map<String, Object> missingTitle = createBody(1L, 1, 10, "缺标题");
        missingTitle.remove("title");
        ResponseEntity<JsonNode> missingTitleResponse = postJson(admin.token(), "/api/v1/admin/voucher", missingTitle);
        assertEquals(HttpStatus.BAD_REQUEST, missingTitleResponse.getStatusCode());
        assertEquals(40001, missingTitleResponse.getBody().path("code").asInt());

        Map<String, Object> zeroStock = createBody(1L, 1, 0, "零库存");
        ResponseEntity<JsonNode> zeroStockResponse = postJson(admin.token(), "/api/v1/admin/voucher", zeroStock);
        assertEquals(HttpStatus.BAD_REQUEST, zeroStockResponse.getStatusCode());
        assertEquals(40001, zeroStockResponse.getBody().path("code").asInt());

        Map<String, Object> unknownShop = createBody(9999L, 1, 10, "不存在商户");
        ResponseEntity<JsonNode> unknownShopResponse = postJson(admin.token(), "/api/v1/admin/voucher", unknownShop);
        assertEquals(HttpStatus.NOT_FOUND, unknownShopResponse.getStatusCode());
        assertEquals(40400, unknownShopResponse.getBody().path("code").asInt());

        long id = postJson(admin.token(), "/api/v1/admin/voucher", createBody(1L, 1, 10, "状态校验券"))
                .getBody().path("data").path("id").asLong();

        ResponseEntity<JsonNode> badAction = publish(admin.token(), id, "TOGGLE");
        assertEquals(HttpStatus.BAD_REQUEST, badAction.getStatusCode());
        assertEquals(40001, badAction.getBody().path("code").asInt());

        jdbc.update("UPDATE tb_voucher SET status = 0 WHERE id = ?", id);
        ResponseEntity<JsonNode> frozen = publish(admin.token(), id, "PUBLISH");
        assertEquals(HttpStatus.CONFLICT, frozen.getStatusCode());
        assertEquals(40903, frozen.getBody().path("code").asInt());

        ResponseEntity<JsonNode> missing = publish(admin.token(), 999999L, "PUBLISH");
        assertEquals(HttpStatus.NOT_FOUND, missing.getStatusCode());
        assertEquals(40400, missing.getBody().path("code").asInt());
    }

    @Test
    void adminOnlyForVoucherAdminEndpoints() {
        Login user = login("13900000051");

        ResponseEntity<JsonNode> create = postJson(user.token(), "/api/v1/admin/voucher",
                createBody(1L, 1, 10, "越权创建"));
        assertEquals(HttpStatus.FORBIDDEN, create.getStatusCode());
        assertEquals(40300, create.getBody().path("code").asInt());

        ResponseEntity<JsonNode> list = getJson(user.token(), "/api/v1/admin/voucher/list");
        assertEquals(HttpStatus.FORBIDDEN, list.getStatusCode());
        assertEquals(40300, list.getBody().path("code").asInt());

        ResponseEntity<JsonNode> publish = publish(user.token(), 1L, "PUBLISH");
        assertEquals(HttpStatus.FORBIDDEN, publish.getStatusCode());
        assertEquals(40300, publish.getBody().path("code").asInt());

        ResponseEntity<JsonNode> noToken = getJson(null, "/api/v1/admin/voucher/list");
        assertEquals(HttpStatus.UNAUTHORIZED, noToken.getStatusCode());
        assertEquals(40100, noToken.getBody().path("code").asInt());
    }

    private Map<String, Object> createBody(Long shopId, int type, int stock, String title) {
        DateTimeFormatter formatter = DateTimeFormatter.ISO_LOCAL_DATE_TIME;
        LocalDateTime now = LocalDateTime.now().withNano(0);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("shopId", shopId);
        body.put("title", title);
        body.put("subTitle", "测试副标题");
        body.put("rules", "测试使用规则");
        body.put("payValue", 9.90);
        body.put("actualValue", 20.00);
        body.put("type", type);
        body.put("stock", stock);
        body.put("beginTime", now.minusMinutes(5).format(formatter));
        body.put("endTime", now.plusDays(1).format(formatter));
        return body;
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

    private ResponseEntity<JsonNode> publish(String token, long id, String action) {
        return postJson(token, "/api/v1/admin/voucher/" + id + "/publish", Map.of("action", action));
    }

    private boolean containsVoucher(JsonNode list, long id) {
        for (JsonNode item : list) {
            if (item.path("id").asLong() == id) {
                return true;
            }
        }
        return false;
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
