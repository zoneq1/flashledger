package com.flashledger.infra.db;

import com.flashledger.infra.mq.OrderProducer;
import com.flashledger.infra.mq.TimeoutProducer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 用真实 MySQL 8 容器验证 Flyway V1 建表 + V2 演示数据 + V3/V4 管理员角色 + V6 对账快照。
 */
@ActiveProfiles("test")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@Testcontainers
class FlywayMigrationTest {

    @MockBean
    private OrderProducer orderProducer;
    @MockBean
    private TimeoutProducer timeoutProducer;

    @Container
    static final MySQLContainer<?> MYSQL = new MySQLContainer<>("mysql:8.0").withEnv("TZ", "Asia/Shanghai")
            .withDatabaseName("flashledger")
            .withUsername("test")
            .withPassword("test")
            .withUrlParam("allowPublicKeyRetrieval", "true");

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", MYSQL::getJdbcUrl);
        registry.add("spring.datasource.username", MYSQL::getUsername);
        registry.add("spring.datasource.password", MYSQL::getPassword);
    }

    @Autowired
    private JdbcTemplate jdbc;

    @Test
    void createsSevenTablesAndFlywayHistory() {
        List<String> tables = jdbc.queryForList("SHOW TABLES", String.class);

        assertThat(tables).contains(
                "tb_user",
                "tb_shop",
                "tb_voucher",
                "tb_seckill_voucher",
                "tb_voucher_order",
                "tb_refund_order",
                "tb_local_message",
                "tb_reconcile_snapshot",
                "tb_settlement_daily",
                "tb_voucher_waitlist",
                "tb_merchant_wallet",
                "tb_wallet_ledger",
                "tb_withdrawal",
                "tb_refund_abandon_audit",
                "tb_auth_audit_log",
                "flyway_schema_history");
        assertThat(tables).hasSize(16);

        Integer migrations = jdbc.queryForObject(
                "SELECT COUNT(*) FROM flyway_schema_history WHERE success = 1", Integer.class);
        // V1..V9 商户日结单 + V10 商户角色与店铺绑定 + V11 商户启停与一店一商户 + V12 平台抽佣
        // + V13 秒杀永久一人一单（buyer_key） + V14 秒杀候补队列 + V15 商户钱包与提现
        // + V16 退款失败人工放弃审计 + V17 鉴权审计日志
        assertThat(migrations).isEqualTo(17);
    }

    @Test
    void hasRequiredColumns() {
        assertThat(columns("tb_voucher")).contains("begin_time", "end_time", "stock", "sold", "type");
        assertThat(columns("tb_voucher_order"))
                .contains("amount", "verify_code", "request_id", "status", "cancel_time", "buyer_key")
                .doesNotContain("active_key");
        assertThat(columns("tb_seckill_voucher")).contains("stock", "init_stock", "sold");
        assertThat(columns("tb_reconcile_snapshot")).contains(
                "voucher_id", "stat_time", "init_stock", "db_sold", "redis_stock",
                "in_flight", "diff", "diff_type", "detail");
        assertThat(columns("tb_settlement_daily")).contains(
                "id", "shop_id", "stat_date", "order_count", "used_amount",
                "refund_amount", "net_amount", "commission_rate", "platform_fee",
                "merchant_amount", "status", "create_time");
        assertThat(columns("tb_shop")).contains("commission_rate");
        assertThat(columns("tb_voucher_waitlist")).contains(
                "id", "voucher_id", "user_id", "status", "order_id", "create_time", "update_time");
        assertThat(columns("tb_merchant_wallet")).contains(
                "shop_id", "available_balance", "frozen_balance", "total_withdrawn",
                "create_time", "update_time");
        assertThat(columns("tb_wallet_ledger")).contains(
                "id", "shop_id", "biz_type", "biz_id", "amount", "balance_after", "remark", "create_time");
        assertThat(columns("tb_withdrawal")).contains(
                "id", "shop_id", "merchant_user_id", "amount", "status",
                "apply_time", "audit_time", "auditor_id", "reject_reason");
        assertThat(columns("tb_refund_abandon_audit")).contains(
                "id", "order_id", "refund_id", "operator_id", "reason",
                "restored_status", "create_time");
        assertThat(columns("tb_auth_audit_log")).contains(
                "id", "user_id", "phone", "action", "result", "ip",
                "user_agent", "trace_id", "detail", "create_time");
        assertThat(columns("tb_user")).contains("role", "shop_id", "status");
        Integer shopRate = jdbc.queryForObject(
                "SELECT COUNT(*) FROM tb_shop WHERE commission_rate = 0.0500", Integer.class);
        assertThat(shopRate).isEqualTo(2);
        Integer merchant = jdbc.queryForObject(
                "SELECT COUNT(*) FROM tb_user WHERE phone = '13700000000' AND role = 2 AND shop_id = 1 "
                        + "AND status = 1",
                Integer.class);
        assertThat(merchant).isEqualTo(1);
        Integer ordinary = jdbc.queryForObject(
                "SELECT COUNT(*) FROM tb_voucher WHERE type = 0 AND stock > 0", Integer.class);
        assertThat(ordinary).isEqualTo(3);
        Integer adminRole = jdbc.queryForObject(
                "SELECT role FROM tb_user WHERE phone = '13900000000'", Integer.class);
        assertThat(adminRole).isEqualTo(1);
        Integer adminCount = jdbc.queryForObject(
                "SELECT COUNT(*) FROM tb_user WHERE role = 1", Integer.class);
        assertThat(adminCount).isEqualTo(1);
    }

    @Test
    void hasRequiredIndexes() {
        assertThat(indexes("tb_user")).contains("uk_phone", "uk_shop_id");
        assertThat(indexes("tb_shop")).contains("idx_type_id");
        assertThat(indexes("tb_voucher")).contains("idx_shop_status", "idx_end_time");
        assertThat(indexes("tb_seckill_voucher")).contains("idx_end_time");
        assertThat(indexes("tb_voucher_order")).contains(
                "uk_request_id",
                "uk_seckill_buyer",
                "uk_verify_code",
                "idx_status_create",
                "idx_voucher_status",
                "idx_use_time",
                "idx_user_status_create");
        assertThat(indexes("tb_voucher_order")).doesNotContain("uk_user_voucher", "uk_active_user_voucher");
        assertThat(indexes("tb_refund_order")).contains("uk_order", "idx_status_retry");
        assertThat(indexes("tb_local_message")).contains("uk_biz", "idx_poll");
        assertThat(indexes("tb_reconcile_snapshot")).contains("idx_voucher_time");
        assertThat(indexes("tb_settlement_daily")).contains("uk_shop_date");
        assertThat(indexes("tb_voucher_waitlist")).contains("uk_voucher_user", "idx_status_create");
        assertThat(indexes("tb_wallet_ledger")).contains("uk_wallet_biz", "idx_shop_created");
        assertThat(indexes("tb_withdrawal")).contains("idx_shop_status", "idx_status_apply");
        assertThat(indexes("tb_refund_abandon_audit")).contains("idx_order_time", "idx_refund");
        assertThat(indexes("tb_auth_audit_log")).contains("idx_user_time", "idx_action_time");
    }

    @Test
    void usesInnoDbAndExpectedCollation() {
        List<String> engines = jdbc.queryForList(
                "SELECT engine FROM information_schema.tables "
                        + "WHERE table_schema = DATABASE() AND table_name LIKE 'tb_%'",
                String.class);
        List<String> collations = jdbc.queryForList(
                "SELECT table_collation FROM information_schema.tables "
                        + "WHERE table_schema = DATABASE() AND table_name LIKE 'tb_%'",
                String.class);

        assertThat(engines).hasSize(15).containsOnly("InnoDB");
        assertThat(collations).hasSize(15).containsOnly("utf8mb4_0900_ai_ci");
    }

    @Test
    void hasNoPhysicalForeignKeys() {
        Integer foreignKeys = jdbc.queryForObject(
                "SELECT COUNT(*) FROM information_schema.referential_constraints "
                        + "WHERE constraint_schema = DATABASE()",
                Integer.class);

        assertThat(foreignKeys).isZero();
    }

    private List<String> columns(String table) {
        return jdbc.queryForList(
                "SELECT column_name FROM information_schema.columns "
                        + "WHERE table_schema = DATABASE() AND table_name = ?",
                String.class,
                table);
    }

    private List<String> indexes(String table) {
        return jdbc.queryForList(
                "SELECT DISTINCT index_name FROM information_schema.statistics "
                        + "WHERE table_schema = DATABASE() AND table_name = ?",
                String.class,
                table);
    }
}