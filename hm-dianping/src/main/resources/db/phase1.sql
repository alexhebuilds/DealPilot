-- 先单独执行查询。若有结果，停止迁移并人工核对，禁止自动删除历史订单。
SELECT user_id, voucher_id, COUNT(*) AS order_count
FROM tb_voucher_order GROUP BY user_id, voucher_id HAVING COUNT(*) > 1;

-- 无重复且确认未创建同等索引后，在停写窗口执行一次
ALTER TABLE tb_voucher_order ADD UNIQUE KEY uk_user_voucher (user_id, voucher_id);
