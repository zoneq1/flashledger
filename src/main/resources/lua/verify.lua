-- 核销预占脚本：同一券码只允许一个请求进入 DB 核销
-- KEYS[1] 预占键 seckill:verify:used:{verifyCode}
-- ARGV[1] 订单号
-- 成功返回 1；已被占用返回 0。预占键 7 天过期，避免异常退出后永久占用。
local ok = redis.call('SET', KEYS[1], ARGV[1], 'NX', 'EX', 604800)
if ok then
    return 1
end
return 0
