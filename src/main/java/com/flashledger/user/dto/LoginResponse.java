package com.flashledger.user.dto;

/**
 * 登录 / 刷新响应；token 为短时效 Access JWT，refreshToken 需随刷新请求提交。
 */
public record LoginResponse(String token, String refreshToken, long expiresIn, UserVO user) {

    /**
     * 登录用户摘要；role：0 普通用户、1 管理员、2 商户，shopId 仅商户绑定非空。
     */
    public record UserVO(Long id, String name, Integer role, Long shopId) {
    }
}
