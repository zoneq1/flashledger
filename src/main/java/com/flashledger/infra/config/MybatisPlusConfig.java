package com.flashledger.infra.config;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.context.annotation.Configuration;

/**
 * MyBatis-Plus 配置：显式扫描各业务模块的 Mapper。
 */
@Configuration
@MapperScan({
        "com.flashledger.user.mapper",
        "com.flashledger.shop.mapper",
        "com.flashledger.voucher.mapper",
        "com.flashledger.order.mapper",
        "com.flashledger.reconcile.mapper"
})
public class MybatisPlusConfig {
}