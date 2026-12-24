package com.hmdp.event;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.support.Acknowledgment;
import org.springframework.stereotype.Component;

/**
 * Consumes order-created events from Kafka and records them in an idempotent
 * audit/notification projection. Manual acknowledgement is sent only after the
 * local database write succeeds; duplicate deliveries are ignored by event_key.
 */
@Slf4j
@Component
@ConditionalOnProperty(name = "hmdp.kafka.enabled", havingValue = "true")
public class OrderEventKafkaConsumer {
    private final JdbcTemplate db;
    private final ObjectMapper mapper;

    public OrderEventKafkaConsumer(JdbcTemplate db, ObjectMapper mapper) {
        this.db = db;
        this.mapper = mapper;
    }

    @KafkaListener(topics = "${hmdp.kafka.order-topic:hmdp.order.events}",
            groupId = "${hmdp.kafka.consumer-group:hmdp-order-event-audit}")
    public void onOrderEvent(ConsumerRecord<String, String> record, Acknowledgment ack) {
        JsonNode event;
        try {
            event = mapper.readTree(record.value());
        } catch (Exception e) {
            log.error("订单事件消息无法解析，offset={}，将重试：{}", record.offset(), record.value(), e);
            throw new IllegalStateException("订单事件消息无法解析", e);
        }
        String eventKey = event.path("eventKey").asText();
        Long orderId = requiredLong(event, "orderId");
        Long userId = requiredLong(event, "userId");
        Long voucherId = requiredLong(event, "voucherId");
        String type = event.path("type").asText("");
        if (eventKey.isEmpty() || !"ORDER_CREATED".equals(type)) {
            throw new IllegalArgumentException("无效的订单事件：" + record.value());
        }
        int inserted = db.update("INSERT IGNORE INTO order_event_consumed(event_key, order_id, user_id, voucher_id, payload) " +
                        "VALUES(?,?,?,?,?)", eventKey, orderId, userId, voucherId, record.value());
        if (inserted == 1) {
            log.info("订单事件已消费：{}，订单 {}，用户 {}，券 {}", eventKey, orderId, userId, voucherId);
        } else {
            log.info("订单事件重复投递已忽略：{}", eventKey);
        }
        ack.acknowledge();
    }

    private static Long requiredLong(JsonNode event, String field) {
        JsonNode value = event.path(field);
        if (!value.isNumber()) {
            throw new IllegalArgumentException("订单事件缺少字段：" + field);
        }
        return value.asLong();
    }
}
