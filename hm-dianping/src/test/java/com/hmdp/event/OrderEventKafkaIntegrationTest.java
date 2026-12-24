package com.hmdp.event;

import com.hmdp.entity.Voucher;
import com.hmdp.entity.VoucherOrder;
import com.hmdp.service.IVoucherOrderService;
import com.hmdp.service.IVoucherService;
import com.hmdp.service.impl.SeckillVoucherServiceImpl;
import com.hmdp.service.impl.VoucherOrderServiceImpl;
import com.hmdp.service.impl.VoucherServiceImpl;
import com.hmdp.utils.RedisIdWorker;
import org.apache.kafka.clients.admin.AdminClient;
import org.apache.kafka.clients.admin.AdminClientConfig;
import org.apache.kafka.clients.admin.NewTopic;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.sql.Connection;
import java.sql.DriverManager;
import java.time.LocalDateTime;
import java.util.Collections;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

@EnabledIfSystemProperty(named = "kafka.bootstrap", matches = ".+")
@EnabledIfSystemProperty(named = "phase1.mysqlPort", matches = "[0-9]+")
@EnabledIfSystemProperty(named = "redis.exe", matches = ".+")
class OrderEventKafkaIntegrationTest {
    @Configuration
    @EnableAutoConfiguration
    @MapperScan("com.hmdp.mapper")
    @Import({VoucherOrderServiceImpl.class, SeckillVoucherServiceImpl.class, VoucherServiceImpl.class,
            RedisIdWorker.class, OrderEventOutbox.class, OrderEventPublisher.class,
            OrderEventKafkaConsumer.class, KafkaOrderEventConfig.class})
    static class TestConfig {}

