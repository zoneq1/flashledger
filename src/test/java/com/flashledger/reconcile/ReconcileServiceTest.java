package com.flashledger.reconcile;

import com.flashledger.infra.mq.OrderProducer;
import com.flashledger.infra.mq.TimeoutProducer;
import com.flashledger.reconcile.domain.ReconcileSummary;
import com.flashledger.reconcile.service.ReconcileService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.data.redis.core.StringRedisTemplate;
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

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * W2-G 对账集成测试：真实 MySQL + Redis，覆盖一致、少单补单、漂移回写、多单冻结、台账残留。
 */
@Testcontainers
@ActiveProfiles("test")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
class ReconcileServiceTest {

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
    private ReconcileService reconcileService;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private StringRedisTemplate redis;

    @BeforeEach
    void prepare() {
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("DELETE FROM tb_reconcile_snapshot");
        jdbc.update("DELETE FROM tb_voucher_order");
        jdbc.update("UPDATE tb_voucher SET begin_time = ?, end_time = ?, status = 1, type = 1 WHERE id = 1",
                now.minusHours(1), now.plusHours(2));
        jdbc.update("UPDATE tb_seckill_voucher SET begin_time = ?, end_time = ?, "
                        + "stock = 37, init_stock = 200, sold = 163 WHERE voucher_id = 1",
                now.minusHours(1), now.plusHours(2));

        redis.delete(List.of("seckill:stock:1", "seckill:order:1", "seckill:pend:1",
                "seckill:retry:1", "lock:reconcile:1", "reconcile:fail:1",
                "seckill:order:meta:1"));
        redis.opsForValue().set("seckill:stock:1", "37");
    }

    @Test
    void consistentVoucherWritesZeroDiffSnapshot() {
        ReconcileSummary summary = reconcileService.reconcile(1L);

        assertThat(summary.scanned()).isEqualTo(1);
        assertThat(summary.consistent()).isEqualTo(1);
        Map<String, Object> snapshot = latestSnapshot();
        assertThat(((Number) snapshot.get("diff")).intValue()).isZero();
        assertThat(snapshot.get("diff_type")).isNull();
    }

    @Test
    void stalePendingWithoutDbOrderIsRepairedAndSoldSynced() {
        jdbc.update("UPDATE tb_seckill_voucher SET stock = 36 WHERE voucher_id = 1");
        redis.opsForValue().set("seckill:stock:1", "36");
        redis.opsForZSet().add("seckill:pend:1",
                "13900000099:888888888888888889", System.currentTimeMillis() - 120_000);

        ReconcileSummary summary = reconcileService.reconcile(1L);

        assertThat(summary.repaired()).isEqualTo(1);
        Integer orderCount = jdbc.queryForObject(
                "SELECT COUNT(*) FROM tb_voucher_order WHERE id = 888888888888888889", Integer.class);
        assertThat(orderCount).isEqualTo(1);
        Integer sold = jdbc.queryForObject(
                "SELECT sold FROM tb_seckill_voucher WHERE voucher_id = 1", Integer.class);
        assertThat(sold).isEqualTo(164);
        assertThat(redis.opsForZSet().zCard("seckill:pend:1")).isZero();

        Map<String, Object> snapshot = latestSnapshot();
        assertThat(((Number) snapshot.get("diff")).intValue()).isEqualTo(1);
        assertThat(snapshot.get("diff_type")).isEqualTo("MISSING_ORDER");
    }

    @Test
    void redisStockDriftIsRebuiltFromDb() {
        jdbc.update("UPDATE tb_seckill_voucher SET stock = 30 WHERE voucher_id = 1");
        redis.opsForValue().set("seckill:stock:1", "30");

        ReconcileSummary summary = reconcileService.reconcile(1L);

        assertThat(summary.drifted()).isEqualTo(1);
        assertThat(redis.opsForValue().get("seckill:stock:1")).isEqualTo("37");
        Integer dbStock = jdbc.queryForObject(
                "SELECT stock FROM tb_seckill_voucher WHERE voucher_id = 1", Integer.class);
        assertThat(dbStock).isEqualTo(37);
        Map<String, Object> snapshot = latestSnapshot();
        assertThat(snapshot.get("diff_type")).isEqualTo("STOCK_DRIFT");
    }

    @Test
    void extraOrderFreezesActivity() {
        jdbc.update("UPDATE tb_seckill_voucher SET stock = 40 WHERE voucher_id = 1");
        redis.opsForValue().set("seckill:stock:1", "40");

        ReconcileSummary summary = reconcileService.reconcile(1L);

        assertThat(summary.frozen()).isEqualTo(1);
        Integer status = jdbc.queryForObject(
                "SELECT status FROM tb_voucher WHERE id = 1", Integer.class);
        assertThat(status).isZero();
        Map<String, Object> snapshot = latestSnapshot();
        assertThat(snapshot.get("diff_type")).isEqualTo("EXTRA_ORDER");
    }

    @Test
    void lingeringLedgerEntryIsCleanedWithoutDiff() {
        jdbc.update("INSERT INTO tb_voucher_order "
                        + "(id, user_id, voucher_id, amount, status, create_time) "
                        + "VALUES (888888888888888889, 13900000099, 1, 32.00, 1, ?)",
                LocalDateTime.now());
        jdbc.update("UPDATE tb_seckill_voucher SET stock = 37 WHERE voucher_id = 1");
        redis.opsForValue().set("seckill:stock:1", "37");
        redis.opsForZSet().add("seckill:pend:1",
                "13900000099:888888888888888889", System.currentTimeMillis() - 120_000);

        ReconcileSummary summary = reconcileService.reconcile(1L);

        assertThat(summary.lingering()).isEqualTo(1);
        assertThat(redis.opsForZSet().zCard("seckill:pend:1")).isZero();
        Map<String, Object> snapshot = latestSnapshot();
        assertThat(((Number) snapshot.get("diff")).intValue()).isZero();
        assertThat(snapshot.get("diff_type")).isEqualTo("LINGERING");
    }

    private Map<String, Object> latestSnapshot() {
        return jdbc.queryForMap("SELECT * FROM tb_reconcile_snapshot ORDER BY id DESC LIMIT 1");
    }
}