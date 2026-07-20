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
 * 日结单接口集成测试：口径聚合、管理员校验、确认锁定与重算差异拒绝。
 */
@Testcontainers
@ActiveProfiles("test")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class SettlementApiTest {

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
    private SettlementService settlementService;

    private final LocalDate day = LocalDate.now();

    @BeforeEach
    void prepare() {
        jdbc.update("DELETE FROM tb_voucher_order");
        jdbc.update("DELETE FROM tb_local_message");
        jdbc.update("DELETE FROM tb_settlement_daily");
    }

    @Test
    void queryAggregatesWithSameDefinition() {
        insertOrder(9201L, "100.00", 3, day, null);
        insertOrder(9202L, "20.00", 3, day, null);
        insertOrder(9203L, "40.00", 6, day, day);
        insertOrder(9204L, "10.00", 6, day, day);
        insertOrder(9205L, "30.00", 6, null, day);
        insertOrder(9206L, "200.00", 3, day.minusDays(1), null);

        Login admin = login("13900000000");
        Login user = login("13900000051");

        ResponseEntity<JsonNode> missing = getDaily(admin.token(), day);
        assertEquals(HttpStatus.NOT_FOUND, missing.getStatusCode());
        assertEquals(40400, missing.getBody().path("code").asInt());

        settlementService.rebuildDaily(1L, day);

        ResponseEntity<JsonNode> response = getDaily(admin.token(), day);
        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertEquals(0, response.getBody().path("code").asInt());
        JsonNode data = response.getBody().path("data");
        assertEquals("2", data.path("orderCount").asText());
        assertEquals(0, new BigDecimal("120.00").compareTo(data.path("usedAmount").decimalValue()));
        assertEquals(0, new BigDecimal("50.00").compareTo(data.path("refundAmount").decimalValue()));
        assertEquals(0, new BigDecimal("70.00").compareTo(data.path("netAmount").decimalValue()));
        assertEquals(day.toString(), data.path("date").asText());
        assertEquals(0, data.path("status").asInt());

        ResponseEntity<JsonNode> forbidden = getDaily(user.token(), day);
        assertEquals(HttpStatus.FORBIDDEN, forbidden.getStatusCode());
        assertEquals(40300, forbidden.getBody().path("code").asInt());
    }

    @Test
    void confirmLocksDraftAndBlocksFurtherOverwrite() {
        insertOrder(9211L, "100.00", 3, day, null);
        insertOrder(9212L, "20.00", 6, day, day);
        settlementService.rebuildDaily(1L, day);

        Login admin = login("13900000000");
        long id = getDaily(admin.token(), day).getBody().path("data").path("id").asLong();

        ResponseEntity<JsonNode> confirmed = confirm(admin.token(), id);
        assertEquals(HttpStatus.OK, confirmed.getStatusCode());
        assertEquals(1, confirmed.getBody().path("data").path("status").asInt());
        assertEquals(1, rowStatus(id));

        ResponseEntity<JsonNode> again = confirm(admin.token(), id);
        assertEquals(HttpStatus.OK, again.getStatusCode());
        assertEquals(1, again.getBody().path("data").path("status").asInt());

        insertOrder(9213L, "60.00", 3, day, null);
        settlementService.rebuildDaily(1L, day);
        assertEquals(1, rowStatus(id));
        assertEquals(0, new BigDecimal("100.00").compareTo(rowAmount(id, "used_amount")));
        assertEquals(1, rowCount(id, "order_count"));

        ResponseEntity<JsonNode> mismatch = confirm(admin.token(), id);
        assertEquals(HttpStatus.CONFLICT, mismatch.getStatusCode());
        assertEquals(40903, mismatch.getBody().path("code").asInt());
        assertEquals(1, rowStatus(id));
        assertEquals(0, new BigDecimal("100.00").compareTo(rowAmount(id, "used_amount")));
    }

    @Test
    void staleDraftIsRefreshedAndRejectedThenConfirmSucceeds() {
        insertOrder(9221L, "100.00", 3, day, null);
        settlementService.rebuildDaily(1L, day);

        Login admin = login("13900000000");
        long id = getDaily(admin.token(), day).getBody().path("data").path("id").asLong();
        jdbc.update("UPDATE tb_settlement_daily SET used_amount = 999.00, net_amount = 999.00 WHERE id = ?", id);

        ResponseEntity<JsonNode> mismatch = confirm(admin.token(), id);
        assertEquals(HttpStatus.CONFLICT, mismatch.getStatusCode());
        assertEquals(40903, mismatch.getBody().path("code").asInt());
        assertEquals(0, rowStatus(id));
        assertEquals(0, new BigDecimal("100.00").compareTo(rowAmount(id, "used_amount")));

        ResponseEntity<JsonNode> ok = confirm(admin.token(), id);
        assertEquals(HttpStatus.OK, ok.getStatusCode());
        assertEquals(1, ok.getBody().path("data").path("status").asInt());
    }

    @Test
    void adminOnlyAndUnknownId() {
        Login admin = login("13900000000");
        Login user = login("13900000051");

        ResponseEntity<JsonNode> nonAdminConfirm = confirm(user.token(), 1L);
        assertEquals(HttpStatus.FORBIDDEN, nonAdminConfirm.getStatusCode());
        assertEquals(40300, nonAdminConfirm.getBody().path("code").asInt());

        ResponseEntity<JsonNode> unknown = confirm(admin.token(), 99999L);
        assertEquals(HttpStatus.NOT_FOUND, unknown.getStatusCode());
        assertEquals(40400, unknown.getBody().path("code").asInt());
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

    private int rowCount(long id, String column) {
        Integer count = jdbc.queryForObject(
                "SELECT " + column + " FROM tb_settlement_daily WHERE id = ?", Integer.class, id);
        return count == null ? -1 : count;
    }

    private BigDecimal rowAmount(long id, String column) {
        return jdbc.queryForObject(
                "SELECT " + column + " FROM tb_settlement_daily WHERE id = ?", BigDecimal.class, id);
    }

    private ResponseEntity<JsonNode> getDaily(String token, LocalDate date) {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(token);
        return rest.exchange("/api/v1/settlement/daily?shopId=1&date=" + date, HttpMethod.GET,
                new HttpEntity<>(headers), JsonNode.class);
    }

    private ResponseEntity<JsonNode> confirm(String token, long id) {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(token);
        headers.setContentType(MediaType.APPLICATION_JSON);
        return rest.exchange("/api/v1/settlement/" + id + "/confirm", HttpMethod.POST,
                new HttpEntity<>(Map.of(), headers), JsonNode.class);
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
