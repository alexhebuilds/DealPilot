package com.hmdp.guide;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.springframework.stereotype.Component;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import org.springframework.beans.factory.annotation.Autowired;

/** 独立单进程按请求顺序处理。冷启动或进程异常时保留业务库直读。 */
@Component
class RuleIndex {
    private final ObjectMapper json;
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();
    private final Path folder;
    private final long timeoutMs;
    private Process worker;
    private BufferedReader reader;
    private BufferedWriter writer;
    private boolean ready, stopped;
    private int delay = 1;

    @Autowired
    RuleIndex(ObjectMapper json) { this(json,Paths.get("retrieval").toAbsolutePath(),4000); }

    RuleIndex(ObjectMapper json,Path folder,long timeoutMs) {
        this.json=json;
        this.folder=folder;
        this.timeoutMs=timeoutMs;
    }

    @PostConstruct
    synchronized void warmup() {
        if (stopped || worker!=null) return;
        try {
            var builder = new ProcessBuilder("node","worker.mjs").directory(folder.toFile());
            builder.environment().keySet().removeIf(k -> !Set.of("PATH","SYSTEMROOT","WINDIR","USERPROFILE",
                    "USERNAME","TEMP","TMP","LOCALAPPDATA","APPDATA","GUIDE_PYTHON","GUIDE_BGE_PATH",
                    "HOME","LANG","SYSTEMDRIVE","COMSPEC").contains(k.toUpperCase(Locale.ROOT)));
            builder.redirectError(ProcessBuilder.Redirect.DISCARD);
            Process current = builder.start();
            worker = current;
            reader = current.inputReader(StandardCharsets.UTF_8);
            writer = current.outputWriter(StandardCharsets.UTF_8);
            current.onExit().thenRun(() -> restart(current));
            if (worker!=current) return;
            var deadline = timer.schedule(() -> restart(current),150,TimeUnit.SECONDS);
            io.execute(() -> {
                try {
                    if (!"READY".equals(current.inputReader(StandardCharsets.UTF_8).readLine())) throw new EOFException();
                    synchronized (this) {
                        if (worker==current) ready=true;
                    }
                } catch (IOException e) { restart(current); }
                finally { deadline.cancel(false); }
            });
        } catch (IOException e) { restart(worker); }
    }

    private synchronized void restart(Process current) {
        if (stopped || worker!=current) return;
        closeProcess();
        timer.schedule(this::warmup,delay,TimeUnit.SECONDS);
        delay=Math.min(30,delay*2);
    }

    JsonNode lookupBatch(List<JsonNode> vouchers,String question, GuideDeadline limit) {
        return exchange(Map.of("vouchers",vouchers,"query",question),limit);
    }

    String rankTool(Map<String,String> tools,String question,GuideDeadline limit) {
        var response=exchange(Map.of("tools",tools,"query",question),limit);
        return response==null ? "" : response.path("tool").asText("");
    }

    private JsonNode exchange(Map<String,?> payload,GuideDeadline limit) {
        Process current;
        Future<JsonNode> result;
        synchronized (this) {
            // A short caller budget should not cause a healthy shared worker to restart.
            if (!ready || limit.remaining().toMillis() <= timeoutMs) return null;
            ready=false; // 忙时直接读业务规则，避免排队放大超时
            current=worker;
            var in=reader;
            var out=writer;
            result=io.submit(() -> {
                out.write(json.writeValueAsString(payload));
                out.newLine();
                out.flush();
                String line=in.readLine();
                if (line==null) throw new EOFException();
                JsonNode hits=json.readTree(line);
                if (!hits.isObject()) throw new IOException("Invalid retrieval response");
                return hits;
            });
        }
        try {
            var hits=result.get(timeoutMs,TimeUnit.MILLISECONDS);
            synchronized (this) {
                if (worker==current) {
                    ready=true;
                    delay=1;
                }
            }
            return hits;
        } catch (InterruptedException e) {
            result.cancel(true);
            restart(current);
            Thread.currentThread().interrupt();
            throw new CancellationException("检索已取消");
        } catch (TimeoutException | ExecutionException e) {
            // 下次预热成功前使用业务库规则
        }
        restart(current);
        return null;
    }

    private void closeProcess() {
        ready=false;
        var old=worker;
        worker=null;
        if (old!=null) {
            old.descendants().forEach(ProcessHandle::destroyForcibly);
            old.destroyForcibly();
        }
    }

    @PreDestroy
    synchronized void stop() {
        stopped=true;
        Process current=worker;
        closeProcess();
        timer.shutdownNow();
        io.shutdownNow();
        if (current!=null) {
            try { current.waitFor(2,TimeUnit.SECONDS); }
            catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
        }
    }
}
