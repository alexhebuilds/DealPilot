package com.hmdp.service.impl;

import com.hmdp.dto.UserDTO;
import com.hmdp.marketing.*;
import com.hmdp.service.IVoucherOrderService;
import com.hmdp.utils.UserHolder;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

@EnabledIfSystemProperty(named = "phase1.mysqlPort", matches = "[0-9]+")
@EnabledIfSystemProperty(named = "redis.exe", matches = ".+")
class CampaignIntegrationTest extends VoucherOrderIntegrationTest {
    @Override
    void verifyFlow(ConfigurableApplicationContext ctx, JdbcTemplate sql) {
        new ResourceDatabasePopulator(new ClassPathResource("db/phase2.sql"),
                new ClassPathResource("db/phase3.sql")).execute(sql.getDataSource());
        CampaignService service = ctx.getBean(CampaignService.class);
        CampaignPublisher publisher = ctx.getBean(CampaignPublisher.class);
        IVoucherOrderService orders = ctx.getBean(IVoucherOrderService.class);
        UserDTO user = new UserDTO();
        user.setId(42L);
        UserHolder.saveUser(user);
        CampaignDraft draft = new CampaignDraft();
        draft.shopId = 1L;
        draft.title = "双人餐";
        draft.rules = "仅限堂食";
        draft.payValue = 8000L;
        draft.actualValue = 10000L;
        draft.minSpend = 12000L;
        draft.stock = 2;
        draft.beginTime = LocalDateTime.now().minusMinutes(1);
        draft.endTime = LocalDateTime.now().plusHours(2);
        draft.validFrom = LocalDate.now();
        draft.validTo = LocalDate.now().plusDays(5);
        draft.weekdays = "" + LocalDate.now().getDayOfWeek().getValue();
        assertFalse(service.create(draft).getSuccess());
        sql.update("INSERT INTO merchant_shop(user_id,shop_id,role) VALUES (42,1,'OWNER')");
        Long id = (Long) service.create(draft).getData();
        assertFalse(orders.seckillVoucher(id).getSuccess());
        assertTrue(service.change(id, 1, "PUBLISHED").getSuccess());
        publisher.flush();
        assertFalse(service.change(id, 1, "PAUSED").getSuccess());
        assertEquals(1, service.batch(Collections.singletonList(1L)).size());
        Map<?, ?> cost = (Map<?, ?>) service.quote(id, 16800, LocalDate.now()).getData();
        assertEquals(14800L, cost.get("total"));
        assertEquals(2000L, cost.get("saving"));
        assertFalse(service.quote(id, 11999, LocalDate.now()).getSuccess());
        assertFalse(service.quote(id, 16800, LocalDate.now().plusDays(1)).getSuccess());
        assertTrue(orders.seckillVoucher(id).getSuccess());
        user.setId(43L);
        assertFalse(service.change(id, 2, "PAUSED").getSuccess());
        user.setId(42L);
        org.springframework.data.redis.core.StringRedisTemplate redis = ctx.getBean(org.springframework.data.redis.core.StringRedisTemplate.class);
        org.springframework.transaction.support.TransactionTemplate tx = ctx.getBean(org.springframework.transaction.support.TransactionTemplate.class);
        tx.executeWithoutResult(status -> {
            assertTrue(service.change(id, 2, "PAUSED").getSuccess());
            status.setRollbackOnly();
        });
        assertEquals("1", redis.opsForHash().get("seckill:activity:"+id,"status"));
        assertTrue(service.change(id, 2, "PAUSED").getSuccess());
        publisher.flush();
        String activityKey = "seckill:activity:" + id;
        assertEquals("3", redis.opsForHash().get(activityKey, "version"));
        assertEquals("PAUSED", redis.opsForHash().get(activityKey, "state"));
        sql.update("UPDATE campaign_outbox SET status='PENDING' WHERE voucher_id=? AND version=2", id);
        publisher.flush();
        assertEquals("2", redis.opsForHash().get(activityKey, "status"));
        assertEquals("3", redis.opsForHash().get(activityKey, "version"));
        assertTrue(service.batch(Collections.singletonList(1L)).isEmpty());
        assertFalse(service.quote(id, 16800, LocalDate.now()).getSuccess());
        redis.opsForValue().set("seckill:blocked:"+id,"NO_STOCK");
        List<?> activities = (List<?>) service.list(1L).getData();
        assertEquals(1, activities.size());
        Map<?,?> blocked = (Map<?,?>) activities.get(0);
        assertEquals(true, blocked.get("blocked"));
        assertEquals("NO_STOCK", blocked.get("blockReason"));
        assertEquals(redis.opsForValue().get("seckill:stock:"+id), blocked.get("redisStock"));
        assertFalse(service.recordStockReview(id, " ").getSuccess());
        assertTrue(service.recordStockReview(id, "核对后保留库存锁").getSuccess());
        List<?> reviews = (List<?>) service.stockReviews(id).getData();
        assertEquals(1, reviews.size());
        Map<?,?> review = (Map<?,?>) reviews.get(0);
        assertEquals(42L, ((Number) review.get("operatorId")).longValue());
        assertEquals("LOCK_RETAINED", review.get("result"));
        user.setId(43L);
        assertFalse(service.stockReviews(id).getSuccess());
        assertFalse(service.recordStockReview(id, "无权写入").getSuccess());
        assertFalse(service.unlockStock(id, "无权解锁").getSuccess());
        user.setId(42L);
        assertFalse(service.change(id, 3, "PUBLISHED").getSuccess());
        redis.opsForStream().createGroup("stream.orders",
                org.springframework.data.redis.connection.stream.ReadOffset.from("0"), "g1");
        new VoucherOrderConsumer(redis, orders).readBatch();
        assertEquals(1, sql.queryForObject("SELECT COUNT(*) FROM tb_voucher_order WHERE voucher_id=?", Integer.class, id));
        assertEquals(0L, redis.opsForStream().pending("stream.orders", "g1").getTotalPendingMessages());
        String stockKey = "seckill:stock:"+id;
        redis.opsForValue().set(stockKey,"999");
        assertFalse(service.unlockStock(id, "库存不一致").getSuccess());
        assertEquals("NO_STOCK", redis.opsForValue().get("seckill:blocked:"+id));
        redis.opsForValue().set(stockKey,"1");
        String buyerKey = "seckill:order:"+id;
        assertEquals(1L,redis.opsForSet().remove(buyerKey,"42"));
        redis.opsForSet().add(buyerKey,"43");
        assertFalse(service.unlockStock(id, "相同人数但购买人不符").getSuccess());
        assertEquals("NO_STOCK",redis.opsForValue().get("seckill:blocked:"+id));
        Map<?,?> mismatch = (Map<?,?>) ((List<?>) service.stockReviews(id).getData()).get(0);
        assertEquals("BUYER_MISMATCH",mismatch.get("result"));
        redis.opsForSet().remove(buyerKey,"43");
        redis.opsForSet().add(buyerKey,"42");
        assertTrue(service.unlockStock(id, "一致且队列已排空").getSuccess());
        assertFalse(redis.hasKey("seckill:blocked:"+id));
        assertTrue(service.batch(Collections.singletonList(1L)).isEmpty());
        Map<?,?> unlocked = (Map<?,?>) ((List<?>) service.stockReviews(id).getData()).get(0);
        assertEquals("UNLOCKED", unlocked.get("result"));
        assertTrue(service.change(id, 3, "PUBLISHED").getSuccess());
        publisher.flush();
        assertEquals("4", redis.opsForHash().get(activityKey, "version"));
        assertEquals("1", redis.opsForValue().get(stockKey));
        user.setId(43L);
        assertTrue(orders.seckillVoucher(id).getSuccess());
        user.setId(44L);
        assertFalse(orders.seckillVoucher(id).getSuccess());
        user.setId(42L);
        RedisMessageListenerContainer listener = new RedisMessageListenerContainer();
        listener.setConnectionFactory(redis.getConnectionFactory());
        LinkedBlockingQueue<String> events = new LinkedBlockingQueue<>();
        listener.addMessageListener((message, pattern) ->
                events.add(new String(message.getBody(), StandardCharsets.UTF_8)),
                new ChannelTopic("hmdp:campaign:changed"));
        listener.afterPropertiesSet();
        listener.start();
        try {
            assertTrue(service.change(id, 4, "ENDED").getSuccess());
            publisher.flush();
            assertEquals(id + ":5:ENDED", events.poll(3, TimeUnit.SECONDS));
            sql.update("UPDATE campaign_outbox SET status='PENDING' WHERE voucher_id=?", id);
            publisher.flush();
            assertNull(events.poll(200, TimeUnit.MILLISECONDS));
            assertEquals("ENDED", redis.opsForHash().get(activityKey, "state"));
            assertEquals("2", redis.opsForHash().get(activityKey, "status"));
            assertEquals("0", redis.opsForValue().get(stockKey));
        } catch (Exception failure) {
            throw new AssertionError(failure);
        } finally {
            try {
                listener.destroy();
            } catch (Exception failure) {
                throw new AssertionError(failure);
            }
        }
        assertFalse(service.change(id, 5, "PUBLISHED").getSuccess());
    }
}
