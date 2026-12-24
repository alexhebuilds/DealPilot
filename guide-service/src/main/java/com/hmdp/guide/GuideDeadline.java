package com.hmdp.guide;

import java.time.Duration;
import java.util.concurrent.CancellationException;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;
import org.springframework.web.client.ResourceAccessException;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Flux;
import reactor.core.scheduler.Schedulers;

/** Absolute monotonic deadline shared by model rounds, paginated reads and fallback. */
final class GuideDeadline {
    private final long end;

    GuideDeadline(Duration duration) {
        this(System.nanoTime() + duration.toNanos());
    }

    private GuideDeadline(long end) { this.end = end; }

    Duration remaining() {
        if (Thread.currentThread().isInterrupted()) throw new CancellationException();
        long left = end - System.nanoTime();
        if (left <= 0) throw new ResourceAccessException("导购查询超时");
        return Duration.ofNanos(left);
    }

    Duration modelWait() {
        return Duration.ofNanos(Math.min(remaining().toNanos(),Duration.ofSeconds(20).toNanos()));
    }

    void awaitModel(Flux<?> stream) {
        stream.blockLast(modelWait());
    }

    GuideDeadline tool() {
        long now = System.nanoTime();
        return new GuideDeadline(now + Math.min(end - now,Duration.ofSeconds(8).toNanos()));
    }

    // Only the blocking HTTP read runs off-thread. Cards and memory stay on the caller.
    <T> T read(Supplier<T> request) {
        try {
            T result = Mono.fromSupplier(() -> {
                remaining();
                return request.get();
            }).subscribeOn(Schedulers.boundedElastic()).block(remaining());
            remaining();
            return result;
        } catch (IllegalStateException e) {
            if (e.getCause() instanceof TimeoutException)
                throw new ResourceAccessException("业务查询超时");
            throw e;
        }
    }
}
