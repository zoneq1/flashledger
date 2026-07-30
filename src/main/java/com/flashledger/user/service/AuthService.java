package com.flashledger.user.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.flashledger.common.BizException;
import com.flashledger.common.ResultCode;
import com.flashledger.infra.web.AuthContext;
import com.flashledger.user.config.AuthProperties;
import com.flashledger.user.domain.AuthAuditLog;
import com.flashledger.user.domain.User;
import com.flashledger.user.dto.LoginRequest;
import com.flashledger.user.dto.LoginResponse;
import com.flashledger.user.mapper.AuthAuditMapper;
import com.flashledger.user.mapper.UserMapper;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.time.Duration;
import java.time.LocalDateTime;

/**
 * 登录服务：固定验证码登录、JWT + Refresh Token 会话、失败锁定与 IP 限流、审计日志。
 */
@Service
public class AuthService {

    private static final Logger log = LoggerFactory.getLogger(AuthService.class);
    private static final String LOGIN_FAIL_KEY_PREFIX = "auth:login:fail:";
    private static final String LOGIN_LOCK_KEY_PREFIX = "auth:login:lock:";
    private static final String LOGIN_IP_KEY_PREFIX = "auth:login:ip:";

    private final UserMapper userMapper;
    private final StringRedisTemplate redis;
    private final AuthProperties properties;
    private final TokenService tokenService;
    private final AuthAuditMapper auditMapper;

    public AuthService(UserMapper userMapper,
                       StringRedisTemplate redis,
                       AuthProperties properties,
                       TokenService tokenService,
                       AuthAuditMapper auditMapper) {
        this.userMapper = userMapper;
        this.redis = redis;
        this.properties = properties;
        this.tokenService = tokenService;
        this.auditMapper = auditMapper;
    }

    /**
     * 手机号 + 固定验证码登录；成功后签发 Access JWT 与 refresh token。
     */
    public LoginResponse login(LoginRequest request, HttpServletRequest httpRequest) {
        String phone = request.phone();
        String ip = clientIp(httpRequest);

        if (Boolean.TRUE.equals(redis.hasKey(LOGIN_LOCK_KEY_PREFIX + phone))) {
            audit(null, phone, "LOGIN_FAIL", "FAIL", httpRequest, "账号已锁定");
            throw new BizException(ResultCode.RATE_LIMITED, "验证码错误次数过多，请稍后再试");
        }
        if (!allowIp(ip)) {
            audit(null, phone, "LOGIN_FAIL", "FAIL", httpRequest, "IP 限流");
            throw new BizException(ResultCode.RATE_LIMITED, "登录请求过于频繁，请稍后再试");
        }
        if (!properties.getLoginCode().equals(request.code())) {
            recordLoginFailure(phone);
            audit(null, phone, "LOGIN_FAIL", "FAIL", httpRequest, "验证码错误");
            throw new BizException(ResultCode.PARAM_INVALID, "验证码错误");
        }

        User user = findByPhone(phone);
        if (user == null) {
            user = createUser(phone);
        }
        if (Integer.valueOf(0).equals(user.getStatus())) {
            audit(user.getId(), phone, "LOGIN_FAIL", "FAIL", httpRequest, "账号已停用");
            throw new BizException(ResultCode.FORBIDDEN, "账号已停用");
        }
        redis.delete(LOGIN_FAIL_KEY_PREFIX + phone);

        TokenService.TokenPair pair = tokenService.createSession(user);
        audit(user.getId(), phone, "LOGIN_SUCCESS", "SUCCESS", httpRequest, null);
        return new LoginResponse(pair.accessToken(), pair.refreshToken(), pair.expiresInSeconds(),
                new LoginResponse.UserVO(user.getId(), user.getNickName(), user.getRole(), user.getShopId()));
    }

    /**
     * 刷新令牌：校验通过后返回新的 Access Token 与轮换后的 refresh token。
     */
    public LoginResponse refresh(String refreshToken, HttpServletRequest httpRequest) {
        TokenService.RefreshResult result;
        try {
            result = tokenService.refresh(refreshToken);
        } catch (BizException e) {
            audit(null, null, "REFRESH", "FAIL", httpRequest, "refresh token 无效");
            throw e;
        }
        User user = userMapper.selectById(result.userId());
        if (user == null) {
            tokenService.revokeAll(result.userId());
            audit(result.userId(), null, "REFRESH", "FAIL", httpRequest, "用户不存在");
            throw new BizException(ResultCode.UNAUTHORIZED, "登录已失效，请重新登录");
        }
        if (Integer.valueOf(0).equals(user.getStatus())) {
            tokenService.revokeAll(user.getId());
            audit(user.getId(), user.getPhone(), "REFRESH", "FAIL", httpRequest, "账号已停用");
            throw new BizException(ResultCode.FORBIDDEN, "账号已停用");
        }
        audit(user.getId(), user.getPhone(), "REFRESH", "SUCCESS", httpRequest, null);
        TokenService.TokenPair pair = result.tokens();
        return new LoginResponse(pair.accessToken(), pair.refreshToken(), pair.expiresInSeconds(),
                new LoginResponse.UserVO(user.getId(), user.getNickName(), user.getRole(), user.getShopId()));
    }

