package com.hmdp.service.impl;

import cn.hutool.core.util.StrUtil;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.hmdp.dto.Result;
import com.hmdp.entity.Shop;
import com.hmdp.mapper.ShopMapper;
import com.hmdp.service.IShopService;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.hmdp.utils.CacheClient;
import com.hmdp.utils.SystemConstants;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.geo.Distance;
import org.springframework.data.geo.GeoResult;
import org.springframework.data.geo.GeoResults;
import org.springframework.data.geo.Point;
import org.springframework.data.redis.connection.RedisGeoCommands;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.domain.geo.GeoReference;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;
import java.util.concurrent.TimeUnit;

import static com.hmdp.utils.RedisConstants.*;

@Service
public class ShopServiceImpl extends ServiceImpl<ShopMapper, Shop> implements IShopService {

    @Autowired
    private StringRedisTemplate stringRedisTemplate;
    @Autowired
    private CacheClient cacheClient;

    @Override
    public Result queryById(Long id) {
        Shop shop = cacheClient.getWithLogicalExpire(
                CACHE_SHOP_KEY, LOCK_SHOP_KEY, id, Shop.class, this::getById,
                CACHE_SHOP_TTL, TimeUnit.MINUTES, LOCK_SHOP_TTL, TimeUnit.SECONDS
        );
        if (shop == null) {
            return Result.fail("商铺不存在!");
        }
        return Result.ok(shop);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public Result updateByShop(Shop shop) {
        Long id = shop.getId();
        if (id == null) {
            return Result.fail("商铺id不能为空");
        }
        updateById(shop);
        stringRedisTemplate.delete(CACHE_SHOP_KEY + id);
        return Result.ok();
    }

    /**
     * 根据类型查询商铺信息
     * @param typeId 商铺类型
     * @param current 当前页
     * @param x x坐标
     * @param y y坐标
     * @return
     */
    @Override
    public Result queryShopByType(Integer typeId, Integer current, Double x, Double y) {
        // 1. 判断是否需要按距离筛选：前端没传坐标就走普通分页
        if (x == null || y == null) {
            // 1.1. 不需要按距离排序，直接用 MySQL 按 type_id 物理分页
            Page<Shop> shopPage = query().eq("type_id", typeId).page(new Page<>(current, SystemConstants.DEFAULT_PAGE_SIZE));
            return Result.ok(shopPage.getRecords());
        }
        // 2. 需要按距离筛选：计算本页的边界
        //    from 是本页第一条记录在结果集中的下标（从 0 开始），end 是最后一条的下标 + 1
        //    例：current=1 → from=0, end=5；current=2 → from=5, end=10
        int from = (current - 1) * SystemConstants.DEFAULT_PAGE_SIZE;
        int end = current * SystemConstants.DEFAULT_PAGE_SIZE;
        // 3. 拼出该类型商铺的 GEO key：每种类型一个 GEO 集合，member 是商铺 id
        String key = SHOP_GEO_KEY + typeId;
        // 4. 以用户坐标为中心，搜索半径 5km 内的商铺，并让 Redis 返回距离
        //    注意：Redis GEO 的 search 不支持分页偏移，只能 limit(n) 取前 n 条，
        //    所以这里先取前 end 条，再在内存中 skip(from) 截出本页数据
        GeoResults<RedisGeoCommands.GeoLocation<String>> geoResults = stringRedisTemplate.opsForGeo().search(
                key,
                GeoReference.fromCoordinate(x, y),
                new Distance(5000),
                RedisGeoCommands.GeoSearchCommandArgs.newGeoSearchArgs().includeDistance().limit(end)
        );
        // 4.1. Redis 没有任何结果，直接返回空列表
        if(geoResults == null){
            return Result.ok(Collections.emptyList());
        }
        // 5. 取出结果集，内容已按距离由近到远排好序
        List<GeoResult<RedisGeoCommands.GeoLocation<String>>> geoResultsList = geoResults.getContent();
        // 5.1. 列表下标范围是 [0, size-1]，本页要从下标 from 开始取，必须满足 size > from
        //     提前拦截还能避免 ids 为空时拼出 IN () / ORDER BY FIELD(id, ) 这种非法 SQL
        if (geoResultsList.size() <= from) {
            return Result.ok(Collections.emptyList());
        }
        // 6. 跳过前 from 条，遍历本页商铺，收集 id 和各自到用户的距离
        List<Long> ids = new ArrayList<>(geoResultsList.size());
        Map<Long, Double> distances = new HashMap<>(geoResultsList.size());
        geoResultsList.stream().skip(from).forEach(geoResult -> {
            // member 中存的就是商铺 id
            Long shopId = Long.valueOf(geoResult.getContent().getName());
            ids.add(shopId);
            // 只有 includeDistance() 开启后才有距离，getValue() 默认单位为米
            Double distance = geoResult.getDistance().getValue();
            distances.put(shopId, distance);
        });
        // 7. 按 id 批量查商铺详情；ORDER BY FIELD 让结果顺序与 Redis 的距离排序保持一致
        String idsStr = StrUtil.join(",", ids);
        List<Shop> shops = query().in("id", ids).last("ORDER BY FIELD(id, " + idsStr + ")").list();
        // 8. 把距离回填到每个商铺对象上，前端才能拿到 distance
        for (Shop shop : shops) {
            shop.setDistance(distances.get(shop.getId()));
        }
        // 9. 返回带距离的商铺列表
        return Result.ok(shops);
    }
}