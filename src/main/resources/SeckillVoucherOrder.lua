-- KEYS 是我们从Java传过来的3个key
-- KEYS[1]：库存key
-- KEYS[2]：保存已下单用户集合key
-- KEYS[3]：stream队列名字
-- ARGV 是参数：userId、voucherId、orderId

local stockKey = KEYS[1]
local orderKey = KEYS[2]
local streamKey = KEYS[3]
local userId = ARGV[1]
local voucherId = ARGV[2]
local orderId = ARGV[3]

-- 取出库存
local stock = tonumber(redis.call('get', stockKey))
-- 如果库存不存在 或者 <=0，返回1：库存不足
if not stock or stock <= 0 then
    return 1
end

-- 判断这个用户是不是已经在下单集合里面，是就返回2：重复下单
if redis.call('sismember', orderKey, userId) == 1 then
    return 2
end

-- 走到这里说明校验通过
redis.call('decr', stockKey)    -- 库存-1
redis.call('sadd', orderKey, userId) -- 把用户加入集合，标记已经买过
-- xadd：往stream里面追加一条消息，消息内容：userId、voucherId、orderId
redis.call('xadd', streamKey, '*', 'userId', userId, 'voucherId', voucherId, 'id', orderId)

return 0 -- 返回0：全部成功