package com.hmdp.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.hmdp.dto.Result;
import com.hmdp.entity.SeckillVoucher;
import com.hmdp.entity.VoucherOrder;
import com.hmdp.mapper.VoucherOrderMapper;
import com.hmdp.service.ISeckillVoucherService;
import com.hmdp.service.IVoucherOrderService;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.hmdp.utils.*;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.springframework.aop.framework.AopContext;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Lazy;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.RedisSystemException;
import org.springframework.data.redis.connection.stream.*;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

import static com.hmdp.utils.RedisConstants.SECKILL_ORDER_KEY;
import static com.hmdp.utils.RedisConstants.SECKILL_STOCK_KEY;

/**
 * <p>
 *  服务实现类
 * </p>
 *
 * @author 虎哥
 * @since 2021-12-22
 */
@Service
@Slf4j
public class VoucherOrderServiceImpl extends ServiceImpl<VoucherOrderMapper, VoucherOrder> implements IVoucherOrderService {
    @Autowired
    private ISeckillVoucherService seckillVoucherService;
    @Autowired
    private RedisIdWorker redisIdWorker;
    @Autowired
    private StringRedisTemplate stringRedisTemplate;
    // 自注入代理对象：调用 createOrderDb 必须走代理，@Transactional 才会生效
    // @Lazy 延迟解析，避免自注入造成的循环依赖问题
    @Autowired
    @Lazy
    private IVoucherOrderService self;
    /*@Autowired
    private RedisLockUtil redisLockUtil;*/
    /*@Autowired
    private RedissonClient redissonClient;*/
    // 加载lua脚本
    private static final DefaultRedisScript<Long> SECKILL_SCRIPT;
    // 类一旦加载，就加载lua脚本，先于其他方法执行
    static {
        // new 一个DefaultRedisScript对象，用于加载lua脚本
        SECKILL_SCRIPT = new DefaultRedisScript<>();
        // 设置lua脚本的位置，这里是类路径下的SeckillVoucherOrder.lua文件
        SECKILL_SCRIPT.setLocation(new ClassPathResource("SeckillVoucherOrder.lua"));
        // 设置结果类型，这里是Long类型,
        // 0表示该用户有抢购资格，1表示该库存不足，2表示用户已抢购过
        SECKILL_SCRIPT.setResultType(Long.class);
    }
    // 优雅关闭标志：@PreDestroy 时置为 false，循环检测到后退出
    private volatile boolean running = true;
    // pending-list 消息最大重试次数，超过后 ACK 丢弃并告警，避免毒消息一直占着队首阻塞消费
    private static final int MAX_PENDING_RETRY = 3;
    // pending-list 重试失败后的等待时间（毫秒），避免空转刷日志
    private static final long PENDING_RETRY_SLEEP_MS = 500;
    // pending-list 消息的重试次数，key 为消息id，ACK 成功后移除，避免内存堆积
    private final Map<String, Integer> pendingRetryCount = new ConcurrentHashMap<>();

    /**
     * 后台消费线程：XREADGROUP 消费 Stream，数据库落库 + XACK
     * 每轮循环先重试 pending-list（上次消费失败未 ACK 的消息），再消费新消息
     */
    @PostConstruct
    public void streamConsumer() {
        new Thread(() -> {
            while (running) {
                try {
                    // 1. 先处理 pending-list，把上次消费失败、没 ACK 的消息重试掉，避免消息丢失
                    handlePendingList();

                    // 2. 再读取新消息，">" 只返回还没投递给本消费组的消息
                    List<MapRecord<String, Object, Object>> records = stringRedisTemplate.opsForStream().read(
                            Consumer.from(RedisConstants.STREAM_ORDER_GROUP, RedisConstants.STREAM_ORDER_CONSUMER),
                            StreamReadOptions.empty()
                                    .count(1)
                                    .block(Duration.ofMillis(RedisConstants.STREAM_READ_BLOCK_MS)),
                            StreamOffset.create(RedisConstants.STREAM_ORDER_QUEUE, ReadOffset.lastConsumed())
                    );
                    if (records == null || records.isEmpty()) {
                        continue;
                    }

                    // 消费失败时不会 ACK，消息留在 pending-list，由下一轮的 handlePendingList 重试
                    handleRecord(records.get(0));

                } catch (RuntimeException e) {
                    if (isConnectionClosed(e)) {
                        if (!running) {
                            log.info("应用正在关闭，Stream 消费者线程退出");
                        } else {
                            log.info("Redis 连接已关闭，Stream 消费者线程退出");
                        }
                        break;
                    }

                    log.error("stream消费异常，消息留在pending等待重试", e);
                    sleep(500);
                }
            }
            log.info("Stream 消费者线程已完全退出");
        }, "stream-order-consumer").start();
    }

