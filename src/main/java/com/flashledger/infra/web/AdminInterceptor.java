package com.flashledger.infra.web;

import com.flashledger.common.BizException;
import com.flashledger.common.ResultCode;
import com.flashledger.user.domain.User;
import com.flashledger.user.mapper.UserMapper;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

/**
 * 管理端角色拦截器：在登录拦截器之后执行，要求 tb_user.role = 1。
 * <p>只拦 /api/v1/admin/**，不把整段路径从用户登录体系中放行。</p>
 */
@Component
public class AdminInterceptor implements HandlerInterceptor {

    private static final int ADMIN_ROLE = 1;

    private final UserMapper userMapper;

    public AdminInterceptor(UserMapper userMapper) {
        this.userMapper = userMapper;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        Long userId = AuthContext.getUserId();
        if (userId == null) {
            throw new BizException(ResultCode.UNAUTHORIZED);
        }
        User user = userMapper.selectById(userId);
        if (user == null || !Integer.valueOf(ADMIN_ROLE).equals(user.getRole())) {
            throw new BizException(ResultCode.FORBIDDEN);
        }
        return true;
    }
}