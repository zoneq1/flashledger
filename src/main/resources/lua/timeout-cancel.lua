-- 超时取消的 Redis 回补脚本
-- KEYS[1] 库存键 seckill:stock:{voucherId}
-- KEYS[2] 在途 ZSet seckill:pend:{voucherId}
-- KEYS[3] 补发 Hash seckill:retry:{voucherId}
-- KEYS[4] 订单快照 seckill:order:meta:{orderId}
-- ARGV[1] userId
-- ARGV[2] orderId
-- ARGV[3] voucherId
-- 注意：不删除 seckill:order:{voucherId} 哈希，取消后仍保持一人一单。

if redis.call('EXISTS', KEYS[1]) == 1 then
    redis.call('INCR', KEYS[1])
end
redis.call('ZREM', KEYS[2], ARGV[2])
redis.call('HDEL', KEYS[3], ARGV[2])
redis.call('DEL', KEYS[4])
return 1