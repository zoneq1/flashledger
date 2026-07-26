package com.flashledger.infra.config;

import com.baomidou.mybatisplus.annotation.DbType;
import com.baomidou.mybatisplus.extension.plugins.MybatisPlusInterceptor;
import com.baomidou.mybatisplus.extension.plugins.inner.PaginationInnerInterceptor;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * MyBatis-Plus 配置：显式扫描各业务模块的 Mapper，并启用分页插件。
 */
@Configuration
@MapperScan({
        "com.flashledger.user.mapper",
        "com.flashledger.shop.mapper",
        "com.flashledger.voucher.mapper",
        "com.flashledger.order.mapper",
        "com.flashledger.reconcile.mapper",
        "com.flashledger.infra.outbox",
        "com.flashledger.verify.mapper",
        "com.flashledger.refund.mapper",
        "com.flashledger.settle.mapper",
        "com.flashledger.seckill.mapper",
        "com.flashledger.wallet.mapper"
})
public class MybatisPlusConfig {

    @Bean
    public MybatisPlusInterceptor mybatisPlusInterceptor() {
        MybatisPlusInterceptor interceptor = new MybatisPlusInterceptor();
        interceptor.addInnerInterceptor(new PaginationInnerInterceptor(DbType.MYSQL));
        return interceptor;
    }
}