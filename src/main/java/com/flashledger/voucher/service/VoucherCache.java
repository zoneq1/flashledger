package com.flashledger.voucher.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.flashledger.voucher.dto.VoucherDetailVO;
import jakarta.annotation.PreDestroy;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;

/**
 * 券详情缓存：逻辑过期 + 空值缓存 + Redis 互斥重建，热点 key 不设置物理过期。
 */
@Component
public class VoucherCache {

    private static final String KEY_PREFIX = "cache:voucher:";
    private static final String LOCK_PREFIX = "cache:lock:voucher:";
    private static final String NULL_VALUE = "__NULL__";

    private final StringRedisTemplate redis;
    private final ObjectMapper objectMapper;
    private final ExecutorService refreshExecutor = Executors.newFixedThreadPool(2, runnable -> {
        Thread thread = new Thread(runnable, "voucher-cache-refresh");
        thread.setDaemon(true);
        return thread;
    });

    public VoucherCache(StringRedisTemplate redis, ObjectMapper objectMapper) {
        this.redis = redis;
        this.objectMapper = objectMapper;
    }

    /**
     * 删除券详情缓存，发布/下架后让下一次读取回源。
     */
    public void evict(Long id) {
        redis.delete(KEY_PREFIX + id);
    }

    public VoucherDetailVO get(Long id, Function<Long, VoucherDetailVO> loader) {
        String key = KEY_PREFIX + id;
        String json = redis.opsForValue().get(key);
        if (json != null) {
            if (NULL_VALUE.equals(json)) {
                return null;
            }
            CacheValue value = parse(json);
            if (value != null) {
                if (value.expireAt() <= System.currentTimeMillis()) {
                    refreshAsync(id, loader);
                }
                return value.data();
            }
            redis.delete(key);
        }
        return loadWithMutex(id, loader);
    }

    private VoucherDetailVO loadWithMutex(Long id, Function<Long, VoucherDetailVO> loader) {
        String lockKey = LOCK_PREFIX + id;
        Boolean locked = redis.opsForValue().setIfAbsent(lockKey, "1", Duration.ofSeconds(5));
        if (!Boolean.TRUE.equals(locked)) {
            sleepQuietly(30);
            String json = redis.opsForValue().get(KEY_PREFIX + id);
            if (json != null && !NULL_VALUE.equals(json)) {
                CacheValue value = parse(json);
                if (value != null) {
                    return value.data();
                }
            }
            // 等锁超时就直接回源，优先保证请求可用
            return loader.apply(id);
        }

        try {
            // 双重检查：可能已被前一个持锁线程重建
            String json = redis.opsForValue().get(KEY_PREFIX + id);
            if (json != null) {
                if (NULL_VALUE.equals(json)) {
                    return null;
                }
                CacheValue value = parse(json);
                if (value != null && value.expireAt() > System.currentTimeMillis()) {
                    return value.data();
                }
            }
            VoucherDetailVO data = loader.apply(id);
            write(id, data);
            return data;
        } finally {
            redis.delete(lockKey);
        }
    }

    private void refreshAsync(Long id, Function<Long, VoucherDetailVO> loader) {
        refreshExecutor.submit(() -> {
            try {
                String lockKey = LOCK_PREFIX + id;
                Boolean locked = redis.opsForValue().setIfAbsent(lockKey, "1", Duration.ofSeconds(5));
                if (!Boolean.TRUE.equals(locked)) {
                    return;
                }
                try {
                    VoucherDetailVO data = loader.apply(id);
                    write(id, data);
                } finally {
                    redis.delete(lockKey);
                }
            } catch (Exception ignored) {
                // 异步刷新失败不影响本次读，等待下一次过期重试
            }
        });
    }

    private void write(Long id, VoucherDetailVO data) {
        if (data == null) {
            redis.opsForValue().set(KEY_PREFIX + id, NULL_VALUE, Duration.ofMinutes(2));
            return;
        }
        long ttlMinutes = 30 + ThreadLocalRandom.current().nextLong(0, 6);
        long expireAt = System.currentTimeMillis() + TimeUnit.MINUTES.toMillis(ttlMinutes);
        CacheValue value = new CacheValue(data, expireAt);
        try {
            redis.opsForValue().set(
                    KEY_PREFIX + id,
                    objectMapper.writeValueAsString(value),
                    Duration.ofMinutes(ttlMinutes + 6));
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("券详情缓存序列化失败", e);
        }
    }

    private CacheValue parse(String json) {
        try {
            return objectMapper.readValue(json, CacheValue.class);
        } catch (JsonProcessingException e) {
            return null;
        }
    }

    private void sleepQuietly(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @PreDestroy
    public void shutdown() {
        refreshExecutor.shutdownNow();
    }

    private record CacheValue(VoucherDetailVO data, long expireAt) {
    }
}