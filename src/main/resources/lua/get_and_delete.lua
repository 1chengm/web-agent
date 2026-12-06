-- 原子读取并删除单个字符串键（用于一次性绑定码、OAuth state 消费）
local val = redis.call('GET', KEYS[1])
if val then
    redis.call('DEL', KEYS[1])
end
return val
