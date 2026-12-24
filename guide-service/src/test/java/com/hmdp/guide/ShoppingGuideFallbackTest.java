package com.hmdp.guide;

import org.junit.jupiter.api.Test;
import org.springframework.web.client.ResourceAccessException;

import java.io.IOException;
import java.io.UncheckedIOException;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ShoppingGuideFallbackTest {
    @Test void partialAnswerIsNotReplayedAndOpenModelUsesLocalFallback() {
        var model=mock(org.springframework.ai.openai.OpenAiChatModel.class);
        var chunk=new org.springframework.ai.chat.model.ChatResponse(java.util.List.of(
                new org.springframework.ai.chat.model.Generation(
                        new org.springframework.ai.chat.messages.AssistantMessage("已收到。"))));
        when(model.stream(any(org.springframework.ai.chat.prompt.Prompt.class)))
                .thenReturn(reactor.core.publisher.Flux.just(chunk)
                        .concatWith(reactor.core.publisher.Flux.error(new java.util.concurrent.TimeoutException())));
        var catalog=mock(Catalog.class);
        when(catalog.get(anyString())).thenReturn(new com.fasterxml.jackson.databind.ObjectMapper().createArrayNode());
        var app=new ShoppingGuide(catalog,null,model);
        for(int i=0;i<6;i++) {
            String answer=app.reply("附近美食",new Conversation(),(t,d)->{});
            assertTrue(answer.contains("智能回答暂不可用"));
            assertEquals(i<5,answer.startsWith("已收到。"));
        }
        verify(model,times(5)).stream(any(org.springframework.ai.chat.prompt.Prompt.class));
    }
    @Test void openToolIsSkippedEvenInFallback() {
        GuideTools tools = mock(GuideTools.class);
        var guards = new java.util.HashMap<String,GuideResilience>();
        when(tools.searchNearbyShops("美食","",3000,1,0)).thenThrow(new ResourceAccessException("timeout"));
        for (int i=0;i<6;i++) {
            String answer = ShoppingGuide.fallback(tools,new Conversation(),(t,d)->{},guards,
                    new GuideDeadline(java.time.Duration.ofSeconds(5)));
            assertTrue(answer.contains("附近门店暂时无法查询"));
        }
        verify(tools,times(5)).searchNearbyShops("美食","",3000,1,0);
        verify(tools,times(6)).listShopVouchers(1);
    }

    @Test void modelRetriesTwiceThenFallsBack() {
        var model=mock(org.springframework.ai.openai.OpenAiChatModel.class);
        when(model.stream(any(org.springframework.ai.chat.prompt.Prompt.class)))
                .thenReturn(reactor.core.publisher.Flux.error(new java.util.concurrent.TimeoutException()));
        var catalog=mock(Catalog.class);
        when(catalog.get(anyString())).thenReturn(new com.fasterxml.jackson.databind.ObjectMapper().createArrayNode());
        var app=new ShoppingGuide(catalog,null,model);
        String answer=app.reply("附近美食",new Conversation(),(t,d)->{});
        assertTrue(answer.contains("智能回答暂不可用"));
        verify(model,times(3)).stream(any(org.springframework.ai.chat.prompt.Prompt.class));
    }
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
