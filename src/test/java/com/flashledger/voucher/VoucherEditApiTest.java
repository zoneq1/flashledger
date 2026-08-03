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

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 券编辑集成测试：商户编辑本店下架券、权限与状态校验、管理员编辑任意券。
 */
@Testcontainers
@ActiveProfiles("test")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class VoucherEditApiTest {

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
        jdbc.update("UPDATE tb_user SET role = 2, shop_id = 1, status = 1, nick_name = '商户管理员' "
                + "WHERE phone = '13700000000'");
        Set<String> stockKeys = redis.keys("seckill:stock:*");
        if (stockKeys != null && !stockKeys.isEmpty()) {
            redis.delete(stockKeys);
        }
    }

    @Test
    void merchantEditsOwnOfflineVoucherAndRefreshesDetailCache() {
        Login merchant = login("13700000000");
        ResponseEntity<JsonNode> created = postJson(merchant.token(), "/api/v1/merchant/voucher",
                createBody(1L, 1, 6, "编辑前秒杀券"));
        assertEquals(HttpStatus.OK, created.getStatusCode());
        long id = created.getBody().path("data").path("id").asLong();

        // 上架并读一次详情，让旧标题进入详情缓存
        assertOk(postJson(merchant.token(), "/api/v1/merchant/voucher/" + id + "/publish",
                Map.of("action", "PUBLISH")));
        assertOk(getJson(merchant.token(), "/api/v1/voucher/" + id));
        // 下架后编辑
        assertOk(postJson(merchant.token(), "/api/v1/merchant/voucher/" + id + "/publish",
                Map.of("action", "UNPUBLISH")));

        LocalDateTime begin = LocalDateTime.now().withNano(0).plusHours(1);
        LocalDateTime end = begin.plusDays(1);
        DateTimeFormatter formatter = DateTimeFormatter.ISO_LOCAL_DATE_TIME;
        Map<String, Object> body = updateBody("编辑后秒杀券", "新副标题", "新规则",
                8.80, 30.00, begin.format(formatter), end.format(formatter));
        // 越权字段必须被忽略
        body.put("stock", 999);
        body.put("type", 0);
        body.put("shopId", 2);
        body.put("status", 1);
        ResponseEntity<JsonNode> updated = putJson(merchant.token(),
                "/api/v1/merchant/voucher/" + id, body);
        assertEquals(HttpStatus.OK, updated.getStatusCode());
        JsonNode data = updated.getBody().path("data");
        assertEquals("编辑后秒杀券", data.path("title").asText());
        assertEquals(2, data.path("status").asInt());
        assertEquals(1L, data.path("shopId").asLong());
        assertEquals(6, data.path("stock").asInt());

        Map<String, Object> row = jdbc.queryForMap(
                "SELECT title, sub_title, rules, pay_value, actual_value, begin_time, end_time, "
                        + "type, shop_id, status FROM tb_voucher WHERE id = ?", id);
        assertEquals("编辑后秒杀券", row.get("title"));
        assertEquals("新副标题", row.get("sub_title"));
        assertEquals("新规则", row.get("rules"));
        assertEquals(0, new BigDecimal("8.80").compareTo((BigDecimal) row.get("pay_value")));
        assertEquals(0, new BigDecimal("30.00").compareTo((BigDecimal) row.get("actual_value")));
        assertEquals(begin, row.get("begin_time"));
        assertEquals(end, row.get("end_time"));
        assertEquals(1, ((Number) row.get("type")).intValue());
        assertEquals(1L, ((Number) row.get("shop_id")).longValue());
        assertEquals(2, ((Number) row.get("status")).intValue());

        Map<String, Object> seckill = jdbc.queryForMap(
                "SELECT init_stock, stock, sold, begin_time, end_time FROM tb_seckill_voucher "
                        + "WHERE voucher_id = ?", id);
        assertEquals(6, ((Number) seckill.get("init_stock")).intValue());
        assertEquals(6, ((Number) seckill.get("stock")).intValue());
        assertEquals(0, ((Number) seckill.get("sold")).intValue());
        assertEquals(begin, seckill.get("begin_time"));
        assertEquals(end, seckill.get("end_time"));

        // 重新上架后详情应为新标题，且库存键按未售库存初始化
        assertOk(postJson(merchant.token(), "/api/v1/merchant/voucher/" + id + "/publish",
                Map.of("action", "PUBLISH")));
        ResponseEntity<JsonNode> detail = getJson(merchant.token(), "/api/v1/voucher/" + id);
        assertOk(detail);
        assertEquals("编辑后秒杀券", detail.getBody().path("data").path("title").asText());
        assertEquals("6", redis.opsForValue().get("seckill:stock:" + id));
    }

    @Test
    void editingStateOwnershipAndValidationChecks() {
        Login merchant = login("13700000000");
        ResponseEntity<JsonNode> created = postJson(merchant.token(), "/api/v1/merchant/voucher",
                createBody(1L, 0, 3, "状态校验普通券"));
        assertEquals(HttpStatus.OK, created.getStatusCode());
        long id = created.getBody().path("data").path("id").asLong();

        // 上架状态禁止编辑
        assertOk(postJson(merchant.token(), "/api/v1/merchant/voucher/" + id + "/publish",
                Map.of("action", "PUBLISH")));
        ResponseEntity<JsonNode> onlineEdit = putJson(merchant.token(),
                "/api/v1/merchant/voucher/" + id, updateBody("上架时改名", null, null, 9.90, 20.00,
                        "2026-12-20T10:00:00", "2026-12-22T10:00:00"));
        assertEquals(HttpStatus.CONFLICT, onlineEdit.getStatusCode());
        assertEquals(40903, onlineEdit.getBody().path("code").asInt());
        assertOk(postJson(merchant.token(), "/api/v1/merchant/voucher/" + id + "/publish",
                Map.of("action", "UNPUBLISH")));

        // 他店券：先校验归属再校验状态
        String beforeTitle = jdbc.queryForObject("SELECT title FROM tb_voucher WHERE id = 3", String.class);
        ResponseEntity<JsonNode> otherShop = putJson(merchant.token(),
                "/api/v1/merchant/voucher/3", updateBody("跨店改名", null, null, 9.90, 20.00,
                        "2026-12-20T10:00:00", "2026-12-22T10:00:00"));
        assertEquals(HttpStatus.FORBIDDEN, otherShop.getStatusCode());
        assertEquals(40300, otherShop.getBody().path("code").asInt());
        assertEquals(beforeTitle, jdbc.queryForObject("SELECT title FROM tb_voucher WHERE id = 3", String.class));

        // 不存在
        ResponseEntity<JsonNode> missing = putJson(merchant.token(), "/api/v1/merchant/voucher/9999999",
                updateBody("不存在", null, null, 9.90, 20.00, "2026-12-20T10:00:00", "2026-12-22T10:00:00"));
        assertEquals(HttpStatus.NOT_FOUND, missing.getStatusCode());
        assertEquals(40400, missing.getBody().path("code").asInt());

        // 活动时间非法
        ResponseEntity<JsonNode> badTime = putJson(merchant.token(),
                "/api/v1/merchant/voucher/" + id, updateBody("时间非法", null, null, 9.90, 20.00,
                        "2026-12-22T10:00:00", "2026-12-20T10:00:00"));
        assertEquals(HttpStatus.BAD_REQUEST, badTime.getStatusCode());
        assertEquals(40001, badTime.getBody().path("code").asInt());

        // 必填缺失
        Map<String, Object> noTitle = updateBody("x", null, null, 9.90, 20.00,
                "2026-12-20T10:00:00", "2026-12-22T10:00:00");
        noTitle.put("title", " ");
        ResponseEntity<JsonNode> invalid = putJson(merchant.token(),
                "/api/v1/merchant/voucher/" + id, noTitle);
        assertEquals(HttpStatus.BAD_REQUEST, invalid.getStatusCode());
        assertEquals(40001, invalid.getBody().path("code").asInt());

        // 冻结状态（status=0）禁止编辑
        jdbc.update("UPDATE tb_voucher SET status = 0 WHERE id = ?", id);
        ResponseEntity<JsonNode> frozenEdit = putJson(merchant.token(),
                "/api/v1/merchant/voucher/" + id, updateBody("冻结时改名", null, null, 9.90, 20.00,
                        "2026-12-20T10:00:00", "2026-12-22T10:00:00"));
        assertEquals(HttpStatus.CONFLICT, frozenEdit.getStatusCode());
        assertEquals(40903, frozenEdit.getBody().path("code").asInt());
        jdbc.update("UPDATE tb_voucher SET status = 2 WHERE id = ?", id);

        // 管理员、普通用户调用商户接口均拒绝，未登录 401
        Login admin = login("13900000000");
        ResponseEntity<JsonNode> adminCall = putJson(admin.token(), "/api/v1/merchant/voucher/" + id,
                updateBody("管理员调商户接口", null, null, 9.90, 20.00,
                        "2026-12-20T10:00:00", "2026-12-22T10:00:00"));
        assertEquals(HttpStatus.FORBIDDEN, adminCall.getStatusCode());
        assertEquals(40300, adminCall.getBody().path("code").asInt());

        Login ordinary = login("13933339999");
        ResponseEntity<JsonNode> ordinaryCall = putJson(ordinary.token(), "/api/v1/merchant/voucher/" + id,
                updateBody("普通用户调商户接口", null, null, 9.90, 20.00,
                        "2026-12-20T10:00:00", "2026-12-22T10:00:00"));
        assertEquals(HttpStatus.FORBIDDEN, ordinaryCall.getStatusCode());

        ResponseEntity<JsonNode> noToken = putJson(null, "/api/v1/merchant/voucher/" + id,
                updateBody("匿名", null, null, 9.90, 20.00, "2026-12-20T10:00:00", "2026-12-22T10:00:00"));
        assertEquals(HttpStatus.UNAUTHORIZED, noToken.getStatusCode());
        assertEquals(40100, noToken.getBody().path("code").asInt());

        // 停用商户的既有 token 视为未登录，不能再编辑
        jdbc.update("UPDATE tb_user SET status = 0 WHERE phone = '13700000000'");
        ResponseEntity<JsonNode> disabledCall = putJson(merchant.token(), "/api/v1/merchant/voucher/" + id,
                updateBody("停用后改名", null, null, 9.90, 20.00, "2026-12-20T10:00:00", "2026-12-22T10:00:00"));
        assertEquals(HttpStatus.UNAUTHORIZED, disabledCall.getStatusCode());
        assertEquals(40100, disabledCall.getBody().path("code").asInt());
    }

    @Test
    void adminEditsAnyOfflineVoucher() {
        Login admin = login("13900000000");
        ResponseEntity<JsonNode> created = postJson(admin.token(), "/api/v1/admin/voucher",
                createBody(2L, 0, 8, "管理员编辑前"));
        assertEquals(HttpStatus.OK, created.getStatusCode());
        long id = created.getBody().path("data").path("id").asLong();

        LocalDateTime begin = LocalDateTime.now().withNano(0).plusHours(1);
        LocalDateTime end = begin.plusDays(1);
        DateTimeFormatter formatter = DateTimeFormatter.ISO_LOCAL_DATE_TIME;
        ResponseEntity<JsonNode> updated = putJson(admin.token(), "/api/v1/admin/voucher/" + id,
                updateBody("管理员编辑后", "新副标题", "新规则", 12.50, 40.00,
                        begin.format(formatter), end.format(formatter)));
        assertEquals(HttpStatus.OK, updated.getStatusCode());
        JsonNode data = updated.getBody().path("data");
        assertEquals("管理员编辑后", data.path("title").asText());
        assertEquals(2L, data.path("shopId").asLong());
        assertEquals(8, data.path("stock").asInt());
        assertEquals(2, data.path("status").asInt());

        Map<String, Object> row = jdbc.queryForMap(
                "SELECT title, sub_title, rules, pay_value, actual_value, shop_id, type, status "
                        + "FROM tb_voucher WHERE id = ?", id);
        assertEquals("管理员编辑后", row.get("title"));
        assertEquals("新副标题", row.get("sub_title"));
        assertEquals("新规则", row.get("rules"));
        assertEquals(0, new BigDecimal("12.50").compareTo((BigDecimal) row.get("pay_value")));
        assertEquals(0, new BigDecimal("40.00").compareTo((BigDecimal) row.get("actual_value")));
        assertEquals(2L, ((Number) row.get("shop_id")).longValue());
        assertEquals(0, ((Number) row.get("type")).intValue());
        assertEquals(2, ((Number) row.get("status")).intValue());

        // 上架后禁止编辑
        assertOk(postJson(admin.token(), "/api/v1/admin/voucher/" + id + "/publish",
                Map.of("action", "PUBLISH")));
        ResponseEntity<JsonNode> onlineEdit = putJson(admin.token(), "/api/v1/admin/voucher/" + id,
                updateBody("上架后改名", null, null, 12.50, 40.00,
                        "2026-12-20T09:00:00", "2026-12-23T09:00:00"));
        assertEquals(HttpStatus.CONFLICT, onlineEdit.getStatusCode());
        assertEquals(40903, onlineEdit.getBody().path("code").asInt());

        // 仅管理员可调用，非管理员/商户/未登录被拒绝
        Login merchant = login("13700000000");
        ResponseEntity<JsonNode> merchantCall = putJson(merchant.token(), "/api/v1/admin/voucher/" + id,
                updateBody("商户调管理员接口", null, null, 12.50, 40.00,
                        "2026-12-20T09:00:00", "2026-12-23T09:00:00"));
        assertEquals(HttpStatus.FORBIDDEN, merchantCall.getStatusCode());
        assertEquals(40300, merchantCall.getBody().path("code").asInt());

        Login ordinary = login("13933339998");
        ResponseEntity<JsonNode> ordinaryCall = putJson(ordinary.token(), "/api/v1/admin/voucher/" + id,
                updateBody("普通用户调管理员接口", null, null, 12.50, 40.00,
                        "2026-12-20T09:00:00", "2026-12-23T09:00:00"));
        assertEquals(HttpStatus.FORBIDDEN, ordinaryCall.getStatusCode());

        ResponseEntity<JsonNode> noToken = putJson(null, "/api/v1/admin/voucher/" + id,
                updateBody("匿名调管理员接口", null, null, 12.50, 40.00,
                        "2026-12-20T09:00:00", "2026-12-23T09:00:00"));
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

    private Map<String, Object> updateBody(String title, String subTitle, String rules,
                                           double payValue, double actualValue,
                                           String beginTime, String endTime) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("title", title);
        body.put("subTitle", subTitle);
        body.put("rules", rules);
        body.put("payValue", payValue);
        body.put("actualValue", actualValue);
        body.put("beginTime", beginTime);
        body.put("endTime", endTime);
        return body;
    }

    private void assertOk(ResponseEntity<JsonNode> response) {
        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertTrue(response.getBody() != null && response.getBody().path("code").asInt() == 0);
    }

    private ResponseEntity<JsonNode> postJson(String token, String path, Object body) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        if (token != null) {
            headers.setBearerAuth(token);
        }
        return rest.exchange(path, HttpMethod.POST, new HttpEntity<>(body, headers), JsonNode.class);
    }

    private ResponseEntity<JsonNode> putJson(String token, String path, Object body) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        if (token != null) {
            headers.setBearerAuth(token);
        }
        return rest.exchange(path, HttpMethod.PUT, new HttpEntity<>(body, headers), JsonNode.class);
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