    /**
     * 处理 pending-list：用具体的 ID（"0"）读取本消费者已投递但未 ACK 的消息
     * 注意：这里不能加 block()，pending-list 为空时要立即返回，否则会卡住新消息的消费
     */
    private void handlePendingList() {
        List<MapRecord<String, Object, Object>> records = stringRedisTemplate.opsForStream().read(
                Consumer.from(RedisConstants.STREAM_ORDER_GROUP, RedisConstants.STREAM_ORDER_CONSUMER),
                StreamReadOptions.empty().count(1),
                StreamOffset.create(RedisConstants.STREAM_ORDER_QUEUE, ReadOffset.from("0"))
        );
        if (records == null || records.isEmpty()) {
            return;
        }

        MapRecord<String, Object, Object> record = records.get(0);
        String recordId = record.getId().getValue();
        int retryCount = pendingRetryCount.merge(recordId, 1, Integer::sum);

        // 重试次数用尽：直接 ACK 掉这条消息，否则它会一直排在 pending-list 队首，后面的消息永远读不到
        if (retryCount > MAX_PENDING_RETRY) {
            log.error("pending消息重试超过{}次，放弃并ACK，需要人工补偿，recordId:{}, value:{}",
                    MAX_PENDING_RETRY, recordId, record.getValue());
            ackRecord(record.getId());
            pendingRetryCount.remove(recordId);
            return;
        }

        log.warn("开始第{}次重试pending消息，recordId:{}", retryCount, recordId);
        try {
            handleRecord(record);
            pendingRetryCount.remove(recordId);
        } catch (RuntimeException e) {
            // 连接不可用直接抛出去，让外层循环退出
            if (isConnectionClosed(e)) {
                throw e;
            }
            // 重试失败：不 ACK，消息继续留在 pending-list，等待下一轮重试
            log.error("pending消息第{}次重试失败，仍留在pending-list，recordId:{}", retryCount, recordId, e);
            sleep(PENDING_RETRY_SLEEP_MS);
        }
    }

    /**
     * 处理单条消息：解析 -> 数据库落库 -> XACK
     * createOrderDb 内部有"订单已存在则跳过"的兜底，所以重复消费不会重复下单
     */
    private void handleRecord(MapRecord<String, Object, Object> record) {
        Map<Object, Object> value = record.getValue();
        Long orderId   = Long.parseLong(value.get("id").toString());
        Long voucherId = Long.parseLong(value.get("voucherId").toString());
        Long userId    = Long.parseLong(value.get("userId").toString());

        // 必须通过代理对象调用，@Transactional 才会生效；直接 this.createOrderDb() 不走事务
        self.createOrderDb(orderId, userId, voucherId);

        // 事务提交成功后再 ACK，保证“落库成功”与“消息确认”顺序一致
        ackRecord(record.getId());
    }

    /**
     * 确认消息：XACK，从 pending-list 中移除
     */
    private void ackRecord(RecordId recordId) {
        stringRedisTemplate.opsForStream()
                .acknowledge(RedisConstants.STREAM_ORDER_QUEUE, RedisConstants.STREAM_ORDER_GROUP, recordId);
    }

