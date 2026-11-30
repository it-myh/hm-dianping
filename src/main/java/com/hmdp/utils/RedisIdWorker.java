package com.hmdp.utils;

import jakarta.annotation.Resource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.stereotype.Component;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;

/**
 * Redis分布式ID生成器
 * 组成：时间戳 + 当日自增序列号
 * 优点：简单、不用配置机器ID、天然支持按日分key，防止自增key过大
 */
@Component
public class RedisIdWorker {

    /**
     * 起始基准时间：2020-01-01 00:00:00 UTC，用来压缩时间戳长度
     */
    private static final long BEGIN_TIMESTAMP = 1577836800L;
    /**
     * 序列号占用位数 12位，最大值 2^12 = 4095
     */
    private static final int COUNT_BITS = 12;

    @Resource
    private StringRedisTemplate stringRedisTemplate;

    /**
     * 获取下一个分布式ID
     * @param keyPrefix 业务前缀，比如 shop、order
     * @return 全局唯一Long类型ID
     */
    public long nextId(String keyPrefix) {
        // 1. 计算时间戳
        LocalDateTime now = LocalDateTime.now();
        long nowSecond = now.toEpochSecond(ZoneOffset.UTC);
        long timestamp = nowSecond - BEGIN_TIMESTAMP;

        // 2. 按日期拼接redis key，每天一个key，避免单个key自增无限变大
        String date = now.format(DateTimeFormatter.ofPattern("yyyy:MM:dd"));
        String redisKey = "icr:" + keyPrefix + ":" + date;

        // 3. redis自增
        ValueOperations<String, String> ops = stringRedisTemplate.opsForValue();
        Long seq = ops.increment(redisKey);
        // 4. 位运算拼接ID：时间戳左移12位，低12位放序列号
        return timestamp << COUNT_BITS | seq;
    }
}
