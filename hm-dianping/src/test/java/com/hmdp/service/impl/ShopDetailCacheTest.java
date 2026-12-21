package com.hmdp.service.impl;

import com.hmdp.entity.Shop;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ShopDetailCacheTest {
    @Test
    void cachesHitsAndMissesUntilInvalidated() {
        ShopDetailCache cache = new ShopDetailCache();
        Shop original = new Shop();
        Shop updated = new Shop();
        assertSame(original, cache.get(1L, true, () -> original));
        assertSame(original, cache.get(1L, true, () -> fail("unexpected reload")));
        assertNull(cache.get(2L, true, () -> null));
        assertNull(cache.get(2L, true, () -> fail("unexpected reload")));
        cache.invalidate(1L, () -> {});
        assertSame(updated, cache.get(1L, true, () -> updated));
    }

    @Test
    void disabledModeAlwaysLoads() {
        ShopDetailCache cache = new ShopDetailCache();
        Shop original = new Shop();
        Shop updated = new Shop();
        cache.get(1L, true, () -> original);
        assertSame(updated, cache.get(1L, false, () -> updated));
    }
}
