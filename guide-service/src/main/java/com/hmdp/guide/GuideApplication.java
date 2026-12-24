package com.hmdp.guide;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;
import java.util.concurrent.Semaphore;
import java.util.function.BiConsumer;

@SpringBootApplication
@RestController
public class GuideApplication {
    public static void main(String[] args) { SpringApplication.run(GuideApplication.class,args); }

    private final ShoppingGuide guide;
    private final Catalog catalog;
    private final ObjectMapper mapper;
    private RedisSessionStore shared;

    @org.springframework.beans.factory.annotation.Autowired(required=false)
    void sharedSessions(RedisSessionStore store) { shared=store; }
    private final Semaphore slots = new Semaphore(2);
    private final Map<String,Conversation> history = Collections.synchronizedMap(new LinkedHashMap<>() {
        @Override protected boolean removeEldestEntry(Map.Entry<String,Conversation> e) { return size() > 64; }
    });
    private final Deque<Long> requests = new ArrayDeque<>();

    public GuideApplication(ShoppingGuide guide, Catalog catalog, ObjectMapper mapper) {
        this.guide = guide;
        this.catalog = catalog;
        this.mapper = mapper;
    }

    record Question(String text,UUID conversation) {}

    private synchronized boolean allowed() {
        long now = System.currentTimeMillis();
        while (!requests.isEmpty() && now - requests.peekFirst() >= 60000) requests.removeFirst();
        if (requests.size() >= 10) return false;
        requests.addLast(now);
        return true;
    }

    @PostMapping(value="/guide/chat",produces=MediaType.TEXT_EVENT_STREAM_VALUE)
    public ResponseEntity<StreamingResponseBody> chat(@RequestHeader(value="Authorization",defaultValue="") String token,
            @RequestBody Question q) throws NoSuchAlgorithmException {
        if (q.text() == null || q.text().isBlank() || q.text().length() > 500 || q.conversation() == null)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        try {
            if (!catalog.authenticated(token)) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        } catch (org.springframework.web.client.RestClientException unavailable) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
        }
        if (!allowed()) throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS);
        String key = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(token.getBytes(StandardCharsets.UTF_8))) + q.conversation();
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(output -> {
            BiConsumer<String,Object> send = (event,data) -> {
                try {
                    String line = "event: " + event + "\ndata: " + mapper.writeValueAsString(data) + "\n\n";
                    output.write(line.getBytes(StandardCharsets.UTF_8));
                    output.flush();
                } catch (IOException e) { throw new UncheckedIOException(e); }
            };
            if (!slots.tryAcquire()) {
                send.accept("error","导购正在忙，请稍后重试");
                return;
            }
            try {
                if (q.text().contains("收藏")) {
                    send.accept("start","local");
                    send.accept("tool","favorites");
                    send.accept("text",FavoriteInquiry.answer(catalog,token,q.text()));
                    send.accept("done",true);
                    return;
                }
                if (OrderInquiry.matches(q.text())) {
                    send.accept("start","local");
                    send.accept("tool","orderStatus");
                    send.accept("text",OrderInquiry.answer(catalog,token,q.text()));
                    send.accept("done",true);
                    return;
                }
                String command = q.text().strip();
                boolean prefs = Set.of("保存偏好","清除偏好","查看偏好").contains(command);
                send.accept("start",prefs ? "local" : "DeepSeek");
                try (var lease=shared==null ? null : shared.acquire(key)) {
                    processTurn(token,q,key,command,prefs,lease,send);
                }
                send.accept("done",true);
            } catch (RedisSessionStore.Busy busy) {
                send.accept("error","本轮未保存，会话正在处理其他请求或已超时，请稍后重试。");
            } catch (io.lettuce.core.RedisException unavailable) {
                send.accept("error","暂时无法确认会话状态，请稍后重试。");
            } catch (UncheckedIOException disconnected) {
                // 浏览器关闭了流
            } catch (RuntimeException e) {
                send.accept("error","查询中断，请稍后重试");
            } finally { slots.release(); }
        });
    }

    private void processTurn(String token,Question q,String key,String command,boolean prefs,
                             RedisSessionStore.Lease lease,BiConsumer<String,Object> send) {
        boolean clear=command.equals("清除偏好");
        Conversation memory=lease==null ? history.get(key) : clear ? null : lease.read();
        if (memory==null) {
            Conversation fresh=new Conversation();
            try {
                if (!clear) fresh.restore(catalog.preferences(token,q.conversation(),"读取",""));
            } catch (RuntimeException unavailable) {
                if (lease!=null) throw unavailable;
                send.accept("text","暂时无法恢复已保存偏好。");
            }
            memory=lease==null ? history.computeIfAbsent(key,ignored->fresh) : fresh;
        }
        synchronized (memory) {
            if (prefs) {
                String value=memory.snapshot();
                if (clear) {
                    catalog.preferences(token,q.conversation(),command,"");
                    if (lease==null) history.remove(key,memory);
                    else lease.commit(null);
                    send.accept("text","已清除本会话偏好和对话记忆。");
                } else if (command.equals("查看偏好")) {
                    send.accept("text","当前人数和总预算："+value.replace("|"," / "));
                } else if (value.equals("|")) {
                    send.accept("text","请先告诉我人数或总预算。");
                } else {
                    catalog.preferences(token,q.conversation(),command,value);
                    send.accept("text","已保存本会话的人数和总预算，7 天后过期。修改后请重新保存。");
                }
                return;
            }
            try {
                String answer=guide.reply(q.text(),memory,send);
                memory.finish(q.text(),answer);
                if (lease!=null) lease.commit(memory);
            } catch (RuntimeException failure) {
                if (lease==null) history.remove(key,memory);
                throw failure;
            }
        }
    }
}
