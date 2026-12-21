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
        if (!catalog.authenticated(token)) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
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
                if (OrderInquiry.matches(q.text())) {
                    send.accept("start","local");
                    send.accept("tool","orderStatus");
                    send.accept("text",OrderInquiry.answer(catalog,token,q.text()));
                    send.accept("done",true);
                    return;
                }
                send.accept("start","DeepSeek");
                Conversation memory = history.computeIfAbsent(key, ignored -> new Conversation());
                synchronized (memory) {
                    try {
                        String answer = guide.reply(q.text(),memory,send);
                        memory.finish(q.text(),answer);
                    } catch (RuntimeException e) {
                        history.remove(key,memory);
                        throw e;
                    }
                }
                send.accept("done",true);
            } catch (UncheckedIOException disconnected) {
                // 浏览器关闭了流
            } catch (RuntimeException e) {
                send.accept("error","查询中断，请稍后重试");
            } finally { slots.release(); }
        });
    }
}
