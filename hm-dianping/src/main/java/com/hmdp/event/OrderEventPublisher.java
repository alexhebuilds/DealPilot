package com.hmdp.event;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.concurrent.TimeUnit;

/**
 * Relays pending outbox events to Kafka. Publishing is at-least-once:
 * a crash after Kafka ack but before markDone only causes a duplicate event,
 * which the consumer deduplicates by event_key.
 */
@Slf4j
@Component
@ConditionalOnProperty(name = "hmdp.kafka.enabled", havingValue = "true")
public class OrderEventPublisher {
    private final OrderEventOutbox outbox;
    @SuppressWarnings("rawtypes")
    private final KafkaTemplate kafkaTemplate;

    @Value("${hmdp.kafka.batch-size:50}")
    private int batchSize;

    @SuppressWarnings("rawtypes")
    public OrderEventPublisher(OrderEventOutbox outbox, KafkaTemplate kafkaTemplate) {
        this.outbox = outbox;
        this.kafkaTemplate = kafkaTemplate;
    }

    @Scheduled(fixedDelayString = "${hmdp.kafka.publish-delay-ms:1000}")
    @SuppressWarnings("unchecked")
    public void flush() {
        for (OrderEventOutbox.OutboxEvent event : outbox.pending(batchSize)) {
            try {
                kafkaTemplate.send(event.getTopic(), event.getEventKey(), event.getPayload())
                        .get(10, TimeUnit.SECONDS);
                outbox.markDone(event.getEventId());
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return;
            } catch (Exception failure) {
                Throwable cause = failure.getCause() == null ? failure : failure.getCause();
                outbox.markFailed(event.getEventId(), cause.getClass().getSimpleName() + ": " + cause.getMessage());
                log.warn("订单事件 {} 投递 Kafka 失败，等待重试：{}", event.getEventKey(), cause.toString());
            }
        }
    }
}
