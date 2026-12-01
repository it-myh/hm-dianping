package com.hmdp.utils;

import cn.hutool.core.lang.UUID;
import jakarta.annotation.Resource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;
import java.util.Collections;
import java.util.concurrent.TimeUnit;

@Component
public class RedisLockUtil {

    @Resource
    private StringRedisTemplate stringRedisTemplate;

    // 释放锁Lua脚本
    private static final String UNLOCK_SCRIPT =
            "if redis.call('get',KEYS[1]) == ARGV[1] then " +
                    "    return redis.call('del',KEYS[1]) " +
                    "else " +
                    "    return 0 " +
                    "end";

    private static final DefaultRedisScript<Long> SCRIPT = new DefaultRedisScript<>(UNLOCK_SCRIPT, Long.class);

    /**
     * 尝试获取锁
     * @param lockKey 锁key
     * @param expireTime 过期时长
     * @param unit 时间单位
     * @return 成功返回uuid（用于释放锁），失败返回null
     */
    public String tryLock(String lockKey, long expireTime, TimeUnit unit) {
        String uuid = UUID.randomUUID().toString(true);// true 表示不包含横杠
        Boolean ok = stringRedisTemplate.opsForValue()
                .setIfAbsent(lockKey, uuid, expireTime, unit);
        if (Boolean.TRUE.equals(ok)) {
            return uuid;
        }
        return null;
    }

    /**
     * 释放锁
     * @param lockKey 锁key
     * @param uuid 加锁返回的唯一标识
     */
    public void unlock(String lockKey, String uuid) {
        stringRedisTemplate.execute(SCRIPT, Collections.singletonList(lockKey), uuid);
    }
}
