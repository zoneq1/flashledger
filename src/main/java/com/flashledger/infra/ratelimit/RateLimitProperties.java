package com.flashledger.infra.ratelimit;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * 秒杀限流配置。
 */
@Component
@ConfigurationProperties(prefix = "flashledger.ratelimit")
public class RateLimitProperties {

    /**
     * 总开关；关闭后切面直接放行，不访问 Redis。
     */
    private boolean enabled = true;

    /**
     * 单用户每秒允许请求数。
     */
    private int qpsPerUser = 5;

    /**
     * 单 IP 每秒允许请求数。
     */
    private int qpsPerIp = 20;

    /**
     * 滑动窗口长度，单位毫秒。
     */
    private long windowMs = 1000;

    /**
     * 管理端开关在 Redis 中的 key；值为 "0" 时关闭。
     */
    private String enabledKey = "flashledger:ratelimit:enabled";

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public int getQpsPerUser() {
        return qpsPerUser;
    }

    public void setQpsPerUser(int qpsPerUser) {
        this.qpsPerUser = qpsPerUser;
    }

    public int getQpsPerIp() {
        return qpsPerIp;
    }

    public void setQpsPerIp(int qpsPerIp) {
        this.qpsPerIp = qpsPerIp;
    }

    public long getWindowMs() {
        return windowMs;
    }

    public void setWindowMs(long windowMs) {
        this.windowMs = windowMs;
    }

    public String getEnabledKey() {
        return enabledKey;
    }

    public void setEnabledKey(String enabledKey) {
        this.enabledKey = enabledKey;
    }
}
