package com.flashledger.voucher.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.flashledger.common.BizException;
import com.flashledger.common.ResultCode;
import com.flashledger.shop.domain.Shop;
import com.flashledger.shop.mapper.ShopMapper;
import com.flashledger.voucher.domain.SeckillVoucher;
import com.flashledger.voucher.domain.Voucher;
import com.flashledger.voucher.dto.AdminVoucherVO;
import com.flashledger.voucher.dto.CreateVoucherRequest;
import com.flashledger.voucher.dto.PublishVoucherRequest;
import com.flashledger.voucher.dto.UpdateVoucherRequest;
import com.flashledger.voucher.mapper.SeckillVoucherMapper;
import com.flashledger.voucher.mapper.VoucherMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 管理端券服务：创建、列表、发布/下架。
 * <p>创建后的券为下架状态（status=2），库存一次性写入；显式发布后才上架（status=1）。</p>
 */
@Service
public class AdminVoucherService {

    private static final Logger log = LoggerFactory.getLogger(AdminVoucherService.class);

    private static final int TYPE_ORDINARY = 0;
    private static final int TYPE_SECKILL = 1;
    private static final int STATUS_ON = 1;
    private static final int STATUS_OFF = 2;
    private static final int STATUS_EXPIRED = 3;
    private static final String ACTION_PUBLISH = "PUBLISH";
    private static final String ACTION_UNPUBLISH = "UNPUBLISH";

    private final VoucherMapper voucherMapper;
    private final SeckillVoucherMapper seckillVoucherMapper;
    private final ShopMapper shopMapper;
    private final StringRedisTemplate redis;
    private final TransactionTemplate transactionTemplate;
    private final VoucherBloom voucherBloom;
    private final VoucherCache voucherCache;

    public AdminVoucherService(VoucherMapper voucherMapper,
                               SeckillVoucherMapper seckillVoucherMapper,
                               ShopMapper shopMapper,
                               StringRedisTemplate redis,
                               TransactionTemplate transactionTemplate,
                               VoucherBloom voucherBloom,
                               VoucherCache voucherCache) {
        this.voucherMapper = voucherMapper;
        this.seckillVoucherMapper = seckillVoucherMapper;
        this.shopMapper = shopMapper;
        this.redis = redis;
        this.transactionTemplate = transactionTemplate;
        this.voucherBloom = voucherBloom;
        this.voucherCache = voucherCache;
    }

    /**
     * 创建券：写 tb_voucher，秒杀券同事务写 tb_seckill_voucher（init_stock=stock）。
     */
    public AdminVoucherVO create(CreateVoucherRequest request) {
        Shop shop = shopMapper.selectById(request.shopId());
        if (shop == null) {
            throw new BizException(ResultCode.NOT_FOUND, "商户不存在");
        }
        if (!request.beginTime().isBefore(request.endTime())) {
            throw new BizException(ResultCode.PARAM_INVALID, "活动结束时间必须晚于开始时间");
        }
        boolean seckill = Integer.valueOf(TYPE_SECKILL).equals(request.type());

        Voucher voucher = new Voucher();
        voucher.setShopId(request.shopId());
        voucher.setTitle(request.title());
        voucher.setSubTitle(request.subTitle());
        voucher.setRules(request.rules());
        voucher.setPayValue(request.payValue());
        voucher.setActualValue(request.actualValue());
        voucher.setType(request.type());
        voucher.setStatus(STATUS_OFF);
        voucher.setBeginTime(request.beginTime());
        voucher.setEndTime(request.endTime());
        if (!seckill) {
            voucher.setStock(request.stock());
            voucher.setSold(0);
        }

        transactionTemplate.executeWithoutResult(status -> {
            voucherMapper.insert(voucher);
            if (seckill) {
                SeckillVoucher stock = new SeckillVoucher();
                stock.setVoucherId(voucher.getId());
                stock.setStock(request.stock());
                stock.setInitStock(request.stock());
                stock.setSold(0);
                stock.setBeginTime(request.beginTime());
                stock.setEndTime(request.endTime());
                seckillVoucherMapper.insert(stock);
            }
        });

        try {
            voucherBloom.add(voucher.getId());
        } catch (Exception e) {
            // 布隆写入失败不影响已落库的券，回源仍可读到详情
            log.warn("新券写入布隆过滤器失败 voucherId={}", voucher.getId(), e);
        }

        SeckillVoucher stock = seckill ? seckillVoucherMapper.selectById(voucher.getId()) : null;
        return toVO(voucher, shop, stock);
    }

