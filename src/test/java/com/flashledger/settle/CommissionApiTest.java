package com.flashledger.settle;

import com.fasterxml.jackson.databind.JsonNode;
import com.flashledger.infra.mq.OrderProducer;
import com.flashledger.infra.mq.TimeoutProducer;
import com.flashledger.settle.service.SettlementService;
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
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * 平台抽佣接口集成测试：费率设置权限与校验、日结抽佣口径、负净额、
 * 已确认日结单按费率快照锁定以及商户列表返回佣金率。
 */
@Testcontainers
@ActiveProfiles("test")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class CommissionApiTest {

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
    private SettlementService settlementService;

    private final LocalDate day = LocalDate.now();

    @BeforeEach
    void prepare() {
        jdbc.update("DELETE FROM tb_voucher_order");
        jdbc.update("DELETE FROM tb_local_message");
        jdbc.update("DELETE FROM tb_settlement_daily");
        jdbc.update("UPDATE tb_shop SET commission_rate = 0.0500 WHERE id IN (1, 2)");
    }

    @Test
    void adminUpdatesRateAndDailyUsesSnapshotThenLocksOnConfirm() {
        Login admin = login("13900000000");
        Login merchant = login("13700000000");

        ResponseEntity<JsonNode> updated = updateRate(admin.token(), 1L, "0.08");
        assertEquals(HttpStatus.OK, updated.getStatusCode());
        assertEquals(1L, updated.getBody().path("data").path("shopId").asLong());
        assertEquals(0, new BigDecimal("0.08")
                .compareTo(updated.getBody().path("data").path("commissionRate").decimalValue()));

        insertOrder(9301L, "100.00", 3, day, null);
        settlementService.rebuildDaily(1L, day);

        ResponseEntity<JsonNode> daily = getDaily(merchant.token(), day);
        assertEquals(HttpStatus.OK, daily.getStatusCode());
        JsonNode data = daily.getBody().path("data");
        assertEquals(0, new BigDecimal("100.00").compareTo(data.path("netAmount").decimalValue()));
        assertEquals(0, new BigDecimal("0.08").compareTo(data.path("commissionRate").decimalValue()));
        assertEquals(0, new BigDecimal("8.00").compareTo(data.path("platformFee").decimalValue()));
        assertEquals(0, new BigDecimal("92.00").compareTo(data.path("merchantAmount").decimalValue()));

        long id = data.path("id").asLong();
        ResponseEntity<JsonNode> confirmed = confirm(admin.token(), id);
        assertEquals(HttpStatus.OK, confirmed.getStatusCode());
        assertEquals(1, confirmed.getBody().path("data").path("status").asInt());

        // 已确认后变更费率：重算不覆盖已确认行，再确认因费率快照不一致被拒绝
        assertEquals(HttpStatus.OK, updateRate(admin.token(), 1L, "0.10").getStatusCode());
        settlementService.rebuildDaily(1L, day);
        assertEquals(1, rowStatus(id));
        assertEquals(0, new BigDecimal("0.0800").compareTo(rowAmount(id, "commission_rate")));
        assertEquals(0, new BigDecimal("8.00").compareTo(rowAmount(id, "platform_fee")));
        assertEquals(0, new BigDecimal("92.00").compareTo(rowAmount(id, "merchant_amount")));

        ResponseEntity<JsonNode> rejected = confirm(admin.token(), id);
        assertEquals(HttpStatus.CONFLICT, rejected.getStatusCode());
        assertEquals(40903, rejected.getBody().path("code").asInt());
        assertEquals(0, new BigDecimal("0.0800").compareTo(rowAmount(id, "commission_rate")));
        assertEquals(0, new BigDecimal("8.00").compareTo(rowAmount(id, "platform_fee")));
    }

    @Test
    void negativeNetProducesNegativeFeeAndMerchantAmount() {
        Login admin = login("13900000000");
        assertEquals(HttpStatus.OK, updateRate(admin.token(), 1L, "0.10").getStatusCode());

        insertOrder(9311L, "10.00", 3, day, null);
        insertOrder(9312L, "30.00", 6, day, day);
        settlementService.rebuildDaily(1L, day);

        JsonNode data = getDaily(admin.token(), day).getBody().path("data");
        assertEquals(0, new BigDecimal("-20.00").compareTo(data.path("netAmount").decimalValue()));
        assertEquals(0, new BigDecimal("-2.00").compareTo(data.path("platformFee").decimalValue()));
        assertEquals(0, new BigDecimal("-18.00").compareTo(data.path("merchantAmount").decimalValue()));

        ResponseEntity<JsonNode> confirmed = confirm(admin.token(), data.path("id").asLong());
        assertEquals(HttpStatus.OK, confirmed.getStatusCode());
        assertEquals(1, confirmed.getBody().path("data").path("status").asInt());
    }

    @Test
    void rateUpdateRejectsInvalidValuesAndNonAdmin() {
        Login admin = login("13900000000");
        Login merchant = login("13700000000");
        Login user = login("13900000061");

        assertError(updateRate(user.token(), 1L, "0.08"), HttpStatus.FORBIDDEN, 40300);
        assertError(updateRate(merchant.token(), 1L, "0.08"), HttpStatus.FORBIDDEN, 40300);
        assertError(updateRate(null, 1L, "0.08"), HttpStatus.UNAUTHORIZED, 40100);
        assertError(updateRate(admin.token(), 1L, "-0.01"), HttpStatus.BAD_REQUEST, 40001);
        assertError(updateRate(admin.token(), 1L, "1.01"), HttpStatus.BAD_REQUEST, 40001);
        assertError(updateRate(admin.token(), 1L, "0.12345"), HttpStatus.BAD_REQUEST, 40001);
        assertError(updateRate(admin.token(), 99999L, "0.08"), HttpStatus.NOT_FOUND, 40400);

        BigDecimal stored = jdbc.queryForObject(
                "SELECT commission_rate FROM tb_shop WHERE id = 1", BigDecimal.class);
        assertEquals(0, new BigDecimal("0.0500").compareTo(stored));
    }

    @Test
    void adminMerchantListIncludesShopCommissionRate() {
        Login admin = login("13900000000");
        ResponseEntity<JsonNode> list = get(admin.token(), "/api/v1/admin/merchant/list");
        assertEquals(HttpStatus.OK, list.getStatusCode());

        JsonNode merchant = null;
        for (JsonNode item : list.getBody().path("data")) {
            if ("13700000000".equals(item.path("phone").asText())) {
                merchant = item;
                break;
            }
        }
        assertNotNull(merchant);
        assertEquals(0, new BigDecimal("0.0500")
                .compareTo(merchant.path("commissionRate").decimalValue()));
    }

    private void insertOrder(Long orderId, String amount, int status,
                             LocalDate useDate, LocalDate refundDate) {
        // 每条订单使用独立 user_id，避免命中活跃订单唯一键 uk_active_user_voucher
        jdbc.update("INSERT INTO tb_voucher_order "
                        + "(id, user_id, voucher_id, amount, status, create_time, use_time, refund_time) "
                        + "VALUES (?, ?, 1, ?, ?, NOW(3), ?, ?)",
                orderId, orderId, new BigDecimal(amount), status,
                useDate == null ? null : useDate.atTime(10, 0),
                refundDate == null ? null : refundDate.atTime(11, 0));
    }

    private int rowStatus(long id) {
        Integer status = jdbc.queryForObject(
                "SELECT status FROM tb_settlement_daily WHERE id = ?", Integer.class, id);
        return status == null ? -1 : status;
    }

    private BigDecimal rowAmount(long id, String column) {
        return jdbc.queryForObject(
                "SELECT " + column + " FROM tb_settlement_daily WHERE id = ?", BigDecimal.class, id);
    }

    private ResponseEntity<JsonNode> updateRate(String token, Long shopId, String rate) {
        HttpHeaders headers = jsonHeaders(token);
        return rest.exchange("/api/v1/admin/shop/" + shopId + "/commission-rate", HttpMethod.PUT,
                new HttpEntity<>(Map.of("commissionRate", new BigDecimal(rate)), headers), JsonNode.class);
    }

    private ResponseEntity<JsonNode> getDaily(String token, LocalDate date) {
        return get(token, "/api/v1/settlement/daily?shopId=1&date=" + date);
    }

    private ResponseEntity<JsonNode> confirm(String token, long id) {
        HttpHeaders headers = jsonHeaders(token);
        return rest.exchange("/api/v1/settlement/" + id + "/confirm", HttpMethod.POST,
                new HttpEntity<>(Map.of(), headers), JsonNode.class);
    }

    private ResponseEntity<JsonNode> get(String token, String path) {
        HttpHeaders headers = new HttpHeaders();
        if (token != null) {
            headers.setBearerAuth(token);
        }
        return rest.exchange(path, HttpMethod.GET, new HttpEntity<>(headers), JsonNode.class);
    }

    private void assertError(ResponseEntity<JsonNode> response, HttpStatus status, int code) {
        assertEquals(status, response.getStatusCode());
        assertEquals(code, response.getBody().path("code").asInt());
    }

    private HttpHeaders jsonHeaders(String token) {
        HttpHeaders headers = new HttpHeaders();
        if (token != null) {
            headers.setBearerAuth(token);
        }
        headers.setContentType(MediaType.APPLICATION_JSON);
        return headers;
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
