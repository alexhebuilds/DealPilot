package com.hmdp.service.impl;

import com.hmdp.entity.Shop;
import org.springframework.stereotype.Component;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

@Component
final class ShopDetailCache {
    private final Map<Long, Entry> entries = new LinkedHashMap<Long, Entry>(16, .75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<Long, Entry> eldest) {
            return size() > 1024;
        }
    };
    private final Object[] locks = new Object[64];

    ShopDetailCache() {
        for (int i = 0; i < locks.length; i++) {
            locks[i] = new Object();
        }
    }

    Shop get(Long id, boolean enabled, Supplier<Shop> load) {
        synchronized (lock(id)) {
            if (enabled) {
                Entry entry;
                synchronized (entries) {
                    entry = entries.get(id);
                }
                if (entry != null && System.nanoTime() - entry.deadline < 0) {
                    return entry.shop;
                }
            }
            Shop shop = load.get();
            if (enabled) {
                int seconds = shop == null ? 2 : ThreadLocalRandom.current().nextInt(8, 13);
                synchronized (entries) {
                    entries.put(id, new Entry(shop, System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds)));
                }
            }
            return shop;
        }
    }

    void invalidate(Long id, Runnable deleteRedis) {
        synchronized (lock(id)) {
            synchronized (entries) {
                entries.remove(id);
            }
            deleteRedis.run();
        }
    }

    void evictLocal(Long id) {
        invalidate(id, () -> {});
    }

    private Object lock(Long id) {
        return locks[id.hashCode() & (locks.length - 1)];
    }

    private static final class Entry {
        private final Shop shop;
        private final long deadline;

        private Entry(Shop shop, long deadline) {
            this.shop = shop;
            this.deadline = deadline;
        }
    }
}
