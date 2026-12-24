package com.hmdp.event;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.annotation.EnableKafka;
import org.springframework.scheduling.annotation.EnableScheduling;

@Configuration
@ConditionalOnProperty(name = "hmdp.kafka.enabled", havingValue = "true")
@EnableKafka
@EnableScheduling
public class KafkaOrderEventConfig {
}
