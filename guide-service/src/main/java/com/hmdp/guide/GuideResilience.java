package com.hmdp.guide;

import java.io.*;
import java.net.*;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.concurrent.*;
import java.util.function.*;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.reactive.function.client.WebClientResponseException;

/** Count exhausted logical calls, never individual attempts. One probe per cooldown. */
final class GuideResilience {
    static final class Open extends RuntimeException {}
    private final LongSupplier clock;
    private final int threshold;
    private final ArrayDeque<Long> failures = new ArrayDeque<>();
    private long generation, openedAt;
    private boolean open, probing;

    GuideResilience() { this(System::nanoTime,5); }
    GuideResilience(LongSupplier clock,int threshold) {
        this.clock = clock;
        this.threshold = threshold;
    }

    private synchronized long enter() {
        if (open) {
            if (probing || clock.getAsLong()-openedAt < Duration.ofSeconds(15).toNanos()) throw new Open();
            probing = true;
        }
        return generation;
    }

    private synchronized void finish(long ticket,boolean success,boolean failed) {
        if (ticket != generation) return;
        long now = clock.getAsLong();
        if (probing) {
            probing = false;
            if (success) {
                open = false;
                failures.clear();
            } else openedAt = now;
            generation++;
        } else if (failed) {
            while (!failures.isEmpty() && now-failures.peekFirst() >= Duration.ofMinutes(1).toNanos())
                failures.removeFirst();
            failures.addLast(now);
            if (failures.size() >= threshold) {
                open = true;
                openedAt = now;
                generation++;
            }
        }
    }

    static boolean temporary(Throwable error) {
        for (Throwable t=error;t!=null && t!=t.getCause();t=t.getCause()) {
            if (t instanceof IllegalArgumentException || t instanceof UncheckedIOException ||
                    t instanceof CancellationException || t instanceof InterruptedException ||
                    t instanceof com.fasterxml.jackson.core.JsonProcessingException) return false;
            if (t instanceof WebClientResponseException e) return transientStatus(e.getStatusCode().value());
            if (t instanceof RestClientResponseException e) return transientStatus(e.getStatusCode().value());
            if (t instanceof TimeoutException || t instanceof SocketTimeoutException ||
                    t instanceof SocketException || t instanceof EOFException ||
                    t instanceof UnknownHostException || t instanceof java.net.http.HttpTimeoutException ||
                    t instanceof ResourceAccessException)
                return true;
        }
        return false;
    }

    private static boolean transientStatus(int code) {
        return code==408 || code==429 || code==502 || code==503 || code==504;
    }

    <T> T call(Supplier<T> action, GuideDeadline deadline, BooleanSupplier replayable) {
        deadline.remaining();
        long ticket = enter();
        boolean success=false, failed=false;
        try {
            for (int attempt=0;;attempt++) {
                try {
                    T value = action.get();
                    success=true;
                    return value;
                } catch (RuntimeException e) {
                    if (Thread.currentThread().isInterrupted() || !temporary(e)) throw e;
                    long delay = 200L << attempt;
                    if (attempt>=2 || !replayable.getAsBoolean() || deadline.remaining().toMillis()<=delay) {
                        failed=true;
                        throw e;
                    }
                    try { Thread.sleep(delay); }
                    catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        throw new CancellationException();
                    }
                    deadline.remaining();
                }
            }
        } finally { finish(ticket,success,failed); }
    }
}
