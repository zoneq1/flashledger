package com.flashledger.order;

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

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 管理端全平台订单查询集成测试：权限、筛选、分页与参数校验。
 */
@Testcontainers
@ActiveProfiles("test")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class AdminOrderApiTest {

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

    private static final Long SHOP_A = 9301L;
    private static final Long SHOP_B = 9302L;
    private static final Long VOUCHER_A = 9301L;
    private static final Long VOUCHER_B = 9302L;
    private static final long ORDER_A_PAID = 930000000000000001L;
    private static final long ORDER_A_USED = 930000000000000002L;
    private static final long ORDER_B_PAID = 930000000000000003L;
    private static final long ORDER_A_YESTERDAY = 930000000000000004L;

    private static final DateTimeFormatter FORMATTER =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    @BeforeEach
    void prepare() {
        jdbc.update("DELETE FROM tb_voucher_order WHERE id IN (?, ?, ?, ?)",
                ORDER_A_PAID, ORDER_A_USED, ORDER_B_PAID, ORDER_A_YESTERDAY);
        jdbc.update("DELETE FROM tb_voucher WHERE id IN (?, ?)", VOUCHER_A, VOUCHER_B);
        jdbc.update("DELETE FROM tb_shop WHERE id IN (?, ?)", SHOP_A, SHOP_B);
        jdbc.update("UPDATE tb_user SET role = 1, shop_id = NULL, status = 1 WHERE phone = '13900000000'");
        jdbc.update("UPDATE tb_user SET role = 2, shop_id = 1, status = 1 WHERE phone = '13700000000'");
        jdbc.update("UPDATE tb_user SET role = 0, shop_id = NULL, status = 1 WHERE phone = '13800000000'");

        jdbc.update("INSERT INTO tb_shop (id, name, type_id, images, area, address, x, y, "
                + "sold, comments, score) VALUES (?, '订单测试店A', 1, '', '', '', 0, 0, 0, 0, 0)", SHOP_A);
        jdbc.update("INSERT INTO tb_shop (id, name, type_id, images, area, address, x, y, "
                + "sold, comments, score) VALUES (?, '订单测试店B', 1, '', '', '', 0, 0, 0, 0, 0)", SHOP_B);

        LocalDateTime now = LocalDateTime.now();
        jdbc.update("INSERT INTO tb_voucher "
                        + "(id, shop_id, title, sub_title, rules, pay_value, actual_value, type, status, stock, sold, begin_time, end_time) "
                        + "VALUES (?, ?, '测试券A', '测试', '测试', 9.90, 20.00, 0, 1, 100, 0, ?, ?)",
                VOUCHER_A, SHOP_A, now.minusDays(10).format(FORMATTER), now.plusDays(10).format(FORMATTER));
        jdbc.update("INSERT INTO tb_voucher "
                        + "(id, shop_id, title, sub_title, rules, pay_value, actual_value, type, status, stock, sold, begin_time, end_time) "
                        + "VALUES (?, ?, '测试券B', '测试', '测试', 19.90, 40.00, 0, 1, 100, 0, ?, ?)",
                VOUCHER_B, SHOP_B, now.minusDays(10).format(FORMATTER), now.plusDays(10).format(FORMATTER));

        LocalDate today = LocalDate.now();
        insertOrder(ORDER_A_PAID, 13800000001L, VOUCHER_A, 2, today.atTime(10, 0));
        insertOrder(ORDER_A_USED, 13800000002L, VOUCHER_A, 3, today.atTime(11, 0));
        insertOrder(ORDER_B_PAID, 13800000003L, VOUCHER_B, 2, today.atTime(12, 0));
        insertOrder(ORDER_A_YESTERDAY, 13800000004L, VOUCHER_A, 2, today.minusDays(1).atTime(13, 0));
    }

    private void insertOrder(long id, long userId, long voucherId, int status, LocalDateTime createTime) {
        jdbc.update("INSERT INTO tb_voucher_order "
                        + "(id, user_id, voucher_id, amount, status, create_time, pay_time, use_time) "
                        + "VALUES (?, ?, ?, 9.90, ?, ?, ?, ?)",
                id, userId, voucherId, status, createTime.format(FORMATTER),
                status >= 2 ? createTime.plusMinutes(1).format(FORMATTER) : null,
                status == 3 ? createTime.plusMinutes(2).format(FORMATTER) : null);
    }

    @Test
    void adminOnlyCanQueryPlatformOrders() {
        String admin = login("13900000000");
        ResponseEntity<JsonNode> response = getJson(admin, "/api/v1/admin/order/page?shopId=" + SHOP_A);
        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertEquals(0, response.getBody().path("code").asInt());
        JsonNode data = response.getBody().path("data");
        assertEquals(3, data.path("total").asLong());
        assertEquals(1, data.path("page").asInt());
        assertEquals(10, data.path("size").asInt());
        JsonNode first = data.path("records").get(0);
        assertEquals(String.valueOf(ORDER_A_USED), first.path("orderId").asText());
        assertEquals("13800000002", first.path("userId").asText());
        assertEquals(SHOP_A.longValue(), first.path("shopId").asLong());
        assertEquals("订单测试店A", first.path("shopName").asText());
        assertEquals("测试券A", first.path("voucherTitle").asText());
        assertEquals(3, first.path("status").asInt());
        assertTrue(first.path("createTime").asText().matches("\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}:\\d{2}"));

        String merchant = login("13700000000");
        ResponseEntity<JsonNode> byMerchant = getJson(merchant, "/api/v1/admin/order/page");
        assertEquals(HttpStatus.FORBIDDEN, byMerchant.getStatusCode());
        assertEquals(40300, byMerchant.getBody().path("code").asInt());

        String ordinary = login("13800000000");
        ResponseEntity<JsonNode> byOrdinary = getJson(ordinary, "/api/v1/admin/order/page");
        assertEquals(HttpStatus.FORBIDDEN, byOrdinary.getStatusCode());
        assertEquals(40300, byOrdinary.getBody().path("code").asInt());

        ResponseEntity<JsonNode> noToken = getJson(null, "/api/v1/admin/order/page");
        assertEquals(HttpStatus.UNAUTHORIZED, noToken.getStatusCode());
        assertEquals(40100, noToken.getBody().path("code").asInt());
    }

    @Test
    void filtersByStatusDateAndPagination() {
        String admin = login("13900000000");
        String today = LocalDate.now().toString();

        ResponseEntity<JsonNode> paid = getJson(admin,
                "/api/v1/admin/order/page?shopId=" + SHOP_A + "&status=2");
        assertEquals(HttpStatus.OK, paid.getStatusCode());
        assertEquals(2, paid.getBody().path("data").path("total").asLong());

        ResponseEntity<JsonNode> todayOnly = getJson(admin,
                "/api/v1/admin/order/page?shopId=" + SHOP_A + "&date=" + today);
        assertEquals(HttpStatus.OK, todayOnly.getStatusCode());
        assertEquals(2, todayOnly.getBody().path("data").path("total").asLong());

        ResponseEntity<JsonNode> secondPage = getJson(admin,
                "/api/v1/admin/order/page?shopId=" + SHOP_A + "&page=2&size=1");
        assertEquals(HttpStatus.OK, secondPage.getStatusCode());
        JsonNode secondPageData = secondPage.getBody().path("data");
        assertEquals(3, secondPageData.path("total").asLong());
        assertEquals(2, secondPageData.path("page").asInt());
        assertEquals(1, secondPageData.path("size").asInt());
        assertEquals(1, secondPageData.path("records").size());
        assertEquals(String.valueOf(ORDER_A_PAID), secondPageData.path("records").get(0).path("orderId").asText());

        ResponseEntity<JsonNode> emptyDate = getJson(admin,
                "/api/v1/admin/order/page?date=2019-01-01");
        assertEquals(HttpStatus.OK, emptyDate.getStatusCode());
        assertEquals(0, emptyDate.getBody().path("data").path("total").asLong());
    }

    @Test
    void rejectsBadStatusAndUnknownShop() {
        String admin = login("13900000000");
        ResponseEntity<JsonNode> badStatus = getJson(admin, "/api/v1/admin/order/page?status=7");
        assertEquals(HttpStatus.BAD_REQUEST, badStatus.getStatusCode());
        assertEquals(40001, badStatus.getBody().path("code").asInt());

        ResponseEntity<JsonNode> unknownShop = getJson(admin, "/api/v1/admin/order/page?shopId=999999");
        assertEquals(HttpStatus.NOT_FOUND, unknownShop.getStatusCode());
        assertEquals(40400, unknownShop.getBody().path("code").asInt());
    }

    private ResponseEntity<JsonNode> getJson(String token, String path) {
        HttpHeaders headers = new HttpHeaders();
        if (token != null) {
            headers.setBearerAuth(token);
        }
        return rest.exchange(path, HttpMethod.GET, new HttpEntity<>(headers), JsonNode.class);
    }

    private String login(String phone) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        HttpEntity<Map<String, String>> request = new HttpEntity<>(
                Map.of("phone", phone, "code", "123456"), headers);
        ResponseEntity<JsonNode> response = rest.postForEntity(
                "/api/v1/auth/login", request, JsonNode.class);
        assertEquals(HttpStatus.OK, response.getStatusCode());
        return response.getBody().path("data").path("token").asText();
    }
}
