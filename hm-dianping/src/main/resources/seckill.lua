-- 时间统一为服务端 epoch 秒，订单号始终按字符串传递
local voucher, user, id, now = ARGV[1], ARGV[2], ARGV[3], tonumber(ARGV[4])
if redis.call('EXISTS', 'seckill:blocked:' .. voucher) == 1 then return 3 end
local stock = 'seckill:stock:' .. voucher
local buyers = 'seckill:order:' .. voucher
local receipt = 'seckill:receipt:' .. id
local meta = redis.call('HMGET', 'seckill:activity:' .. voucher, 'status', 'begin', 'end')
local first, last = tonumber(meta[2]), tonumber(meta[3])
local remaining = tonumber(redis.call('GET', stock))
if meta[1] ~= '1' or not first or not last or not remaining then return 3 end
if now < first then return 4 end
if now >= last then return 5 end
if redis.call('SISMEMBER', buyers, user) == 1 then return 2 end
if remaining <= 0 then return 1 end
if redis.call('EXISTS', receipt) == 1 then return 3 end
-- Lua 运行错误不会回滚之前的写操作，先排除错误类型的队列
local kind = redis.call('TYPE', 'stream.orders').ok
if kind ~= 'none' and kind ~= 'stream' then return 3 end
redis.call('DECR', stock)
redis.call('SADD', buyers, user)
redis.call('HSET', receipt, 'user', user, 'voucher', voucher, 'state', 'PROCESSING')
redis.call('XADD', 'stream.orders', '*', 'userId', user, 'voucherId', voucher, 'id', id)
return 0
