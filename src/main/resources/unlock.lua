-- 比较当前线程标识是否与锁中的线程标识相同
if (redis.call("get", KEYS[1]) == ARGV[1]) then
    -- 相同，释放锁
    return redis.call("del", KEYS[1])
end
-- 不同，继续执行后续操作
return 0