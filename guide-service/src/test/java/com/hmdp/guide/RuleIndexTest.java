package com.hmdp.guide;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class RuleIndexTest {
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
                var answer=index.lookupBatch(List.of(),"hi");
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
