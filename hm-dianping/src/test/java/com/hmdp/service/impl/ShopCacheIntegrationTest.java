package com.hmdp.service.impl;

import com.hmdp.entity.Shop;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;

import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

@EnabledIfSystemProperty(named = "phase1.mysqlPort", matches = "[0-9]+")
@EnabledIfSystemProperty(named = "redis.exe", matches = ".+")
class ShopCacheIntegrationTest {
    @Test void preferencesSurviveRestartAndStayScoped(@TempDir Path dir) throws Exception {
        VoucherOrderIntegrationTest.isolated(dir,(ctx,sql)->{
            StringRedisTemplate redis=ctx.getBean(StringRedisTemplate.class);
            com.hmdp.dto.UserDTO user=new com.hmdp.dto.UserDTO();
            user.setId(31L);
            com.hmdp.utils.UserHolder.saveUser(user);
            try {
                String token=java.util.UUID.randomUUID().toString();
                java.util.UUID session=java.util.UUID.randomUUID();
                new com.hmdp.controller.PreferenceController(redis).save(token,session,"4人|300元");
                com.hmdp.controller.PreferenceController controller=new com.hmdp.controller.PreferenceController(redis);
                String key=redis.keys("guide:prefs:*").iterator().next();
                assertFalse(key.contains(token));
                long ttl=redis.getExpire(key,TimeUnit.SECONDS);
                assertTrue(ttl>604700 && ttl<=604800);
                assertEquals("4人|300元",controller.read(token,session).getData());
                assertNull(controller.read(token,java.util.UUID.randomUUID()).getData());
                assertNull(controller.read("other",session).getData());
                user.setId(32L);
                assertNull(controller.read(token,session).getData());
                user.setId(31L);
                controller.clear(token,session);
                assertNull(controller.read(token,session).getData());
            } finally { com.hmdp.utils.UserHolder.removeUser(); }
        });
    }
    @Test
    void invalidatesPeerAndRejectsLateWrites(@TempDir Path dir) throws Exception {
        VoucherOrderIntegrationTest.isolated(dir, (ctx, sql) -> {
            StringRedisTemplate redis = ctx.getBean(StringRedisTemplate.class);
            ShopCacheStore writer = new ShopCacheStore(redis, new ShopDetailCache());
            ShopCacheStore reader = new ShopCacheStore(redis, new ShopDetailCache());
            RedisMessageListenerContainer listener = reader.shopInvalidations(redis.getConnectionFactory());
            listener.afterPropertiesSet();
            listener.start();
            try {
                Shop old = new Shop();
                old.setName("old");
                Shop updated = new Shop();
                updated.setName("updated");
                assertSame(old, reader.get(1L, true, () -> old));
                writer.invalidate(1L);
                writer.invalidate(1L);
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
                while (reader.get(1L, true, () -> updated) == old && System.nanoTime() < deadline) {
                    Thread.sleep(10);
                }
                assertEquals("updated", reader.get(1L, true, () -> updated).getName());
                AtomicInteger reads = new AtomicInteger();
                Shop current = reader.get(2L, true, () -> {
                    if (reads.incrementAndGet() == 1) {
                        writer.invalidate(2L);
                        return old;
                    }
                    return updated;
                });
                assertSame(updated, current);
                assertEquals(2, reads.get());
                assertEquals("updated", writer.get(2L, false, () -> fail("expected Redis hit")).getName());
            } finally {
                listener.destroy();
            }
        });
    }
}
