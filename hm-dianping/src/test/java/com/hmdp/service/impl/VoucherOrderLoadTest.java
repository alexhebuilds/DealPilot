package com.hmdp.service.impl;

import com.hmdp.dto.Result;
import com.hmdp.dto.UserDTO;
import com.hmdp.entity.Voucher;
import com.hmdp.service.IVoucherOrderService;
import com.hmdp.service.IVoucherService;
import com.hmdp.utils.UserHolder;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.data.redis.connection.stream.ReadOffset;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;

import java.nio.file.*;
import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;

@EnabledIfSystemProperty(named="phase1.mysqlPort", matches="[0-9]+")
@EnabledIfSystemProperty(named="redis.exe", matches=".+")
class VoucherOrderLoadTest {
    private final List<String> raw = new ArrayList<>();
    private final List<String> summary = new ArrayList<>();

    @Test
    void compareConsumers(@TempDir Path dir) throws Exception {
        raw.add("round,threads,workers,users,request,user,outcome,us");
        summary.add("round,threads,workers,users,requests,accepted,duplicate,soldOut,p95us,maxUs,admitMs,drainMs,orders,dbStock,redisStock,pending");
        VoucherOrderIntegrationTest.isolated(dir, (ctx,sql) -> {
            StringRedisTemplate redis = ctx.getBean(StringRedisTemplate.class);
            redis.opsForStream().createGroup("stream.orders",ReadOffset.from("0"),"g1");
            IVoucherOrderService orders = ctx.getBean(IVoucherOrderService.class);
            VoucherOrderConsumer first = new VoucherOrderConsumer(redis,orders);
            first.start();
            try {
                scenario(ctx,sql,0,16,1,1000);
                for (int round=1;round<=3;round++) {
                    scenario(ctx,sql,round,8,1,1000);
                    scenario(ctx,sql,round,32,1,50);
                    if (round%2==1) scenario(ctx,sql,round,32,1,1000);
                    VoucherOrderConsumer second = new VoucherOrderConsumer(redis,orders);
                    second.start();
                    try { scenario(ctx,sql,round,32,2,1000); }
                    finally { second.stop(); }
                    if (round%2==0) scenario(ctx,sql,round,32,1,1000);
                }
            } finally { first.stop(); }
        });
        Files.write(Paths.get("target/requests.csv"),raw);
        Files.write(Paths.get("target/summary.csv"),summary);
    }

    private void scenario(ConfigurableApplicationContext ctx,JdbcTemplate sql,int round,
                          int threads,int workers,int users) throws Exception {
        StringRedisTemplate redis = ctx.getBean(StringRedisTemplate.class);
        IVoucherOrderService orders = ctx.getBean(IVoucherOrderService.class);
        Voucher v = new Voucher();
        v.setShopId(1L);
        v.setTitle("load");
        v.setType(1);
        v.setPayValue(8000L);
        v.setActualValue(10000L);
        v.setStock(100);
        v.setBeginTime(LocalDateTime.now().minusMinutes(5));
        v.setEndTime(LocalDateTime.now().plusMinutes(5));
        ctx.getBean(IVoucherService.class).addSeckillVoucher(v);
        Long id = v.getId();
        String prefix = round+","+threads+","+workers+","+users+",";
        int n = 1000;
        long[] elapsed = new long[n];
        String[] outcomes = new String[n];
        String[] tickets = new String[n];
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads), go = new CountDownLatch(1);
        List<Future<?>> tasks = new ArrayList<>();
        long start;
        try {
            for (int k=0;k<threads;k++) {
                final int lane=k;
                tasks.add(pool.submit(() -> {
                    ready.countDown();
                    go.await();
                    for (int i=lane;i<n;i+=threads) {
                        UserDTO user = new UserDTO();
                        user.setId(1L+i%users);
                        UserHolder.saveUser(user);
                        try {
                            long before=System.nanoTime();
                            Result result=orders.seckillVoucher(id);
                            elapsed[i]=(System.nanoTime()-before)/1000;
                            if (result.getSuccess()) {
                                outcomes[i]="accepted";
                                tickets[i]=(String) result.getData();
                            } else if ("库存不足".equals(result.getErrorMsg())) outcomes[i]="soldOut";
                            else if ("禁止重复下单".equals(result.getErrorMsg())) outcomes[i]="duplicate";
                            else fail("Unexpected rejection: "+result.getErrorMsg());
                        } finally { UserHolder.removeUser(); }
                    }
                    return null;
                }));
            }
            assertTrue(ready.await(10,TimeUnit.SECONDS));
            start=System.nanoTime();
            go.countDown();
            for (Future<?> task:tasks) task.get(45,TimeUnit.SECONDS);
        } finally { pool.shutdownNow(); }
        long admit=(System.nanoTime()-start)/1000000;
        int expected=Math.min(users,100);
        List<String> results=Arrays.asList(outcomes);
        int accepted=Collections.frequency(results,"accepted");
        int duplicate=Collections.frequency(results,"duplicate");
        int sold=Collections.frequency(results,"soldOut");
        assertEquals(expected,accepted);
        assertEquals(n-users,duplicate);
        assertEquals(users-expected,sold);
        int count;
        long pending;
        do {
            count=sql.queryForObject("SELECT COUNT(*) FROM tb_voucher_order WHERE voucher_id=?",Integer.class,id);
            pending=redis.opsForStream().pending("stream.orders","g1").getTotalPendingMessages();
            if (count==expected && pending==0) break;
            assertTrue(System.nanoTime()-start<TimeUnit.SECONDS.toNanos(60),"未能排空队列");
            Thread.sleep(10);
        } while (true);
        long drain=(System.nanoTime()-start)/1000000;
        int stock=sql.queryForObject("SELECT stock FROM tb_seckill_voucher WHERE voucher_id=?",Integer.class,id);
        String cached=redis.opsForValue().get("seckill:stock:"+id);
        assertEquals(100-expected,stock);
        assertEquals(String.valueOf(stock),cached);
        assertEquals(expected,sql.queryForObject("SELECT COUNT(DISTINCT user_id) FROM tb_voucher_order WHERE voucher_id=?",Integer.class,id).intValue());
        Map<String,Long> committed=new HashMap<>();
        sql.query("SELECT id,user_id FROM tb_voucher_order WHERE voucher_id=?",rs -> {
            committed.put(rs.getString(1),rs.getLong(2));
        },id);
        for (int i=0;i<n;i++) {
            if (tickets[i]!=null) {
                assertEquals(Long.valueOf(1L+i%users),committed.remove(tickets[i]));
                assertEquals("SUCCESS",redis.opsForHash().get("seckill:receipt:"+tickets[i],"state"));
            }
            raw.add(prefix+i+","+(1+i%users)+","+outcomes[i]+","+elapsed[i]);
        }
        assertTrue(committed.isEmpty());
        Arrays.sort(elapsed);
        summary.add(prefix+n+","+accepted+","+duplicate+","+sold+","+elapsed[949]+","+elapsed[999]+","+
                admit+","+drain+","+count+","+stock+","+cached+","+pending);
    }
}
