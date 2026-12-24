package com.hmdp.event;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.hmdp.entity.VoucherOrder;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Transactional outbox for order domain events.
 * The row is written in the same transaction as tb_voucher_order, so Kafka
 * delivery can be retried without losing events when the broker is unavailable.
 */
@Slf4j
@Component
@ConditionalOnProperty(name = "hmdp.kafka.enabled", havingValue = "true")
public class OrderEventOutbox {
    private final JdbcTemplate db;
    private final ObjectMapper mapper;

    @Value("${hmdp.kafka.order-topic:hmdp.order.events}")
    private String topic;

    public OrderEventOutbox(JdbcTemplate db, ObjectMapper mapper) {
        this.db = db;
        this.mapper = mapper;
    }

    public String enqueueOrderCreated(VoucherOrder order) {
        String eventKey = "order:" + order.getId() + ":created";
        Map<String, Object> event = new LinkedHashMap<>();
        event.put("eventKey", eventKey);
        event.put("type", "ORDER_CREATED");
        event.put("orderId", order.getId());
        event.put("userId", order.getUserId());
        event.put("voucherId", order.getVoucherId());
        event.put("occurredAt", Instant.now().toString());
        String payload;
        try {
            payload = mapper.writeValueAsString(event);
        } catch (Exception e) {
            throw new IllegalStateException("订单事件序列化失败", e);
        }
        // INSERT IGNORE keeps the outbox entry unique if the order creation is replayed.
        db.update("INSERT IGNORE INTO order_event_outbox(event_key, topic, payload) VALUES(?,?,?)",
                eventKey, topic, payload);
        return eventKey;
    }

    public List<OutboxEvent> pending(int limit) {
        return db.query("SELECT event_id, event_key, topic, payload, retry_count FROM order_event_outbox " +
                        "WHERE status='PENDING' ORDER BY event_id LIMIT ?",
                (rs, rowNum) -> new OutboxEvent(rs.getLong(1), rs.getString(2), rs.getString(3),
                        rs.getString(4), rs.getInt(5)), limit);
    }

    public void markDone(long eventId) {
        db.update("UPDATE order_event_outbox SET status='DONE', last_error=NULL WHERE event_id=? AND status='PENDING'",
                eventId);
    }

    public void markFailed(long eventId, String error) {
        String message = error == null ? "unknown" : error;
        if (message.length() > 500) message = message.substring(0, 500);
        db.update("UPDATE order_event_outbox SET retry_count=retry_count+1, last_error=? " +
                "WHERE event_id=? AND status='PENDING'", message, eventId);
    }

    public static final class OutboxEvent {
        private final long eventId;
        private final String eventKey;
        private final String topic;
        private final String payload;
        private final int retryCount;

        public OutboxEvent(long eventId, String eventKey, String topic, String payload, int retryCount) {
            this.eventId = eventId;
            this.eventKey = eventKey;
            this.topic = topic;
            this.payload = payload;
            this.retryCount = retryCount;
        }

        public long getEventId() { return eventId; }
        public String getEventKey() { return eventKey; }
        public String getTopic() { return topic; }
        public String getPayload() { return payload; }
        public int getRetryCount() { return retryCount; }
    }
}
