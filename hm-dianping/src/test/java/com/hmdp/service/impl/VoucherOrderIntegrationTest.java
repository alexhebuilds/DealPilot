package com.hmdp.service.impl;

import com.hmdp.dto.Result;
import com.hmdp.dto.UserDTO;
import com.hmdp.entity.VoucherOrder;
import com.hmdp.entity.Voucher;
import com.hmdp.service.IVoucherService;
import java.time.LocalDateTime;
import com.hmdp.service.IVoucherOrderService;
import com.hmdp.utils.RedisIdWorker;
import com.hmdp.utils.UserHolder;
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
import org.springframework.data.redis.connection.stream.*;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;

import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.sql.Connection;
import java.sql.DriverManager;
import java.time.Duration;
import java.util.UUID;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;

@EnabledIfSystemProperty(named = "phase1.mysqlPort", matches = "[0-9]+")
@EnabledIfSystemProperty(named = "redis.exe", matches = ".+")
class VoucherOrderIntegrationTest {
    @Configuration
    @EnableAutoConfiguration
    @MapperScan("com.hmdp.mapper")
    @Import({VoucherOrderServiceImpl.class, SeckillVoucherServiceImpl.class, VoucherServiceImpl.class, RedisIdWorker.class,
            com.hmdp.marketing.CampaignService.class, com.hmdp.marketing.CampaignPublisher.class})
    static class TestConfig {}

    @Test
    void transactionAndRecovery(@TempDir Path dir) throws Exception {
        isolated(dir, this::verifyFlow);
    }

    interface Scenario {
        void run(ConfigurableApplicationContext ctx, JdbcTemplate sql) throws Exception;
    }

    static void isolated(Path dir, Scenario scenario) throws Exception {
        int port;
        try (ServerSocket s = new ServerSocket(0)) { port = s.getLocalPort(); }
        Process server = new ProcessBuilder(System.getProperty("redis.exe"), "--bind", "127.0.0.1",
                "--port", String.valueOf(port)).directory(dir.toFile()).start();
        String base = "jdbc:mysql://127.0.0.1:" + Integer.getInteger("phase1.mysqlPort") + "/";
        String schema = "phase1_" + UUID.randomUUID().toString().replace("-", "");
        try (Connection admin = DriverManager.getConnection(base, "root", "")) {
            admin.createStatement().execute("CREATE DATABASE " + schema);
            try (ConfigurableApplicationContext ctx = new SpringApplicationBuilder(TestConfig.class)
                    .web(WebApplicationType.NONE).run("--spring.config.name=phase1-test",
                            "--spring.datasource.url=" + base + schema, "--spring.datasource.username=root",
                            "--spring.datasource.password=", "--spring.redis.host=127.0.0.1",
                            "--spring.redis.port=" + port, "--spring.redis.database=0")) {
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
                scenario.run(ctx, sql);
            } finally {
                admin.createStatement().execute("DROP DATABASE " + schema);
            }
        } finally {
            server.destroyForcibly().waitFor();
            UserHolder.removeUser();
        }
    }

