package com.flashledger.user.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * 鉴权配置：验证码、JWT、会话、刷新令牌与登录防刷参数。
 */
@Component
@ConfigurationProperties(prefix = "flashledger.auth")
public class AuthProperties {

    private String loginCode = "123456";
    private String jwtSecret;
    private long accessTtlMinutes = 15;
    private long refreshTtlDays = 7;
    private long adminRefreshTtlDays = 1;
    private long sessionTtlHours = 12;
    private long adminSessionTtlHours = 2;
    private long idleTimeoutMinutes = 30;
    private int loginMaxFailures = 5;
    private long loginLockMinutes = 15;
    private int loginIpLimitPerMinute = 60;

    public String getLoginCode() {
        return loginCode;
    }

    public void setLoginCode(String loginCode) {
        this.loginCode = loginCode;
    }

    public String getJwtSecret() {
        return jwtSecret;
    }

    public void setJwtSecret(String jwtSecret) {
        this.jwtSecret = jwtSecret;
    }

    public long getAccessTtlMinutes() {
        return accessTtlMinutes;
    }

    public void setAccessTtlMinutes(long accessTtlMinutes) {
        this.accessTtlMinutes = accessTtlMinutes;
    }

    public long getRefreshTtlDays() {
        return refreshTtlDays;
    }

    public void setRefreshTtlDays(long refreshTtlDays) {
        this.refreshTtlDays = refreshTtlDays;
    }

    public long getAdminRefreshTtlDays() {
        return adminRefreshTtlDays;
    }

    public void setAdminRefreshTtlDays(long adminRefreshTtlDays) {
        this.adminRefreshTtlDays = adminRefreshTtlDays;
    }

    public long getSessionTtlHours() {
        return sessionTtlHours;
    }

    public void setSessionTtlHours(long sessionTtlHours) {
        this.sessionTtlHours = sessionTtlHours;
    }

    public long getAdminSessionTtlHours() {
        return adminSessionTtlHours;
    }

    public void setAdminSessionTtlHours(long adminSessionTtlHours) {
        this.adminSessionTtlHours = adminSessionTtlHours;
    }

    public long getIdleTimeoutMinutes() {
        return idleTimeoutMinutes;
    }

    public void setIdleTimeoutMinutes(long idleTimeoutMinutes) {
        this.idleTimeoutMinutes = idleTimeoutMinutes;
    }

    public int getLoginMaxFailures() {
        return loginMaxFailures;
    }

    public void setLoginMaxFailures(int loginMaxFailures) {
        this.loginMaxFailures = loginMaxFailures;
    }

    public long getLoginLockMinutes() {
        return loginLockMinutes;
    }

    public void setLoginLockMinutes(long loginLockMinutes) {
        this.loginLockMinutes = loginLockMinutes;
    }

    public int getLoginIpLimitPerMinute() {
        return loginIpLimitPerMinute;
    }

    public void setLoginIpLimitPerMinute(int loginIpLimitPerMinute) {
        this.loginIpLimitPerMinute = loginIpLimitPerMinute;
    }
}
