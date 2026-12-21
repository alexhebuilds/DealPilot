package com.hmdp.service.impl;

import cn.hutool.json.JSONUtil;
import com.hmdp.entity.Shop;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.function.Supplier;

import static com.hmdp.utils.RedisConstants.CACHE_SHOP_KEY;

@Component
class ShopCacheStore {
    private static final String CHANNEL = "hmdp:shop:invalidate";
    private static final String DETAIL = "cache:shop:detail:";
    private static final String VERSION = "cache:shop:version:";
    private static final DefaultRedisScript<Long> INVALIDATE = new DefaultRedisScript<>(
            "redis.call('INCR',KEYS[1]); redis.call('DEL',KEYS[2],KEYS[3]); " +
            "return redis.call('PUBLISH',ARGV[1],ARGV[2])", Long.class);
    private static final DefaultRedisScript<Long> FILL = new DefaultRedisScript<>(
            "if (redis.call('GET',KEYS[1]) or '0') ~= ARGV[1] then return 0 end " +
            "redis.call('SET',KEYS[2],ARGV[2],'EX',ARGV[3]); return 1", Long.class);

    private final StringRedisTemplate redis;
    private final ShopDetailCache local;

    ShopCacheStore(StringRedisTemplate redis, ShopDetailCache local) {
        this.redis = redis;
        this.local = local;
    }

    Shop get(long id, boolean enabled, Supplier<Shop> loader) {
        return local.get(id, enabled, () -> load(id, loader));
    }

    private Shop load(long id, Supplier<Shop> loader) {
        List<String> keys = Arrays.asList(VERSION + id, DETAIL + id);
        for (int attempt = 0; attempt < 2; attempt++) {
            List<String> snapshot = redis.opsForValue().multiGet(keys);
            if (snapshot == null) throw new IllegalStateException("门店缓存读取失败");
            String value = snapshot.get(1);
            if (value != null) return value.isEmpty() ? null : JSONUtil.toBean(value, Shop.class);
            String version = snapshot.get(0) == null ? "0" : snapshot.get(0);
            Shop shop = loader.get();
            Long filled = redis.execute(FILL, keys, version, shop == null ? "" : JSONUtil.toJsonStr(shop),
                    shop == null ? "2" : "60");
            if (Long.valueOf(1).equals(filled)) return shop;
        }
        return loader.get();
    }

    void invalidate(long id) {
        local.invalidate(id, () -> redis.execute(INVALIDATE,
                Arrays.asList(VERSION + id, DETAIL + id, CACHE_SHOP_KEY + id), CHANNEL, Long.toString(id)));
    }

    @Bean
    @ConditionalOnProperty(name = "hmdp.shop-cache.local-enabled", havingValue = "true")
    RedisMessageListenerContainer shopInvalidations(RedisConnectionFactory factory) {
        RedisMessageListenerContainer listener = new RedisMessageListenerContainer();
        listener.setConnectionFactory(factory);
        listener.addMessageListener((message, pattern) -> {
            String body = new String(message.getBody(), StandardCharsets.UTF_8);
            try {
                local.evictLocal(Long.valueOf(body));
            } catch (NumberFormatException ignored) {
                // Ignore malformed notifications on the shared channel.
            }
        }, new ChannelTopic(CHANNEL));
        return listener;
    }
}
