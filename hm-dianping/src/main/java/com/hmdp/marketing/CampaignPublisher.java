package com.hmdp.marketing;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.Arrays;
import java.util.Map;

@Component
@Slf4j
@RequiredArgsConstructor
public class CampaignPublisher {
    private static final DefaultRedisScript<Long> SYNC = new DefaultRedisScript<>();
    static {
        SYNC.setLocation(new ClassPathResource("sync-campaign.lua"));
        SYNC.setResultType(Long.class);
    }
    private final JdbcTemplate db;
    private final StringRedisTemplate redis;
    private final TransactionTemplate tx;

    @Scheduled(fixedDelay = 5000)
    public void flush() {
        for (Long event : db.queryForList("SELECT event_id FROM campaign_outbox WHERE status='PENDING' " +
                "ORDER BY retry_count,event_id LIMIT 50",Long.class)) {
            try {
                tx.executeWithoutResult(ignored -> sync(event));
            } catch (RuntimeException e) {
                db.update("UPDATE campaign_outbox SET retry_count=retry_count+1 WHERE event_id=?",event);
                log.warn("活动同步待重试，事件 {}，异常类型 {}",event,e.getClass().getSimpleName());
            }
        }
    }

    private void sync(Long event) {
        Map<String,Object> e = db.queryForMap("SELECT * FROM campaign_outbox WHERE event_id=? FOR UPDATE",event);
        if (!"PENDING".equals(e.get("status"))) return;
        Object id = e.get("voucher_id");
        Map<String,Object> row = db.queryForMap("SELECT c.status,c.version,c.initialized,s.stock," +
                "UNIX_TIMESTAMP(s.begin_time) AS first_sec,UNIX_TIMESTAMP(s.end_time) AS last_sec " +
                "FROM marketing_campaign c JOIN tb_seckill_voucher s ON s.voucher_id=c.voucher_id " +
                "WHERE c.voucher_id=? FOR UPDATE",id);
        if (e.get("version").equals(row.get("version"))) {
            Long result = redis.execute(SYNC, Arrays.asList("seckill:activity:" + id,
                    "seckill:stock:" + id, "seckill:blocked:" + id),
                    id.toString(), row.get("version").toString(), row.get("status").toString(),
                    row.get("initialized").toString(), row.get("stock").toString(),
                    row.get("first_sec").toString(), row.get("last_sec").toString());
            if (result == null || result < 0) throw new IllegalStateException("活动同步失败，代码 " + result);
            if ("PUBLISHED".equals(row.get("status"))) {
                db.update("UPDATE marketing_campaign SET initialized=1 WHERE voucher_id=? AND initialized=0",id);
                db.update("UPDATE tb_voucher SET status=1 WHERE id=?",id);
            }
        }
        db.update("UPDATE campaign_outbox SET status='DONE' WHERE event_id=?",event);
    }
}
