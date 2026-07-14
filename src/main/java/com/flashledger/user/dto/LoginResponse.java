package com.flashledger.user.dto;

/**
 * 登录响应，字段与前端 mock 的 { token, user } 对齐。
 */
public record LoginResponse(String token, UserVO user) {

    /**
     * 登录用户摘要；role：0 普通用户、1 管理员、2 商户，shopId 仅商户绑定非空。
     */
    public record UserVO(Long id, String name, Integer role, Long shopId) {
    }
}