package com.hmdp.service;

import com.baomidou.mybatisplus.extension.service.IService;
import com.hmdp.dto.Result;
import com.hmdp.entity.VoucherOrder;

public interface IVoucherOrderService extends IService<VoucherOrder> {
    enum Outcome { SUCCESS, NO_STOCK, DUPLICATE }

    Result seckillVoucher(Long voucherId);
    Result orderStatus(Long orderId);
    Outcome createVoucherOrder(VoucherOrder order);
}
