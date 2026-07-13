package com.flashledger.voucher.service;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.flashledger.voucher.domain.Voucher;
import com.flashledger.voucher.mapper.VoucherMapper;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.List;

/**
 * 券 ID 布隆过滤器：拦截不存在的券，避免无效请求打到数据库。
 * 使用 Redis bitmap，首次访问时从数据库预热。
 */
@Component
public class VoucherBloom {

    private static final String KEY = "bloom:voucher";
    private static final int BIT_SIZE = 1 << 24;
    private static final int HASH_COUNT = 3;

    private final StringRedisTemplate redis;
    private final VoucherMapper voucherMapper;
    private volatile boolean warmed;

    public VoucherBloom(StringRedisTemplate redis, VoucherMapper voucherMapper) {
        this.redis = redis;
        this.voucherMapper = voucherMapper;
    }

    /**
     * 新创建的券写入布隆过滤器，避免首次查询被误判为不存在。
     */
    public void add(Long id) {
        for (int offset : offsets(id)) {
            redis.opsForValue().setBit(KEY, offset, true);
        }
    }

    public boolean mightContain(Long id) {
        ensureWarm();
        for (int offset : offsets(id)) {
            Boolean bit = redis.opsForValue().getBit(KEY, offset);
            if (!Boolean.TRUE.equals(bit)) {
                return false;
            }
        }
        return true;
    }

    private void ensureWarm() {
        if (warmed) {
            return;
        }
        synchronized (this) {
            if (warmed) {
                return;
            }
            List<Object> ids = voucherMapper.selectObjs(
                    new QueryWrapper<Voucher>().select("id"));
            for (Object id : ids) {
                for (int offset : offsets(((Number) id).longValue())) {
                    redis.opsForValue().setBit(KEY, offset, true);
                }
            }
            warmed = true;
        }
    }

    private int[] offsets(long id) {
        byte[] digest = digest(Long.toString(id));
        int h1 = ByteBuffer.wrap(digest, 0, 4).getInt() & 0x7fffffff;
        int h2 = ByteBuffer.wrap(digest, 4, 4).getInt() & 0x7fffffff;
        int h3 = ByteBuffer.wrap(digest, 8, 4).getInt() & 0x7fffffff;
        return new int[]{h1 % BIT_SIZE, h2 % BIT_SIZE, h3 % BIT_SIZE};
    }

    private byte[] digest(String value) {
        try {
            return MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("当前 JDK 不支持 SHA-256", e);
        }
    }
}