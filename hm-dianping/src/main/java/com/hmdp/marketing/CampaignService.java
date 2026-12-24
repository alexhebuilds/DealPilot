package com.hmdp.marketing;

import com.hmdp.dto.Result;
import com.hmdp.entity.Voucher;
import com.hmdp.service.IVoucherService;
import com.hmdp.utils.UserHolder;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.connection.ReturnType;
import java.nio.charset.StandardCharsets;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;

import java.time.LocalDate;
import java.sql.Statement;
import java.util.*;

@Service
@RequiredArgsConstructor
public class CampaignService {
    private final TransactionTemplate tx;
    private static final DefaultRedisScript<Long> UNLOCK_STOCK = new DefaultRedisScript<>();
    static {
        UNLOCK_STOCK.setLocation(new ClassPathResource("unlock-stock.lua"));
        UNLOCK_STOCK.setResultType(Long.class);
    }
    private final JdbcTemplate db;
    private final IVoucherService vouchers;
    private final StringRedisTemplate redis;
    @Autowired(required = false)
    private CampaignRuleCache ruleCache;
    private static final String ACCESS = "role IN ('OWNER','MANAGER','DEMO')";
    private static final String BASE_FIELDS = "SELECT v.id,v.shop_id AS shopId,v.title,";
    private static final String LIVE_FIELDS =
            "v.pay_value AS payValue,v.actual_value AS actualValue," +
            "s.stock,s.begin_time AS beginTime,s.end_time AS endTime,c.status,c.version," +
            "r.valid_from AS validFrom,r.valid_to AS validTo,r.min_spend AS minSpend,r.weekdays " +
            "FROM marketing_campaign c JOIN tb_voucher v ON v.id=c.voucher_id AND v.shop_id=c.shop_id " +
            "JOIN tb_seckill_voucher s ON s.voucher_id=v.id JOIN voucher_rule r ON r.voucher_id=v.id ";
    private static final String DETAIL = BASE_FIELDS + "v.rules," + LIVE_FIELDS;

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
            String blockReason = redis.opsForValue().get("seckill:blocked:" + id);
            boolean blocked = blockReason != null;
            row.put("blocked",blocked);
            if (blocked) {
                row.put("blockReason", "NO_STOCK".equals(blockReason) ? "NO_STOCK" : "REVIEW_REQUIRED");
                row.put("redisStock", redis.opsForValue().get("seckill:stock:" + id));
            }
            Map<Object,Object> activity = redis.opsForHash().entries("seckill:activity:" + id);
            row.put("synced", !"PUBLISHED".equals(row.get("status")) || (!blocked &&
                    "1".equals(activity.get("status")) && String.valueOf(row.get("version")).equals(activity.get("version"))));
        }
        return Result.ok(rows);
    }

    public Result stockReviews(long id) {
        if (!canReviewStock(id)) return Result.fail("无权管理该活动");
        return Result.ok(db.queryForList("SELECT id,operator_id AS operatorId,notes,db_stock AS dbStock," +
                "redis_stock AS redisStock,result,created_at AS createdAt FROM campaign_stock_review " +
                "WHERE voucher_id=? ORDER BY id DESC LIMIT 20", id));
    }

    public Result recordStockReview(long id, String notes) {
        if (!canReviewStock(id)) return Result.fail("无权管理该活动");
        if (notes == null || notes.trim().isEmpty() || notes.trim().length() > 500) {
            return Result.fail("核对说明须为 1 至 500 字");
        }
        if (!Boolean.TRUE.equals(redis.hasKey("seckill:blocked:" + id))) {
            return Result.fail("活动当前没有待核对的库存锁");
        }
        Integer stock = db.queryForObject("SELECT stock FROM tb_seckill_voucher WHERE voucher_id=?", Integer.class, id);
        db.update("INSERT INTO campaign_stock_review " +
                        "(voucher_id,operator_id,notes,db_stock,redis_stock,result) VALUES (?,?,?,?,?,?)",
                id, UserHolder.getUser().getId(), notes.trim(), stock,
                redis.opsForValue().get("seckill:stock:" + id), "LOCK_RETAINED");
        return Result.ok();
    }

    private boolean canReviewStock(long id) {
        List<Long> shops = db.queryForList("SELECT shop_id FROM marketing_campaign WHERE voucher_id=?", Long.class, id);
        return !shops.isEmpty() && canManage(shops.get(0));
    }

    public Result unlockStock(long id, String notes) {
        if (!canReviewStock(id)) return Result.fail("无权管理该活动");
        if (notes == null || notes.trim().isEmpty() || notes.trim().length() > 500) {
            return Result.fail("请填写 1 至 500 字的库存及订单核对说明");
        }
        long operator = UserHolder.getUser().getId();
        KeyHolder audit = new GeneratedKeyHolder();
        db.update(connection -> {
            java.sql.PreparedStatement statement = connection.prepareStatement(
                    "INSERT INTO campaign_stock_review(voucher_id,operator_id,notes,db_stock,result) " +
                    "SELECT s.voucher_id,?,?,s.stock,'UNLOCK_REQUESTED' FROM tb_seckill_voucher s WHERE s.voucher_id=?",
                    Statement.RETURN_GENERATED_KEYS);
            statement.setLong(1, operator);
            statement.setString(2, notes.trim());
            statement.setLong(3, id);
            return statement;
        }, audit);
        long auditId = Objects.requireNonNull(audit.getKey()).longValue();
        return tx.execute(status -> {
            List<Map<String,Object>> rows = db.queryForList(
                    "SELECT c.shop_id,c.status,s.stock FROM marketing_campaign c " +
                    "JOIN tb_seckill_voucher s ON s.voucher_id=c.voucher_id WHERE c.voucher_id=? FOR UPDATE", id);
            if (rows.isEmpty() || !canManage(((Number) rows.get(0).get("shop_id")).longValue())) {
                db.update("UPDATE campaign_stock_review SET result='UNLOCK_DENIED' WHERE id=?", auditId);
                return Result.fail("无权管理该活动");
            }
            Map<String,Object> row = rows.get(0);
            String stock = row.get("stock").toString();
            String redisStock = redis.opsForValue().get("seckill:stock:" + id);
            String result = "UNLOCK_DENIED";
            if ("PAUSED".equals(row.get("status")) && stock.equals(redisStock)) {
                result = verifyBuyersAndUnlock(id,stock);
            }
            db.update("UPDATE campaign_stock_review SET result=?,db_stock=?,redis_stock=? WHERE id=?",
                    result, Integer.valueOf(stock), redisStock, auditId);
            if ("BUYER_MISMATCH".equals(result)) return Result.fail("领券人和限购记录不一致，已保留库存锁");
            if ("REVIEW_CHANGED".equals(result)) return Result.fail("核对期间记录已变更，请重新核对");
            return "UNLOCKED".equals(result) ? Result.ok() : Result.fail("解锁条件未满足，请核对暂停状态、库存、限购记录和订单队列");
        });
    }

    private static final byte[] CHECK_BUYERS = ("for i=1,#ARGV do " +
            "if redis.call('SISMEMBER',KEYS[1],ARGV[i]) == 0 then return 0 end end return 1")
            .getBytes(StandardCharsets.UTF_8);

    // The caller holds the same stock row lock as createVoucherOrder. WATCH keeps
    // batched membership checks valid until the existing atomic unlock script runs.
    private String verifyBuyersAndUnlock(long id, String stock) {
        byte[] buyers = ("seckill:order:" + id).getBytes(StandardCharsets.UTF_8);
        byte[] block = ("seckill:blocked:" + id).getBytes(StandardCharsets.UTF_8);
        return redis.execute((RedisCallback<String>) connection -> {
            connection.watch(buyers, block);
            boolean watching = true;
            try {
                long orders = Objects.requireNonNull(db.queryForObject(
                        "SELECT COUNT(*) FROM tb_voucher_order WHERE voucher_id=?", Long.class, id));
                if (!Long.valueOf(orders).equals(connection.sCard(buyers))) return "BUYER_MISMATCH";
                long last = -1, checked = 0;
                while (checked < orders) {
                    List<Long> page = db.queryForList("SELECT user_id FROM tb_voucher_order " +
                            "WHERE voucher_id=? AND user_id>? ORDER BY user_id LIMIT 512", Long.class, id, last);
                    if (page.isEmpty()) return "BUYER_MISMATCH";
                    byte[][] args = new byte[page.size()+1][];
                    args[0] = buyers;
                    for (int i=0; i<page.size(); i++) {
                        long user = page.get(i);
                        if (user <= last) return "BUYER_MISMATCH";
                        args[i+1] = Long.toString(user).getBytes(StandardCharsets.UTF_8);
                        last = user;
                    }
                    Long matched = connection.eval(CHECK_BUYERS, ReturnType.INTEGER, 1, args);
                    if (!Long.valueOf(1).equals(matched)) return "BUYER_MISMATCH";
                    checked += page.size();
                }
                connection.multi();
                watching = false;
                try {
                    connection.eval(UNLOCK_STOCK.getScriptAsString().getBytes(StandardCharsets.UTF_8),
                            ReturnType.INTEGER, 0, Long.toString(id).getBytes(StandardCharsets.UTF_8),
                            stock.getBytes(StandardCharsets.UTF_8), Long.toString(orders).getBytes(StandardCharsets.UTF_8));
                } catch (RuntimeException failure) {
                    connection.discard();
                    throw failure;
                }
                List<Object> replies = connection.exec();
                if (replies == null || replies.isEmpty()) return "REVIEW_CHANGED";
                return Long.valueOf(1).equals(replies.get(0)) ? "UNLOCKED" : "UNLOCK_DENIED";
            } finally {
                if (watching) connection.unwatch();
            }
        });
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

    @Transactional(readOnly = true, isolation = org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
    public List<Map<String,Object>> batch(List<Long> ids) {
        if (ids.isEmpty() || ids.size() > 50) throw new IllegalArgumentException("最多查询 50 家门店");
        String marks = String.join(",", Collections.nCopies(ids.size(), "?"));
        String filter = "WHERE c.shop_id IN (" + marks + ") AND c.status='PUBLISHED' " +
                "AND v.status=1 AND s.end_time>NOW() ORDER BY v.id DESC";
        if (ruleCache == null) return db.queryForList(DETAIL + filter, ids.toArray());
        List<Map<String,Object>> rows = db.queryForList(BASE_FIELDS + LIVE_FIELDS + filter, ids.toArray());
        Map<Long,Map<String,Object>> missing = new HashMap<>();
        for (Map<String,Object> row : rows) {
            long id = ((Number) row.get("id")).longValue();
            String rules = ruleCache.get(((Number) row.get("shopId")).longValue(), id,
                    ((Number) row.get("version")).intValue());
            row.put("rules", rules);
            if (rules == null) missing.put(id, row);
        }
        if (!missing.isEmpty()) {
            String slots = String.join(",", Collections.nCopies(missing.size(), "?"));
            db.query("SELECT id,rules FROM tb_voucher WHERE id IN (" + slots + ")", rs -> {
                long id = rs.getLong(1);
                String rules = rs.getString(2);
                Map<String,Object> row = missing.get(id);
                row.put("rules", rules);
                ruleCache.put(((Number) row.get("shopId")).longValue(), id,
                        ((Number) row.get("version")).intValue(), rules);
            }, missing.keySet().toArray());
        }
        return rows;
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
