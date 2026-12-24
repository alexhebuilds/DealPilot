package com.hmdp.guide;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.ResourceAccessException;

import java.time.Duration;
import java.util.ArrayList;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class GuideDeadlineTest {
    @Test void stalledModelStreamIsCancelledAtTheRequestDeadline() {
        var cancelled = new java.util.concurrent.atomic.AtomicBoolean();
        var stream = reactor.core.publisher.Flux.never().doOnCancel(() -> cancelled.set(true));
        var limit = new GuideDeadline(Duration.ofMillis(150));
        var failure = assertThrows(IllegalStateException.class, () -> limit.awaitModel(stream));
        assertInstanceOf(TimeoutException.class,failure.getCause());
        assertTrue(cancelled.get());
    }

    @Test void modelAndToolsCannotExtendTheRequest() {
        var request = new GuideDeadline(Duration.ofSeconds(42));
        assertEquals(Duration.ofSeconds(20),request.modelWait());
        assertTrue(request.tool().remaining().compareTo(Duration.ofSeconds(8)) <= 0);
        var shortRequest = new GuideDeadline(Duration.ofSeconds(1));
        assertTrue(shortRequest.modelWait().compareTo(Duration.ofSeconds(1)) <= 0);
        assertTrue(shortRequest.tool().remaining().compareTo(Duration.ofSeconds(1)) <= 0);
    }

    @Test void expiredFallbackDoesNotStartAnyReads() {
        var catalog = mock(Catalog.class);
        var tools = new GuideTools(catalog,(t,d)->{},null,"",new GuideDeadline(Duration.ZERO));
        String answer = ShoppingGuide.fallback(tools,new Conversation(),(t,d)->{});
        assertTrue(answer.contains("暂时无法查询"));
        verifyNoInteractions(catalog);
    }

    @Test void slowSecondPageIsCancelledWithoutPublishingPartialCards() throws Exception {
        var catalog = mock(Catalog.class);
        var rows = new ObjectMapper().createArrayNode();
        for (int i=0;i<10;i++) rows.addObject().put("id",i).put("x",120.149192).put("y",30.316078);
        var cancelled = new CountDownLatch(1);
        when(catalog.get(anyString())).thenReturn(rows).thenAnswer(invocation -> {
            try { Thread.sleep(5000); }
            catch (InterruptedException e) { cancelled.countDown(); }
            return rows;
        });
        var events = new ArrayList<String>();
        var tools = new GuideTools(catalog,(t,d)->events.add(t),null,"",new GuideDeadline(Duration.ofMillis(600)));
        assertThrows(ResourceAccessException.class,()->tools.searchNearbyShops("美食","",2000,1,0));
        assertTrue(cancelled.await(2,TimeUnit.SECONDS));
        verify(catalog,times(2)).get(anyString());
        assertTrue(events.isEmpty());
    }

    @Test void interruptedThreadNeverStartsFallbackReads() {
        var catalog = mock(Catalog.class);
        var tools = new GuideTools(catalog,(t,d)->{});
        Thread.currentThread().interrupt();
        try {
            assertThrows(CancellationException.class,()-> ShoppingGuide.fallback(tools,new Conversation(),(t,d)->{}));
            assertTrue(Thread.currentThread().isInterrupted());
        } finally { Thread.interrupted(); }
        verifyNoInteractions(catalog);
    }
}
