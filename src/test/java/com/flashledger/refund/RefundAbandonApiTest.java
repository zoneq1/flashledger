package com.flashledger.refund;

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

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 退款失败人工放弃集成测试：状态恢复、退款单原因、审计、权限、幂等、草稿重算与后台订单展示。
 */
@Testcontainers
@ActiveProfiles("test")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class RefundAbandonApiTest {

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
    void prepare() {
        jdbc.update("DELETE FROM tb_refund_abandon_audit");
        jdbc.update("DELETE FROM tb_refund_order");
        jdbc.update("DELETE FROM tb_voucher_order");
        jdbc.update("DELETE FROM tb_local_message");
        jdbc.update("DELETE FROM tb_settlement_daily");
        jdbc.update("DELETE FROM tb_wallet_ledger");
        jdbc.update("DELETE FROM tb_merchant_wallet");
        jdbc.update("UPDATE tb_user SET role = 2, shop_id = 1, status = 1 WHERE phone = '13700000000'");
    }

    @Test
    void abandonPaidOrderRestoresPaidAndWritesAudit() {
        Login admin = login("13900000000");
        insertOrder(9301L, 10L, 5, null, "ABANDON9301", LocalDateTime.now(), LocalDateTime.now());
        insertFailedRefund(6301L, 9301L, 10L, "网关超时");
        Integer stockBefore = stockOf(1L);

        ResponseEntity<JsonNode> response = postAbandon(admin.token(), 9301L, "  渠道已关闭，不再重试  ");
        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertEquals(0, response.getBody().path("code").asInt());
        assertEquals("9301", response.getBody().path("data").path("orderId").asText());
        assertEquals(2, response.getBody().path("data").path("orderStatus").asInt());
        assertEquals("6301", response.getBody().path("data").path("refundId").asText());
        assertEquals(2, response.getBody().path("data").path("refundStatus").asInt());

        assertEquals(2, orderStatus(9301L));
        assertEquals("ABANDON9301", jdbc.queryForObject(
                "SELECT verify_code FROM tb_voucher_order WHERE id = 9301", String.class));
        Map<String, Object> refund = jdbc.queryForMap(
                "SELECT status, reason, finish_time FROM tb_refund_order WHERE id = 6301");
        assertEquals(2, ((Number) refund.get("status")).intValue());
        assertEquals("渠道已关闭，不再重试", refund.get("reason"));
        assertNotNull(refund.get("finish_time"));
        assertEquals(stockBefore, stockOf(1L));
        assertEquals(1, auditCount(9301L));
        Map<String, Object> audit = jdbc.queryForMap(
                "SELECT operator_id, reason, restored_status FROM tb_refund_abandon_audit WHERE order_id = 9301");
        assertEquals(admin.userId(), ((Number) audit.get("operator_id")).longValue());
        assertEquals("渠道已关闭，不再重试", audit.get("reason"));
        assertEquals(2, ((Number) audit.get("restored_status")).intValue());
        assertEquals(0, jdbc.queryForObject(
                "SELECT COUNT(*) FROM tb_local_message WHERE biz_type = 'REFUND'", Integer.class));

        // 重复放弃幂等返回当前状态，不重复写审计、不覆盖已记录原因
        ResponseEntity<JsonNode> again = postAbandon(admin.token(), 9301L, "再次放弃");
        assertEquals(HttpStatus.OK, again.getStatusCode());
        assertEquals(2, again.getBody().path("data").path("orderStatus").asInt());
        assertEquals(1, auditCount(9301L));
        assertEquals("渠道已关闭，不再重试", jdbc.queryForObject(
                "SELECT reason FROM tb_refund_order WHERE id = 6301", String.class));

        // 后台订单列表返回退款单状态与原因，供前端展示放弃入口
        JsonNode record = findAdminOrder(admin.token(), "9301");
        assertNotNull(record);
        assertEquals("6301", record.path("refundId").asText());
        assertEquals(2, record.path("refundStatus").asInt());
        assertEquals("渠道已关闭，不再重试", record.path("refundReason").asText());
    }

    @Test
    void abandonUsedOrderRestoresUsedAndRebuildsDraft() {
        Login admin = login("13900000000");
        LocalDateTime useTime = LocalDateTime.now().withNano(0);
        insertOrder(9302L, 10L, 5, useTime, "ABANDON9302", LocalDateTime.now(), LocalDateTime.now());
        insertFailedRefund(6302L, 9302L, 10L, "网关超时");
        LocalDate statDate = useTime.toLocalDate();
        jdbc.update("INSERT INTO tb_settlement_daily "
                        + "(shop_id, stat_date, order_count, used_amount, refund_amount, net_amount, "
                        + "commission_rate, platform_fee, merchant_amount, status, create_time) "
                        + "VALUES (1, ?, 0, 0.00, 0.00, 0.00, 0.0500, 0.00, 0.00, 0, NOW(3))",
                statDate);

        ResponseEntity<JsonNode> response = postAbandon(admin.token(), 9302L, "人工核实不退款");
        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertEquals(3, response.getBody().path("data").path("orderStatus").asInt());
        assertEquals(3, orderStatus(9302L));
        assertEquals(useTime, jdbc.queryForObject(
                "SELECT use_time FROM tb_voucher_order WHERE id = 9302", LocalDateTime.class));
        assertEquals("ABANDON9302", jdbc.queryForObject(
                "SELECT verify_code FROM tb_voucher_order WHERE id = 9302", String.class));
        Map<String, Object> daily = jdbc.queryForMap(
                "SELECT order_count, used_amount, platform_fee, merchant_amount, status "
                        + "FROM tb_settlement_daily WHERE shop_id = 1 AND stat_date = ?", statDate);
        assertEquals(1, ((Number) daily.get("order_count")).intValue());
        assertEquals(0, new BigDecimal("80.00").compareTo((BigDecimal) daily.get("used_amount")));
        assertEquals(0, new BigDecimal("4.00").compareTo((BigDecimal) daily.get("platform_fee")));
        assertEquals(0, new BigDecimal("76.00").compareTo((BigDecimal) daily.get("merchant_amount")));
        assertEquals(0, ((Number) daily.get("status")).intValue());
        Map<String, Object> audit = jdbc.queryForMap(
                "SELECT restored_status FROM tb_refund_abandon_audit WHERE order_id = 9302");
        assertEquals(3, ((Number) audit.get("restored_status")).intValue());
    }

    @Test
    void confirmedDailyIsNotOverwrittenWhenRestoringUsedOrder() {
        Login admin = login("13900000000");
        LocalDate yesterday = LocalDate.now().minusDays(1);
        LocalDateTime useTime = yesterday.atTime(12, 0);
        insertOrder(9303L, 10L, 5, useTime, "ABANDON9303", LocalDateTime.now(), LocalDateTime.now());
        insertFailedRefund(6303L, 9303L, 10L, "网关超时");
        jdbc.update("INSERT INTO tb_settlement_daily "
                        + "(shop_id, stat_date, order_count, used_amount, refund_amount, net_amount, "
                        + "commission_rate, platform_fee, merchant_amount, status, create_time) "
                        + "VALUES (1, ?, 1, 80.00, 0.00, 80.00, 0.0500, 4.00, 76.00, 1, NOW(3))",
                yesterday);

        ResponseEntity<JsonNode> response = postAbandon(admin.token(), 9303L, "人工放弃");
        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertEquals(3, orderStatus(9303L));
        Map<String, Object> daily = jdbc.queryForMap(
                "SELECT order_count, used_amount, status FROM tb_settlement_daily "
                        + "WHERE shop_id = 1 AND stat_date = ?", yesterday);
        assertEquals(1, ((Number) daily.get("order_count")).intValue());
        assertEquals(0, new BigDecimal("80.00").compareTo((BigDecimal) daily.get("used_amount")));
        assertEquals(1, ((Number) daily.get("status")).intValue());
    }

    @Test
    void illegalStatePermissionAndValidationAreRejected() {
        Login admin = login("13900000000");
        Login merchant = login("13700000000");
        Login user = login("13800000000");

        // 退款单仍在执行中，不能放弃
        insertOrder(9304L, 10L, 5, null, "ABANDON9304", LocalDateTime.now(), LocalDateTime.now());
        insertRefund(6304L, 9304L, 10L, 0, null);
        ResponseEntity<JsonNode> pending = postAbandon(admin.token(), 9304L, "放弃");
        assertEquals(HttpStatus.CONFLICT, pending.getStatusCode());
        assertEquals(40903, pending.getBody().path("code").asInt());
        assertEquals(5, orderStatus(9304L));
        assertEquals(0, auditCount(9304L));

        // 退款已成功，不能放弃
        insertOrder(9305L, 10L, 5, null, "ABANDON9305", LocalDateTime.now(), LocalDateTime.now());
        insertRefund(6305L, 9305L, 10L, 1, "已退款");
        ResponseEntity<JsonNode> success = postAbandon(admin.token(), 9305L, "放弃");
        assertEquals(HttpStatus.CONFLICT, success.getStatusCode());
        assertEquals(40903, success.getBody().path("code").asInt());
        assertEquals(5, orderStatus(9305L));
        assertEquals(0, auditCount(9305L));

        // 退款失败订单：商户与普通用户无权限，订单保持退款中且无审计
        insertOrder(9306L, 10L, 5, null, "ABANDON9306", LocalDateTime.now(), LocalDateTime.now());
        insertFailedRefund(6306L, 9306L, 10L, "网关超时");
        ResponseEntity<JsonNode> byMerchant = postAbandon(merchant.token(), 9306L, "放弃");
        assertEquals(HttpStatus.FORBIDDEN, byMerchant.getStatusCode());
        assertEquals(40300, byMerchant.getBody().path("code").asInt());
        ResponseEntity<JsonNode> byUser = postAbandon(user.token(), 9306L, "放弃");
        assertEquals(HttpStatus.FORBIDDEN, byUser.getStatusCode());
        assertEquals(40300, byUser.getBody().path("code").asInt());
        assertEquals(5, orderStatus(9306L));
        assertEquals(0, auditCount(9306L));

        // 参数校验：原因必填、最多 255 字
        ResponseEntity<JsonNode> blank = postAbandon(admin.token(), 9306L, "   ");
        assertEquals(HttpStatus.BAD_REQUEST, blank.getStatusCode());
        ResponseEntity<JsonNode> tooLong = postAbandon(admin.token(), 9306L, "x".repeat(256));
        assertEquals(HttpStatus.BAD_REQUEST, tooLong.getStatusCode());
        assertEquals(5, orderStatus(9306L));
        assertEquals(0, auditCount(9306L));

        // 订单/退款单不存在
        ResponseEntity<JsonNode> missingOrder = postAbandon(admin.token(), 999999L, "放弃");
        assertEquals(HttpStatus.NOT_FOUND, missingOrder.getStatusCode());
        assertEquals(40400, missingOrder.getBody().path("code").asInt());
        insertOrder(9307L, 10L, 5, null, "ABANDON9307", LocalDateTime.now(), LocalDateTime.now());
        ResponseEntity<JsonNode> missingRefund = postAbandon(admin.token(), 9307L, "放弃");
        assertEquals(HttpStatus.NOT_FOUND, missingRefund.getStatusCode());
        assertEquals(40400, missingRefund.getBody().path("code").asInt());
    }

    private void insertOrder(Long orderId, Long userId, int status, LocalDateTime useTime,
                             String verifyCode, LocalDateTime createTime, LocalDateTime payTime) {
        jdbc.update("INSERT INTO tb_voucher_order "
                        + "(id, user_id, voucher_id, amount, status, verify_code, create_time, pay_time, use_time) "
                        + "VALUES (?, ?, 1, ?, ?, ?, ?, ?, ?)",
                orderId, userId, new BigDecimal("80.00"), status, verifyCode,
                createTime, payTime, useTime);
    }

    private void insertFailedRefund(Long refundId, Long orderId, Long userId, String reason) {
        insertRefund(refundId, orderId, userId, 2, reason);
    }

    private void insertRefund(Long refundId, Long orderId, Long userId, int status, String reason) {
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("INSERT INTO tb_refund_order "
                        + "(id, order_id, user_id, amount, status, reason, retry_count, "
                        + "stock_backed, create_time, finish_time) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, 0, ?, ?)",
                refundId, orderId, userId, new BigDecimal("80.00"), status, reason,
                status == 2 ? 5 : 0, now, status == 2 ? now : null);
    }

    private int orderStatus(Long orderId) {
        Integer status = jdbc.queryForObject(
                "SELECT status FROM tb_voucher_order WHERE id = ?", Integer.class, orderId);
        return status == null ? -1 : status;
    }

    private Integer stockOf(Long voucherId) {
        return jdbc.queryForObject(
                "SELECT stock FROM tb_seckill_voucher WHERE voucher_id = ?", Integer.class, voucherId);
    }

    private int auditCount(Long orderId) {
        Integer count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM tb_refund_abandon_audit WHERE order_id = ?", Integer.class, orderId);
        return count == null ? 0 : count;
    }

    private JsonNode findAdminOrder(String token, String orderId) {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(token);
        ResponseEntity<JsonNode> response = rest.exchange(
                "/api/v1/admin/order/page?shopId=1&size=50", HttpMethod.GET,
                new HttpEntity<>(headers), JsonNode.class);
        assertEquals(HttpStatus.OK, response.getStatusCode());
        List<JsonNode> records = new ArrayList<>();
        response.getBody().path("data").path("records").forEach(records::add);
        assertTrue(records.size() >= 1);
        for (JsonNode record : records) {
            if (orderId.equals(record.path("orderId").asText())) {
                return record;
            }
        }
        return null;
    }

    private ResponseEntity<JsonNode> postAbandon(String token, Long orderId, String reason) {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(token);
        headers.setContentType(MediaType.APPLICATION_JSON);
        return rest.exchange("/api/v1/admin/refund/" + orderId + "/abandon", HttpMethod.POST,
                new HttpEntity<>(Map.of("reason", reason), headers), JsonNode.class);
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
