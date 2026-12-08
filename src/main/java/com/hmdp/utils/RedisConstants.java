package com.hmdp.utils;

public class RedisConstants {
    // 登录验证码缓存key
    public static final String LOGIN_CODE_KEY = "login:code:";
    public static final Long LOGIN_CODE_TTL = 5L;

    // 登录用户缓存key
    public static final String LOGIN_USER_KEY = "login:token:";
    public static final Long LOGIN_USER_TTL = 36L;

    // 空值缓存key
    public static final Long CACHE_NULL_TTL = 2L;

    // 店铺缓存key
    public static final Long CACHE_SHOP_TTL = 30L;
    public static final String CACHE_SHOP_KEY = "cache:shop:";

    // 店铺类型缓存key
    public static final String CACHE_SHOP_TYPE_KEY = "cache:shop:type:";

    // 店铺库存锁key
    public static final String LOCK_SHOP_KEY = "lock:shop:";
    public static final Long LOCK_SHOP_TTL = 10L;

    // 秒杀相关库存key和订单key
    public static final String SECKILL_STOCK_KEY = "seckill:stock:";
    public static final String SECKILL_ORDER_KEY = "seckill:order:";

    // Redis Stream 消息队列
    public static final String STREAM_ORDER_QUEUE = "stream.orders";           // 订单消息队列名称
    public static final String STREAM_ORDER_GROUP = "g1";                      // 消费者组名称
    public static final String STREAM_ORDER_CONSUMER = "c1";                   // 消费者名称
    public static final int    STREAM_READ_BLOCK_MS = 2000;                    // 阻塞读取超时（毫秒）
    public static final long   STREAM_PENDING_EXPIRE_MS = 30000;

    // 博客点赞缓存key
    public static final String BLOG_LIKED_KEY = "blog:liked:";

    // 缓存登入用户的关注列表
    public static final String USER_FOLLOW_KEY = "user:follow:";

    // 新闻缓存key
    public static final String FEED_KEY = "feed:";

    // 店铺位置缓存key
    public static final String SHOP_GEO_KEY = "shop:geo:";

    // 用户签到缓存key
    public static final String USER_SIGN_KEY = "sign:";
}