    @Test
    void orderCreatedEventIsPublishedConsumedAndIdempotent(@TempDir Path dir) throws Exception {
        String bootstrap = System.getProperty("kafka.bootstrap");
        String topic = "hmdp.order.events.test." + UUID.randomUUID().toString().replace("-", "");
        String group = "hmdp-order-event-test-" + UUID.randomUUID().toString().replace("-", "");
        Properties adminProps = new Properties();
        adminProps.put(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrap);
        try (AdminClient admin = AdminClient.create(adminProps)) {
            admin.createTopics(Collections.singletonList(new NewTopic(topic, 1, (short) 1)))
                    .all().get(15, TimeUnit.SECONDS);
        }

        int port;
        try (ServerSocket s = new ServerSocket(0)) { port = s.getLocalPort(); }
        Process server = new ProcessBuilder(System.getProperty("redis.exe"), "--bind", "127.0.0.1",
                "--port", String.valueOf(port)).directory(dir.toFile()).start();
        String base = "jdbc:mysql://127.0.0.1:" + Integer.getInteger("phase1.mysqlPort") + "/";
        String schema = "phase1_kafka_" + UUID.randomUUID().toString().replace("-", "");
        try (Connection adminDb = DriverManager.getConnection(base, "root", "")) {
            adminDb.createStatement().execute("CREATE DATABASE " + schema);
            try (ConfigurableApplicationContext ctx = new SpringApplicationBuilder(TestConfig.class)
                    .web(WebApplicationType.NONE).run(
                            "--spring.config.name=phase1-test",
                            "--spring.datasource.url=" + base + schema,
                            "--spring.datasource.username=root",
                            "--spring.datasource.password=",
                            "--spring.redis.host=127.0.0.1",
                            "--spring.redis.port=" + port,
                            "--spring.kafka.bootstrap-servers=" + bootstrap,
                            "--spring.kafka.producer.key-serializer=org.apache.kafka.common.serialization.StringSerializer",
                            "--spring.kafka.producer.value-serializer=org.apache.kafka.common.serialization.StringSerializer",
                            "--spring.kafka.consumer.key-deserializer=org.apache.kafka.common.serialization.StringDeserializer",
                            "--spring.kafka.consumer.value-deserializer=org.apache.kafka.common.serialization.StringDeserializer",
                            "--spring.kafka.consumer.auto-offset-reset=earliest",
                            "--spring.kafka.consumer.enable-auto-commit=false",
                            "--spring.kafka.consumer.group-id=" + group,
                            "--spring.kafka.listener.ack-mode=manual_immediate",
                            "--hmdp.kafka.enabled=true",
                            "--hmdp.kafka.order-topic=" + topic,
                            "--hmdp.kafka.consumer-group=" + group,
                            "--hmdp.kafka.publish-delay-ms=200")) {
                assertTrue(server.isAlive());
                JdbcTemplate sql = ctx.getBean(JdbcTemplate.class);
                assertEquals(schema, sql.queryForObject("SELECT DATABASE()", String.class));
                String ddl = new String(Files.readAllBytes(Paths.get("../hmdp.sql")), "UTF-8");
                for (String table : new String[]{"tb_seckill_voucher", "tb_voucher_order", "tb_voucher"}) {
                    int start = ddl.indexOf("CREATE TABLE `" + table + "`");
                    sql.execute(ddl.substring(start, ddl.indexOf(';', ddl.indexOf(") ENGINE", start))));
                }
                String migration = new String(Files.readAllBytes(Paths.get("src/main/resources/db/phase1.sql")), "UTF-8");
                sql.execute(migration.substring(migration.indexOf("ALTER TABLE")));
                String phase5 = new String(Files.readAllBytes(Paths.get("src/main/resources/db/phase5.sql")), "UTF-8");
                for (String statement : phase5.split(";")) {
                    if (!statement.trim().isEmpty()) sql.execute(statement.trim());
                }

                Voucher voucher = new Voucher();
                voucher.setShopId(1L);
                voucher.setTitle("kafka-event");
                voucher.setType(1);
                voucher.setPayValue(8000L);
                voucher.setActualValue(10000L);
                voucher.setStock(100);
                voucher.setBeginTime(LocalDateTime.now().minusMinutes(5));
                voucher.setEndTime(LocalDateTime.now().plusMinutes(5));
                ctx.getBean(IVoucherService.class).addSeckillVoucher(voucher);
                Long voucherId = voucher.getId();

                IVoucherOrderService orders = ctx.getBean(IVoucherOrderService.class);
                VoucherOrder order = new VoucherOrder();
                order.setId(9001L);
                order.setUserId(42L);
                order.setVoucherId(voucherId);
                assertEquals(IVoucherOrderService.Outcome.SUCCESS, orders.createVoucherOrder(order));

                String eventKey = "order:9001:created";
                String status = null;
                int consumed = 0;
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
                while (System.nanoTime() < deadline) {
                    status = sql.queryForObject("SELECT status FROM order_event_outbox WHERE event_key=?",
                            String.class, eventKey);
                    consumed = sql.queryForObject("SELECT COUNT(*) FROM order_event_consumed WHERE event_key=?",
                            Integer.class, eventKey);
                    if ("DONE".equals(status) && consumed == 1) break;
                    Thread.sleep(100);
                }
                assertEquals("DONE", status, "outbox event should be published to Kafka");
                assertEquals(1, consumed, "consumer should record the event exactly once");
                assertEquals(42L, sql.queryForObject(
                        "SELECT user_id FROM order_event_consumed WHERE event_key=?", Long.class, eventKey));
                assertEquals(voucherId, sql.queryForObject(
                        "SELECT voucher_id FROM order_event_consumed WHERE event_key=?", Long.class, eventKey));

                // Replaying order creation must not create a second outbox row or a second consumed record.
                assertEquals(IVoucherOrderService.Outcome.SUCCESS, orders.createVoucherOrder(order));
                Thread.sleep(800);
                assertEquals(1, sql.queryForObject("SELECT COUNT(*) FROM order_event_outbox", Integer.class));
                assertEquals(1, sql.queryForObject("SELECT COUNT(*) FROM order_event_consumed", Integer.class));
            } finally {
                adminDb.createStatement().execute("DROP DATABASE " + schema);
            }
        } finally {
            server.destroyForcibly().waitFor();
        }
    }
}
