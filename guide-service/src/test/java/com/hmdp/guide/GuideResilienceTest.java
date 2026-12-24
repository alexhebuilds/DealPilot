package com.hmdp.guide;

import java.time.Duration;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class GuideResilienceTest {
    final AtomicLong now = new AtomicLong();
    final GuideResilience guard = new GuideResilience(now::get,2);
    final GuideDeadline deadline = new GuideDeadline(Duration.ofSeconds(10));
    final AtomicInteger attempts = new AtomicInteger();
    String fail() {
        attempts.incrementAndGet();
        throw new IllegalStateException(new TimeoutException());
    }
    @Test void retriesOnlyBeforeOutput() {
        assertEquals("ok",guard.call(()->attempts.get()<2?fail():"ok",deadline,()->true));
        assertEquals(2,attempts.get());
        assertThrows(IllegalStateException.class,()->guard.call(this::fail,deadline,()->false));
        assertEquals(3,attempts.get());
    }
    @Test void invalidSchemaNeverRetriesOrTrips() {
        for (int i=0;i<4;i++) assertThrows(IllegalArgumentException.class,()->guard.call(()->{
            attempts.incrementAndGet();
            throw new IllegalArgumentException("schema");
        },deadline,()->true));
        assertEquals(4,attempts.get());
    }
    @Test void slidingWindowSingleProbeAndRecovery() {
        for(int i=0;i<3;i++) {
            assertThrows(IllegalStateException.class,()->guard.call(this::fail,deadline,()->false));
            if(i==0) now.addAndGet(Duration.ofSeconds(61).toNanos());
        }
        assertThrows(GuideResilience.Open.class,()->guard.call(this::fail,deadline,()->false));
        now.addAndGet(Duration.ofSeconds(15).toNanos());
        assertEquals("probe",guard.call(()->{
            assertThrows(GuideResilience.Open.class,()->guard.call(this::fail,deadline,()->false));
            return "probe";
        },deadline,()->false));
        assertEquals("ok",guard.call(()->"ok",deadline,()->false));
        assertEquals(3,attempts.get());
    }
}
