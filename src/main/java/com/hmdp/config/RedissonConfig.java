package com.hmdp.config;

import lombok.extern.slf4j.Slf4j;
import org.redisson.Redisson;
import org.redisson.api.RedissonClient;
import org.redisson.config.Config;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Slf4j
@Configuration
public class RedissonConfig {
    @Bean
    public RedissonClient redissonClient() {
        Config config = new Config();
        config.useSingleServer()
                .setAddress("redis://localhost:6379")
                .setPassword("123456")
                .setDatabase(0);
                // 连接池最小空闲连接数，一直维持这么多空闲连接，避免频繁创建连接
                //.setConnectionMinimumIdleSize(5)
                // 连接池最大连接数，超过这个数的连接会被阻塞
                //.setConnectionPoolSize(10)
                // 命令等待超时：发送命令后最多等待多久拿结果（毫秒）
                //.setTimeout(3000)
                // 连接超时：连接到Redis服务器的超时时间（毫秒）
                //.setConnectTimeout(10000)
                // 重试间隔：重试之间的间隔时间（毫秒）
                //.setRetryInterval(1000)
                // 重试次数：重试的次数
                //setRetryAttempts(3);
        return Redisson.create(config);
    }
}
