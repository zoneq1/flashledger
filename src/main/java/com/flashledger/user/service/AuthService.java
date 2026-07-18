package com.flashledger.user.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.flashledger.common.BizException;
import com.flashledger.common.ResultCode;
import com.flashledger.user.domain.User;
import com.flashledger.user.dto.LoginRequest;
import com.flashledger.user.dto.LoginResponse;
import com.flashledger.user.mapper.UserMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.time.Duration;
import java.util.UUID;

/**
 * 登录服务：固定验证码登录，手机号首次登录自动建用户，token 存 Redis。
 */
@Service
public class AuthService {

    private static final String TOKEN_KEY_PREFIX = "login:token:";

    private final UserMapper userMapper;
    private final StringRedisTemplate redis;
    private final String loginCode;
    private final long tokenTtlMinutes;

    public AuthService(UserMapper userMapper,
                       StringRedisTemplate redis,
                       @Value("${flashledger.auth.login-code:123456}") String loginCode,
                       @Value("${flashledger.auth.token-ttl-minutes:30}") long tokenTtlMinutes) {
        this.userMapper = userMapper;
        this.redis = redis;
        this.loginCode = loginCode;
        this.tokenTtlMinutes = tokenTtlMinutes;
    }

    public LoginResponse login(LoginRequest request) {
        if (!loginCode.equals(request.code())) {
            throw new BizException(ResultCode.PARAM_INVALID, "验证码错误");
        }

        User user = findByPhone(request.phone());
        if (user == null) {
            user = createUser(request.phone());
        }
        if (Integer.valueOf(0).equals(user.getStatus())) {
            throw new BizException(ResultCode.FORBIDDEN, "账号已停用");
        }

        String token = UUID.randomUUID().toString().replace("-", "");
        redis.opsForValue().set(
                TOKEN_KEY_PREFIX + token,
                String.valueOf(user.getId()),
                Duration.ofMinutes(tokenTtlMinutes));

        return new LoginResponse(token, new LoginResponse.UserVO(
                user.getId(), user.getNickName(), user.getRole(), user.getShopId()));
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

    /**
     * 提供给需要判断 token 是否存在的场景；当前拦截器直接读 Redis。
     */
    public boolean isValidToken(String token) {
        if (!StringUtils.hasText(token)) {
            return false;
        }
        return Boolean.TRUE.equals(redis.hasKey(TOKEN_KEY_PREFIX + token));
    }
}