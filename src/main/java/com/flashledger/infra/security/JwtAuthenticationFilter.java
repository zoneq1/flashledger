package com.flashledger.infra.security;

import com.flashledger.common.BizException;
import com.flashledger.user.domain.User;
import com.flashledger.user.mapper.UserMapper;
import com.flashledger.user.service.TokenService;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.util.StringUtils;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.List;

/**
 * JWT 认证过滤器：校验 Access Token 与 Redis 会话后，从数据库加载用户角色生成权限。
 * <p>Access Token 不携带角色和店铺，停用或改角色即时生效。</p>
 */
public class JwtAuthenticationFilter extends OncePerRequestFilter {

    private static final String HEADER = "Authorization";

    private final TokenService tokenService;
    private final UserMapper userMapper;

    public JwtAuthenticationFilter(TokenService tokenService, UserMapper userMapper) {
        this.tokenService = tokenService;
        this.userMapper = userMapper;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        String token = resolveToken(request);
        if (StringUtils.hasText(token) && SecurityContextHolder.getContext().getAuthentication() == null) {
            try {
                TokenService.SessionInfo session = tokenService.authenticate(token);
                User user = userMapper.selectById(session.userId());
                if (user != null && !Integer.valueOf(0).equals(user.getStatus())) {
                    List<GrantedAuthority> authorities = resolveAuthorities(user.getRole());
                    if (!authorities.isEmpty()) {
                        Authentication authentication =
                                new UsernamePasswordAuthenticationToken(user.getId(), null, authorities);
                        SecurityContext context = SecurityContextHolder.createEmptyContext();
                        context.setAuthentication(authentication);
                        SecurityContextHolder.setContext(context);
                    }
                }
            } catch (BizException e) {
                // token 无效、会话不存在或已撤销：按未登录继续，由 Security 入口点统一返回 40100
                SecurityContextHolder.clearContext();
            }
        }
        filterChain.doFilter(request, response);
    }

    private String resolveToken(HttpServletRequest request) {
        String token = request.getHeader(HEADER);
        if (!StringUtils.hasText(token)) {
            return null;
        }
        token = token.trim();
        if (token.startsWith("Bearer ")) {
            return token.substring(7).trim();
        }
        return token;
    }

    /**
     * 角色映射：0 普通用户、1 管理员、2 商户，未知角色不授予权限。
     */
    private List<GrantedAuthority> resolveAuthorities(Integer role) {
        if (role == null) {
            return List.of();
        }
        return switch (role) {
            case 0 -> List.of(new SimpleGrantedAuthority("ROLE_USER"));
            case 1 -> List.of(new SimpleGrantedAuthority("ROLE_ADMIN"));
            case 2 -> List.of(new SimpleGrantedAuthority("ROLE_MERCHANT"));
            default -> List.of();
        };
    }
}
