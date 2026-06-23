-- 超时取消的 Redis 回补脚本
-- KEYS[1] 库存键 seckill:stock:{voucherId}
-- KEYS[2] 在途 ZSet seckill:pend:{voucherId}
-- KEYS[3] 补发 Hash seckill:retry:{voucherId}
-- KEYS[4] 订单快照 seckill:order:meta:{orderId}
-- KEYS[5] 用户订单占位 seckill:order:{voucherId}
-- ARGV[1] userId
-- ARGV[2] orderId
-- ARGV[3] voucherId
-- 取消后释放占位，允许同一用户重新抢购；仅当哈希仍指向本次订单时删除，避免误删新单。

if redis.call('EXISTS', KEYS[1]) == 1 then
    redis.call('INCR', KEYS[1])
end
redis.call('ZREM', KEYS[2], ARGV[2])
redis.call('HDEL', KEYS[3], ARGV[2])
redis.call('DEL', KEYS[4])
if redis.call('HGET', KEYS[5], ARGV[1]) == ARGV[2] then
    redis.call('HDEL', KEYS[5], ARGV[1])
end
return 1