    void verifyFlow(ConfigurableApplicationContext ctx, JdbcTemplate sql) {
        IVoucherOrderService orders = ctx.getBean(IVoucherOrderService.class);
        StringRedisTemplate redis = ctx.getBean(StringRedisTemplate.class);
        VoucherOrderConsumer worker = new VoucherOrderConsumer(redis, orders);
        Voucher voucher = new Voucher();
        voucher.setShopId(1L);
        voucher.setTitle("phase1");
        voucher.setType(1);
        voucher.setPayValue(8000L);
        voucher.setActualValue(10000L);
        voucher.setStock(100);
        voucher.setBeginTime(LocalDateTime.now().minusMinutes(5));
        voucher.setEndTime(LocalDateTime.now().plusMinutes(5));
        ctx.getBean(IVoucherService.class).addSeckillVoucher(voucher);
        Long voucherId = voucher.getId();
        assertEquals("100", redis.opsForValue().get("seckill:stock:" + voucherId));
        login(1);
        Long first = Long.valueOf((String) orders.seckillVoucher(voucherId).getData());
        assertEquals("PROCESSING", orders.orderStatus(first).getData());
        assertFalse(orders.seckillVoucher(voucherId).getSuccess());
        redis.opsForStream().createGroup("stream.orders", ReadOffset.from("0"), "g1");
        // 模拟旧消费者已提交数据库，但未更新回执、未 ACK 就退出
        redis.opsForStream().read(Consumer.from("g1", "old"), StreamReadOptions.empty().count(1),
                StreamOffset.create("stream.orders", ReadOffset.lastConsumed()));
        VoucherOrder order = new VoucherOrder();
        order.setId(first);
        order.setUserId(1L);
        order.setVoucherId(voucherId);
        sql.execute("CREATE TRIGGER fail_once BEFORE INSERT ON tb_voucher_order FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='test'");
        assertThrows(org.springframework.dao.DataAccessException.class, () -> orders.createVoucherOrder(order));
        assertEquals(100, stock(sql));
        sql.execute("DROP TRIGGER fail_once");
        assertEquals(IVoucherOrderService.Outcome.SUCCESS, orders.createVoucherOrder(order));
        new VoucherOrderConsumer(redis, orders).recover(Duration.ofMillis(1));
        assertEquals(99, stock(sql));
        assertEquals("SUCCESS", orders.orderStatus(first).getData());
        assertEquals("SUCCESS", redis.opsForHash().get("seckill:receipt:" + first, "state"));
        long accepted = IntStream.rangeClosed(2, 1000).parallel().filter(i -> {
            login(i);
            try { return orders.seckillVoucher(voucherId).getSuccess(); }
            finally { UserHolder.removeUser(); }
        }).count();
        assertEquals(99, accepted);
        for (int batch = 0; batch < 5; batch++) worker.readBatch();
        assertEquals(0, stock(sql));
        assertEquals(100, sql.queryForObject("SELECT COUNT(DISTINCT user_id) FROM tb_voucher_order", Integer.class).intValue());
        assertEquals(0L, redis.opsForStream().pending("stream.orders", "g1").getTotalPendingMessages());
        // 人为制造 Redis 与 MySQL 相差一张券，验证不能多落单
        login(1001);
        redis.opsForValue().set("seckill:stock:" + voucherId, "1");
        Result extra = orders.seckillVoucher(voucherId);
        worker.readBatch();
        assertEquals("FAILED", orders.orderStatus(Long.valueOf((String) extra.getData())).getData());
        assertEquals("1", redis.opsForValue().get("seckill:stock:" + voucherId));
        assertFalse(orders.seckillVoucher(voucherId).getSuccess(), "数据库缺货后暂停受理");
        assertEquals("NO_STOCK", redis.opsForValue().get("seckill:blocked:"+voucherId));
        java.util.Map<String,String> receipt = new java.util.HashMap<>();
        receipt.put("user","1001");
        receipt.put("voucher",voucherId.toString());
        receipt.put("state","PROCESSING");
        redis.opsForHash().putAll("seckill:receipt:8855", receipt);
        java.util.Map<String,String> message = new java.util.HashMap<>();
        message.put("id","8855");
        message.put("userId","1001");
        message.put("voucherId",voucherId.toString());
        redis.opsForStream().add("stream.orders", message);
        sql.execute("CREATE TRIGGER reject_order BEFORE INSERT ON tb_voucher_order FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='test'");
        sql.update("UPDATE tb_seckill_voucher SET stock=1");
        worker.readBatch();
        for (int i = 0; i < 4; i++) {
            try { Thread.sleep(15); } catch (InterruptedException e) { throw new AssertionError(e); }
            worker.recover(Duration.ofMillis(1));
        }
        assertEquals(1L, redis.opsForStream().size("stream.orders.review").longValue());
        assertEquals("REVIEW_REQUIRED", orders.orderStatus(8855L).getData());
        sql.execute("DROP TRIGGER reject_order");
        redis.opsForStream().add("stream.orders", message);
        worker.readBatch();
        assertEquals("SUCCESS",orders.orderStatus(8855L).getData());
        assertEquals(0L, redis.opsForStream().pending("stream.orders", "g1").getTotalPendingMessages());
        assertEquals(101, sql.queryForObject("SELECT COUNT(*) FROM tb_voucher_order", Integer.class).intValue());
    }

    private int stock(JdbcTemplate sql) {
        return sql.queryForObject("SELECT stock FROM tb_seckill_voucher", Integer.class);
    }

    private void login(long id) {
        UserDTO user = new UserDTO();
        user.setId(id);
        UserHolder.saveUser(user);
    }
}
