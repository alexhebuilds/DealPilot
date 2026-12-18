-- 相同订单重复投递时，只有首次终结可以返还预扣
local voucher, user, id, outcome = ARGV[1], ARGV[2], ARGV[3], ARGV[4]
local receipt = 'seckill:receipt:' .. id
local r = redis.call('HMGET', receipt, 'user', 'voucher', 'state')
if r[1] ~= user or r[2] ~= voucher then return 0 end
if r[3] ~= 'PROCESSING' then return 1 end
if outcome == 'SUCCESS' then
    redis.call('EXPIRE', receipt, 86400)
    redis.call('HSET', receipt, 'state', 'SUCCESS')
    return 1
end
if outcome ~= 'DUPLICATE' and outcome ~= 'NO_STOCK' then return 0 end
local buyers = 'seckill:order:' .. voucher
local stock = 'seckill:stock:' .. voucher
if redis.call('SISMEMBER', buyers, user) ~= 1 or not redis.call('GET', stock) then return 0 end
redis.call('INCR', stock)
-- 已有另一笔有效订单时必须保留限购标记
if outcome == 'NO_STOCK' then
    -- 库存漂移时终止新预扣，待对账后再开放
    redis.call('SET', 'seckill:blocked:' .. voucher, 'NO_STOCK')
    redis.call('DEL', 'seckill:activity:' .. voucher)
    redis.call('SREM', buyers, user)
end
redis.call('HSET', receipt, 'state', 'FAILED', 'reason', outcome)
redis.call('EXPIRE', receipt, 86400)
return 1
