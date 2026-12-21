package com.hmdp.controller;


import com.hmdp.dto.Result;
import com.hmdp.marketing.CampaignService;
import com.hmdp.utils.UserHolder;
import com.hmdp.entity.Voucher;
import com.hmdp.service.IVoucherService;
import org.springframework.web.bind.annotation.*;

import javax.annotation.Resource;

/**
 * <p>
 *  前端控制器
 * </p>
 *
 * @author 虎哥
 * @since 2021-12-22
 */
@RestController
@RequestMapping("/voucher")
public class VoucherController {

    @Resource
    private IVoucherService voucherService;
    @Resource
    private CampaignService campaigns;

    private boolean permitted(Voucher voucher) {
        return UserHolder.getUser() != null && voucher.getId() == null && campaigns.canManage(voucher.getShopId());
    }

    /**
     * 新增普通券
     * @param voucher 优惠券信息
     * @return 优惠券id
     */
    @PostMapping
    public Result addVoucher(@RequestBody Voucher voucher) {
        if (!permitted(voucher)) return Result.fail("无权发券");
        voucher.setType(0);
        voucherService.save(voucher);
        return Result.ok(voucher.getId());
    }

    // 保留旧路径以提示旧客户端，秒杀券统一通过营销活动发布。
    @PostMapping("/seckill")
    public Result addSeckillVoucher(@RequestBody Voucher voucher) {
        return Result.fail("旧发券入口已停用，请在商户工作台创建并发布秒杀活动");
    }

    /**
     * 查询店铺的优惠券列表
     * @param shopId 店铺id
     * @return 优惠券列表
     */
    @GetMapping("/list/{shopId}")
    public Result queryVoucherOfShop(@PathVariable("shopId") Long shopId) {
       return voucherService.queryVoucherOfShop(shopId);
    }
}
