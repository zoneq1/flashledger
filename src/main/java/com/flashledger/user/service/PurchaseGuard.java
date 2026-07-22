package com.flashledger.user.service;

import com.flashledger.common.BizException;
import com.flashledger.common.ResultCode;
import com.flashledger.user.domain.User;
import com.flashledger.user.mapper.UserMapper;
import org.springframework.stereotype.Component;

/**
 * 购买资格守卫：仅普通用户可购买券，管理员与商户账号均拒绝。
 */
@Component
public class PurchaseGuard {

    private static final int NORMAL_ROLE = 0;
    private static final int ADMIN_ROLE = 1;
    private static final int MERCHANT_ROLE = 2;

    private final UserMapper userMapper;

    public PurchaseGuard(UserMapper userMapper) {
        this.userMapper = userMapper;
    }

    /**
     * 校验指定用户是否具备购买资格；管理员、商户及其他非普通用户角色拒绝。
     */
    public void requirePurchaser(Long userId) {
        if (userId == null) {
            throw new BizException(ResultCode.UNAUTHORIZED);
        }
        User user = userMapper.selectById(userId);
        if (user == null) {
            throw new BizException(ResultCode.UNAUTHORIZED);
        }
        Integer role = user.getRole();
        if (Integer.valueOf(ADMIN_ROLE).equals(role)) {
            throw new BizException(ResultCode.FORBIDDEN, "管理员账号不能购买券");
        }
        if (Integer.valueOf(MERCHANT_ROLE).equals(role)) {
            throw new BizException(ResultCode.FORBIDDEN, "商户账号不能购买券");
        }
        if (!Integer.valueOf(NORMAL_ROLE).equals(role)) {
            throw new BizException(ResultCode.FORBIDDEN, "当前账号不能购买券");
        }
    }
}
