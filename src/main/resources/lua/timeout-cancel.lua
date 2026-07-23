-- 超时取消的 Redis 回补脚本
-- KEYS[1] 库存键 seckill:stock:{voucherId}
-- KEYS[2] 在途 ZSet seckill:pend:{voucherId}
-- KEYS[3] 补发 Hash seckill:retry:{voucherId}
-- KEYS[4] 订单快照 seckill:order:meta:{orderId}
-- KEYS[5] 用户订单占位 seckill:order:{voucherId}（秒杀永久限购，不删除）
-- ARGV[1] userId
-- ARGV[2] orderId
-- ARGV[3] voucherId
-- 取消/退款只回补库存、清在途与快照；保留用户订单占位，避免同一用户再次抢购同一张秒杀券。

if redis.call('EXISTS', KEYS[1]) == 1 then
    redis.call('INCR', KEYS[1])
end
redis.call('ZREM', KEYS[2], ARGV[2])
redis.call('HDEL', KEYS[3], ARGV[2])
redis.call('DEL', KEYS[4])
return 1