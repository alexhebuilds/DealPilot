package com.hmdp.service.impl;

import io.lettuce.core.RedisClient;
import io.lettuce.core.ScriptOutputType;
import io.lettuce.core.api.sync.RedisCommands;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;

@EnabledIfSystemProperty(named = "redis.exe", matches = ".+")
class SeckillRedisTest {
    @Test
    void admissionAndCompensation(@TempDir Path dir) throws Exception {
        int port;
        try (ServerSocket s = new ServerSocket(0)) { port = s.getLocalPort(); }
        Process server = new ProcessBuilder(System.getProperty("redis.exe"), "--bind", "127.0.0.1",
                "--port", String.valueOf(port), "--appendonly", "no").directory(dir.toFile()).start();
        RedisClient client = RedisClient.create("redis://127.0.0.1:" + port);
        try {
            Thread.sleep(800);
            assertTrue(server.isAlive());
            RedisCommands<String, String> redis = client.connect().sync();
            String lua = script("seckill");
            redis.set("seckill:stock:7", "100");
            assertEquals(3, admit(redis, lua, 1, 100));
            redis.hset("seckill:activity:7", "begin", "100");
            redis.hset("seckill:activity:7", "end", "200");
            redis.hset("seckill:activity:7", "status", "2");
            assertEquals(3, admit(redis, lua, 1, 100));
            redis.hset("seckill:activity:7", "status", "1");
            assertEquals(4, admit(redis, lua, 1, 99));
            assertEquals(5, admit(redis, lua, 1, 200));
            redis.del("seckill:stock:7");
            assertEquals(3, admit(redis, lua, 1, 100));
            redis.set("seckill:stock:7", "100");
            assertEquals(0, admit(redis, lua, 1, 100));
            assertEquals(2, admit(redis, lua, 1, 101));
            String finish = script("finish-order");
            for (int i = 0; i < 2; i++) {
                redis.eval(finish, ScriptOutputType.INTEGER, new String[0], "7","1","10001","NO_STOCK");
            }
            assertEquals("100", redis.get("seckill:stock:7"));
            assertFalse(redis.sismember("seckill:order:7", "1"));
            assertEquals(3, admit(redis, lua, 2, 199));
            redis.hset("seckill:activity:7", "status", "1");
            redis.hset("seckill:activity:7", "begin", "100");
            redis.hset("seckill:activity:7", "end", "200");
            assertEquals(3, admit(redis, lua, 2, 199));
            redis.del("seckill:blocked:7");
            long accepted = IntStream.rangeClosed(2, 1001).parallel()
                    .filter(i -> admit(redis, lua, i, 199) == 0).count();
            assertEquals(100, accepted);
            assertEquals("0", redis.get("seckill:stock:7"));
            assertEquals(101L, redis.xlen("stream.orders").longValue());
        } finally {
            client.shutdown();
            server.destroyForcibly().waitFor();
        }
    }

    private long admit(RedisCommands<String, String> redis, String lua, int user, int time) {
        return redis.<Long>eval(lua, ScriptOutputType.INTEGER, new String[0],
                "7", "" + user, "" + (10000 + user), "" + time);
    }

    private String script(String name) throws Exception {
        return new String(Files.readAllBytes(Paths.get("src/main/resources/" + name + ".lua")), "UTF-8");
    }
}
