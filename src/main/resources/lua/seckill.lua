-- 秒杀预扣脚本：一人一单、库存扣减、在途台账一次完成。
-- KEYS[1] 库存 key，KEYS[2] 参与者 Hash，KEYS[3] 在途 ZSet，KEYS[4] 订单元数据 Hash
-- ARGV[1] userId，ARGV[2] orderId，ARGV[3] 当前毫秒时间戳，ARGV[4] voucherId，ARGV[5] 金额，ARGV[6] 订单/在途 TTL 秒
-- 返回 {code, orderId}：0 成功，-1 库存不足，-2 重复参与，-3 库存未初始化

-- 先判重：库存耗尽的瞬间，老用户重试也必须拿到原单号，而不是库存不足
local existing = redis.call('HGET', KEYS[2], ARGV[1])
if existing then
    return {-2, existing}
end

local stock = redis.call('GET', KEYS[1])
if not stock then
    return {-3, '0'}
end
if tonumber(stock) <= 0 then
    return {-1, '0'}
end

redis.call('DECRBY', KEYS[1], 1)
redis.call('HSET', KEYS[2], ARGV[1], ARGV[2])
redis.call('ZADD', KEYS[3], ARGV[3], ARGV[1] .. ':' .. ARGV[2])
redis.call('HSET', KEYS[4],
        'userId', ARGV[1],
        'voucherId', ARGV[4],
        'amount', ARGV[5],
        'createTime', ARGV[3])
redis.call('EXPIRE', KEYS[2], ARGV[6])
redis.call('EXPIRE', KEYS[3], ARGV[6])
redis.call('EXPIRE', KEYS[4], 86400)
return {0, ARGV[2]}