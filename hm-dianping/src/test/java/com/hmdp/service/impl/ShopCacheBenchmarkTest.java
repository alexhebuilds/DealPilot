package com.hmdp.service.impl;

import com.hmdp.entity.Shop;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.data.redis.core.*;
import static org.junit.jupiter.api.Assertions.*;

@EnabledIfSystemProperty(named="phase1.mysqlPort",matches="[0-9]+")
@EnabledIfSystemProperty(named="redis.exe",matches=".+")
class ShopCacheBenchmarkTest {
    private static int calls(StringRedisTemplate redis,String command) {
        Properties stats = redis.execute((RedisCallback<Properties>) c -> c.info("commandstats"));
        return Integer.parseInt(stats.getProperty("cmdstat_"+command,"calls=0").split(",")[0].substring(6));
    }

    @Test void compare(@TempDir Path dir) throws Exception {
        VoucherOrderIntegrationTest.isolated(dir,(context,db)->{
            StringRedisTemplate redis=context.getBean(StringRedisTemplate.class);
            db.execute("CREATE TABLE cache_fixture(id INT PRIMARY KEY,name VARCHAR(64))");
            for(int i=1;i<=32;i++) db.update("INSERT INTO cache_fixture VALUES (?,?)",i,"shop"+i);
            List<String> lines=new ArrayList<>();
            lines.add("round,local,requests,p50ns,p95ns,p99ns,mget,evalsha,eval,db,localHits,totalHits,visibleUs");
            ExecutorService pool=Executors.newFixedThreadPool(8);
            try {
                for(int round=0;round<=3;round++) for(int mode=0;mode<2;mode++) {
                    boolean local=(round+mode)%2==0;
                    ShopCacheStore store=new ShopCacheStore(redis,new ShopDetailCache());
                    ShopCacheStore writer=new ShopCacheStore(redis,new ShopDetailCache());
                    for(long id=1;id<=32;id++) writer.invalidate(id);
                    AtomicInteger loads=new AtomicInteger();
                    int reads=calls(redis,"mget"), scripts=calls(redis,"evalsha"), eval=calls(redis,"eval");
                    long[] ns=new long[4096];
                    List<Future<?>> tasks=new ArrayList<>();
                    for(int t=0;t<8;t++) {
                        final int lane=t;
                        tasks.add(pool.submit(()->{
                            for(int i=lane;i<ns.length;i+=8) {
                                long id=i%32+1;
                                long start=System.nanoTime();
                                Shop shop=store.get(id,local,()->{
                                    loads.incrementAndGet();
                                    Shop s=new Shop();
                                    s.setName(db.queryForObject("SELECT name FROM cache_fixture WHERE id=?",String.class,id));
                                    return s;
                                });
                                ns[i]=System.nanoTime()-start;
                                assertEquals("shop"+id,shop.getName());
                            }
                        }));
                    }
                    for(Future<?> task:tasks) task.get(60,TimeUnit.SECONDS);
                    Arrays.sort(ns);
                    reads=calls(redis,"mget")-reads;
                    scripts=calls(redis,"evalsha")-scripts;
                    eval=calls(redis,"eval")-eval;
                    org.springframework.data.redis.listener.RedisMessageListenerContainer listener=store.shopInvalidations(redis.getConnectionFactory());
                    listener.afterPropertiesSet();
                    listener.start();
                    try {
                        db.update("UPDATE cache_fixture SET name='new' WHERE id=1");
                        long start=System.nanoTime();
                        writer.invalidate(1L);
                        while(!"new".equals(store.get(1L,local,()->{
                            Shop shop=new Shop();
                            shop.setName(db.queryForObject("SELECT name FROM cache_fixture WHERE id=1",String.class));
                            return shop;
                        }).getName())) {
                            assertTrue(System.nanoTime()-start<TimeUnit.SECONDS.toNanos(14));
                            Thread.sleep(1);
                        }
                        long elapsed=(System.nanoTime()-start)/1000;
                        if(round>0) lines.add(round+","+local+","+ns.length+","+ns[2047]+","+ns[3891]+","+ns[4055]+","+
                                reads+","+scripts+","+eval+","+loads.get()+","+(ns.length-reads)+","+(ns.length-loads.get())+","+elapsed);
                    } finally {
                        listener.destroy();
                        db.update("UPDATE cache_fixture SET name='shop1' WHERE id=1");
                    }
                }
            } finally { pool.shutdownNow(); }
            Files.write(Paths.get("../docs/evaluation/cache-reads.csv"),lines);
        });
    }
}
