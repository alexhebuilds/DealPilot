package com.hmdp.guide;

import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;

class GuideToolRouterTest {
    @Test
    void selectsToolsAndKeepsLookupForVoucherDetails() {
        assertEquals(Set.of("searchNearbyShops"), GuideToolRouter.candidates("两个人预算180元，附近两公里有什么店"));
        assertEquals(Set.of("listShopVouchers"), GuideToolRouter.candidates("第二家有什么券"));
        assertEquals(Set.of("listShopVouchers", "explainVoucherRules"), GuideToolRouter.candidates("第二张周末能用吗"));
        assertEquals(Set.of("listShopVouchers", "calculateVoucherCost"), GuideToolRouter.candidates("账单168元，用这张要付多少"));
    }

    @Test
    void followsSearchWithVoucherLookupAndRuleChecks() {
        String question = "附近哪家券最划算，周日能用吗";
        assertEquals(Set.of("searchNearbyShops"), GuideToolRouter.candidates(question));
        assertEquals(Set.of("listShopVouchers"), GuideToolRouter.afterSuccess(question,"searchNearbyShops"));
        assertEquals(Set.of("listShopVouchers","explainVoucherRules"),
                GuideToolRouter.afterSuccess(question,"listShopVouchers"));
        assertEquals(Set.of(), GuideToolRouter.candidates("那第二家呢"));
    }

    @Test
    void retainsQuoteAndRuleToolsForCombinedFollowUp() {
        assertEquals(Set.of("listShopVouchers","explainVoucherRules","calculateVoucherCost"),
                GuideToolRouter.afterSuccess("规则是什么，账单168元要付多少","listShopVouchers"));
        assertEquals(Set.of(), GuideToolRouter.afterSuccess("附近有什么店","searchNearbyShops"));
        org.junit.jupiter.api.Assertions.assertFalse(ShoppingGuide.hasRoutingEvidence("[ ]"));
        org.junit.jupiter.api.Assertions.assertFalse(ShoppingGuide.hasRoutingEvidence("null"));
        org.junit.jupiter.api.Assertions.assertTrue(ShoppingGuide.hasRoutingEvidence("[{\"id\":1}]"));
    }
}
