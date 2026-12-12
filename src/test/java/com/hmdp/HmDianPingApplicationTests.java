package com.hmdp;

import com.hmdp.entity.Shop;
import com.hmdp.service.IShopService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.geo.Point;
import org.springframework.data.redis.connection.RedisGeoCommands;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static com.hmdp.utils.RedisConstants.SHOP_GEO_KEY;

@SpringBootTest
class HmDianPingApplicationTests {
    @Autowired
    private StringRedisTemplate stringRedisTemplate;
    @Autowired
    private IShopService shopService;

    @Test
    void testGeo() {
        // 1.查询所有店铺
        List<Shop> list = shopService.list();
        // 2.将店铺按类型分组
        Map<Long, List<Shop>> shopMap = list.stream().collect(Collectors.groupingBy(Shop::getTypeId));
        // 3.将店铺的位置存入Redis中
        for (Map.Entry<Long, List<Shop>> entry : shopMap.entrySet()) {
            // 3.1 创建一个列表用于存放GeoLocation对象
            List<RedisGeoCommands.GeoLocation<String>> geoLocations = new ArrayList<>();
            // 3.2 得到店铺类型id,作为Redis的key的一部分标志
            Long typeId = entry.getKey();
            String key = SHOP_GEO_KEY + typeId;
            // 3.3 得到店铺列表
            List<Shop> shopList = entry.getValue();
            // 3.4 遍历店铺列表，创建GeoLocation对象并添加到列表中
            for (Shop shop : shopList) {
                // 创建GeoLocation对象
                RedisGeoCommands.GeoLocation<String> geoLocation = new RedisGeoCommands.GeoLocation<>(shop.getId().toString(), new Point(shop.getX(), shop.getY()));
                // 添加到列表中
                geoLocations.add(geoLocation);
            }
            // 3.5 将一个类型的店铺位置一次性添加到Redis中，减少IO操作
            stringRedisTemplate.opsForGeo().add(key, geoLocations);
        }
    }

}