    /**
     * 商户创建券：请求中的 shopId 必须等于当前商户绑定店铺，防止跨店创建。
     */
    public AdminVoucherVO createForShop(CreateVoucherRequest request, Long shopId) {
        if (!shopId.equals(request.shopId())) {
            throw new BizException(ResultCode.FORBIDDEN, "只能为本店铺创建券");
        }
        return create(request);
    }

    /**
     * 商户发布/下架券：仅能操作绑定店铺名下的券。
     */
    public AdminVoucherVO publishForShop(Long id, PublishVoucherRequest request, Long shopId) {
        Voucher voucher = voucherMapper.selectById(id);
        if (voucher == null) {
            throw new BizException(ResultCode.NOT_FOUND, "券不存在");
        }
        if (!shopId.equals(voucher.getShopId())) {
            throw new BizException(ResultCode.FORBIDDEN, "只能操作本店铺的券");
        }
        return publish(id, request);
    }

    /**
     * 商户编辑券：仅能修改绑定店铺名下的券，其他校验交给 update。
     */
    public AdminVoucherVO updateForShop(Long id, UpdateVoucherRequest request, Long shopId) {
        Voucher voucher = voucherMapper.selectById(id);
        if (voucher == null) {
            throw new BizException(ResultCode.NOT_FOUND, "券不存在");
        }
        if (!shopId.equals(voucher.getShopId())) {
            throw new BizException(ResultCode.FORBIDDEN, "只能操作本店铺的券");
        }
        return update(id, request);
    }

    /**
     * 编辑券信息：仅下架状态可改，可改标题、副标题、规则、金额与活动时间；
     * 库存、类型、店铺与状态不在编辑范围内，秒杀券同事务同步活动时间。
     */
    public AdminVoucherVO update(Long id, UpdateVoucherRequest request) {
        if (!request.beginTime().isBefore(request.endTime())) {
            throw new BizException(ResultCode.PARAM_INVALID, "活动结束时间必须晚于开始时间");
        }
        Voucher current = voucherMapper.selectById(id);
        if (current == null) {
            throw new BizException(ResultCode.NOT_FOUND, "券不存在");
        }
        if (!Integer.valueOf(STATUS_OFF).equals(current.getStatus())
                && !Integer.valueOf(STATUS_EXPIRED).equals(current.getStatus())) {
            throw new BizException(ResultCode.STATUS_NOT_ALLOWED, "仅下架或过期状态的券可编辑");
        }
        boolean seckill = Integer.valueOf(TYPE_SECKILL).equals(current.getType());
        Boolean updated = transactionTemplate.execute(status -> {
            int rows = voucherMapper.update(null, new LambdaUpdateWrapper<Voucher>()
                    .eq(Voucher::getId, id)
                    .in(Voucher::getStatus, STATUS_OFF, STATUS_EXPIRED)
                    .set(Voucher::getTitle, request.title())
                    .set(Voucher::getSubTitle, request.subTitle())
                    .set(Voucher::getRules, request.rules())
                    .set(Voucher::getPayValue, request.payValue())
                    .set(Voucher::getActualValue, request.actualValue())
                    .set(Voucher::getBeginTime, request.beginTime())
                    .set(Voucher::getEndTime, request.endTime()));
            if (rows == 0) {
                return false;
            }
            if (seckill) {
                seckillVoucherMapper.update(null, new LambdaUpdateWrapper<SeckillVoucher>()
                        .eq(SeckillVoucher::getVoucherId, id)
                        .set(SeckillVoucher::getBeginTime, request.beginTime())
                        .set(SeckillVoucher::getEndTime, request.endTime()));
            }
            return true;
        });
        if (!Boolean.TRUE.equals(updated)) {
            Voucher latest = voucherMapper.selectById(id);
            if (latest == null) {
                throw new BizException(ResultCode.NOT_FOUND, "券不存在");
            }
            throw new BizException(ResultCode.STATUS_NOT_ALLOWED, "仅下架或过期状态的券可编辑");
        }
        try {
            voucherCache.evict(id);
        } catch (Exception e) {
            log.warn("券详情缓存清除失败 voucherId={}", id, e);
        }
        Voucher voucher = voucherMapper.selectById(id);
        return toVO(voucher, shopMapper.selectById(voucher.getShopId()), seckillOf(voucher));
    }