    /**
     * 登出：撤销当前会话及 refresh token。
     */
    public void logout(String authorization, HttpServletRequest httpRequest) {
        Long userId = AuthContext.getUserId();
        String token = stripBearer(authorization);
        try {
            tokenService.logout(token);
        } catch (BizException e) {
            audit(userId, null, "LOGOUT", "FAIL", httpRequest, "token 无效");
            throw e;
        }
        User user = userId == null ? null : userMapper.selectById(userId);
        audit(userId, user == null ? null : user.getPhone(), "LOGOUT", "SUCCESS", httpRequest, null);
    }

    private boolean allowIp(String ip) {
        String key = LOGIN_IP_KEY_PREFIX + ip;
        Long count = redis.opsForValue().increment(key);
        if (count != null && count == 1L) {
            redis.expire(key, Duration.ofMinutes(1));
        }
        return count == null || count <= properties.getLoginIpLimitPerMinute();
    }

    private void recordLoginFailure(String phone) {
        String failKey = LOGIN_FAIL_KEY_PREFIX + phone;
        Long count = redis.opsForValue().increment(failKey);
        if (count != null && count == 1L) {
            redis.expire(failKey, Duration.ofMinutes(properties.getLoginLockMinutes()));
        }
        if (count != null && count >= properties.getLoginMaxFailures()) {
            redis.opsForValue().set(LOGIN_LOCK_KEY_PREFIX + phone, "1",
                    Duration.ofMinutes(properties.getLoginLockMinutes()));
            redis.delete(failKey);
        }
    }

    private User findByPhone(String phone) {
        return userMapper.selectOne(new LambdaQueryWrapper<User>().eq(User::getPhone, phone));
    }

    private User createUser(String phone) {
        User user = new User();
        user.setPhone(phone);
        user.setPassword("");
        user.setIcon("");
        user.setNickName("用户" + phone.substring(phone.length() - 4));
        user.setRole(0);
        try {
            userMapper.insert(user);
            return user;
        } catch (DuplicateKeyException e) {
            // 并发首次登录时另一个请求已插入，回查即可
            User existing = findByPhone(phone);
            if (existing == null) {
                throw e;
            }
            return existing;
        }
    }

    private void audit(Long userId, String phone, String action, String result,
                       HttpServletRequest request, String detail) {
        try {
            AuthAuditLog entry = new AuthAuditLog();
            entry.setUserId(userId);
            entry.setPhone(maskPhone(phone));
            entry.setAction(action);
            entry.setResult(result);
            entry.setIp(clientIp(request));
            entry.setUserAgent(truncate(request == null ? null : request.getHeader("User-Agent"), 255));
            entry.setTraceId(MDC.get("traceId"));
            entry.setDetail(detail);
            entry.setCreateTime(LocalDateTime.now());
            auditMapper.insert(entry);
        } catch (Exception e) {
            log.warn("写入鉴权审计日志失败 action={}", action, e);
        }
    }

    private String maskPhone(String phone) {
        if (!StringUtils.hasText(phone)) {
            return null;
        }
        if (phone.length() < 7) {
            return "****";
        }
        return phone.substring(0, 3) + "****" + phone.substring(phone.length() - 4);
    }

    private String clientIp(HttpServletRequest request) {
        if (request == null) {
            return "unknown";
        }
        String forwarded = request.getHeader("X-Forwarded-For");
        if (StringUtils.hasText(forwarded)) {
            String first = forwarded.split(",")[0].trim();
            if (!first.isEmpty()) {
                return first;
            }
        }
        return request.getRemoteAddr();
    }

    private String stripBearer(String authorization) {
        if (!StringUtils.hasText(authorization)) {
            return null;
        }
        String token = authorization.trim();
        if (token.startsWith("Bearer ")) {
            return token.substring(7);
        }
        return token;
    }

    private String truncate(String value, int maxLength) {
        if (value == null || value.length() <= maxLength) {
            return value;
        }
        return value.substring(0, maxLength);
    }
}