    /**
     * 判断异常是否为 Redis 连接不可用（连接不可用时消费线程直接退出）
     */
    private static boolean isConnectionClosed(Throwable e) {
        String msg = String.valueOf(e.getMessage());
        return e instanceof IllegalStateException
                || e instanceof RedisSystemException
                || e instanceof RedisConnectionFailureException
                || msg.contains("Connection closed")
                || msg.contains("was destroyed")
                || msg.contains("Connection failure")
                || msg.contains("Unable to connect");
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException ignored) {
        }
    }

    @PreDestroy
    public void shutdownConsumer() {
        log.info("Spring 容器即将关闭，通知 Stream 消费者线程退出...");
        running = false;
        try { Thread.sleep(1000); } catch (InterruptedException ignored) {}
    }
    // 开启异步线程，用于处理订单信息
    // 阻塞队列，保存待落库订单任务
    // private final BlockingQueue<VoucherOrder> orderTaskQueue = new LinkedBlockingQueue<>(1024 * 1024);
    /*@Resource(name = "seckillOrderPool")
    private ExecutorService seckillOrderPool;*/
    // 类初始化的时候启动一个后台线程，专门异步落库
    /*@PostConstruct
    public void startConsumeThread() {
        new Thread(() -> {
            while (true) {
                try {
                    // 队列为空就阻塞等待
                    VoucherOrder order = orderTaskQueue.take();
                    // 真正写数据库
                    save(order);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
        }, "seckill-order-consumer").start();
    }*/
    /**
     * 使用的是synchronized锁，实现一人一单核心逻辑(缺点就是锁在字符串常量池中，会占用内存空间，不能主动释放)
     * @param voucherId
     * @return
     */
    /*@Override
    public Result seckillVoucher(Long voucherId) {
        // 1. 获取秒杀优惠券
        SeckillVoucher seckillVoucher = seckillVoucherService.getById(voucherId);
        // 2. 获取秒杀的有效时间，然后判断是否在有效时间内
        LocalDateTime now = LocalDateTime.now();
        if (now.isBefore(seckillVoucher.getBeginTime()) || now.isAfter(seckillVoucher.getEndTime())) {
            return Result.fail("秒杀优惠券已过期");
        }
        // 3. 判断库存是否充足
        if (seckillVoucher.getStock() <= 0) {
            return Result.fail("秒杀优惠券库存不足");
        }
        // 5. 加锁，一人只能抢购一次
        Long userId = UserHolder.getUser().getId();
        synchronized (userId.toString().intern()) {
            // 6. 创建IVoucherOrderService的代理对象，才能实现事务管理
            IVoucherOrderService proxy = (IVoucherOrderService) AopContext.currentProxy();
            return proxy.createVoucherOrder(voucherId);
        }
    }*/

    /**
     * 使用ConcurrentHashMap + ReentrantLock实现一人一单核心逻辑（可以控制超时时间，然后可以移除该用户对应的锁，避免内存堆积）
     * @param voucherId
     * @return
     */
    /*@Override
    public Result seckillVoucher(Long voucherId) {
        // 1. 获取秒杀优惠券
        SeckillVoucher seckillVoucher = seckillVoucherService.getById(voucherId);
        // 2. 获取秒杀的有效时间，然后判断是否在有效时间内
        LocalDateTime now = LocalDateTime.now();
        if (now.isBefore(seckillVoucher.getBeginTime()) || now.isAfter(seckillVoucher.getEndTime())) {
            return Result.fail("秒杀优惠券已过期");
        }
        // 3. 判断库存是否充足
        if (seckillVoucher.getStock() <= 0) {
            return Result.fail("秒杀优惠券库存不足");
        }
        // 5. 加锁，一人只能抢购一次
        Long userId = UserHolder.getUser().getId();
        ReentrantLock userLock = UserLockManager.getLock(userId);
        boolean acquire = false;
        try {
            // 尝试获取锁，超时300ms返回false，说明有其他线程正在抢购
            // 如果获取成功，说明当前线程是第一个抢购的，继续执行后续操作
            acquire = userLock.tryLock(300, TimeUnit.MILLISECONDS);
            if (!acquire) {
                return Result.fail("抢购繁忙，请稍后重试");
            }
            // ✅ 必须用代理对象调用，@Transactional 才会生效！！
            IVoucherOrderService proxy = (IVoucherOrderService) AopContext.currentProxy();
            return proxy.createVoucherOrder(voucherId);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Result.fail("请求中断，请重试");
        } finally {
            // 6. 释放锁
            if (acquire) {
                userLock.unlock();
            }
            // 7. 将用户对应的锁从Map中删除，避免内存堆积
            UserLockManager.removeLock(userId);
        }
    }*/

    /**
     * 使用Redis分布式锁实现一人一单核心逻辑
     * @param voucherId
     * @return
     */
    /*@Override
    public Result seckillVoucher(Long voucherId) {
        // 1. 获取秒杀优惠券
        SeckillVoucher seckillVoucher = seckillVoucherService.getById(voucherId);
        // 2. 获取秒杀的有效时间，然后判断是否在有效时间内
        LocalDateTime now = LocalDateTime.now();
        if (now.isBefore(seckillVoucher.getBeginTime()) || now.isAfter(seckillVoucher.getEndTime())) {
            return Result.fail("秒杀优惠券已过期");
        }
        // 3. 判断库存是否充足
        if (seckillVoucher.getStock() <= 0) {
            return Result.fail("秒杀优惠券库存不足");
        }

        // 5. 设置Redis分布式锁，一人只能抢购一次
        Long userId = UserHolder.getUser().getId();
        // 5.1 设置锁的key
        String lock = "lock:voucher:" + userId + ":" + voucherId;
        // 5.2 设置默认没有线程拿到锁，uuid就是线程的唯一标识
        String uuid = null;
        try {
            // 尝试获取锁，超时300ms返回false，说明有其他线程正在抢购
            // 如果获取成功，说明当前线程是第一个抢购的，继续执行后续操作
            uuid = redisLockUtil.tryLock(lock, 300, TimeUnit.MILLISECONDS);
            if (uuid == null) {
                return Result.fail("抢购繁忙，请稍后重试");
            }
            // ✅ 必须用代理对象调用，@Transactional 才会生效！！
            IVoucherOrderService proxy = (IVoucherOrderService) AopContext.currentProxy();
            return proxy.createVoucherOrder(voucherId);
        } finally {
            // 6. 释放锁
            if(uuid != null){
                redisLockUtil.unlock(lock, uuid);
            }
            // 6. 这里实现了lua脚本的释放锁逻辑，就不用再手动释放锁了
            redisLockUtil.unlock(lock, uuid);
        }
    }*/

    /**
     * 使用Redisson实现一人一单核心逻辑
     * @param voucherId
     * @return
     */
    /*@Override
    public Result seckillVoucher(Long voucherId) {
        // 1. 获取秒杀优惠券
        SeckillVoucher seckillVoucher = seckillVoucherService.getById(voucherId);
        // 2. 获取秒杀的有效时间，然后判断是否在有效时间内
        LocalDateTime now = LocalDateTime.now();
        if (now.isBefore(seckillVoucher.getBeginTime()) || now.isAfter(seckillVoucher.getEndTime())) {
            return Result.fail("秒杀优惠券已过期");
        }
        // 3. 判断库存是否充足
        if (seckillVoucher.getStock() <= 0) {
            return Result.fail("秒杀优惠券库存不足");
        }
        // 5. 设置Redisson分布式锁，一人只能抢购一次
        Long userId = UserHolder.getUser().getId();
        // 5.1 设置锁的key,设置锁
        String lockKey = "lock:voucher:" + userId + ":" + voucherId;
        RLock lock = redissonClient.getLock(lockKey);
        boolean acquire = false;
        try {
            // 自带回旋锁，在300ms内会自动重试获取锁，然后自带看门狗，业务没有执行完成，会自动续期锁的时间
            acquire = lock.tryLock(300, TimeUnit.MILLISECONDS);
            if (!acquire) {
                return Result.fail("抢购繁忙，请稍后重试");
            }
            // ✅ 必须用代理对象调用，@Transactional 才会生效！！
            IVoucherOrderService proxy = (IVoucherOrderService) AopContext.currentProxy();
            return proxy.createVoucherOrder(voucherId);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Result.fail("请求中断，请重试");
        } finally {
            // 6. 释放锁
            if (acquire) {
                lock.unlock();
            }
        }
    }*/

    /**
     * 使用lua脚本实现秒杀资格校验和扣库存
     * 然后将订单信息丢入Java自带的BlockingQueue队列，等待异步处理，后续业务逻辑继续执行
     * @param voucherId
     * @return
     */
    /*@Override
    public Result seckillVoucher(Long voucherId) {
        // 1. 定义库存key和下单集合key,以及用户id
        String stockKey = SECKILL_STOCK_KEY + voucherId;
        String orderKey = SECKILL_ORDER_KEY + voucherId;
        Long userId = UserHolder.getUser().getId();

        // 2. 使用lua脚本实现秒杀资格校验和扣库存
        Long result = stringRedisTemplate.execute(SECKILL_SCRIPT, List.of(stockKey, orderKey), userId.toString());
        int code = result.intValue();
        // 3. 判断result的结果1，2直接返回错误信息，0返回成功
        // 3.1 result==1,返回错误信息，库存不足
        if (code == 1) {
            return Result.fail("秒杀优惠券库存不足");
        }
        // 3.2 result==2,返回错误信息，用户已购买过该优惠券
        if (code == 2) {
            return Result.fail("不能重复抢购，一人一单");
        }

        // 4. 说明用户抢购成功逻辑执行完成，设置订单信息
        VoucherOrder voucherOrder = new VoucherOrder();
        // 设置订单id
        long id = redisIdWorker.nextId("order");
        voucherOrder.setId(id);
        // 设置购买的代金券id
        voucherOrder.setVoucherId(voucherId);
        // 设置下单用户id
        voucherOrder.setUserId(userId);

        // 5. 将订单信息丢入队列，等待异步处理，后续业务逻辑继续执行
        /*boolean success = orderTaskQueue.offer(voucherOrder);
        if(!success){
            return Result.fail("业务繁忙，请稍后重试");
        }
        seckillOrderPool.execute(() -> {
            try {
                save(voucherOrder);
                log.info("秒杀订单创建成功，订单id：{}", id);
            } catch (Exception e) {
                // 异常记录日志，后续可以做补偿、消息重试等操作
                log.error("秒杀订单创建失败，订单id：{}", id, e);
            }
        });

        // 6. 直接返回订单id
        return Result.ok(id);
    }*/

    /**
     * 秒杀入口：Lua 校验 + 推送到 Redis Stream
     */
    @Override
    public Result seckillVoucher(Long voucherId) {
        // 拼三个key
        String stockKey = RedisConstants.SECKILL_STOCK_KEY + voucherId;
        String orderKey = RedisConstants.SECKILL_ORDER_KEY + voucherId;
        String streamKey = RedisConstants.STREAM_ORDER_QUEUE;

        // 获取当前登录用户id
        Long userId = UserHolder.getUser().getId();
        // 生成全局唯一订单id（RedisIdWorker，雪花id）
        long orderId = redisIdWorker.nextId("order");

        // 把key和参数传给lua脚本执行
        List<String> keys = List.of(stockKey, orderKey, streamKey);
        Long res = stringRedisTemplate.execute(
                SECKILL_SCRIPT,
                keys,
                userId.toString(),
                voucherId.toString(),
                String.valueOf(orderId)
        );

        int code = res.intValue();
        if (code == 1) {
            return Result.fail("秒杀优惠券库存不足");
        }
        if (code == 2) {
            return Result.fail("不能重复抢购，一人一单");
        }
        // lua执行成功，消息已经进stream，直接返回，不用等数据库
        return Result.ok("抢购提交成功，正在处理订单，订单号：" + orderId);
    }

    @Transactional(rollbackFor = Exception.class)
    public void createOrderDb(Long orderId, Long userId, Long voucherId) {
        // 数据库兜底：防止 Redis 和 DB 不一致
        VoucherOrder exist = getOne(new LambdaQueryWrapper<VoucherOrder>()
                .eq(VoucherOrder::getUserId, userId)
                .eq(VoucherOrder::getVoucherId, voucherId));
        if (exist != null) {
            log.warn("订单已经存在，跳过落库 userId:{},voucherId:{}", userId, voucherId);
            return;
        }
        // 数据库层面扣库存，加库存大于0判断，兜底防超卖
        boolean deduct = seckillVoucherService.update()
                .setSql("stock = stock - 1")
                .eq("voucher_id", voucherId)
                .gt("stock", 0)
                .update();
        if (!deduct) {
            throw new RuntimeException("数据库库存不足，订单回滚");
        }
        VoucherOrder order = new VoucherOrder();
        order.setId(orderId);
        order.setUserId(userId);
        order.setVoucherId(voucherId);
        save(order);
        log.info("订单落库成功 orderId:{}", orderId);
    }



    @Transactional(rollbackFor = Exception.class)
    public Result createVoucherOrder(Long voucherId) {
        // 7. 判断该用户是否已经下过该优惠券订单（一人一单核心逻辑）（也可以使用count>0判断）
        // 7.1. 从数据库中查询该用户是否已购买过该优惠券
        VoucherOrder voucherOrder = getOne(new LambdaQueryWrapper<VoucherOrder>()
                .eq(VoucherOrder::getUserId, UserHolder.getUser().getId())
                .eq(VoucherOrder::getVoucherId, voucherId));
        // 7.2. 如果查询到订单，说明用户购买过该优惠券，返回失败
        if (voucherOrder != null) {
            return Result.fail("已购买过该优惠券!");
        }
        // 8. 减少库存
        boolean success = seckillVoucherService.update().setSql("stock = stock - 1").eq("voucher_id", voucherId).gt("stock", 0).update();
        if (!success) {
            return Result.fail("秒杀优惠券库存不足");
        }
        // 9. 保存订单
        VoucherOrder newVoucherOrder = new VoucherOrder();
        // 设置订单id
        long id = redisIdWorker.nextId("order");
        newVoucherOrder.setId(id);
        // 设置购买的代金券id
        newVoucherOrder.setVoucherId(voucherId);
        // 设置下单用户id
        Long userId = UserHolder.getUser().getId();
        newVoucherOrder.setUserId(userId);
        // 10. 插入用户抢购到的优惠劵订单
        save(newVoucherOrder);
        // 11. 返回订单id
        return Result.ok(id);
    }
}