package com.flashledger.wallet;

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
 * 商户钱包与提现接口集成测试：日结确认入账、提现冻结/打款/驳回、权限与幂等。
 */
@Testcontainers
@ActiveProfiles("test")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class WalletApiTest {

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
        jdbc.update("DELETE FROM tb_withdrawal");
        jdbc.update("DELETE FROM tb_wallet_ledger");
        jdbc.update("DELETE FROM tb_merchant_wallet");
        jdbc.update("DELETE FROM tb_user WHERE role = 2 AND shop_id = 2");
        jdbc.update("DELETE FROM tb_user WHERE phone = '13700000002'");
    }

    @Test
    void confirmCreditsWalletAndDuplicateConfirmDoesNotDoubleCredit() {
        insertOrder(9401L, "100.00", 3, day, null);
        settlementService.rebuildDaily(1L, day);
        Login admin = login("13900000000");
        Login merchant = login("13700000000");
        long id = dailyId(admin.token());
        assertEquals(0, new BigDecimal("95.00").compareTo(settlementMerchantAmount(id)));

        ResponseEntity<JsonNode> before = getWallet(merchant.token());
        assertEquals(0, new BigDecimal("0.00").compareTo(
                before.getBody().path("data").path("availableBalance").decimalValue()));

        ResponseEntity<JsonNode> confirmed = confirm(admin.token(), id);
        assertEquals(HttpStatus.OK, confirmed.getStatusCode());

        JsonNode wallet = getWallet(merchant.token()).getBody().path("data");
        assertEquals(0, new BigDecimal("95.00").compareTo(wallet.path("availableBalance").decimalValue()));
        assertEquals(0, new BigDecimal("0.00").compareTo(wallet.path("frozenBalance").decimalValue()));
        assertEquals("1", wallet.path("shopId").asText());

        ResponseEntity<JsonNode> again = confirm(admin.token(), id);
        assertEquals(HttpStatus.OK, again.getStatusCode());
        JsonNode ledger = getLedger(merchant.token()).getBody().path("data");
        assertEquals(1, ledger.path("total").asInt());
        assertEquals(0, new BigDecimal("95.00").compareTo(
                ledger.path("records").get(0).path("amount").decimalValue()));
        assertEquals(0, new BigDecimal("95.00").compareTo(
                getWallet(merchant.token()).getBody().path("data").path("availableBalance").decimalValue()));
    }

    @Test
    void withdrawFreezesBalanceAndApproveMovesToWithdrawn() {
        fundWallet(9901L, "100.00", day);
        Login admin = login("13900000000");
        Login merchant = login("13700000000");

        ResponseEntity<JsonNode> applied = withdraw(merchant.token(), "40.00");
        assertEquals(HttpStatus.OK, applied.getStatusCode());
        long withdrawalId = applied.getBody().path("data").path("id").asLong();
        assertEquals(0, applied.getBody().path("data").path("status").asInt());

        JsonNode wallet = getWallet(merchant.token()).getBody().path("data");
        assertEquals(0, new BigDecimal("55.00").compareTo(wallet.path("availableBalance").decimalValue()));
        assertEquals(0, new BigDecimal("40.00").compareTo(wallet.path("frozenBalance").decimalValue()));
        assertEquals(0, new BigDecimal("95.00").compareTo(
                wallet.path("totalBalance").decimalValue()));
        assertEquals(0, new BigDecimal("0.00").compareTo(
                getWallet(merchant.token()).getBody().path("data").path("totalWithdrawn").decimalValue()));

        ResponseEntity<JsonNode> approved = approve(admin.token(), withdrawalId);
        assertEquals(HttpStatus.OK, approved.getStatusCode());
        assertEquals(1, approved.getBody().path("data").path("status").asInt());

        JsonNode after = getWallet(merchant.token()).getBody().path("data");
        assertEquals(0, new BigDecimal("55.00").compareTo(after.path("availableBalance").decimalValue()));
        assertEquals(0, new BigDecimal("0.00").compareTo(after.path("frozenBalance").decimalValue()));
        assertEquals(0, new BigDecimal("40.00").compareTo(after.path("totalWithdrawn").decimalValue()));

        ResponseEntity<JsonNode> again = approve(admin.token(), withdrawalId);
        assertEquals(HttpStatus.OK, again.getStatusCode());
        assertEquals(1, again.getBody().path("data").path("status").asInt());

        JsonNode ledger = getLedger(merchant.token()).getBody().path("data");
        assertEquals(2, ledger.path("total").asInt());
        JsonNode latest = ledger.path("records").get(0);
        assertEquals("WITHDRAWAL_PAID", latest.path("bizType").asText());
        assertEquals(0, new BigDecimal("-40.00").compareTo(latest.path("amount").decimalValue()));
        assertEquals(0, new BigDecimal("55.00").compareTo(latest.path("balanceAfter").decimalValue()));

        ResponseEntity<JsonNode> rejectAfterPaid = reject(admin.token(), withdrawalId, "重复操作");
        assertEquals(HttpStatus.CONFLICT, rejectAfterPaid.getStatusCode());
        assertEquals(40903, rejectAfterPaid.getBody().path("code").asInt());
    }

    @Test
    void rejectReturnsFrozenBackToAvailable() {
        fundWallet(9902L, "100.00", day);
        Login admin = login("13900000000");
        Login merchant = login("13700000000");
        long withdrawalId = withdraw(merchant.token(), "30.00")
                .getBody().path("data").path("id").asLong();

        ResponseEntity<JsonNode> rejected = reject(admin.token(), withdrawalId, "收款信息有误");
        assertEquals(HttpStatus.OK, rejected.getStatusCode());
        assertEquals(2, rejected.getBody().path("data").path("status").asInt());
        assertEquals("收款信息有误", rejected.getBody().path("data").path("rejectReason").asText());

        JsonNode wallet = getWallet(merchant.token()).getBody().path("data");
        assertEquals(0, new BigDecimal("95.00").compareTo(wallet.path("availableBalance").decimalValue()));
        assertEquals(0, new BigDecimal("0.00").compareTo(wallet.path("frozenBalance").decimalValue()));
        assertEquals(0, new BigDecimal("0.00").compareTo(wallet.path("totalWithdrawn").decimalValue()));

        ResponseEntity<JsonNode> again = reject(admin.token(), withdrawalId, "已经处理过");
        assertEquals(HttpStatus.OK, again.getStatusCode());
        assertEquals(2, again.getBody().path("data").path("status").asInt());

        JsonNode ledger = getLedger(merchant.token()).getBody().path("data");
        assertEquals(1, ledger.path("total").asInt());

        ResponseEntity<JsonNode> approveAfterReject = approve(admin.token(), withdrawalId);
        assertEquals(HttpStatus.CONFLICT, approveAfterReject.getStatusCode());
        assertEquals(40903, approveAfterReject.getBody().path("code").asInt());
    }

    @Test
    void insufficientBalanceAndValidationAreRejected() {
        Login merchant = login("13700000000");
        ResponseEntity<JsonNode> noFunds = withdraw(merchant.token(), "10.00");
        assertEquals(HttpStatus.CONFLICT, noFunds.getStatusCode());
        assertEquals(40903, noFunds.getBody().path("code").asInt());

        fundWallet(9903L, "50.00", day);
        ResponseEntity<JsonNode> tooMuch = withdraw(merchant.token(), "60.00");
        assertEquals(HttpStatus.CONFLICT, tooMuch.getStatusCode());
        assertEquals(40903, tooMuch.getBody().path("code").asInt());

        ResponseEntity<JsonNode> zero = withdraw(merchant.token(), "0");
        assertEquals(HttpStatus.BAD_REQUEST, zero.getStatusCode());
        assertEquals(40001, zero.getBody().path("code").asInt());

        ResponseEntity<JsonNode> negative = withdraw(merchant.token(), "-1");
        assertEquals(HttpStatus.BAD_REQUEST, negative.getStatusCode());
        assertEquals(40001, negative.getBody().path("code").asInt());

        JsonNode wallet = getWallet(merchant.token()).getBody().path("data");
        assertEquals(0, new BigDecimal("47.50").compareTo(wallet.path("availableBalance").decimalValue()));
        assertEquals(0, new BigDecimal("0.00").compareTo(wallet.path("frozenBalance").decimalValue()));
    }

    @Test
    void permissionsAndShopIsolation() {
        Login admin = login("13900000000");
        Login merchant1 = login("13700000000");
        Login user = login("13800000000");

        ResponseEntity<JsonNode> userWallet = getWallet(user.token());
        assertEquals(HttpStatus.FORBIDDEN, userWallet.getStatusCode());
        assertEquals(40300, userWallet.getBody().path("code").asInt());
        ResponseEntity<JsonNode> adminWallet = getWallet(admin.token());
        assertEquals(HttpStatus.FORBIDDEN, adminWallet.getStatusCode());

        ResponseEntity<JsonNode> userApprove = approve(user.token(), 1L);
        assertEquals(HttpStatus.FORBIDDEN, userApprove.getStatusCode());
        ResponseEntity<JsonNode> merchantApprove = approve(merchant1.token(), 1L);
        assertEquals(HttpStatus.FORBIDDEN, merchantApprove.getStatusCode());

        ResponseEntity<JsonNode> created = createMerchant(admin.token(), "13700000002", 2);
        assertEquals(HttpStatus.OK, created.getStatusCode());
        Login merchant2 = login("13700000002");

        fundWallet(9904L, "100.00", day);
        long withdrawalId = withdraw(merchant1.token(), "20.00")
                .getBody().path("data").path("id").asLong();

        JsonNode page2 = getWithdrawals(merchant2.token()).getBody().path("data");
        assertEquals(0, page2.path("total").asInt());
        JsonNode page1 = getWithdrawals(merchant1.token()).getBody().path("data");
        assertEquals(1, page1.path("total").asInt());

        JsonNode adminPage = adminWithdrawals(admin.token(), "shopId=2").getBody().path("data");
        assertEquals(0, adminPage.path("total").asInt());
        JsonNode adminPage1 = adminWithdrawals(admin.token(), "shopId=1&status=0").getBody().path("data");
        assertEquals(1, adminPage1.path("total").asInt());
        assertEquals(0, new BigDecimal("0.00").compareTo(
                getWallet(merchant2.token()).getBody().path("data").path("availableBalance").decimalValue()));

        ResponseEntity<JsonNode> approved = approve(admin.token(), withdrawalId);
        assertEquals(HttpStatus.OK, approved.getStatusCode());
    }

    @Test
    void negativeSettlementAllowsNegativeAvailableAndBlocksWithdraw() {
        // 已核销后又退款 100：used=0, refund=100, net=-100, 费用=-5, 商户应结=-95
        insertOrder(9402L, "100.00", 6, day, day);
        settlementService.rebuildDaily(1L, day);
        Login admin = login("13900000000");
        Login merchant = login("13700000000");
        long id = dailyId(admin.token());
        assertEquals(0, new BigDecimal("-95.00").compareTo(settlementMerchantAmount(id)));

        ResponseEntity<JsonNode> confirmed = confirm(admin.token(), id);
        assertEquals(HttpStatus.OK, confirmed.getStatusCode());
        JsonNode wallet = getWallet(merchant.token()).getBody().path("data");
        assertEquals(0, new BigDecimal("-95.00").compareTo(wallet.path("availableBalance").decimalValue()));

        ResponseEntity<JsonNode> withdraw = withdraw(merchant.token(), "1.00");
        assertEquals(HttpStatus.CONFLICT, withdraw.getStatusCode());
        assertEquals(40903, withdraw.getBody().path("code").asInt());

        ResponseEntity<JsonNode> unknownApprove = approve(admin.token(), 999999L);
        assertEquals(HttpStatus.NOT_FOUND, unknownApprove.getStatusCode());
        assertEquals(40400, unknownApprove.getBody().path("code").asInt());
    }

    private void fundWallet(Long orderId, String amount, LocalDate useDate) {
        insertOrder(orderId, amount, 3, useDate, null);
        settlementService.rebuildDaily(1L, useDate);
        Login admin = login("13900000000");
        long id = jdbc.queryForObject(
                "SELECT id FROM tb_settlement_daily WHERE shop_id = 1 AND stat_date = ?",
                Long.class, useDate);
        ResponseEntity<JsonNode> confirmed = confirm(admin.token(), id);
        assertEquals(HttpStatus.OK, confirmed.getStatusCode());
    }

    private void insertOrder(Long orderId, String amount, int status,
                             LocalDate useDate, LocalDate refundDate) {
        jdbc.update("INSERT INTO tb_voucher_order "
                        + "(id, user_id, voucher_id, amount, status, create_time, use_time, refund_time) "
                        + "VALUES (?, ?, 1, ?, ?, NOW(3), ?, ?)",
                orderId, orderId, new BigDecimal(amount), status,
                useDate == null ? null : useDate.atTime(10, 0),
                refundDate == null ? null : refundDate.atTime(11, 0));
    }

    private long dailyId(String adminToken) {
        ResponseEntity<JsonNode> daily = rest.exchange(
                "/api/v1/settlement/daily?shopId=1&date=" + day,
                HttpMethod.GET, new HttpEntity<>(authHeaders(adminToken)), JsonNode.class);
        assertEquals(HttpStatus.OK, daily.getStatusCode());
        return daily.getBody().path("data").path("id").asLong();
    }

    private BigDecimal settlementMerchantAmount(long id) {
        return jdbc.queryForObject(
                "SELECT merchant_amount FROM tb_settlement_daily WHERE id = ?", BigDecimal.class, id);
    }

    private ResponseEntity<JsonNode> confirm(String token, long id) {
        HttpHeaders headers = authHeaders(token);
        headers.setContentType(MediaType.APPLICATION_JSON);
        return rest.exchange("/api/v1/settlement/" + id + "/confirm", HttpMethod.POST,
                new HttpEntity<>(Map.of(), headers), JsonNode.class);
    }

    private ResponseEntity<JsonNode> getWallet(String token) {
        return rest.exchange("/api/v1/merchant/wallet", HttpMethod.GET,
                new HttpEntity<>(authHeaders(token)), JsonNode.class);
    }

    private ResponseEntity<JsonNode> getLedger(String token) {
        return rest.exchange("/api/v1/merchant/wallet/ledger?page=1&size=20", HttpMethod.GET,
                new HttpEntity<>(authHeaders(token)), JsonNode.class);
    }

    private ResponseEntity<JsonNode> withdraw(String token, String amount) {
        HttpHeaders headers = authHeaders(token);
        headers.setContentType(MediaType.APPLICATION_JSON);
        return rest.exchange("/api/v1/merchant/withdrawal", HttpMethod.POST,
                new HttpEntity<>(Map.of("amount", new BigDecimal(amount)), headers), JsonNode.class);
    }

    private ResponseEntity<JsonNode> getWithdrawals(String token) {
        return rest.exchange("/api/v1/merchant/withdrawal/page?page=1&size=20", HttpMethod.GET,
                new HttpEntity<>(authHeaders(token)), JsonNode.class);
    }

    private ResponseEntity<JsonNode> adminWithdrawals(String token, String query) {
        return rest.exchange("/api/v1/admin/withdrawal/page?" + query + "&page=1&size=20",
                HttpMethod.GET, new HttpEntity<>(authHeaders(token)), JsonNode.class);
    }

    private ResponseEntity<JsonNode> approve(String token, long id) {
        HttpHeaders headers = authHeaders(token);
        headers.setContentType(MediaType.APPLICATION_JSON);
        return rest.exchange("/api/v1/admin/withdrawal/" + id + "/approve", HttpMethod.POST,
                new HttpEntity<>(Map.of(), headers), JsonNode.class);
    }

    private ResponseEntity<JsonNode> reject(String token, long id, String reason) {
        HttpHeaders headers = authHeaders(token);
        headers.setContentType(MediaType.APPLICATION_JSON);
        return rest.exchange("/api/v1/admin/withdrawal/" + id + "/reject", HttpMethod.POST,
                new HttpEntity<>(Map.of("reason", reason), headers), JsonNode.class);
    }

    private ResponseEntity<JsonNode> createMerchant(String token, String phone, long shopId) {
        HttpHeaders headers = authHeaders(token);
        headers.setContentType(MediaType.APPLICATION_JSON);
        return rest.exchange("/api/v1/admin/merchant", HttpMethod.POST,
                new HttpEntity<>(Map.of("phone", phone, "shopId", shopId), headers), JsonNode.class);
    }

    private HttpHeaders authHeaders(String token) {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(token);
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
