package com.flashledger.infra.web;

import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.List;

/**
 * 当前请求的登录用户上下文，底层基于 Spring Security 的 SecurityContext 存取。
 */
public final class AuthContext {

    private AuthContext() {
    }

    public static void setUserId(Long userId) {
        if (userId == null) {
            clear();
            return;
        }
        SecurityContext context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(new UsernamePasswordAuthenticationToken(userId, null, List.of()));
        SecurityContextHolder.setContext(context);
    }

    public static Long getUserId() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !(authentication.getPrincipal() instanceof Long userId)) {
            return null;
        }
        return userId;
    }

    public static void clear() {
        SecurityContextHolder.clearContext();
    }
}
