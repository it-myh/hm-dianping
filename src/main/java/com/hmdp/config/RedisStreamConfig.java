package com.hmdp.config;

import com.hmdp.utils.RedisConstants;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.Resource;
import org.springframework.data.redis.connection.stream.ReadOffset;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
@Component
public class RedisStreamConfig {

    @Resource
    private StringRedisTemplate stringRedisTemplate;

    /**
     * 初始化Redis流消费组
     */
    @PostConstruct
    public void initStreamGroup() {
        try {
            // 创建消费组 g1，从stream第一条消息开始，“0”代表：从第一条消息开始消费
            stringRedisTemplate.opsForStream()
                    .createGroup(RedisConstants.STREAM_ORDER_QUEUE, ReadOffset.from("0"), RedisConstants.STREAM_ORDER_GROUP);
        } catch (Exception e) {
            // 消费组已存在直接忽略
        }
    }
}
