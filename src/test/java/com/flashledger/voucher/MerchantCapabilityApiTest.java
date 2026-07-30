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

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 商户端券与对账权限集成测试：本店操作、跨店拒绝、停用后失效、管理员不借用商户接口。
 */
@Testcontainers
@ActiveProfiles("test")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class MerchantCapabilityApiTest {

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
        jdbc.update("DELETE FROM tb_user WHERE phone LIKE '1393333%'");
        jdbc.update("DELETE FROM tb_seckill_voucher WHERE voucher_id > 7");
        jdbc.update("DELETE FROM tb_voucher WHERE id > 7");
        jdbc.update("DELETE FROM tb_reconcile_snapshot");
        jdbc.update("UPDATE tb_user SET role = 2, shop_id = 1, status = 1 WHERE phone = '13700000000'");
        Set<String> keys = redis.keys("seckill:stock:*");
        if (keys != null && !keys.isEmpty()) {
            redis.delete(keys);
        }
    }

    @Test
    void merchantCreatesListsAndPublishesOwnVoucher() {
        Login merchant = login("13700000000");
        ResponseEntity<JsonNode> created = postJson(merchant.token(), "/api/v1/merchant/voucher",
                createBody(1L, 1, 5, "商户自建秒杀券"));
        assertEquals(HttpStatus.OK, created.getStatusCode());
        JsonNode data = created.getBody().path("data");
        long id = data.path("id").asLong();
        assertTrue(id > 7);
        assertEquals(1L, data.path("shopId").asLong());
        assertEquals(2, data.path("status").asInt());
        assertEquals(5, data.path("stock").asInt());

        ResponseEntity<JsonNode> list = getJson(merchant.token(), "/api/v1/merchant/voucher/list");
        assertEquals(HttpStatus.OK, list.getStatusCode());
        JsonNode items = list.getBody().path("data");
        assertTrue(containsVoucher(items, id));
        assertFalse(containsVoucher(items, 3L));
        for (JsonNode item : items) {
            assertEquals(1L, item.path("shopId").asLong());
        }

        ResponseEntity<JsonNode> published = postJson(merchant.token(),
                "/api/v1/merchant/voucher/" + id + "/publish", Map.of("action", "PUBLISH"));
        assertEquals(HttpStatus.OK, published.getStatusCode());
        assertEquals(1, published.getBody().path("data").path("status").asInt());
        assertEquals("5", redis.opsForValue().get("seckill:stock:" + id));

        ResponseEntity<JsonNode> detail = getJson(merchant.token(), "/api/v1/voucher/" + id);
        assertEquals(HttpStatus.OK, detail.getStatusCode());
        assertEquals(0, detail.getBody().path("code").asInt());

        ResponseEntity<JsonNode> unpublished = postJson(merchant.token(),
                "/api/v1/merchant/voucher/" + id + "/publish", Map.of("action", "UNPUBLISH"));
        assertEquals(HttpStatus.OK, unpublished.getStatusCode());
        assertEquals(2, unpublished.getBody().path("data").path("status").asInt());
    }

    @Test
    void merchantCannotTouchOtherShopAndAdminCannotUseMerchantApi() {
        Login merchant = login("13700000000");

        ResponseEntity<JsonNode> otherShopCreate = postJson(merchant.token(), "/api/v1/merchant/voucher",
                createBody(2L, 0, 5, "跨店创建券"));
        assertEquals(HttpStatus.FORBIDDEN, otherShopCreate.getStatusCode());
        assertEquals(40300, otherShopCreate.getBody().path("code").asInt());
        Integer createdRows = jdbc.queryForObject(
                "SELECT COUNT(*) FROM tb_voucher WHERE title = '跨店创建券'", Integer.class);
        assertEquals(0, createdRows);

        ResponseEntity<JsonNode> otherShopPublish = postJson(merchant.token(),
                "/api/v1/merchant/voucher/3/publish", Map.of("action", "UNPUBLISH"));
        assertEquals(HttpStatus.FORBIDDEN, otherShopPublish.getStatusCode());
        assertEquals(40300, otherShopPublish.getBody().path("code").asInt());
        Integer voucherStatus = jdbc.queryForObject(
                "SELECT status FROM tb_voucher WHERE id = 3", Integer.class);
        assertEquals(1, voucherStatus);

        Login admin = login("13900000000");
        ResponseEntity<JsonNode> adminCreate = postJson(admin.token(), "/api/v1/merchant/voucher",
                createBody(1L, 0, 5, "管理员调商户接口"));
        assertEquals(HttpStatus.FORBIDDEN, adminCreate.getStatusCode());
        assertEquals(40300, adminCreate.getBody().path("code").asInt());

        ResponseEntity<JsonNode> adminList = getJson(admin.token(), "/api/v1/merchant/voucher/list");
        assertEquals(HttpStatus.FORBIDDEN, adminList.getStatusCode());

        ResponseEntity<JsonNode> adminDiff = getJson(admin.token(),
                "/api/v1/merchant/reconcile/diff?voucherId=1");
        assertEquals(HttpStatus.FORBIDDEN, adminDiff.getStatusCode());

        Login ordinary = login("13933339999");
        ResponseEntity<JsonNode> ordinaryCreate = postJson(ordinary.token(), "/api/v1/merchant/voucher",
                createBody(1L, 0, 5, "普通用户调商户接口"));
        assertEquals(HttpStatus.FORBIDDEN, ordinaryCreate.getStatusCode());

        ResponseEntity<JsonNode> noToken = getJson(null, "/api/v1/merchant/voucher/list");
        assertEquals(HttpStatus.UNAUTHORIZED, noToken.getStatusCode());
        assertEquals(40100, noToken.getBody().path("code").asInt());
    }

    @Test
    void merchantReadsOnlyOwnShopReconcileDiff() {
        jdbc.update("INSERT INTO tb_reconcile_snapshot "
                        + "(voucher_id, stat_time, init_stock, db_sold, redis_stock, in_flight, diff, "
                        + "diff_type, detail) VALUES (?, NOW(3), 10, 5, 4, 0, 1, 'MISSING_ORDER', ?)",
                1L, "[{\"reason\":\"MISSING_ORDER\",\"orderId\":123,\"userId\":456}]");
        jdbc.update("INSERT INTO tb_reconcile_snapshot "
                        + "(voucher_id, stat_time, init_stock, db_sold, redis_stock, in_flight, diff, "
                        + "diff_type, detail) VALUES (?, NOW(3), 10, 5, 5, 0, 0, 'CONSISTENT', NULL)",
                3L);

        Login merchant = login("13700000000");
        ResponseEntity<JsonNode> own = getJson(merchant.token(),
                "/api/v1/merchant/reconcile/diff?voucherId=1");
        assertEquals(HttpStatus.OK, own.getStatusCode());
        assertEquals(1, own.getBody().path("data").path("voucherId").asInt());
        assertEquals(1, own.getBody().path("data").path("diff").asInt());
        assertEquals("MISSING_ORDER", own.getBody().path("data").path("details").get(0).path("reason").asText());

        ResponseEntity<JsonNode> other = getJson(merchant.token(),
                "/api/v1/merchant/reconcile/diff?voucherId=3");
        assertEquals(HttpStatus.FORBIDDEN, other.getStatusCode());
        assertEquals(40300, other.getBody().path("code").asInt());

        ResponseEntity<JsonNode> missingVoucher = getJson(merchant.token(),
                "/api/v1/merchant/reconcile/diff?voucherId=999999");
        assertEquals(HttpStatus.NOT_FOUND, missingVoucher.getStatusCode());
        assertEquals(40400, missingVoucher.getBody().path("code").asInt());

        jdbc.update("DELETE FROM tb_reconcile_snapshot WHERE voucher_id = 1");
        ResponseEntity<JsonNode> noSnapshot = getJson(merchant.token(),
                "/api/v1/merchant/reconcile/diff?voucherId=1");
        assertEquals(HttpStatus.NOT_FOUND, noSnapshot.getStatusCode());
        assertEquals(40400, noSnapshot.getBody().path("code").asInt());
    }

    @Test
    void disabledMerchantLosesCapabilitiesWithExistingToken() {
        Login admin = login("13900000000");
        ResponseEntity<JsonNode> createdMerchant = postJson(admin.token(), "/api/v1/admin/merchant",
                Map.of("phone", "13933330001", "shopId", 2));
        assertEquals(HttpStatus.OK, createdMerchant.getStatusCode());
        long merchantId = createdMerchant.getBody().path("data").path("id").asLong();

        Login merchant = login("13933330001");
        assertEquals(2, merchant.role());
        ResponseEntity<JsonNode> before = postJson(merchant.token(), "/api/v1/merchant/voucher",
                createBody(2L, 0, 3, "停用前创建券"));
        assertEquals(HttpStatus.OK, before.getStatusCode());

        ResponseEntity<JsonNode> disabled = postJson(admin.token(),
                "/api/v1/admin/merchant/" + merchantId + "/status", Map.of("status", 0));
        assertEquals(HttpStatus.OK, disabled.getStatusCode());

        ResponseEntity<JsonNode> afterCreate = postJson(merchant.token(), "/api/v1/merchant/voucher",
                createBody(2L, 0, 3, "停用后创建券"));
        assertEquals(HttpStatus.UNAUTHORIZED, afterCreate.getStatusCode());
        assertEquals(40100, afterCreate.getBody().path("code").asInt());

        ResponseEntity<JsonNode> afterList = getJson(merchant.token(), "/api/v1/merchant/voucher/list");
        assertEquals(HttpStatus.UNAUTHORIZED, afterList.getStatusCode());

        ResponseEntity<JsonNode> afterDiff = getJson(merchant.token(),
                "/api/v1/merchant/reconcile/diff?voucherId=3");
        assertEquals(HttpStatus.UNAUTHORIZED, afterDiff.getStatusCode());

        ResponseEntity<JsonNode> afterDaily = getJson(merchant.token(),
                "/api/v1/settlement/daily?shopId=2&date=" + LocalDate.now());
        assertEquals(HttpStatus.UNAUTHORIZED, afterDaily.getStatusCode());
        assertEquals(40100, afterDaily.getBody().path("code").asInt());

        ResponseEntity<JsonNode> afterVerify = postJson(merchant.token(), "/api/v1/verify",
                Map.of("verifyCode", "DISABLED0001", "shopId", 2));
        assertEquals(HttpStatus.UNAUTHORIZED, afterVerify.getStatusCode());
        assertEquals(40100, afterVerify.getBody().path("code").asInt());

        ResponseEntity<JsonNode> enabled = postJson(admin.token(),
                "/api/v1/admin/merchant/" + merchantId + "/status", Map.of("status", 1));
        assertEquals(HttpStatus.OK, enabled.getStatusCode());
        Login merchantAgain = login("13933330001");
        ResponseEntity<JsonNode> afterEnable = postJson(merchantAgain.token(), "/api/v1/merchant/voucher",
                createBody(2L, 0, 3, "启用后创建券"));
        assertEquals(HttpStatus.OK, afterEnable.getStatusCode());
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

    private boolean containsVoucher(JsonNode list, long id) {
        for (JsonNode item : list) {
            if (item.path("id").asLong() == id) {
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

    private Login login(String phone) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        HttpEntity<Map<String, String>> request = new HttpEntity<>(
                Map.of("phone", phone, "code", "123456"), headers);
        ResponseEntity<JsonNode> response = rest.postForEntity(
                "/api/v1/auth/login", request, JsonNode.class);
        assertEquals(HttpStatus.OK, response.getStatusCode());
        JsonNode data = response.getBody().path("data");
        JsonNode user = data.path("user");
        Long shopId = user.path("shopId").isNull() ? null : user.path("shopId").asLong();
        return new Login(data.path("token").asText(), user.path("role").asInt(), shopId);
    }

    private record Login(String token, int role, Long shopId) {
    }
}
