package com.hmdp.marketing;

import com.hmdp.dto.Result;
import com.hmdp.entity.Voucher;
import com.hmdp.service.IVoucherService;
import com.hmdp.utils.UserHolder;
import lombok.RequiredArgsConstructor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.data.redis.core.script.DefaultRedisScript;

import java.time.LocalDate;
import java.util.*;

@Service
@RequiredArgsConstructor
public class CampaignService {
    private final JdbcTemplate db;
    private final IVoucherService vouchers;
    private final StringRedisTemplate redis;
    private static final String ACCESS = "role IN ('OWNER','MANAGER','DEMO')";
    private static final String DETAIL =
            "SELECT v.id,v.shop_id AS shopId,v.title,v.rules,v.pay_value AS payValue,v.actual_value AS actualValue," +
            "s.stock,s.begin_time AS beginTime,s.end_time AS endTime,c.status,c.version," +
            "r.valid_from AS validFrom,r.valid_to AS validTo,r.min_spend AS minSpend,r.weekdays " +
            "FROM marketing_campaign c JOIN tb_voucher v ON v.id=c.voucher_id AND v.shop_id=c.shop_id " +
            "JOIN tb_seckill_voucher s ON s.voucher_id=v.id JOIN voucher_rule r ON r.voucher_id=v.id ";

    public boolean canManage(Long shop) {
        return shop != null && UserHolder.getUser() != null && db.queryForObject(
                "SELECT COUNT(*) FROM merchant_shop WHERE user_id=? AND shop_id=? AND " + ACCESS,
                Integer.class, UserHolder.getUser().getId(), shop) > 0;
    }

    public Result shops() {
        return Result.ok(db.queryForList("SELECT s.id,s.name FROM tb_shop s JOIN merchant_shop m ON m.shop_id=s.id " +
                "WHERE m.user_id=? AND " + ACCESS, UserHolder.getUser().getId()));
    }

    public Result list(Long shop) {
        if (!canManage(shop)) return Result.fail("无权管理该门店");
        List<Map<String,Object>> rows = db.queryForList(DETAIL + "WHERE c.shop_id=? ORDER BY v.id DESC", shop);
        Map<Long,Long> counts = new HashMap<>();
        db.query("SELECT o.voucher_id,COUNT(*) FROM tb_voucher_order o JOIN marketing_campaign c " +
                "ON c.voucher_id=o.voucher_id WHERE c.shop_id=? GROUP BY o.voucher_id",
                rs -> { counts.put(rs.getLong(1), rs.getLong(2)); }, shop);
        for (Map<String,Object> row : rows) {
            long id = ((Number) row.get("id")).longValue();
            row.put("issued", counts.getOrDefault(id, 0L));
            boolean blocked = Boolean.TRUE.equals(redis.hasKey("seckill:blocked:" + id));
            row.put("blocked",blocked);
            Map<Object,Object> activity = redis.opsForHash().entries("seckill:activity:" + id);
            row.put("synced", !"PUBLISHED".equals(row.get("status")) || (!blocked &&
                    "1".equals(activity.get("status")) && String.valueOf(row.get("version")).equals(activity.get("version"))));
        }
        return Result.ok(rows);
    }

    @Transactional
    public Result create(CampaignDraft d) {
        if (!canManage(d.shopId)) return Result.fail("无权管理该门店");
        if (!d.valid()) return Result.fail("请检查金额、库存、活动时间及用券日期");
        Voucher v = new Voucher();
        v.setShopId(d.shopId);
        v.setTitle(d.title.trim());
        v.setPayValue(d.payValue);
        v.setActualValue(d.actualValue);
        v.setRules(d.rules);
        v.setSubTitle("每人限领一张，不可叠加");
        v.setType(1);
        v.setStatus(2);
        if (!vouchers.save(v)) throw new IllegalStateException("创建活动失败");
        Long id = v.getId();
        db.update("INSERT INTO tb_seckill_voucher(voucher_id,stock,begin_time,end_time) VALUES(?,?,?,?)",
                id,d.stock,d.beginTime.withNano(0),d.endTime.withNano(0));
        db.update("INSERT INTO marketing_campaign(voucher_id,shop_id) VALUES(?,?)",id,d.shopId);
        db.update("INSERT INTO voucher_rule(voucher_id,valid_from,valid_to,weekdays,min_spend,rule_text) " +
                "VALUES(?,?,?,?,?,?)",id,d.validFrom,d.validTo,d.weekdays,d.minSpend,d.rules);
        return Result.ok(id);
    }

