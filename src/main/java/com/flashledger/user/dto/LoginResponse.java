package com.flashledger.user.dto;

/**
 * 登录响应，字段与前端 mock 的 { token, user } 对齐。
 */
public record LoginResponse(String token, UserVO user) {

    /**
     * 登录用户摘要。
     */
    public record UserVO(Long id, String name) {
    }
}