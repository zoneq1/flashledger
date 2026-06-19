package com.flashledger.infra.web;

import com.flashledger.common.BizException;
import com.flashledger.common.ResultCode;
import com.flashledger.user.domain.User;
import com.flashledger.user.mapper.UserMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;

/**
 * 管理端角色拦截：未登录 401、普通用户 403、管理员放行。
 */
@ExtendWith(MockitoExtension.class)
class AdminInterceptorTest {

    @Mock
    private UserMapper userMapper;

    @InjectMocks
    private AdminInterceptor interceptor;

    @AfterEach
    void clearAuth() {
        AuthContext.clear();
    }

    @Test
    void rejectsRequestWithoutLogin() {
        assertThatThrownBy(() -> interceptor.preHandle(
                new MockHttpServletRequest(), new MockHttpServletResponse(), new Object()))
                .isInstanceOf(BizException.class)
                .extracting("resultCode")
                .isEqualTo(ResultCode.UNAUTHORIZED);
    }

    @Test
    void rejectsNormalUser() {
        AuthContext.setUserId(1L);
        when(userMapper.selectById(1L)).thenReturn(user(0));

        assertThatThrownBy(() -> interceptor.preHandle(
                new MockHttpServletRequest(), new MockHttpServletResponse(), new Object()))
                .isInstanceOf(BizException.class)
                .extracting("resultCode")
                .isEqualTo(ResultCode.FORBIDDEN);
    }

    @Test
    void allowsAdmin() {
        AuthContext.setUserId(2L);
        when(userMapper.selectById(2L)).thenReturn(user(1));

        assertThat(interceptor.preHandle(
                new MockHttpServletRequest(), new MockHttpServletResponse(), new Object())).isTrue();
    }

    private User user(int role) {
        User user = new User();
        user.setRole(role);
        return user;
    }
}