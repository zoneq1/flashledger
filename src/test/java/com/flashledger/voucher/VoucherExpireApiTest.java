package com.flashledger.voucher;

import com.fasterxml.jackson.databind.JsonNode;
import com.flashledger.infra.mq.OrderProducer;
import com.flashledger.infra.mq.TimeoutProducer;
import com.flashledger.voucher.service.VoucherExpireService;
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
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 秒杀券过期自动下架与过期券编辑后重新上架集成测试。
 */
@Testcontainers
@ActiveProfiles("test")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class VoucherExpireApiTest {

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
    @Autowired
    private VoucherExpireService voucherExpireService;

    @BeforeEach
    void prepare() {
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
    void expireOnlyDelistsExpiredOnlineSeckillVouchersAndListHidesExpired() {
        LocalDateTime now = LocalDateTime.now();
        insertVoucher(9001L, 1, 1, now.minusHours(2), now.minusHours(1), 5);
        insertVoucher(9002L, 1, 1, now.minusHours(1), now.plusHours(1), 5);
        insertVoucher(9003L, 1, 0, now.minusHours(2), now.minusHours(1), 5);
        insertVoucher(9004L, 1, 2, now.minusHours(2), now.minusHours(1), 5);
        insertVoucher(9005L, 0, 1, now.minusHours(2), now.minusHours(1), 10);
        insertVoucher(9006L, 0, 1, now.minusHours(1), now.plusHours(1), 10);

        voucherExpireService.expire();

        assertEquals(3, statusOf(9001L));
        assertEquals(1, statusOf(9002L));
        assertEquals(0, statusOf(9003L));
        assertEquals(2, statusOf(9004L));
        // 自动过期只处理秒杀券，普通券状态保持不动
        assertEquals(1, statusOf(9005L));
        assertEquals(1, statusOf(9006L));

        Set<Long> listed = listVoucherIds(login("13800000008").token(), 1L);
        assertFalse(listed.contains(9001L), "过期秒杀券不应出现在首页列表");
        assertTrue(listed.contains(9002L), "未过期秒杀券应正常展示");
        assertFalse(listed.contains(9003L), "冻结券不应出现在首页列表");
        assertFalse(listed.contains(9004L), "下架券不应出现在首页列表");
        assertFalse(listed.contains(9005L), "已过结束时间的券不应出现在首页列表");
        assertTrue(listed.contains(9006L), "未过期普通券应正常展示");
    }

    @Test
    void expiredVoucherCannotBePublishedUntilTimeExtendedThenCanRepublish() {
        LocalDateTime now = LocalDateTime.now().withNano(0);
        insertVoucher(9010L, 1, 1, now.minusHours(2), now.minusHours(1), 4);
        insertVoucher(9011L, 1, 3, now.minusHours(2), now.minusHours(1), 4);
        voucherExpireService.expire();
        assertEquals(3, statusOf(9010L));

        Login merchant = login("13700000000");
        // 未延长结束时间时不能发布
        ResponseEntity<JsonNode> stillExpired = postJson(merchant.token(),
                "/api/v1/merchant/voucher/9011/publish", Map.of("action", "PUBLISH"));
        assertEquals(HttpStatus.CONFLICT, stillExpired.getStatusCode());
        assertEquals(40903, stillExpired.getBody().path("code").asInt());

        // 过期券可编辑，改完时间后保持过期状态，等待重新发布
        ResponseEntity<JsonNode> edited = putJson(merchant.token(), "/api/v1/merchant/voucher/9010",
                updateBody("过期后重新编辑", now.minusHours(1), now.plusDays(2)));
        assertEquals(HttpStatus.OK, edited.getStatusCode());
        assertEquals(3, edited.getBody().path("data").path("status").asInt());
        assertEquals(3, statusOf(9010L));
        assertEquals("过期后重新编辑", jdbc.queryForObject(
                "SELECT title FROM tb_voucher WHERE id = 9010", String.class));
        assertEquals(Timestamp.valueOf(now.plusDays(2)), jdbc.queryForObject(
                "SELECT end_time FROM tb_seckill_voucher WHERE voucher_id = 9010", Timestamp.class));

        // 重新上架成功，Redis 库存 key 按新结束时间设置
        ResponseEntity<JsonNode> published = postJson(merchant.token(),
                "/api/v1/merchant/voucher/9010/publish", Map.of("action", "PUBLISH"));
        assertEquals(HttpStatus.OK, published.getStatusCode());
        assertEquals(1, published.getBody().path("data").path("status").asInt());
        assertEquals(1, statusOf(9010L));
        String stock = redis.opsForValue().get("seckill:stock:9010");
        assertNotNull(stock);
        assertEquals("4", stock);
        Long ttl = redis.getExpire("seckill:stock:9010");
        assertNotNull(ttl);
        assertTrue(ttl != null && ttl > 0);
    }

    @Test
    void adminCanEditAndRepublishExpiredVoucherOfAnyShop() {
        LocalDateTime now = LocalDateTime.now().withNano(0);
        insertVoucher(9020L, 1, 3, now.minusHours(2), now.minusHours(1), 6);
        Login admin = login("13900000000");
        ResponseEntity<JsonNode> edited = putJson(admin.token(), "/api/v1/admin/voucher/9020",
                updateBody("管理员延长过期券", now.minusMinutes(5), now.plusDays(1)));
        assertEquals(HttpStatus.OK, edited.getStatusCode());
        assertEquals(3, edited.getBody().path("data").path("status").asInt());

        ResponseEntity<JsonNode> published = postJson(admin.token(),
                "/api/v1/admin/voucher/9020/publish", Map.of("action", "PUBLISH"));
        assertEquals(HttpStatus.OK, published.getStatusCode());
        assertEquals(1, published.getBody().path("data").path("status").asInt());
        assertEquals(1, statusOf(9020L));

        // 冻结券仍不可编辑
        jdbc.update("UPDATE tb_voucher SET status = 0 WHERE id = 9020");
        ResponseEntity<JsonNode> frozen = putJson(admin.token(), "/api/v1/admin/voucher/9020",
                updateBody("冻结券改名", now.minusMinutes(5), now.plusDays(1)));
        assertEquals(HttpStatus.CONFLICT, frozen.getStatusCode());
        assertEquals(40903, frozen.getBody().path("code").asInt());
    }

    private int statusOf(long id) {
        Integer status = jdbc.queryForObject("SELECT status FROM tb_voucher WHERE id = ?", Integer.class, id);
        return status == null ? -1 : status;
    }

    private void insertVoucher(long id, int type, int status,
                               LocalDateTime begin, LocalDateTime end, int stock) {
        jdbc.update("INSERT INTO tb_voucher (id, shop_id, title, sub_title, rules, pay_value, actual_value, "
                        + "type, status, stock, sold, begin_time, end_time) "
                        + "VALUES (?, 1, ?, '副标题', '规则', 9.90, 20.00, ?, ?, ?, 0, ?, ?)",
                id, "测试券" + id, type, status, type == 1 ? 0 : stock,
                Timestamp.valueOf(begin), Timestamp.valueOf(end));
        if (type == 1) {
            jdbc.update("INSERT INTO tb_seckill_voucher (voucher_id, stock, init_stock, sold, begin_time, end_time) "
                            + "VALUES (?, ?, ?, 0, ?, ?)",
                    id, stock, stock, Timestamp.valueOf(begin), Timestamp.valueOf(end));
        }
    }

    private Set<Long> listVoucherIds(String token, Long shopId) {
        ResponseEntity<JsonNode> response = getJson(token, "/api/v1/voucher/list?shopId=" + shopId);
        assertEquals(HttpStatus.OK, response.getStatusCode());
        Set<Long> ids = new HashSet<>();
        for (JsonNode node : response.getBody().path("data")) {
            ids.add(node.path("id").asLong());
        }
        return ids;
    }

    private Map<String, Object> updateBody(String title, LocalDateTime begin, LocalDateTime end) {
        DateTimeFormatter formatter = DateTimeFormatter.ISO_LOCAL_DATE_TIME;
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("title", title);
        body.put("subTitle", "新副标题");
        body.put("rules", "新规则");
        body.put("payValue", 8.80);
        body.put("actualValue", 30.00);
        body.put("beginTime", begin.format(formatter));
        body.put("endTime", end.format(formatter));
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
