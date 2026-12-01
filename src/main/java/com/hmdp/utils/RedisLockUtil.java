package com.hmdp.utils;

import cn.hutool.core.lang.UUID;
import jakarta.annotation.Resource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;
import java.util.Collections;
import java.util.concurrent.TimeUnit;

@Component
public class RedisLockUtil {
    @Resource
    private StringRedisTemplate stringRedisTemplate;
    // 加载lua脚本
    private static final DefaultRedisScript<Long> UNLOCK_SCRIPT;
    // 类一旦加载，就加载lua脚本，先于其他方法执行
    static {
        // new 一个DefaultRedisScript对象，用于加载lua脚本
        UNLOCK_SCRIPT = new DefaultRedisScript<>();
        // 设置lua脚本的位置，这里是类路径下的unlock.lua文件
        UNLOCK_SCRIPT.setLocation(new ClassPathResource("unlock.lua"));
        // 设置结果类型，这里是Long类型,1表示释放锁成功,0表示释放锁失败
        UNLOCK_SCRIPT.setResultType(Long.class);
    }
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
        stringRedisTemplate.execute(UNLOCK_SCRIPT, Collections.singletonList(lockKey), uuid);
    }
}