    /**
     * 管理端券列表，可按商户过滤，包含上架与下架状态。
     */
    public List<AdminVoucherVO> list(Long shopId) {
        LambdaQueryWrapper<Voucher> wrapper = new LambdaQueryWrapper<Voucher>()
                .orderByAsc(Voucher::getId);
        if (shopId != null) {
            wrapper.eq(Voucher::getShopId, shopId);
        }
        List<Voucher> vouchers = voucherMapper.selectList(wrapper);
        if (vouchers.isEmpty()) {
            return List.of();
        }
        List<Long> ids = vouchers.stream().map(Voucher::getId).toList();
        Map<Long, SeckillVoucher> seckillMap = seckillVoucherMapper.selectBatchIds(ids).stream()
                .collect(Collectors.toMap(SeckillVoucher::getVoucherId, Function.identity()));
        List<Long> shopIds = vouchers.stream().map(Voucher::getShopId).distinct().toList();
        Map<Long, Shop> shopMap = shopMapper.selectBatchIds(shopIds).stream()
                .collect(Collectors.toMap(Shop::getId, Function.identity()));
        return vouchers.stream()
                .map(voucher -> toVO(voucher, shopMap.get(voucher.getShopId()), seckillMap.get(voucher.getId())))
                .toList();
    }

    /**
     * 发布/下架：显式 action 幂等处理，发布时确保秒杀库存 key 存在并刷新布隆与详情缓存。
     */
    public AdminVoucherVO publish(Long id, PublishVoucherRequest request) {
        String action = request.action().trim().toUpperCase(Locale.ROOT);
        boolean publishing;
        if (ACTION_PUBLISH.equals(action)) {
            publishing = true;
        } else if (ACTION_UNPUBLISH.equals(action)) {
            publishing = false;
        } else {
            throw new BizException(ResultCode.PARAM_INVALID, "action 仅支持 PUBLISH 或 UNPUBLISH");
        }

        Voucher voucher = voucherMapper.selectById(id);
        if (voucher == null) {
            throw new BizException(ResultCode.NOT_FOUND, "券不存在");
        }

        if (publishing) {
            if (Integer.valueOf(STATUS_ON).equals(voucher.getStatus())) {
                return toVO(voucher, shopMapper.selectById(voucher.getShopId()),
                        seckillOf(voucher));
            }
            if (!Integer.valueOf(STATUS_OFF).equals(voucher.getStatus())
                    && !Integer.valueOf(STATUS_EXPIRED).equals(voucher.getStatus())) {
                throw new BizException(ResultCode.STATUS_NOT_ALLOWED, "仅下架或过期状态的券可发布");
            }
            LocalDateTime now = LocalDateTime.now();
            if (!voucher.getEndTime().isAfter(now)) {
                throw new BizException(ResultCode.STATUS_NOT_ALLOWED, "活动已结束，无法发布");
            }
            if (Integer.valueOf(TYPE_SECKILL).equals(voucher.getType())) {
                ensureSeckillStock(voucher, now);
            }
            int fromStatus = voucher.getStatus();
            int rows = voucherMapper.updateStatusIf(id, fromStatus, STATUS_ON);
            if (rows == 0) {
                Voucher latest = voucherMapper.selectById(id);
                if (latest != null && Integer.valueOf(STATUS_ON).equals(latest.getStatus())) {
                    return toVO(latest, shopMapper.selectById(latest.getShopId()), seckillOf(latest));
                }
                throw new BizException(ResultCode.STATUS_NOT_ALLOWED, "券状态已变化，发布失败");
            }
            voucher.setStatus(STATUS_ON);
            refreshAfterStatusChange(id, true);
        } else {
            if (Integer.valueOf(STATUS_OFF).equals(voucher.getStatus())) {
                return toVO(voucher, shopMapper.selectById(voucher.getShopId()),
                        seckillOf(voucher));
            }
            if (!Integer.valueOf(STATUS_ON).equals(voucher.getStatus())) {
                throw new BizException(ResultCode.STATUS_NOT_ALLOWED, "仅上架状态的券可下架");
            }
            int rows = voucherMapper.updateStatusIf(id, STATUS_ON, STATUS_OFF);
            if (rows == 0) {
                Voucher latest = voucherMapper.selectById(id);
                if (latest != null && Integer.valueOf(STATUS_OFF).equals(latest.getStatus())) {
                    return toVO(latest, shopMapper.selectById(latest.getShopId()), seckillOf(latest));
                }
                throw new BizException(ResultCode.STATUS_NOT_ALLOWED, "券状态已变化，下架失败");
            }
            voucher.setStatus(STATUS_OFF);
            refreshAfterStatusChange(id, false);
        }

        Shop shop = shopMapper.selectById(voucher.getShopId());
        return toVO(voucher, shop, seckillOf(voucher));
    }

