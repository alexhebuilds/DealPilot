package com.hmdp.service.impl;

import com.hmdp.entity.VoucherOrder;
import com.hmdp.service.IVoucherOrderService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.domain.Range;
import org.springframework.data.redis.connection.stream.*;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StreamOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

import javax.annotation.PostConstruct;
import javax.annotation.PreDestroy;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

@Component
@Slf4j
public class VoucherOrderConsumer {
    private static final String STREAM = "stream.orders";
    private static final String GROUP = "g1";
    private static final Duration IDLE = Duration.ofSeconds(30);
    private final String name = "order-" + UUID.randomUUID();
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final StringRedisTemplate redis;
    private final IVoucherOrderService service;
    private final DefaultRedisScript<Long> finish = new DefaultRedisScript<>();
    private final DefaultRedisScript<Long> review = new DefaultRedisScript<>(
            "redis.call('XADD','stream.orders.review','*','source',ARGV[1]); " +
            "local k='seckill:receipt:'..ARGV[2]; " +
            "if redis.call('HGET',k,'state')=='PROCESSING' and redis.call('HGET',k,'user')==ARGV[3] " +
            "and redis.call('HGET',k,'voucher')==ARGV[4] then redis.call('HSET',k,'review','1') end; " +
            "return redis.call('XACK','stream.orders','g1',ARGV[1])", Long.class);

    public VoucherOrderConsumer(StringRedisTemplate redis, IVoucherOrderService service) {
        this.redis = redis;
        this.service = service;
        finish.setLocation(new ClassPathResource("finish-order.lua"));
        finish.setResultType(Long.class);
    }

    @PostConstruct
    void start() {
        worker.submit(() -> {
            long nextCheck = 0;
            while (!worker.isShutdown()) {
                try {
                    if (System.nanoTime() - nextCheck >= 0 || nextCheck == 0) {
                        recover(IDLE);
                        nextCheck = System.nanoTime() + Duration.ofSeconds(5).toNanos();
                    }
                    readBatch();
                } catch (Exception e) {
                    if (worker.isShutdown()) return;
                    log.warn("订单队列读取失败，请检查 Redis 和消费组 g1", e);
                    try {
                        Thread.sleep(2000);
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        return;
                    }
                }
            }
        });
    }

    @PreDestroy
    void stop() {
        // 先等阻塞读取和本批确认结束。立即中断可能让下一条消息滞留在 pending。
        worker.shutdown();
        try {
            if (!worker.awaitTermination(5, TimeUnit.SECONDS)) worker.shutdownNow();
        } catch (InterruptedException e) {
            worker.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }

    void readBatch() {
        StreamOperations<String, String, String> ops = redis.opsForStream();
        List<MapRecord<String, String, String>> batch = ops.read(Consumer.from(GROUP, name),
                StreamReadOptions.empty().count(20).block(Duration.ofSeconds(1)),
                StreamOffset.create(STREAM, ReadOffset.lastConsumed()));
        if (batch != null) batch.forEach(record -> process(record, 1));
    }

    void recover(Duration idle) {
        PendingMessages pending = redis.opsForStream().pending(STREAM, GROUP, Range.unbounded(), 100);
        if (pending == null) return;
        for (PendingMessage message : pending) {
            if (message.getElapsedTimeSinceLastDelivery().compareTo(idle) < 0) continue;
            List<ByteRecord> claimed = redis.execute((RedisCallback<List<ByteRecord>>) connection ->
                    connection.xClaim(STREAM.getBytes(StandardCharsets.UTF_8), GROUP, name, idle, message.getId()));
            if (claimed == null) continue;
            for (ByteRecord record : claimed) {
                process(record.deserialize(redis.getStringSerializer()), message.getTotalDeliveryCount() + 1);
            }
        }
    }

    private void process(MapRecord<String, String, String> record, long attempt) {
        try {
            Map<String, String> fields = record.getValue();
            VoucherOrder order = new VoucherOrder();
            order.setId(Long.valueOf(fields.get("id")));
            order.setUserId(Long.valueOf(fields.get("userId")));
            order.setVoucherId(Long.valueOf(fields.get("voucherId")));
            String key = "seckill:receipt:" + order.getId();
            Map<Object, Object> receipt = redis.opsForHash().entries(key);
            if (!order.getUserId().toString().equals(receipt.get("user"))
                    || !order.getVoucherId().toString().equals(receipt.get("voucher"))) {
                throw new IllegalStateException("预扣记录缺失或不匹配");
            }
            if ("PROCESSING".equals(receipt.get("state"))) {
                // 跨 Bean 调用，返回时事务已提交。未知异常保留预扣，等待重放核对。
                IVoucherOrderService.Outcome result = service.createVoucherOrder(order);
                Long done = redis.execute(finish, Collections.emptyList(), order.getVoucherId().toString(),
                        order.getUserId().toString(), order.getId().toString(), result.name());
                if (!Long.valueOf(1).equals(done)) throw new IllegalStateException("预扣终结失败");
            }
            redis.opsForStream().acknowledge(STREAM, GROUP, record.getId());
        } catch (Exception e) {
            log.warn("订单消息 {} 第 {} 次处理失败", record.getId(), attempt, e);
            if (attempt >= 5) {
                Map<String,String> fields = record.getValue();
                redis.execute(review, Collections.emptyList(), record.getId().getValue(),
                        fields.getOrDefault("id",""),fields.getOrDefault("userId",""),fields.getOrDefault("voucherId",""));
            }
        }
    }
}
