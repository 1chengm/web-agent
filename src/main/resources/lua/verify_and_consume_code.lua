-- 原子校验邮箱验证码哈希并计数/消费：
-- 返回值：1=校验成功已消费；-1=验证码不存在或已过期；-2=错误次数达上限已作废；0=验证码不匹配
local stored = redis.call('HGET', KEYS[1], 'codeHash')
if not stored then
    return -1
end
if stored == ARGV[1] then
    redis.call('DEL', KEYS[1])
    return 1
end
local attempts = redis.call('HINCRBY', KEYS[1], 'attempts', 1)
if attempts >= tonumber(ARGV[2]) then
    redis.call('DEL', KEYS[1])
    return -2
end
return 0
