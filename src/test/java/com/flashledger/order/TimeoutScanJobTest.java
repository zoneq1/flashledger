package com.flashledger.order;

import com.flashledger.infra.mq.OrderProducer;
import com.flashledger.infra.mq.TimeoutProducer;
import com.flashledger.order.job.TimeoutScanJob;
import com.flashledger.order.service.TimeoutService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.math.BigDecimal;
import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/**
 * 超时扫描任务测试：只选中 status=1 且早于阈值的订单。
 */
@Testcontainers
@ActiveProfiles("test")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@SpringBootTest
class TimeoutScanJobTest {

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

    @MockBean
    private OrderProducer orderProducer;
    @MockBean
    private TimeoutProducer timeoutProducer;
    @MockBean
    private TimeoutService timeoutService;

    @Autowired
    private TimeoutScanJob timeoutScanJob;
    @Autowired
    private JdbcTemplate jdbc;

    @BeforeEach
    void setUp() {
        jdbc.update("DELETE FROM tb_voucher_order");
    }

    @Test
    void scansOnlyStalePendingOrders() {
        insert(9_100_000_000_000_001L, 1, 40);
        insert(9_100_000_000_000_002L, 1, 10);
        insert(9_100_000_000_000_003L, 2, 40);

        int processed = timeoutScanJob.scan();

        assertEquals(1, processed);
        verify(timeoutService).cancel(9_100_000_000_000_001L);
        verify(timeoutService, never()).cancel(9_100_000_000_000_002L);
        verify(timeoutService, never()).cancel(9_100_000_000_000_003L);
    }

    private void insert(Long id, int status, int minutesAgo) {
        jdbc.update("INSERT INTO tb_voucher_order "
                        + "(id, user_id, voucher_id, amount, status, create_time) VALUES (?, ?, ?, ?, ?, ?)",
                id, id, 1L, new BigDecimal("9.90"), status,
                LocalDateTime.now().minusMinutes(minutesAgo));
    }
}