    // 唯一操作标记防止回滚覆盖并发发布、暂停或库存异常。
    private static final DefaultRedisScript<String> CLOSE = new DefaultRedisScript<>(
            "local old=redis.call('HGET',KEYS[1],'status'); " +
            "if old then redis.call('HSET',KEYS[1],'status','2','pauseId',ARGV[1],'previousStatus',old) end; return old",String.class);
    private static final DefaultRedisScript<Long> RESTORE = new DefaultRedisScript<>(
            "if redis.call('HGET',KEYS[1],'pauseId')==ARGV[1] and redis.call('EXISTS',KEYS[2])==0 then " +
            "redis.call('HSET',KEYS[1],'status',redis.call('HGET',KEYS[1],'previousStatus'));return redis.call('HDEL',KEYS[1],'pauseId','previousStatus') end;return 0",Long.class);

    private void closeGate(Long id) {
        String mark = UUID.randomUUID().toString();
        String key = "seckill:activity:" + id;
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public void afterCompletion(int status) {
                if (status == STATUS_ROLLED_BACK) {
                    redis.execute(RESTORE, Arrays.asList(key, "seckill:blocked:" + id), mark);
                }
            }
        });
        redis.execute(CLOSE, Collections.singletonList(key), mark);
    }

    @Transactional
    public Result change(Long id, int version, String target) {
        List<Map<String,Object>> rows = db.queryForList("SELECT c.shop_id,c.status,c.version,s.end_time>NOW() AS active " +
                "FROM marketing_campaign c JOIN tb_seckill_voucher s ON s.voucher_id=c.voucher_id " +
                "WHERE c.voucher_id=? FOR UPDATE",id);
        if (rows.isEmpty() || !canManage(((Number) rows.get(0).get("shop_id")).longValue()))
            return Result.fail("活动不存在或无权管理");
        Map<String,Object> row = rows.get(0);
        if (((Number) row.get("version")).intValue() != version) return Result.fail("活动已更新，请刷新");
        String old = (String) row.get("status");
        boolean publish = "PUBLISHED".equals(target);
        if ("ENDED".equals(old) || target.equals(old)
                || !(publish || "ENDED".equals(target) || ("PAUSED".equals(target) && "PUBLISHED".equals(old))))
            return Result.fail("不允许该状态切换");
        if (publish && "0".equals(row.get("active").toString())) return Result.fail("活动已过期");
        // 暂停先关闸，Redis 不可用则拒绝确认暂停。发布由提交后的事件打开。
        if (publish && Boolean.TRUE.equals(redis.hasKey("seckill:blocked:" + id))) {
            return Result.fail("库存异常，请先完成对账");
        }
        if (!publish) closeGate(id);
        db.update("UPDATE marketing_campaign SET status=?, version=version+1," +
                "published_at=IF(?='PUBLISHED',COALESCE(published_at,NOW()),published_at) WHERE voucher_id=?",
                target,target,id);
        db.update("UPDATE tb_voucher SET status=? WHERE id=?",2,id);
        db.update("INSERT INTO campaign_outbox(voucher_id,version) VALUES(?,?)",id,version+1);
        return Result.ok();
    }

    public List<Map<String,Object>> batch(List<Long> ids) {
        if (ids.isEmpty() || ids.size() > 50) throw new IllegalArgumentException("最多查询 50 家门店");
        String marks = String.join(",", Collections.nCopies(ids.size(), "?"));
        return db.queryForList(DETAIL + "WHERE c.shop_id IN (" + marks + ") AND c.status='PUBLISHED' " +
                "AND v.status=1 AND s.end_time>NOW() ORDER BY v.id DESC",ids.toArray());
    }

    public Result quote(Long id, long bill, LocalDate date) {
        if (bill <= 0 || bill > 100000000) return Result.fail("账单金额无效");
        List<Map<String,Object>> rows = db.queryForList(DETAIL +
                "WHERE v.id=? AND v.status=1 AND c.status='PUBLISHED' AND s.end_time>NOW() " +
                "AND ? BETWEEN r.valid_from AND r.valid_to AND ? >= DATE(s.begin_time) " +
                "AND LOCATE(?,r.weekdays)>0", id,date,date,String.valueOf(date.getDayOfWeek().getValue()));
        if (rows.isEmpty() || date.isBefore(LocalDate.now())) return Result.fail("活动不可用或日期不符合用券规则");
        Map<String,Object> row = rows.get(0);
        if (bill < ((Number) row.get("minSpend")).longValue()) return Result.fail("未达到最低消费");
        long pay = ((Number) row.get("payValue")).longValue();
        long balance = Math.max(0, bill - ((Number) row.get("actualValue")).longValue());
        Map<String,Long> cost = new LinkedHashMap<>();
        cost.put("pay",pay);
        cost.put("balance",balance);
        cost.put("total",pay + balance);
        cost.put("saving",bill - pay - balance);
        return Result.ok(cost);
    }
}
