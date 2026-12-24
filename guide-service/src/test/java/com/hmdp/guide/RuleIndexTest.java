package com.hmdp.guide;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class RuleIndexTest {
    @Test void shortBudgetSkipsRetrievalWithoutRestartingWorker(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("worker.mjs"), """
            import readline from 'node:readline'
            let count=0
            readline.createInterface({input:process.stdin}).on('line',()=>
              console.log(JSON.stringify({count:++count,pid:process.pid})))
            console.log('READY')
            """);
        var index = new RuleIndex(new ObjectMapper(),dir,1000);
        index.warmup();
        try {
            var limit = new GuideDeadline(java.time.Duration.ofSeconds(10));
            for (int i=0;i<100;i++) {
                var first = index.lookupBatch(List.of(),"first",limit);
                if (first == null) {
                    Thread.sleep(50);
                    continue;
                }
                assertNull(index.lookupBatch(List.of(),"skip",new GuideDeadline(java.time.Duration.ofMillis(500))));
                var second = index.lookupBatch(List.of(),"second",limit);
                assertNotNull(second);
                assertEquals(first.get("pid"),second.get("pid"));
                assertEquals(2,second.path("count").asInt());
                return;
            }
            fail("worker did not become ready");
        } finally { index.stop(); }
    }

    @Test void restartsAfterStalledRead(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("worker.mjs"), """
            import fs from 'node:fs'
            const first=!fs.existsSync('started')
            fs.writeFileSync('started','1')
            process.stdin.on('data',()=>{
              if(first) fs.writeFileSync('stalled','1')
              else console.log(JSON.stringify({ok:true}))
            })
            console.log('READY')
            """);
        var index = new RuleIndex(new ObjectMapper(),dir,300);
        index.warmup();
        try {
            for (int i=0;i<100;i++) {
                var answer=index.lookupBatch(List.of(),"hi",new GuideDeadline(java.time.Duration.ofSeconds(2)));
                if(answer!=null) {
                    assertTrue(Files.exists(dir.resolve("stalled")));
                    assertTrue(answer.path("ok").asBoolean());
                    return;
                }
                Thread.sleep(80);
            }
            fail("worker did not recover");
        } finally { index.stop(); }
    }
}
