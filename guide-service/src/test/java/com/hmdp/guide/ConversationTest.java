package com.hmdp.guide;

import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.Message;
import java.util.ArrayList;
import static org.junit.jupiter.api.Assertions.*;

class ConversationTest {
    @Test void asynchronousSummaryOnlyIncludesUserTopics() throws Exception {
        var c = new Conversation();
        c.finish("火锅停车 3人预算200元","库存99张");
        for(int i=0;i<3;i++) c.finish("继续","好的");
        for(int i=0;i<100;i++) {
            var messages = new ArrayList<Message>();
            c.appendPromptContext(messages,"",false,true);
            String summary = messages.get(0).getText();
            if (summary.contains("火锅")) {
                assertTrue(summary.contains("停车"));
                assertFalse(summary.contains("99"));
                assertEquals(6,c.recent().size());
                return;
            }
            Thread.sleep(10);
        }
        fail("summary not ready");
    }
    @Test void lastExplicitPreferenceWinsInEitherOrder() {
        Conversation c = new Conversation();
        assertTrue(c.context("预算300元，后来预算不限，4人，人数未定").contains("人数：；总预算：；"));
        assertTrue(c.context("人数未定，最后3个人，预算不限，最后总预算 260 元").contains("人数：3人；总预算：260元；"));
        c.finish("总预算从260元改到 350 元，人数改为 5 位","好");
        assertTrue(c.context("人均预算80，账单160元，券面额100元").contains("人数：5人；总预算：350元；"));
        assertTrue(c.context("预算 350 元改成 280 元").contains("总预算：280元"));
        assertTrue(c.context("每人预算100元，人均预算不限").contains("总预算：280元"));
        assertTrue(c.context("人均 预算90元，第二位半价吗").contains("人数：5人；总预算：280元"));
        assertTrue(c.context("每人 预算不限，人数不确定").contains("人数：；总预算：280元"));
    }

    @Test void referencesFollowDisplayedOrderAndDoNotReuseInvalidSelections() {
        Conversation c = new Conversation();
        var a = new GuideTools.Shop(10,"甲",60,100,"");
        var b = new GuideTools.Shop(20,"乙",50,200,"");
        c.observe("shop_card",a);
        c.observe("shop_card",b);
        c.finish("查店","");
        assertTrue(c.context("第二家").contains("指代门店：乙"));
        c.observe("tool","searchNearbyShops");
        c.observe("shop_card",b);
        c.observe("shop_card",a);
        c.finish("重新排序","");
        c.context("这家有券吗");
        assertTrue(c.needsChoice());
        assertTrue(c.context("第二家").contains("指代门店：甲"));
        c.context("第九家");
        assertTrue(c.needsChoice());
        c.context("这家什么时候开门");
        assertTrue(c.needsChoice());
        assertTrue(c.context("第一家").contains("指代门店：乙"));
        assertFalse(c.needsChoice());
        c.context("第一家还是第二家");
        assertTrue(c.needsChoice());
    }

    @Test void invalidShopAlsoClearsTheImplicitCoupon() {
        Conversation c = new Conversation();
        c.observe("shop_card",new GuideTools.Shop(10,"甲",60,100,""));
        c.observe("voucher_card",new com.fasterxml.jackson.databind.ObjectMapper()
                .createObjectNode().put("shopId",10).put("id",11));
        c.finish("查店和券","");
        assertTrue(c.context("这家这张券").contains("指代门店：甲"));
        c.context("第九家");
        c.context("这张券还能用吗");
        assertTrue(c.needsChoice());
        assertTrue(c.context("第一家这张券").contains("券ID=11"));
    }

