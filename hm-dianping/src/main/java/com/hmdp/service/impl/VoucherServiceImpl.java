package com.hmdp.service.impl;

import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.hmdp.dto.Result;
import com.hmdp.entity.SeckillVoucher;
import com.hmdp.entity.Voucher;
import com.hmdp.mapper.VoucherMapper;
import com.hmdp.service.ISeckillVoucherService;
import com.hmdp.service.IVoucherService;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.Map;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import javax.annotation.Resource;
import java.util.List;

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
public class VoucherServiceImpl extends ServiceImpl<VoucherMapper, Voucher> implements IVoucherService {

    @Resource
    private ISeckillVoucherService seckillVoucherService;
    @Resource
    private StringRedisTemplate stringRedisTemplate;

    @Override
    public Result queryVoucherOfShop(Long shopId) {
        // 查询优惠券信息
        List<Voucher> vouchers = getBaseMapper().queryVoucherOfShop(shopId);
        // 返回结果
        return Result.ok(vouchers);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void addSeckillVoucher(Voucher voucher) {
        // 保存优惠券
        if (voucher.getStock() == null || voucher.getStock() < 0 || voucher.getBeginTime() == null
                || voucher.getEndTime() == null || !voucher.getBeginTime().isBefore(voucher.getEndTime())) {
            throw new IllegalArgumentException("秒杀库存或时间无效");
        }
        if (voucher.getStatus() == null) voucher.setStatus(1);
        if (!save(voucher)) throw new IllegalStateException("保存券失败");
        // 保存秒杀信息
        SeckillVoucher seckillVoucher = new SeckillVoucher();
        seckillVoucher.setVoucherId(voucher.getId());
        seckillVoucher.setStock(voucher.getStock());
        seckillVoucher.setBeginTime(voucher.getBeginTime());
        seckillVoucher.setEndTime(voucher.getEndTime());
        if (!seckillVoucherService.save(seckillVoucher)) throw new IllegalStateException("保存秒杀信息失败");
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                String id = voucher.getId().toString();
                ZoneId zone = ZoneId.systemDefault();
                Map<String, String> meta = new HashMap<>();
                meta.put("status", voucher.getStatus().toString());
                meta.put("begin", String.valueOf(voucher.getBeginTime().atZone(zone).toEpochSecond()));
                meta.put("end", String.valueOf(voucher.getEndTime().atZone(zone).toEpochSecond()));
                stringRedisTemplate.opsForValue().setIfAbsent(SECKILL_STOCK_KEY + id, voucher.getStock().toString());
                stringRedisTemplate.opsForHash().putAll("seckill:activity:" + id, meta);
            }
        });
    }
}
