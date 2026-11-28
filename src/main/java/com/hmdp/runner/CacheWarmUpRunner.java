package com.hmdp.runner;

import com.hmdp.entity.Shop;
import com.hmdp.mapper.ShopMapper;
import com.hmdp.utils.CacheClient;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.CommandLineRunner;
import org.springframework.stereotype.Component;

import java.util.List;

import static com.hmdp.utils.RedisConstants.CACHE_SHOP_KEY;
import static com.hmdp.utils.RedisConstants.CACHE_SHOP_TTL;
import java.util.concurrent.TimeUnit;

@Slf4j
@Component
public class CacheWarmUpRunner implements CommandLineRunner {

    @Resource
    private ShopMapper shopMapper;
    @Resource
    private CacheClient cacheClient;

    @Override
    public void run(String... args) throws Exception {
        log.info("===== 开始商铺缓存预热 =====");
        List<Long> hotShopIds = List.of(1L, 2L, 3L, 4L, 5L, 6L, 7L, 8L, 9L, 10L, 11L, 12L, 13L, 14L);
        for (Long id : hotShopIds) {
            Shop shop = shopMapper.selectById(id);
            if (shop != null) {
                cacheClient.setWithLogicalExpire(CACHE_SHOP_KEY + id, shop, CACHE_SHOP_TTL, TimeUnit.MINUTES);
            }
        }
        log.info("===== 商铺缓存预热完成 =====");
    }

}