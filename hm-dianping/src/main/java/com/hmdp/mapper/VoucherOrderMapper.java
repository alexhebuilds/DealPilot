package com.hmdp.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.hmdp.entity.VoucherOrder;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/**
 * <p>
 *  Mapper 接口
 * </p>
 *
 * @author 虎哥
 * @since 2021-12-22
 */
public interface VoucherOrderMapper extends BaseMapper<VoucherOrder> {
    @Select("SELECT stock FROM tb_seckill_voucher WHERE voucher_id = #{voucher} FOR UPDATE")
    Integer lockStock(@Param("voucher") Long voucher);

    @Select("SELECT id FROM tb_voucher_order WHERE user_id = #{user} AND voucher_id = #{voucher} LIMIT 1")
    Long findPurchase(@Param("user") Long user, @Param("voucher") Long voucher);
}
