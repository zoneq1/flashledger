package com.flashledger.user.controller;

import com.flashledger.common.Result;
import com.flashledger.user.dto.LoginRequest;
import com.flashledger.user.dto.LoginResponse;
import com.flashledger.user.dto.RefreshTokenRequest;
import com.flashledger.user.service.AuthService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 鉴权接口：登录、刷新令牌、登出。
 */
@RestController
@RequestMapping("/api/v1/auth")
public class AuthController {

    private final AuthService authService;

    public AuthController(AuthService authService) {
        this.authService = authService;
    }

    @PostMapping("/login")
    public Result<LoginResponse> login(@Valid @RequestBody LoginRequest request,
                                       HttpServletRequest httpRequest) {
        return Result.ok(authService.login(request, httpRequest));
    }

    @PostMapping("/refresh")
    public Result<LoginResponse> refresh(@Valid @RequestBody RefreshTokenRequest request,
                                         HttpServletRequest httpRequest) {
        return Result.ok(authService.refresh(request.refreshToken(), httpRequest));
    }

    @PostMapping("/logout")
    public Result<Void> logout(@RequestHeader(value = "Authorization", required = false) String authorization,
                               HttpServletRequest httpRequest) {
        authService.logout(authorization, httpRequest);
        return Result.ok();
    }
}
