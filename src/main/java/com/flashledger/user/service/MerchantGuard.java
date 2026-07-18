package com.flashledger.user.service;

import com.flashledger.common.BizException;
import com.flashledger.common.ResultCode;
import com.flashledger.infra.web.AuthContext;
import com.flashledger.user.domain.User;
import com.flashledger.user.mapper.UserMapper;
import org.springframework.stereotype.Component;

/**
 * 商户接口访问守卫：要求登录人为启用状态且已绑定店铺的商户（role=2，status=1）。
 */
@Component
public class MerchantGuard {

    private static final int MERCHANT_ROLE = 2;
    private static final int STATUS_ENABLED = 1;

    private final UserMapper userMapper;

    public MerchantGuard(UserMapper userMapper) {
        this.userMapper = userMapper;
    }

    /**
     * 校验并返回当前商户账号；不满足条件抛出 401/403。
     */
    public User requireMerchant() {
        Long userId = AuthContext.getUserId();
        if (userId == null) {
            throw new BizException(ResultCode.UNAUTHORIZED);
        }
        User user = userMapper.selectById(userId);
        if (user == null) {
            throw new BizException(ResultCode.UNAUTHORIZED);
        }
        if (!Integer.valueOf(MERCHANT_ROLE).equals(user.getRole())) {
            throw new BizException(ResultCode.FORBIDDEN, "仅商户可访问");
        }
        if (!Integer.valueOf(STATUS_ENABLED).equals(user.getStatus())) {
            throw new BizException(ResultCode.FORBIDDEN, "商户账号已停用");
        }
        if (user.getShopId() == null) {
            throw new BizException(ResultCode.FORBIDDEN, "商户未绑定店铺");
        }
        return user;
    }

    /**
     * 返回当前商户绑定店铺 id。
     */
    public Long requireShopId() {
        return requireMerchant().getShopId();
    }
}
