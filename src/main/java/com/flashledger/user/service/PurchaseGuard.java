package com.flashledger.user.service;

import com.flashledger.common.BizException;
import com.flashledger.common.ResultCode;
import com.flashledger.user.domain.User;
import com.flashledger.user.mapper.UserMapper;
import org.springframework.stereotype.Component;

/**
 * 购买资格守卫：商户账号不能购买任何券，避免自买自卖与刷流水。
 */
@Component
public class PurchaseGuard {

    private static final int MERCHANT_ROLE = 2;

    private final UserMapper userMapper;

    public PurchaseGuard(UserMapper userMapper) {
        this.userMapper = userMapper;
    }

    /**
     * 校验指定用户是否具备购买资格；商户账号直接拒绝。
     */
    public void requirePurchaser(Long userId) {
        if (userId == null) {
            throw new BizException(ResultCode.UNAUTHORIZED);
        }
        User user = userMapper.selectById(userId);
        if (user == null) {
            throw new BizException(ResultCode.UNAUTHORIZED);
        }
        if (Integer.valueOf(MERCHANT_ROLE).equals(user.getRole())) {
            throw new BizException(ResultCode.FORBIDDEN, "商户账号不能购买券");
        }
    }
}
