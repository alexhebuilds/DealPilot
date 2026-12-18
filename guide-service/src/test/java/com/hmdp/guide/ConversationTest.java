package com.hmdp.guide;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ConversationTest {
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
