-- 校验锁持有者令牌一致后再原子删除（防止误删他人持有的锁）
if redis.call('get', KEYS[1]) == ARGV[1] then
    return redis.call('del', KEYS[1])
else
    return 0
end
