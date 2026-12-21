package com.hmdp.marketing;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;

@Component
@ConditionalOnProperty(name = "hmdp.campaign-cache.local-enabled", havingValue = "true")
public class CampaignRuleCache {
    private static final class Entry {
        final long shop;
        final int version;
        final String rules;
        final long created = System.nanoTime();

        Entry(long shop, int version, String rules) {
            this.shop = shop;
            this.version = version;
            this.rules = rules;
        }
    }

    private final Map<Long, Entry> entries = new LinkedHashMap<Long, Entry>(16, .75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<Long, Entry> eldest) {
            return size() > 1024;
        }
    };

    synchronized String get(long shop, long voucher, int version) {
        Entry entry = entries.get(voucher);
        if (entry == null || entry.shop != shop || entry.version != version
                || System.nanoTime() - entry.created >= TimeUnit.SECONDS.toNanos(30)) return null;
        return entry.rules;
    }

    synchronized void put(long shop, long voucher, int version, String rules) {
        Entry entry = entries.get(voucher);
        if (entry == null || entry.version <= version) {
            entries.put(voucher, new Entry(shop, version, rules));
        }
    }

    synchronized void invalidate(long voucher, int version) {
        Entry entry = entries.get(voucher);
        if (entry == null || entry.version < version) {
            // 保留版本下限，防止旧查询在通知到达后重新填入。
            entries.put(voucher, new Entry(0, version, null));
        }
    }

    @Bean
    RedisMessageListenerContainer campaignInvalidations(RedisConnectionFactory factory) {
        RedisMessageListenerContainer listener = new RedisMessageListenerContainer();
        listener.setConnectionFactory(factory);
        listener.addMessageListener((message, pattern) -> {
            String[] fields = new String(message.getBody(), StandardCharsets.UTF_8).split(":");
            if (fields.length != 3) return;
            try {
                invalidate(Long.parseLong(fields[0]), Integer.parseInt(fields[1]));
            } catch (NumberFormatException ignored) {
                // 丢弃格式错误的通知，查询时仍核对数据库版本。
            }
        }, new ChannelTopic("hmdp:campaign:changed"));
        return listener;
    }
}
