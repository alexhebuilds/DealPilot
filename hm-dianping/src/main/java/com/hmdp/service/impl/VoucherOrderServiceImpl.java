package com.hmdp.service.impl;

import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.hmdp.dto.Result;
import com.hmdp.entity.SeckillVoucher;
import com.hmdp.entity.VoucherOrder;
import com.hmdp.event.OrderEventOutbox;
import com.hmdp.mapper.VoucherOrderMapper;
import com.hmdp.service.ISeckillVoucherService;
import com.hmdp.service.IVoucherOrderService;
import com.hmdp.utils.RedisIdWorker;
import com.hmdp.utils.UserHolder;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import javax.annotation.Resource;
import java.time.Instant;
import java.util.Collections;
import java.util.Map;

@Service
public class VoucherOrderServiceImpl extends ServiceImpl<VoucherOrderMapper, VoucherOrder>
        implements IVoucherOrderService {
    @Resource
    private ISeckillVoucherService seckillVoucherService;
    @Resource
    private RedisIdWorker redisIdWorker;
    @Resource
    private StringRedisTemplate stringRedisTemplate;
    @Autowired
    private ObjectProvider<OrderEventOutbox> orderEventOutbox;

    private static final DefaultRedisScript<Long> ADMIT = new DefaultRedisScript<>();
    static {
        ADMIT.setLocation(new ClassPathResource("seckill.lua"));
        ADMIT.setResultType(Long.class);
    }

    @Override
    public Result seckillVoucher(Long voucherId) {
        String user = UserHolder.getUser().getId().toString();
        String id = String.valueOf(redisIdWorker.nextId("order"));
        Long code = stringRedisTemplate.execute(ADMIT, Collections.emptyList(),
                voucherId.toString(), user, id, String.valueOf(Instant.now().getEpochSecond()));
        if (code == null) return Result.fail("受理结果未知，请稍后查单");
        switch (code.intValue()) {
            case 0: return Result.ok(id);
            case 1: return Result.fail("库存不足");
            case 2: return Result.fail("禁止重复下单");
            case 4: return Result.fail("秒杀尚未开始");
            case 5: return Result.fail("秒杀已经结束");
            default: return Result.fail("活动暂不可用");
        }
    }

    @Override
    public Result orderStatus(Long orderId) {
        Long user = UserHolder.getUser().getId();
        VoucherOrder order = baseMapper.selectById(orderId);
        if (order != null) {
            return user.equals(order.getUserId()) ? Result.ok("SUCCESS") : Result.fail("订单不可查询");
        }
        Map<Object, Object> receipt = stringRedisTemplate.opsForHash().entries("seckill:receipt:" + orderId);
        if (!user.toString().equals(receipt.get("user"))) return Result.fail("订单不可查询");
        if ("FAILED".equals(receipt.get("state"))) return Result.ok("FAILED");
        if ("1".equals(receipt.get("review"))) return Result.ok("REVIEW_REQUIRED");
        return Result.ok("PROCESSING");
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public Outcome createVoucherOrder(VoucherOrder order) {
        // 先锁定库存行，避免提交后重放在最后一张券上被误判为缺货
        baseMapper.lockStock(order.getVoucherId());
        VoucherOrder existing = baseMapper.selectById(order.getId());
        if (existing != null) {
            if (!order.getUserId().equals(existing.getUserId())
                    || !order.getVoucherId().equals(existing.getVoucherId())) {
                throw new IllegalStateException("订单号冲突，需核对");
            }
            return Outcome.SUCCESS;
        }
        if (baseMapper.findPurchase(order.getUserId(), order.getVoucherId()) != null) {
            return Outcome.DUPLICATE;
        }
        boolean deducted = seckillVoucherService.update(new LambdaUpdateWrapper<SeckillVoucher>()
                .eq(SeckillVoucher::getVoucherId, order.getVoucherId())
                .gt(SeckillVoucher::getStock, 0).setSql("stock=stock-1"));
        if (!deducted) return Outcome.NO_STOCK;
        if (!save(order)) throw new IllegalStateException("订单保存失败");
        OrderEventOutbox outbox = orderEventOutbox.getIfAvailable();
        if (outbox != null) outbox.enqueueOrderCreated(order);
        return Outcome.SUCCESS;
    }
}
