package com.hmdp.service;

import com.hmdp.dto.Result;
import com.hmdp.entity.VoucherOrder;
import com.baomidou.mybatisplus.extension.service.IService;

/**
 * <p>
 *  服务类
 * </p>
 *
 * @author 虎哥
 * @since 2021-12-22
 */
public interface IVoucherOrderService extends IService<VoucherOrder> {
    /**
     * 秒杀优惠券
     * @param voucherId
     * @return
     */
    Result seckillVoucher(Long voucherId);

    /**
     * 创建优惠卷订单
     * @param voucherId
     * @return
     */
    Result createVoucherOrder(Long voucherId);

    /**
     * 订单落库（扣库存 + 保存订单），必须在事务中执行
     * @param orderId 订单id
     * @param userId 下单用户id
     * @param voucherId 优惠券id
     */
    void createOrderDb(Long orderId, Long userId, Long voucherId);
}
