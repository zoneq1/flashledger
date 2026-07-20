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
import java.time.LocalDateTime;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 商户角色集成测试：登录返回角色与绑定店铺、日结与流水的店铺隔离、核销归属校验。
 */
@Testcontainers
@ActiveProfiles("test")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class MerchantApiTest {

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
    void loginReturnsRoleAndShopId() {
        Login merchant = login("13700000000");
        assertEquals(2, merchant.role());
        assertEquals(1L, merchant.shopId());

        Login admin = login("13900000000");
        assertEquals(1, admin.role());
        assertEquals(null, admin.shopId());

        Login user = login("13900000081");
        assertEquals(0, user.role());
        assertEquals(null, user.shopId());
    }

    @Test
    void merchantOnlyReadsOwnShopDailyAndCannotConfirm() {
        insertOrder(9301L, "100.00", 3, 1L, day.atTime(10, 0), null, "DAILYCODE001");
        insertOrder(9302L, "50.00", 3, 3L, day.atTime(10, 0), null, "DAILYCODE002");
        settlementService.rebuildDaily(1L, day);
        settlementService.rebuildDaily(2L, day);

        Login merchant = login("13700000000");
        Login admin = login("13900000000");

        ResponseEntity<JsonNode> own = getDaily(merchant.token(), 1L);
        assertEquals(HttpStatus.OK, own.getStatusCode());
        assertEquals(0, own.getBody().path("code").asInt());
        assertEquals(1, own.getBody().path("data").path("orderCount").asInt());

        ResponseEntity<JsonNode> other = getDaily(merchant.token(), 2L);
        assertEquals(HttpStatus.FORBIDDEN, other.getStatusCode());
        assertEquals(40300, other.getBody().path("code").asInt());

        long ownId = own.getBody().path("data").path("id").asLong();
        ResponseEntity<JsonNode> confirm = confirm(merchant.token(), ownId);
        assertEquals(HttpStatus.FORBIDDEN, confirm.getStatusCode());
        assertEquals(40300, confirm.getBody().path("code").asInt());

        ResponseEntity<JsonNode> adminOther = getDaily(admin.token(), 2L);
        assertEquals(HttpStatus.OK, adminOther.getStatusCode());

        ResponseEntity<JsonNode> adminConfirm = confirm(admin.token(), ownId);
        assertEquals(HttpStatus.OK, adminConfirm.getStatusCode());
        assertEquals(1, adminConfirm.getBody().path("data").path("status").asInt());
    }

    @Test
    void merchantVerifiesOnlyOwnShop() {
        insertOrder(9311L, "100.00", 2, 1L, LocalDateTime.now(), null, "MCHTEST00001");
        insertOrder(9312L, "100.00", 2, 3L, LocalDateTime.now(), null, "MCHTEST00002");
        insertOrder(9313L, "100.00", 2, 3L, LocalDateTime.now(), null, "MCHTEST00003");

        Login merchant = login("13700000000");
        Login admin = login("13900000000");
        Login user = login("13900000082");

        ResponseEntity<JsonNode> own = verify(merchant.token(), "MCHTEST00001", 1L);
        assertEquals(HttpStatus.OK, own.getStatusCode());
        assertEquals(0, own.getBody().path("code").asInt());
        assertEquals(3, own.getBody().path("data").path("status").asInt());

        ResponseEntity<JsonNode> other = verify(merchant.token(), "MCHTEST00002", 2L);
        assertEquals(HttpStatus.FORBIDDEN, other.getStatusCode());
        assertEquals(40300, other.getBody().path("code").asInt());

        ResponseEntity<JsonNode> ordinary = verify(user.token(), "MCHTEST00003", 2L);
        assertEquals(HttpStatus.FORBIDDEN, ordinary.getStatusCode());
        assertEquals(40300, ordinary.getBody().path("code").asInt());

        ResponseEntity<JsonNode> adminOther = verify(admin.token(), "MCHTEST00003", 2L);
        assertEquals(HttpStatus.OK, adminOther.getStatusCode());
        assertEquals(3, adminOther.getBody().path("data").path("status").asInt());
    }

    @Test
    void flowIsScopedAndFilterable() {
        insertOrder(9321L, "100.00", 2, 1L, day.atTime(9, 0), null, "FLOWCODE0001");
        insertOrder(9322L, "30.00", 3, 1L, day.atTime(10, 0), null, "FLOWCODE0002");
        insertOrder(9323L, "20.00", 6, 1L, day.atTime(11, 0), null, "FLOWCODE0003");
        insertOrder(9324L, "50.00", 2, 3L, day.atTime(12, 0), null, "FLOWCODE0004");
        insertOrder(9325L, "40.00", 2, 1L, day.minusDays(1).atTime(12, 0), null, "FLOWCODE0005");

        Login merchant = login("13700000000");
        Login admin = login("13900000000");
        Login user = login("13900000083");

        ResponseEntity<JsonNode> all = getFlow(merchant.token(), 1L, day.toString(), null, 1, 20);
        assertEquals(HttpStatus.OK, all.getStatusCode());
        JsonNode data = all.getBody().path("data");
        assertEquals(3, data.path("total").asInt());
        assertEquals(3, data.path("records").size());
        for (JsonNode record : data.path("records")) {
            assertTrue(record.path("orderId").asText().startsWith("932"));
        }

        ResponseEntity<JsonNode> statusFiltered = getFlow(merchant.token(), 1L, day.toString(), 3, 1, 20);
        assertEquals(1, statusFiltered.getBody().path("data").path("total").asInt());
        assertEquals("9322", statusFiltered.getBody().path("data").path("records").get(0).path("orderId").asText());

        ResponseEntity<JsonNode> paged = getFlow(merchant.token(), 1L, day.toString(), null, 1, 1);
        assertEquals(1, paged.getBody().path("data").path("records").size());
        assertEquals(3, paged.getBody().path("data").path("total").asInt());
        assertEquals(1, paged.getBody().path("data").path("page").asInt());

        ResponseEntity<JsonNode> noDate = getFlow(merchant.token(), 1L, null, null, 1, 20);
        assertEquals(4, noDate.getBody().path("data").path("total").asInt());

        ResponseEntity<JsonNode> other = getFlow(merchant.token(), 2L, day.toString(), null, 1, 20);
        assertEquals(HttpStatus.FORBIDDEN, other.getStatusCode());
        assertEquals(40300, other.getBody().path("code").asInt());

        ResponseEntity<JsonNode> ordinary = getFlow(user.token(), 1L, day.toString(), null, 1, 20);
        assertEquals(HttpStatus.FORBIDDEN, ordinary.getStatusCode());

        ResponseEntity<JsonNode> adminOther = getFlow(admin.token(), 2L, day.toString(), null, 1, 20);
        assertEquals(HttpStatus.OK, adminOther.getStatusCode());
        assertEquals(1, adminOther.getBody().path("data").path("total").asInt());
    }

    private void insertOrder(Long orderId, String amount, int status, Long voucherId,
                             LocalDateTime createTime, LocalDateTime refundTime, String verifyCode) {
        jdbc.update("INSERT INTO tb_voucher_order "
                        + "(id, user_id, voucher_id, amount, status, create_time, pay_time, "
                        + "use_time, refund_time, verify_code) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                orderId, orderId, voucherId, new BigDecimal(amount), status,
                createTime,
                status >= 2 && status != 4 ? createTime.plusMinutes(1) : null,
                status == 3 ? createTime.plusMinutes(2) : null,
                refundTime, verifyCode);
    }

    private ResponseEntity<JsonNode> getDaily(String token, Long shopId) {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(token);
        return rest.exchange("/api/v1/settlement/daily?shopId=" + shopId + "&date=" + day,
                HttpMethod.GET, new HttpEntity<>(headers), JsonNode.class);
    }

    private ResponseEntity<JsonNode> confirm(String token, long id) {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(token);
        headers.setContentType(MediaType.APPLICATION_JSON);
        return rest.exchange("/api/v1/settlement/" + id + "/confirm", HttpMethod.POST,
                new HttpEntity<>(Map.of(), headers), JsonNode.class);
    }

    private ResponseEntity<JsonNode> verify(String token, String verifyCode, Long shopId) {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(token);
        headers.setContentType(MediaType.APPLICATION_JSON);
        return rest.exchange("/api/v1/verify", HttpMethod.POST,
                new HttpEntity<>(Map.of("verifyCode", verifyCode, "shopId", shopId), headers),
                JsonNode.class);
    }

    private ResponseEntity<JsonNode> getFlow(String token, Long shopId, String date,
                                             Integer status, int page, int size) {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(token);
        StringBuilder url = new StringBuilder("/api/v1/settlement/orders?shopId=")
                .append(shopId).append("&page=").append(page).append("&size=").append(size);
        if (date != null) {
            url.append("&date=").append(date);
        }
        if (status != null) {
            url.append("&status=").append(status);
        }
        return rest.exchange(url.toString(), HttpMethod.GET, new HttpEntity<>(headers), JsonNode.class);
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
        String token = data.path("token").asText();
        assertNotNull(token);
        JsonNode user = data.path("user");
        Long shopId = user.path("shopId").isNull() ? null : user.path("shopId").asLong();
        return new Login(token, user.path("role").asInt(), shopId);
    }

    private record Login(String token, int role, Long shopId) {
    }
}