    /**
     * 发布秒杀券前确保 Redis 库存 key 存在；已存在值不覆盖，保留在途预扣后的余量。
     */
    private void ensureSeckillStock(Voucher voucher, LocalDateTime now) {
        SeckillVoucher stock = seckillVoucherMapper.selectById(voucher.getId());
        if (stock == null || stock.getStock() == null) {
            throw new BizException(ResultCode.SYSTEM_ERROR, "秒杀券库存记录缺失");
        }
        long ttlSeconds = Duration.between(now, voucher.getEndTime()).plusDays(1).getSeconds();
        if (ttlSeconds <= 0) {
            throw new BizException(ResultCode.STATUS_NOT_ALLOWED, "活动已结束，无法发布");
        }
        String key = "seckill:stock:" + voucher.getId();
        Duration ttl = Duration.ofSeconds(ttlSeconds);
        Boolean created = redis.opsForValue().setIfAbsent(
                key, String.valueOf(stock.getStock()), ttl);
        if (!Boolean.TRUE.equals(created)) {
            // 重新上架时保留已有库存值，只按新结束时间延长 key 的过期时间
            redis.expire(key, ttl);
        }
    }

    private void refreshAfterStatusChange(Long id, boolean addBloom) {
        if (addBloom) {
            try {
                voucherBloom.add(id);
            } catch (Exception e) {
                log.warn("券写入布隆过滤器失败 voucherId={}", id, e);
            }
        }
        try {
            voucherCache.evict(id);
        } catch (Exception e) {
            log.warn("券详情缓存清除失败 voucherId={}", id, e);
        }
    }

    private SeckillVoucher seckillOf(Voucher voucher) {
        return Integer.valueOf(TYPE_SECKILL).equals(voucher.getType())
                ? seckillVoucherMapper.selectById(voucher.getId())
                : null;
    }

    private AdminVoucherVO toVO(Voucher voucher, Shop shop, SeckillVoucher seckill) {
        int stock;
        int total;
        int sold;
        if (Integer.valueOf(TYPE_SECKILL).equals(voucher.getType())) {
            stock = seckill == null ? 0 : valueOf(seckill.getStock());
            total = seckill == null ? 0 : valueOf(seckill.getInitStock());
            sold = seckill == null ? 0 : valueOf(seckill.getSold());
        } else {
            stock = valueOf(voucher.getStock());
            sold = valueOf(voucher.getSold());
            total = stock + sold;
        }
        return new AdminVoucherVO(
                voucher.getId(),
                voucher.getShopId(),
                shop == null ? "" : shop.getName(),
                voucher.getTitle(),
                voucher.getSubTitle(),
                voucher.getRules(),
                voucher.getPayValue(),
                voucher.getActualValue(),
                voucher.getType(),
                voucher.getStatus(),
                stock,
                total,
                sold,
                voucher.getBeginTime(),
                voucher.getEndTime());
    }

    private int valueOf(Integer value) {
        return value == null ? 0 : value;
    }
}
