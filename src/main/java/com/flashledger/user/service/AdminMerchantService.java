package com.flashledger.user.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.flashledger.common.BizException;
import com.flashledger.common.ResultCode;
import com.flashledger.shop.domain.Shop;
import com.flashledger.shop.mapper.ShopMapper;
import com.flashledger.user.domain.User;
import com.flashledger.user.dto.CreateMerchantRequest;
import com.flashledger.user.dto.MerchantVO;
import com.flashledger.user.mapper.UserMapper;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 管理端商户账号服务：列表、创建、修改绑定店铺、启用/停用。
 * <p>一个店铺只绑定一个商户账号，应用层校验并依赖 uk_shop_id 兜底。</p>
 */
@Service
public class AdminMerchantService {

    private static final int MERCHANT_ROLE = 2;
    private static final int STATUS_ENABLED = 1;

    private final UserMapper userMapper;
    private final ShopMapper shopMapper;
    private final TokenService tokenService;

    public AdminMerchantService(UserMapper userMapper, ShopMapper shopMapper, TokenService tokenService) {
        this.userMapper = userMapper;
        this.shopMapper = shopMapper;
        this.tokenService = tokenService;
    }

    /**
     * 商户账号列表，包含启用与停用状态。
     */
    public List<MerchantVO> list() {
        List<User> merchants = userMapper.selectList(new LambdaQueryWrapper<User>()
                .eq(User::getRole, MERCHANT_ROLE)
                .orderByAsc(User::getId));
        if (merchants.isEmpty()) {
            return List.of();
        }
        List<Long> shopIds = merchants.stream()
                .map(User::getShopId)
                .filter(id -> id != null)
                .distinct()
                .toList();
        Map<Long, Shop> shopMap = shopIds.isEmpty()
                ? Map.of()
                : shopMapper.selectBatchIds(shopIds).stream()
                .collect(Collectors.toMap(Shop::getId, Function.identity()));
        return merchants.stream()
                .map(merchant -> toVO(merchant, shopMap.get(merchant.getShopId())))
                .toList();
    }

    /**
     * 创建商户账号：手机号必须未被占用，店铺必须存在且未绑定其他商户。
     */
    public MerchantVO create(CreateMerchantRequest request) {
        Shop shop = shopMapper.selectById(request.shopId());
        if (shop == null) {
            throw new BizException(ResultCode.NOT_FOUND, "店铺不存在");
        }
        Long phoneCount = userMapper.selectCount(new LambdaQueryWrapper<User>()
                .eq(User::getPhone, request.phone()));
        if (phoneCount != null && phoneCount > 0) {
            throw new BizException(ResultCode.STATUS_NOT_ALLOWED, "手机号已存在");
        }
        requireShopFree(request.shopId(), null);

        User user = new User();
        user.setPhone(request.phone());
        user.setPassword("");
        user.setIcon("");
        user.setNickName("商户" + request.phone().substring(request.phone().length() - 4));
        user.setRole(MERCHANT_ROLE);
        user.setShopId(request.shopId());
        user.setStatus(STATUS_ENABLED);
        try {
            userMapper.insert(user);
        } catch (DuplicateKeyException e) {
            throw new BizException(ResultCode.STATUS_NOT_ALLOWED, "手机号或店铺已被占用");
        }
        return toVO(user, shop);
    }

    /**
     * 修改商户绑定店铺：目标店铺不能被其他商户占用。
     */
    public MerchantVO updateShop(Long id, Long shopId) {
        User merchant = requireMerchant(id);
        Shop shop = shopMapper.selectById(shopId);
        if (shop == null) {
            throw new BizException(ResultCode.NOT_FOUND, "店铺不存在");
        }
        if (shopId.equals(merchant.getShopId())) {
            return toVO(merchant, shop);
        }
        requireShopFree(shopId, id);
        merchant.setShopId(shopId);
        try {
            userMapper.updateById(merchant);
        } catch (DuplicateKeyException e) {
            throw new BizException(ResultCode.STATUS_NOT_ALLOWED, "该店铺已绑定其他商户");
        }
        // 店铺绑定变化后旧会话中的店铺上下文立即失效
        tokenService.revokeAll(id);
        return toVO(merchant, shop);
    }

    /**
     * 启用/停用商户：仅修改 status，保留店铺绑定。
     */
    public MerchantVO updateStatus(Long id, Integer status) {
        User merchant = requireMerchant(id);
        if (status == null || (status != 0 && status != 1)) {
            throw new BizException(ResultCode.PARAM_INVALID, "status 仅支持 0 或 1");
        }
        if (!status.equals(merchant.getStatus())) {
            merchant.setStatus(status);
            userMapper.updateById(merchant);
            // 停用后立即踢掉该商户全部会话
            tokenService.revokeAll(id);
        }
        return toVO(merchant, merchant.getShopId() == null
                ? null : shopMapper.selectById(merchant.getShopId()));
    }

    private User requireMerchant(Long id) {
        User user = userMapper.selectById(id);
        if (user == null || !Integer.valueOf(MERCHANT_ROLE).equals(user.getRole())) {
            throw new BizException(ResultCode.NOT_FOUND, "商户不存在");
        }
        return user;
    }

    /**
     * 校验店铺是否被其他账号占用；selfId 非空时排除当前商户。
     */
    private void requireShopFree(Long shopId, Long selfId) {
        LambdaQueryWrapper<User> wrapper = new LambdaQueryWrapper<User>()
                .eq(User::getShopId, shopId);
        if (selfId != null) {
            wrapper.ne(User::getId, selfId);
        }
        Long count = userMapper.selectCount(wrapper);
        if (count != null && count > 0) {
            throw new BizException(ResultCode.STATUS_NOT_ALLOWED, "该店铺已绑定其他商户");
        }
    }

    private MerchantVO toVO(User user, Shop shop) {
        return new MerchantVO(
                user.getId(),
                user.getPhone(),
                user.getNickName(),
                user.getShopId(),
                shop == null ? "" : shop.getName(),
                shop == null ? null : shop.getCommissionRate(),
                user.getStatus());
    }
}
