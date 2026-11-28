package com.hmdp.utils;

import cn.hutool.core.lang.func.Func;
import cn.hutool.core.util.BooleanUtil;
import cn.hutool.core.util.IdUtil;
import cn.hutool.core.util.StrUtil;
import cn.hutool.json.JSONObject;
import cn.hutool.json.JSONUtil;
import com.hmdp.entity.Shop;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import java.time.LocalDateTime;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import static com.baomidou.mybatisplus.extension.toolkit.Db.getById;
import static com.hmdp.utils.RedisConstants.*;

/**
 *  封装缓存穿透、击穿、互斥锁等通用逻辑
 */
@Component
@Slf4j
public class CacheClient {
    // 缓存刷新线程池
    @Resource(name = "cacheRefreshPool")
    private ExecutorService cacheRefreshPool;
    /**
     * 构造器注入StringRedisTemplate
     */
    private final StringRedisTemplate stringRedisTemplate;
    public CacheClient(StringRedisTemplate stringRedisTemplate) {
        this.stringRedisTemplate = stringRedisTemplate;
    }
    /**
     * 封装设置缓存数据，任意对象
     * @param key
     * @param value
     * @param ttl
     * @param timeUnit
     */
    public void set(String key, Object value, Long ttl, TimeUnit timeUnit) {
        stringRedisTemplate.opsForValue().set(key, JSONUtil.toJsonStr(value), ttl, timeUnit);
    }
    /**
     * 封装设置缓存数据，任意对象，逻辑过期时间
     * @param key
     * @param value
     * @param logicalTtl
     * @param timeUnit
     */
    public void setWithLogicalExpire(String key, Object value, Long logicalTtl, TimeUnit timeUnit) {
        RedisData redisData = new RedisData();
        redisData.setData(value);
        redisData.setExpireTime(LocalDateTime.now().plusSeconds(timeUnit.toSeconds(logicalTtl)));
        stringRedisTemplate.opsForValue().set(key, JSONUtil.toJsonStr(redisData));
    }
    /**
     * 封装缓存穿透问题
     * @param prefix
     * @param id
     * @param clazz
     * @param dbFallback
     * @param ttl
     * @param timeUnit
     * @param nullTtl
     * @param nullTimeUnit
     * @return
     * @param <R>
     * @param <ID>
     */
    public <R, ID> R getWithNullCache(String prefix, ID id, Class<R> clazz, Function<ID, R> dbFallback, Long ttl, TimeUnit timeUnit, Long nullTtl, TimeUnit nullTimeUnit) {
        // 入参简单校验
        if (prefix == null || id == null || dbFallback == null) {
            throw new IllegalArgumentException("参数不能为null");
        }
        // 定义缓存key
        String key = prefix + id;
        // 1.查看缓存是否有该商铺信息
        String json = stringRedisTemplate.opsForValue().get(key);
        // 2.如果缓存有，直接返回
        if(StrUtil.isNotBlank(json)){
            return JSONUtil.toBean(json, clazz);
        }
        // 走到这里说明json，要么为null，“”，“  ”，这三种情况，排除为空串的情况
        if(json != null){
            return null;
        }
        // 3.如果缓存没有，从数据库查询
        R data = dbFallback.apply(id);
        if(data == null){
            // 如果是id下面没有商铺也将其加入缓存中，防止大量的请求访问数据库，导致缓存穿透
            this.set(key, "", nullTtl, nullTimeUnit);
            return null;
        }
        // 4.如果数据库有，写入缓存，下次就可以直接返回了
        this.set(key, data, ttl, timeUnit);
        // 5.然后返回数据
        return data;
    }
    /**
     * 封装使用互斥锁解决缓存击穿问题
     * @param prefix
     * @param lockPrefix
     * @param id
     * @param clazz
     * @param dbFallback
     * @param ttl
     * @param timeUnit
     * @param nullTtl
     * @param nullTimeUnit
     * @param lockTtl
     * @param lockTimeUnit
     * @return
     * @param <R>
     * @param <ID>
     */
    public <R, ID> R getWithMutexLock(String prefix, String lockPrefix, ID id, Class<R> clazz, Function<ID, R> dbFallback, Long ttl, TimeUnit timeUnit, Long nullTtl, TimeUnit nullTimeUnit, Long lockTtl, TimeUnit lockTimeUnit) {

        String key = prefix + id;
        // ====================== 1. 第一次无锁查缓存（快速响应，大部分请求在这里返回） ======================
        String json = stringRedisTemplate.opsForValue().get(key);
        if(StrUtil.isNotBlank(json)){
            return JSONUtil.toBean(json, clazz);
        }
        if(json != null){ // 空值缓存（防穿透），直接返回null
            return null;
        }
        // ====================== 2. while自旋拿互斥锁（防击穿核心，不要使用递归，递归次数无限 → 直接 StackOverflowError！） ======================
        String lockKey = lockPrefix + id;
        String requestId = IdUtil.simpleUUID();
        while (!BooleanUtil.isTrue(
                stringRedisTemplate.opsForValue().setIfAbsent(lockKey, requestId, lockTtl, lockTimeUnit)
        )) {
            try {
                Thread.sleep(200);
            } catch (InterruptedException e) {
                // 线程被中断，抛出异常
                Thread.currentThread().interrupt();
                throw new RuntimeException("获取锁时线程被中断", e);
            }
        }
        // ====================== 3. 持锁期间的业务逻辑（try-finally保证锁释放） ======================
        try {
            // 🔑 双重检查：拿到锁后再查一次缓存（防止第一次查缓存和拿到锁之间的并发窗口漏洞）
            json = stringRedisTemplate.opsForValue().get(key);
            if (StrUtil.isNotBlank(json)){
                return JSONUtil.toBean(json, clazz);
            }
            // 🔑 空值缓存二次检查：如果缓存是空串（说明之前有线程查过DB，商铺不存在），直接返回null
            if(json != null){
                return null;
            }
            // 缓存还是空 → 查DB + 重建缓存/空值缓存
            R data = dbFallback.apply(id);
            if(data == null){
                this.set(key, "", nullTtl, nullTimeUnit);
                return null;
            }
            this.set(key, data, ttl, timeUnit);
            return data;
        } finally {
            // 🔑 必须释放锁！不管业务逻辑成功/失败/异常，都要执行, 但是只能释放当前线程的锁，所以需要判断是否是当前线程的锁
            if(StrUtil.equals(requestId, stringRedisTemplate.opsForValue().get(lockKey))){
                stringRedisTemplate.delete(lockKey);
            }
        }
    }

