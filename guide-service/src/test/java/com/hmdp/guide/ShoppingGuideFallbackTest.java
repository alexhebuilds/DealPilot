package com.hmdp.guide;

import org.junit.jupiter.api.Test;
import org.springframework.web.client.ResourceAccessException;

import java.io.IOException;
import java.io.UncheckedIOException;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ShoppingGuideFallbackTest {
    @Test void shopFailureDoesNotPreventVoucherLookup() {
        GuideTools tools = mock(GuideTools.class);
        when(tools.searchNearbyShops("美食","",3000,1,0)).thenThrow(new ResourceAccessException("timeout"));
        Conversation memory = new Conversation();
        memory.observe("shop_card",new GuideTools.Shop(8,"旧门店",80,0,""));
        memory.finish("找店","");
        String answer = ShoppingGuide.fallback(tools,memory,(type,data) -> {});
        verify(tools).listShopVouchers(1);
        assertTrue(answer.contains("附近门店暂时无法查询"));
        memory.finish("重新找店",answer);
        assertTrue(memory.context("第一家").contains("上一轮没有"));
    }

    @Test void disconnectedClientStopsFallback() {
        GuideTools tools = mock(GuideTools.class);
        when(tools.searchNearbyShops("美食","",3000,1,0))
                .thenThrow(new UncheckedIOException(new IOException("disconnected")));
        assertThrows(UncheckedIOException.class,
                () -> ShoppingGuide.fallback(tools,new Conversation(),(type,data) -> {}));
        verify(tools,never()).listShopVouchers(1);
    }
}