    @Test void promptContextAllowsIndependentHistoryAndSummary() {
        Conversation conversation = new Conversation();
        conversation.finish("两个人，预算180元","好的");
        String summary = conversation.context("继续");
        var messages = new ArrayList<Message>();
        conversation.appendPromptContext(messages,summary,false,false);
        assertTrue(messages.isEmpty());
        conversation.appendPromptContext(messages,summary,true,false);
        assertEquals(conversation.recent(),messages);
        messages.clear();
        conversation.appendPromptContext(messages,summary,false,true);
        assertEquals(1,messages.size());
        assertTrue(messages.get(0).getText().contains("180元"));
        messages.clear();
        conversation.appendPromptContext(messages,summary,true,true);
        assertEquals(3,messages.size());
        assertEquals(conversation.recent(),messages.subList(0,2));
    }
    @Test void updatesAndClearsVisitConditions() {
        Conversation c = new Conversation();
        c.context("两个人，总预算180元，2026-12-20到店");
        String updated = c.context("改成4人，预算调到300，改到2026-12-23");
        assertTrue(updated.contains("人数：4人；总预算：300元；到店日期：2026-12-23"));
        assertTrue(c.context("账单168元，人均预算100元").contains("总预算：300元"));
        assertTrue(c.context("预算取消，人数未定，日期未定").contains("人数：；总预算：；到店日期：；"));
        assertEquals("请提供有效的到店日期。", c.context("2026-02-30到店"));
        assertTrue(c.needsChoice());
    }

    @Test void resolvesCouponWithinTheReferencedShop() {
        Conversation c = new Conversation();
        var json = new com.fasterxml.jackson.databind.ObjectMapper();
        c.observe("shop_card",new GuideTools.Shop(1,"茶餐厅",80,0,""));
        c.observe("shop_card",new GuideTools.Shop(2,"寿司店",80,0,""));
        c.observe("voucher_card",json.createObjectNode().put("shopId",1).put("id",11));
        c.observe("voucher_card",json.createObjectNode().put("shopId",2).put("id",21));
        c.observe("voucher_card",json.createObjectNode().put("shopId",2).put("id",22));
        c.finish("查店和券","");
        assertTrue(c.context("第二家第二张券").contains("券ID=22"));
        assertTrue(c.context("第二家这张还能用吗").contains("券ID=22"));
        assertTrue(c.context("第一家这张还能用吗").contains("券ID=11"));
        c.context("第九家");
        assertTrue(c.needsChoice());
    }
    @Test void keepsOrderButNeverCachesLiveStock() {
        Conversation c = new Conversation();
        c.observe("shop_card",new GuideTools.Shop(8,"寿司店",88,100,"原地址"));
        c.observe("shop_card",new GuideTools.Shop(3,"新白鹿",61,200,"原地址"));
        c.finish("两个人预算180元","剩余库存99张");
        for(int i=0;i<4;i++) c.finish("继续","好的");
        String hint=c.context("第二家有券吗");
        assertTrue(hint.contains("门店ID=3"));
        assertTrue(hint.contains("180"));
        assertFalse(hint.contains("99张"));
        assertEquals(6,c.recent().size());
        assertFalse(new Conversation().context("第二家").contains("新白鹿"));
        c.finish("改成4人，总预算300元","好的");
        assertTrue(c.context("人均多少").contains("4人"));
        assertFalse(c.context("人均多少").contains("180"));
    }

    @Test void newResultsReplacePreviousSelection() {
        Conversation c = new Conversation();
        c.observe("shop_card",new GuideTools.Shop(3,"新白鹿",61,200,""));
        c.finish("找店","好的");
        c.observe("shop_card",new GuideTools.Shop(8,"寿司店",88,100,""));
        c.finish("换一批","好的");
        assertTrue(c.context("第一家").contains("门店ID=8"));
        assertFalse(c.context("第一家").contains("新白鹿"));
    }

    @Test void remembersVoucherFromSameTurnAsSearch() {
        Conversation c = new Conversation();
        c.observe("shop_card",new GuideTools.Shop(1,"茶餐厅",80,0,""));
        c.observe("voucher_card",new com.fasterxml.jackson.databind.ObjectMapper()
                .createObjectNode().put("id",11).put("shopId",1));
        c.finish("查店和券","这是该店的券");
        assertTrue(c.context("这张能用吗").contains("券ID=11"));
    }

    @Test void multipleCardsAreNotASelection() {
        Conversation c = new Conversation();
        var json = new com.fasterxml.jackson.databind.ObjectMapper();
        for (int id : new int[]{11,12}) c.observe("voucher_card",json.createObjectNode().put("shopId",1).put("id",id));
        c.finish("有哪些券","两张");
        assertTrue(c.context("这张能用吗").contains("请澄清"));
        assertTrue(c.context("第一张券").contains("券ID=11"));
        assertTrue(c.context("这张周末呢").contains("券ID=11"));
    }
}
