package com.flashledger.verify;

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
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * W7-B 撤销核销集成测试：权限、状态、草稿冲正、已确认拒绝、同码再核销。
 */
@Testcontainers
@ActiveProfiles("test")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class RevokeApiTest {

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
    private StringRedisTemplate redis;

    @BeforeEach
    void prepare() {
        jdbc.update("DELETE FROM tb_voucher_order");
        jdbc.update("DELETE FROM tb_local_message");
        jdbc.update("DELETE FROM tb_settlement_daily");
        jdbc.update("DELETE FROM tb_wallet_ledger");
        jdbc.update("DELETE FROM tb_merchant_wallet");
        jdbc.update("UPDATE tb_user SET role = 2, shop_id = 1, status = 1 WHERE phone = '13700000000'");
        Set<String> keys = redis.keys("seckill:verify:used:*");
        if (keys != null && !keys.isEmpty()) {
            redis.delete(keys);
        }
    }

    @Test
    void verifyThenRevokeDraftSettlementAndReverifySameCode() {
        Login admin = login("13900000000");
        insertPaidOrder(9201L, 9201L, "REVOKE9201AB");

        ResponseEntity<JsonNode> verified = postVerify(admin.token(), "REVOKE9201AB", 1L);
        assertEquals(HttpStatus.OK, verified.getStatusCode());
        assertEquals(0, verified.getBody().path("code").asInt());
        assertEquals(3, orderStatus(9201L));
        LocalDate statDate = useDate(9201L);
        assertDaily(1L, statDate, 1, "80.00");

        ResponseEntity<JsonNode> revoked = postRevoke(admin.token(), 9201L);
        assertEquals(HttpStatus.OK, revoked.getStatusCode());
        assertEquals(0, revoked.getBody().path("code").asInt());
        assertEquals("9201", revoked.getBody().path("data").path("orderId").asText());
        assertEquals(2, revoked.getBody().path("data").path("status").asInt());
        assertEquals(2, orderStatus(9201L));
        assertNotNull(verifyCode(9201L));
        assertDaily(1L, statDate, 0, "0.00");
        assertEquals(1, outboxCount("SETTLE", "9201"));
        assertFalse(Boolean.TRUE.equals(redis.hasKey("seckill:verify:used:REVOKE9201AB")));

        // 同一券码可再次核销，日结草稿同步回到 1 笔
        ResponseEntity<JsonNode> again = postVerify(admin.token(), "REVOKE9201AB", 1L);
        assertEquals(HttpStatus.OK, again.getStatusCode());
        assertEquals(0, again.getBody().path("code").asInt());
        assertEquals(3, orderStatus(9201L));
        assertDaily(1L, statDate, 1, "80.00");
        assertEquals(1, outboxCount("SETTLE", "9201"));
    }

    @Test
    void revokePermissionMerchantOtherShopUser() {
        Login admin = login("13900000000");
        Login merchant = login("13700000000");
        insertPaidOrder(9202L, 9202L, "REVOKE9202AB");
        assertEquals(0, postVerify(admin.token(), "REVOKE9202AB", 1L).getBody().path("code").asInt());

        // 绑定店铺的商户可撤销
        ResponseEntity<JsonNode> own = postRevoke(merchant.token(), 9202L);
        assertEquals(HttpStatus.OK, own.getStatusCode());
        assertEquals(2, orderStatus(9202L));
        assertEquals(0, postVerify(admin.token(), "REVOKE9202AB", 1L).getBody().path("code").asInt());

        // 其他店铺商户无权撤销
        jdbc.update("UPDATE tb_user SET role = 2, shop_id = 2, status = 1 WHERE phone = '13900000051'");
        Login otherMerchant = login("13900000051");
        ResponseEntity<JsonNode> other = postRevoke(otherMerchant.token(), 9202L);
        assertEquals(HttpStatus.FORBIDDEN, other.getStatusCode());
        assertEquals(40300, other.getBody().path("code").asInt());
        assertEquals(3, orderStatus(9202L));

        // 普通用户无权撤销
        Login user = login("13900000052");
        ResponseEntity<JsonNode> forbidden = postRevoke(user.token(), 9202L);
        assertEquals(HttpStatus.FORBIDDEN, forbidden.getStatusCode());
        assertEquals(40300, forbidden.getBody().path("code").asInt());
        assertEquals(3, orderStatus(9202L));

        // 管理员可撤销任意店铺
        ResponseEntity<JsonNode> byAdmin = postRevoke(admin.token(), 9202L);
        assertEquals(HttpStatus.OK, byAdmin.getStatusCode());
        assertEquals(2, orderStatus(9202L));
    }

    @Test
    void nonUsedOrderCannotBeRevokedAndStatusDoesNotChange() {
        Login admin = login("13900000000");
        insertPaidOrder(9203L, 9203L, "REVOKE9203AB");

        ResponseEntity<JsonNode> notUsed = postRevoke(admin.token(), 9203L);
        assertEquals(HttpStatus.CONFLICT, notUsed.getStatusCode());
        assertEquals(40903, notUsed.getBody().path("code").asInt());
        assertEquals(2, orderStatus(9203L));

        assertEquals(0, postVerify(admin.token(), "REVOKE9203AB", 1L).getBody().path("code").asInt());
        assertEquals(HttpStatus.OK, postRevoke(admin.token(), 9203L).getStatusCode());
        ResponseEntity<JsonNode> twice = postRevoke(admin.token(), 9203L);
        assertEquals(HttpStatus.CONFLICT, twice.getStatusCode());
        assertEquals(40903, twice.getBody().path("code").asInt());
        assertEquals(2, orderStatus(9203L));

        ResponseEntity<JsonNode> missing = postRevoke(admin.token(), 999999L);
        assertEquals(HttpStatus.NOT_FOUND, missing.getStatusCode());
        assertEquals(40400, missing.getBody().path("code").asInt());
    }

    @Test
    void confirmedSettlementBlocksRevoke() {
        Login admin = login("13900000000");
        Login merchant = login("13700000000");
        insertPaidOrder(9204L, 9204L, "REVOKE9204AB");
        assertEquals(0, postVerify(admin.token(), "REVOKE9204AB", 1L).getBody().path("code").asInt());
        LocalDate statDate = useDate(9204L);
        Long dailyId = jdbc.queryForObject(
                "SELECT id FROM tb_settlement_daily WHERE shop_id = 1 AND stat_date = ?",
                Long.class, statDate);
        ResponseEntity<JsonNode> confirmed = postNoBody(admin.token(), "/api/v1/settlement/" + dailyId + "/confirm");
        assertEquals(HttpStatus.OK, confirmed.getStatusCode());
        assertEquals(0, confirmed.getBody().path("code").asInt());
        assertEquals(1, jdbc.queryForObject(
                "SELECT status FROM tb_settlement_daily WHERE id = ?", Integer.class, dailyId));

        // 已确认日结后，管理员与商户撤销都被拒绝，订单保持已核销
        ResponseEntity<JsonNode> byAdmin = postRevoke(admin.token(), 9204L);
        assertEquals(HttpStatus.CONFLICT, byAdmin.getStatusCode());
        assertEquals(40903, byAdmin.getBody().path("code").asInt());
        ResponseEntity<JsonNode> byMerchant = postRevoke(merchant.token(), 9204L);
        assertEquals(HttpStatus.CONFLICT, byMerchant.getStatusCode());
        assertEquals(40903, byMerchant.getBody().path("code").asInt());
        assertEquals(3, orderStatus(9204L));
        assertDaily(1L, statDate, 1, "80.00");
        assertEquals(1, jdbc.queryForObject(
                "SELECT status FROM tb_settlement_daily WHERE id = ?", Integer.class, dailyId));
    }

    @Test
    void revokeOnlyRebuildsUseDateSettlement() {
        Login admin = login("13900000000");
        LocalDate yesterday = LocalDate.now().minusDays(1);
        LocalDateTime useTime = yesterday.atTime(12, 0);
        insertPaidOrder(9205L, 9205L, "REVOKE9205AB");
        jdbc.update("UPDATE tb_voucher_order SET status = 3, use_time = ? WHERE id = ?", useTime, 9205L);
        jdbc.update("INSERT INTO tb_settlement_daily "
                        + "(shop_id, stat_date, order_count, used_amount, refund_amount, net_amount, "
                        + "commission_rate, platform_fee, merchant_amount, status, create_time) "
                        + "VALUES (1, ?, 1, 80.00, 0.00, 80.00, 0.0500, 4.00, 76.00, 0, NOW(3))",
                yesterday);
        insertPaidOrder(9206L, 9206L, "REVOKE9206AB");
        assertEquals(0, postVerify(admin.token(), "REVOKE9206AB", 1L).getBody().path("code").asInt());
        LocalDate today = useDate(9206L);

        assertEquals(HttpStatus.OK, postRevoke(admin.token(), 9205L).getStatusCode());

        assertDaily(1L, yesterday, 0, "0.00");
        assertDaily(1L, today, 1, "80.00");
    }

    private void insertPaidOrder(Long orderId, Long userId, String verifyCode) {
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("INSERT INTO tb_voucher_order "
                        + "(id, user_id, voucher_id, amount, status, verify_code, create_time, pay_time) "
                        + "VALUES (?, ?, 1, ?, 2, ?, ?, ?)",
                orderId, userId, new BigDecimal("80.00"), verifyCode, now, now);
    }

    private int orderStatus(Long orderId) {
        Integer status = jdbc.queryForObject(
                "SELECT status FROM tb_voucher_order WHERE id = ?", Integer.class, orderId);
        return status == null ? -1 : status;
    }

    private String verifyCode(Long orderId) {
        return jdbc.queryForObject(
                "SELECT verify_code FROM tb_voucher_order WHERE id = ?", String.class, orderId);
    }

    private LocalDate useDate(Long orderId) {
        LocalDateTime useTime = jdbc.queryForObject(
                "SELECT use_time FROM tb_voucher_order WHERE id = ?", LocalDateTime.class, orderId);
        assertNotNull(useTime);
        return useTime.toLocalDate();
    }

    private void assertDaily(Long shopId, LocalDate date, int count, String used) {
        Map<String, Object> row = jdbc.queryForMap(
                "SELECT order_count, used_amount FROM tb_settlement_daily WHERE shop_id = ? AND stat_date = ?",
                shopId, date);
        assertEquals(count, ((Number) row.get("order_count")).intValue());
        assertEquals(0, new BigDecimal(used).compareTo((BigDecimal) row.get("used_amount")));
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

    private ResponseEntity<JsonNode> postRevoke(String token, Long orderId) {
        return postNoBody(token, "/api/v1/verify/" + orderId + "/revoke");
    }

    private ResponseEntity<JsonNode> postNoBody(String token, String path) {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(token);
        return rest.exchange(path, HttpMethod.POST, new HttpEntity<>(headers), JsonNode.class);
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
