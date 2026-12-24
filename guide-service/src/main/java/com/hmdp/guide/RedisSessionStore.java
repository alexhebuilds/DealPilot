package com.hmdp.guide;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.lettuce.core.*;
import io.lettuce.core.api.StatefulRedisConnection;
import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.UUID;

@Component
@ConditionalOnProperty(name="hmdp.guide.shared-sessions",havingValue="true")
final class RedisSessionStore implements AutoCloseable {
    static final class Busy extends RuntimeException {}
    private static final String WRITE = """
            if redis.call('GET',KEYS[1]) ~= ARGV[1] then return 0 end
            if ARGV[2] == '' then redis.call('DEL',KEYS[2])
            else redis.call('SET',KEYS[2],ARGV[2],'EX',ARGV[3]) end
            return 1
            """;
    private static final String RELEASE = """
            if redis.call('GET',KEYS[1]) == ARGV[1] then return redis.call('DEL',KEYS[1]) end
            return 0
            """;
    private final RedisClient client;
    private final StatefulRedisConnection<String,String> connection;
    private final ObjectMapper mapper;
    private final int ttl,leaseSeconds;

    @Autowired
    RedisSessionStore(@Value("${spring.redis.host:127.0.0.1}") String host,
                      @Value("${spring.redis.port:6379}") int port,
                      @Value("${spring.redis.password:}") String password,
                      @Value("${hmdp.guide.session-ttl-seconds:1800}") int ttl,ObjectMapper mapper) {
        this(host,port,password,ttl,60,mapper);
    }

    RedisSessionStore(String host,int port,String password,int ttl,int leaseSeconds,ObjectMapper mapper) {
        if (ttl<1 || leaseSeconds<1) throw new IllegalArgumentException("会话有效期必须为正数");
        this.mapper=mapper;
        this.ttl=ttl;
        this.leaseSeconds=leaseSeconds;
        var uri=RedisURI.Builder.redis(host,port).withTimeout(Duration.ofSeconds(1));
        if (!password.isEmpty()) uri.withPassword(password.toCharArray());
        client=RedisClient.create(uri.build());
        try { connection=client.connect(); }
        catch (RuntimeException e) { client.shutdown(); throw e; }
    }

    Lease acquire(String key) {
        Lease lease=new Lease("guide:session:{"+key+"}");
        if (!"OK".equals(connection.sync().set(lease.lock,lease.owner,SetArgs.Builder.nx().ex(leaseSeconds))))
            throw new Busy();
        return lease;
    }

    final class Lease implements AutoCloseable {
        private final String lock,state;
        private final String owner=UUID.randomUUID().toString();

        private Lease(String key) {
            lock=key+":lock";
            state=key+":state";
        }

        Conversation read() {
            String data=connection.sync().get(state);
            return data==null ? null : Conversation.decode(mapper,data);
        }

        void commit(Conversation memory) {
            Long written=connection.sync().eval(WRITE,ScriptOutputType.INTEGER,new String[]{lock,state},
                    owner,memory==null?"":memory.encode(mapper),Integer.toString(ttl));
            if (!Long.valueOf(1).equals(written)) throw new Busy();
        }

        @Override public void close() {
            connection.sync().eval(RELEASE,ScriptOutputType.INTEGER,new String[]{lock},owner);
        }
    }

    @Override @PreDestroy public void close() {
        try { connection.close(); } finally { client.shutdown(); }
    }
}
