package com.hmdp.guide;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.ByteArrayOutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.Files;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class RedisSessionStoreTest {
    final ObjectMapper mapper=new ObjectMapper();

    public static class Peer {
        public static void main(String[] args) {
            try (var store=new RedisSessionStore("127.0.0.1",Integer.parseInt(args[0]),"",1800,60,new ObjectMapper());
                 var lease=store.acquire("peer")) {
                Conversation memory=lease.read();
                assertEquals("2人|180元",memory.snapshot());
                assertTrue(memory.context("第二家").contains("指代门店：听雨面馆 门店ID=62"));
                memory.finish("改成4人，预算300元","已更新");
                lease.commit(memory);
            }
        }
    }

    private void checkPeer(RedisSessionStore store,int port,Path dir) throws Exception {
        try (var lease=store.acquire("peer")) {
            var memory=new Conversation();
            memory.observe("shop_card",new GuideTools.Shop(61,"青禾小馆",45,0,""));
            memory.observe("shop_card",new GuideTools.Shop(62,"听雨面馆",80,0,""));
            memory.finish("2人预算180元","有两家店");
            lease.commit(memory);
        }
        String cp=System.getProperty("surefire.test.class.path",System.getProperty("java.class.path"));
        Path args=Files.writeString(dir.resolve("classpath.args"),"-cp \""+cp.replace('\\','/')+"\"");
        var peer=new ProcessBuilder(Path.of(System.getProperty("java.home"),"bin","java").toString(),
                "@"+args,Peer.class.getName(),String.valueOf(port)).inheritIO().start();
        try {
            assertTrue(peer.waitFor(20,TimeUnit.SECONDS));
            assertEquals(0,peer.exitValue());
        } finally {
            if (peer.isAlive()) peer.destroyForcibly().waitFor();
            Files.deleteIfExists(args);
        }
        try (var lease=store.acquire("peer")) {
            var updated=lease.read();
            assertEquals("4人|300元",updated.snapshot());
            assertTrue(updated.context("这家").contains("指代门店：听雨面馆 门店ID=62"));
        }
    }

    @Test void snapshotRestoresOnlyCompletedTurnsAndSelections() throws Exception {
        var memory=new Conversation();
        memory.observe("shop_card",new GuideTools.Shop(71,"青禾",45,200,"旧地址"));
        memory.observe("voucher_card",mapper.createObjectNode().put("id",19).put("shopId",71)
                .put("stock",999).put("title","午餐券"));
        memory.finish("火锅，三人预算200元，2027-01-12到店","好的");
        memory.context("第一家第一张券");
        for(int i=0;i<3;i++) memory.finish("继续","好的");
        String encoded=memory.encode(mapper);
        assertFalse(encoded.contains("旧地址"));
        assertFalse(encoded.contains("stock"));
        assertTrue(encoded.contains("火锅"));
        var copy=Conversation.decode(mapper,encoded);
        assertEquals(6,copy.recent().size());
        String hint=copy.context("这家这张券");
        assertTrue(hint.contains("券ID=19"));
        assertTrue(hint.contains("三人；总预算：200元；到店日期：2027-01-12"));
        assertEquals("|",new Conversation().snapshot());
        assertThrows(IllegalArgumentException.class,()->Conversation.decode(mapper,"{}"));
    }

    private String ask(GuideApplication app,String user,UUID id,String text) throws Exception {
        var out=new ByteArrayOutputStream();
        app.chat(user,new GuideApplication.Question(text,id)).getBody().writeTo(out);
        return out.toString(StandardCharsets.UTF_8);
    }

    @Test @EnabledIfEnvironmentVariable(named="GUIDE_TEST_REDIS",matches=".+")
    void independentClientsShareOnlyCommittedState(@TempDir Path dir) throws Exception {
        int port;
        try(var socket=new ServerSocket(0)) { port=socket.getLocalPort(); }
        var server=new ProcessBuilder(System.getenv("GUIDE_TEST_REDIS"),"--bind","127.0.0.1","--port",String.valueOf(port),
                "--dir",dir.toAbsolutePath().toString()).redirectOutput(ProcessBuilder.Redirect.DISCARD)
                .redirectError(ProcessBuilder.Redirect.DISCARD).start();
        try {
            for(int i=0;i<100;i++) {
                try(var ignored=new Socket("127.0.0.1",port)) { break; }
                catch(java.io.IOException e) { Thread.sleep(30); }
            }
            assertTrue(server.isAlive());
            var catalog=mock(Catalog.class);
            when(catalog.authenticated(anyString())).thenReturn(true);
            var guide=mock(ShoppingGuide.class);
            when(guide.reply(anyString(),any(),any())).thenReturn("好");
            String user=UUID.randomUUID().toString();
            UUID session=UUID.randomUUID();
            try(var first=new RedisSessionStore("127.0.0.1",port,"",1,1,mapper);
                var second=new RedisSessionStore("127.0.0.1",port,"",1800,60,mapper)) {
                var a=new GuideApplication(guide,catalog,mapper);
                var b=new GuideApplication(guide,catalog,mapper);
                checkPeer(second,port,dir);
                a.sharedSessions(first);
                b.sharedSessions(second);
                ask(b,user,session,"4人预算300元");
                assertTrue(ask(a,user,session,"查看偏好").contains("4人 / 300元"));
                when(guide.reply(eq("改成5人"),any(),any())).thenAnswer(invocation->{
                    invocation.<Conversation>getArgument(1).context("改成5人");
                    throw new IllegalStateException();
                });
                assertTrue(ask(a,user,session,"改成5人").contains("查询中断"));
                assertTrue(ask(b,user,session,"查看偏好").contains("4人 / 300元"));
                assertFalse(ask(b,user,UUID.randomUUID(),"查看偏好").contains("300元"));
                assertFalse(ask(b,"other",session,"查看偏好").contains("300元"));
                try(var shortLived=first.acquire("short")) { shortLived.commit(new Conversation()); }
                try(var late=first.acquire("test")) {
                    assertThrows(RedisSessionStore.Busy.class,()->second.acquire("test"));
                    Thread.sleep(1200);
                    try(var expired=second.acquire("short")) { assertNull(expired.read()); }
                    try(var current=second.acquire("test")) {
                        assertThrows(RedisSessionStore.Busy.class,()->late.commit(new Conversation()));
                        late.close();
                        assertThrows(RedisSessionStore.Busy.class,()->first.acquire("test"));
                        var memory=new Conversation();
                        memory.finish("预算500元","好的");
                        current.commit(memory);
                    }
                }
                try(var saved=first.acquire("test")) { assertEquals("|500元",saved.read().snapshot()); }
            }
            try(var restarted=new RedisSessionStore("127.0.0.1",port,"",1800,60,mapper)) {
                var app=new GuideApplication(guide,catalog,mapper);
                app.sharedSessions(restarted);
                assertTrue(ask(app,user,session,"查看偏好").contains("300元"));
                ask(app,user,session,"清除偏好");
                assertFalse(ask(app,user,session,"查看偏好").contains("300元"));
            }
        } finally {
            server.destroyForcibly();
            assertTrue(server.waitFor(5,TimeUnit.SECONDS));
            // Windows can briefly retain the Redis working directory after process exit.
            for (int i=0;i<40;i++) {
                try {
                    Files.deleteIfExists(dir);
                    break;
                } catch (java.nio.file.DirectoryNotEmptyException e) {
                    break; // JUnit removes any remaining files.
                } catch (java.nio.file.FileSystemException busy) {
                    Thread.sleep(50);
                }
            }
        }
    }
}
