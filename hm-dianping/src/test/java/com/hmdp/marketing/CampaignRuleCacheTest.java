package com.hmdp.marketing;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class CampaignRuleCacheTest {
    @Test
    void checksDatabaseVersionEvenWhenNotificationIsLost() {
        CampaignRuleCache cache = new CampaignRuleCache();
        cache.put(1, 11, 2, "旧规则");
        assertNull(cache.get(2, 11, 2));
        assertNull(cache.get(1, 12, 2));
        assertNull(cache.get(1, 11, 4));
        cache.put(1, 11, 4, "新规则");
        cache.put(1, 11, 2, "旧规则");
        assertEquals("新规则", cache.get(1, 11, 4));
    }

    @Test
    void blocksLateFillsAndIgnoresDuplicateOrOlderEvents() {
        CampaignRuleCache cache = new CampaignRuleCache();
        cache.invalidate(11, 3);
        cache.put(1, 11, 2, "旧规则");
        assertNull(cache.get(1, 11, 2));
        cache.put(1, 11, 4, "新规则");
        cache.invalidate(11, 4);
        cache.invalidate(11, 3);
        assertEquals("新规则", cache.get(1, 11, 4));
    }
}