    /**
     * 封装使用逻辑过期时间解决缓存击穿问题
     * @param prefix
     * @param id
     * @param clazz
     * @return
     * @param <R>
     * @param <ID>
     */
    public <R, ID> R getWithLogicalExpire(String prefix, String lockPrefix, ID id, Class<R> clazz, Function<ID, R> dbFallback, Long logicalExpireTime, TimeUnit logicalExpireTimeUnit, Long lockTtl, TimeUnit lockTimeUnit) {
        // 校验参数
        if (prefix == null || id == null || dbFallback == null) {
            throw new IllegalArgumentException("参数不能为null");
        }
        // 定义缓存key
        String key = prefix + id;
        // 1.查看缓存是否有该商铺信息
        String json = stringRedisTemplate.opsForValue().get(key);
        // 2.如果没有直接返回null
        if(StrUtil.isBlank(json)){
            return null;
        }
        // 3. 解析缓存数据（移除不安全的 JSONObject 强转）
        RedisData redisData = JSONUtil.toBean(json, RedisData.class);
        LocalDateTime expireTime = redisData.getExpireTime();
        R data = JSONUtil.toBean(JSONUtil.toJsonStr(redisData.getData()), clazz);
        // 4. 如果没有过期直接返回
        if (expireTime.isAfter(LocalDateTime.now())) {
            return data;
        }
        // 5. 过期了 → 获取互斥锁
        String lockKey = lockPrefix + id;
        String requestId = IdUtil.simpleUUID();
        if (BooleanUtil.isTrue(
                stringRedisTemplate.opsForValue().setIfAbsent(lockKey, requestId, lockTtl, lockTimeUnit)
        )) {
            try {
                // DCL 双重检查
                String latestJson = stringRedisTemplate.opsForValue().get(key);
                if (StrUtil.isBlank(latestJson)) {
                    return null;
                }
                RedisData latestRedisData = JSONUtil.toBean(latestJson, RedisData.class);
                R latestData = JSONUtil.toBean(JSONUtil.toJsonStr(latestRedisData.getData()), clazz);
                if (latestRedisData.getExpireTime().isAfter(LocalDateTime.now())) {
                    return latestData;
                }
                // 缓存确实还过期 → 提交异步任务，锁由异步任务持有直到重建完成
                cacheRefreshPool.submit(() -> {
                    try {
                        R newData = dbFallback.apply(id);
                        if (newData != null) {
                            this.setWithLogicalExpire(key, newData, logicalExpireTime, logicalExpireTimeUnit);
                        } else {
                            log.warn("逻辑过期重建时数据库返回null, id={}", id);
                        }
                    } catch (Exception e) {
                        log.error("逻辑过期缓存重建失败, lockKey={}", lockKey, e);
                    } finally {
                        // 🔑 锁在这里释放！等缓存重建完才释放，防止并发重建
                        if (StrUtil.equals(requestId, stringRedisTemplate.opsForValue().get(lockKey))) {
                            stringRedisTemplate.delete(lockKey);
                        }
                    }
                });
            } catch (Exception e) {
                log.error("主线程获取锁后处理异常, lockKey={}", lockKey, e);
                // 主线程异常时兜底释放锁
                if (StrUtil.equals(requestId, stringRedisTemplate.opsForValue().get(lockKey))) {
                    stringRedisTemplate.delete(lockKey);
                }
            }
        }
        // 6. 拿不到锁 / 已提交异步任务 → 返回旧数据兜底
        return data;
    }
}