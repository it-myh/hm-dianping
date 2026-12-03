-- KEYS[1]：库存key seckill:stock:voucherId
-- KEYS[2]：已下单集合key seckill:order:voucherId
-- ARGV[1]：userId
local stockKey = KEYS[1]
local orderKey = KEYS[2]
local userId = ARGV[1]

-- 库存不足 返回 1
local stock = tonumber(redis.call('get', stockKey))
if not stock or stock <= 0 then
    return 1
end
-- 用户已经下单 返回 2
if redis.call('sismember', orderKey, userId) == 1 then
    return 2
end
-- 校验通过：扣库存 + 标记用户已下单
redis.call('decr', stockKey)
redis.call('sadd', orderKey, userId)
-- 成功 返回 0
return 0