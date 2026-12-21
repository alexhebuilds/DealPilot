local voucher, stock, orders = ARGV[1], ARGV[2], tonumber(ARGV[3])
local block = 'seckill:blocked:' .. voucher
if redis.call('GET', block) ~= 'NO_STOCK' then return 0 end
if redis.call('HGET', 'seckill:activity:' .. voucher, 'status') == '1' then return 0 end
if redis.call('GET', 'seckill:stock:' .. voucher) ~= stock then return 0 end
if redis.call('SCARD', 'seckill:order:' .. voucher) ~= orders then return 0 end
if redis.call('XLEN', 'stream.orders.review') ~= 0 then return 0 end

local function field(values, key)
    for i = 1, #values, 2 do
        if values[i] == key then return values[i + 1] end
    end
end

local stream = 'stream.orders'
if redis.call('TYPE', stream).ok ~= 'stream' then return 0 end
local groups = redis.call('XINFO', 'GROUPS', stream)
if #groups ~= 1 or field(groups[1], 'name') ~= 'g1' or field(groups[1], 'pending') ~= 0
        or field(groups[1], 'last-delivered-id') ~= field(redis.call('XINFO', 'STREAM', stream), 'last-generated-id') then
    return 0
end
return redis.call('DEL', block)
