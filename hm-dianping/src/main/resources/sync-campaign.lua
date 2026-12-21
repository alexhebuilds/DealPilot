-- 事件来自已提交的活动变更。此通知只表示 Redis 入口已同步。
local activity, stock, blocked = KEYS[1], KEYS[2], KEYS[3]
local id, version, state = ARGV[1], ARGV[2], ARGV[3]
local previous = redis.call('HGET', activity, 'version')
if previous and tonumber(previous) > tonumber(version) then return -1 end

local status = '2'
if state == 'PUBLISHED' then
    if redis.call('EXISTS', blocked) == 1 then return -2 end
    if ARGV[4] == '0' and previous ~= version then redis.call('SETNX', stock, ARGV[5]) end
    if not tonumber(redis.call('GET', stock)) then return -3 end
    status = '1'
elseif state ~= 'PAUSED' and state ~= 'ENDED' then
    return -4
end

if previous == version and redis.call('HGET', activity, 'state') == state then
    -- 同版本重投不能覆盖暂停操作已经关闭的入口。
    if redis.call('HGET', activity, 'status') ~= status then return -5 end
    return 0
end
redis.call('HSET', activity, 'version', version, 'state', state, 'status', status,
           'begin', ARGV[6], 'end', ARGV[7], 'pauseId', '')
redis.call('HDEL', activity, 'previousStatus')
redis.call('PUBLISH', 'hmdp:campaign:changed', id .. ':' .. version .. ':' .. state)
return 1
