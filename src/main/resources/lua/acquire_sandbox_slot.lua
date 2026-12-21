-- 原子抢占全局沙箱并发槽位（单一 Hash 结构：field = "<provider>:<leaseId>", value = expireAtEpochMs）
-- 每次抢占前顺手清理已过期死租约，防止进程异常退出导致配额永久泄漏。
local key = KEYS[1]
local prefix = ARGV[1] .. ':'
local field = ARGV[2]
local nowMs = tonumber(ARGV[3])
local expireAtMs = tonumber(ARGV[4])
local limit = tonumber(ARGV[5])
local ttlMs = tonumber(ARGV[6])

local entries = redis.call('HGETALL', key)
local active = 0
for i = 1, #entries, 2 do
    local k = entries[i]
    local v = tonumber(entries[i + 1]) or 0
    if v <= nowMs then
        redis.call('HDEL', key, k)
    elseif string.sub(k, 1, #prefix) == prefix then
        active = active + 1
    end
end

if active >= limit then
    return 0
end

redis.call('HSET', key, field, tostring(expireAtMs))
redis.call('PEXPIRE', key, ttlMs)
return 1
