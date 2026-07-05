-- 滑动窗口限流：用户 + IP 双维度，窗口内计数达到阈值即拒绝
-- KEYS[1] 用户窗口 ZSet；KEYS[2] IP 窗口 ZSet；KEYS[3] 管理端开关
-- ARGV[1] 当前毫秒；ARGV[2] 窗口毫秒；ARGV[3] 用户阈值；ARGV[4] IP 阈值；
-- ARGV[5] 唯一成员（now:uuid）；ARGV[6] 配置默认开关（"1"/"0"）
local userKey = KEYS[1]
local ipKey = KEYS[2]
local switchKey = KEYS[3]
local now = tonumber(ARGV[1])
local window = tonumber(ARGV[2])
local userLimit = tonumber(ARGV[3])
local ipLimit = tonumber(ARGV[4])
local member = ARGV[5]
local defaultEnabled = ARGV[6]

local enabled = redis.call('GET', switchKey)
if enabled == '0' or (not enabled and defaultEnabled == '0') then
    return -1
end

redis.call('ZREMRANGEBYSCORE', userKey, 0, now - window)
redis.call('ZREMRANGEBYSCORE', ipKey, 0, now - window)

if redis.call('ZCARD', userKey) >= userLimit then
    return 1
end
if redis.call('ZCARD', ipKey) >= ipLimit then
    return 2
end

redis.call('ZADD', userKey, now, member)
redis.call('ZADD', ipKey, now, member)
redis.call('PEXPIRE', userKey, window * 2)
redis.call('PEXPIRE', ipKey, window * 2)
return 0
