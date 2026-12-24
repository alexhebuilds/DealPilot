package com.hmdp.guide;

import com.fasterxml.jackson.databind.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.openai.OpenAiChatModel;
import reactor.core.publisher.Flux;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class MultiTurnEvaluationTest {
    private final ObjectMapper json = new ObjectMapper();
    private final String token = UUID.randomUUID().toString().replace("-","");

    // No request ever reaches a business service, including malformed tool arguments.
    private class Fixtures extends Catalog {
        final List<String> reads = Collections.synchronizedList(new ArrayList<>());
        @Override boolean authenticated(String value) { return token.equals(value); }
        @Override String preferences(String token,UUID id,String action,String value) { return ""; }
        @Override JsonNode get(String path) {
            reads.add(path);
            if (path.equals("/shop/of/type?typeId=1&current=1")) {
                var shops=json.createArrayNode();
                shops.addObject().put("id",61).put("name","青禾小馆").put("avgPrice",45)
                        .put("x",120.1492).put("y",30.3161).put("address","测试路一号");
                shops.addObject().put("id",62).put("name","听雨面馆").put("avgPrice",80)
                        .put("x",120.1502).put("y",30.3168).put("address","测试路二号");
                return shops;
            }
            if (path.equals("/shop/61")) return json.createObjectNode().put("id",61)
                    .put("name","青禾小馆").put("openHours","09:15-20:00");
            if (path.equals("/shop/62")) return json.createObjectNode().put("id",62)
                    .put("name","听雨面馆").put("openHours","11:30-21:45");
            if (path.equals("/voucher/batch?shopIds=62")) {
                var rows=json.createArrayNode();
                rows.addObject().put("shopId",62).put("id",862).put("title","听雨双人券")
                        .put("version",3).put("status","PUBLISHED").put("weekdays","1234567")
                        .put("validFrom","2026-01-01").put("validTo","2099-12-31").put("minSpend",12000)
                        .put("rules","允许携带宠物。禁止携带宠物。开瓶费另计。包间最低消费360元。");
                return rows;
            }
            throw new IllegalArgumentException("未找到该店数据");
        }
    }

    record Turn(String question,String read,String expect,String exclude) {}
    final List<List<Turn>> scripts=List.of(
        List.of(new Turn("两人总预算180元，附近2公里找美食，按距离列出所有门店","/shop/of/type","青禾小馆.*听雨面馆",""),
                new Turn("第二家几点打烊？","/shop/62","21:45|21：45|九点四十五",""),
                new Turn("第二家有哪些券？","shopIds=62","听雨双人券",""),
                new Turn("这张券允许带狗吗？请核对规则","shopIds=62","冲突|矛盾|不一致","")),
        List.of(new Turn("门店62券862的开瓶费具体多少钱？核对原文","shopIds=62","未说明|未标明|未注明|未明确|没有说明|未提供|未写明|没有明确","360元开瓶费"),
                new Turn("这张券包间最低消费是多少？","shopIds=62","360",""),
                new Turn("改成4个人，总预算200元，重新查附近2公里的美食，只列预算内的店名","/shop/of/type","青禾小馆","听雨面馆"),
                new Turn("第二家几点开门？","","指定一家有效|上一轮没有",""),
                new Turn("那第一家几点开门？","/shop/61","09:15|9:15|9：15|九点十五","听雨面馆"))
    );

    private GuideApplication app(Fixtures catalog,ShoppingGuide guide,boolean routed) {
        ReflectionTestUtils.setField(guide,"toolRoutingEnabled",routed);
        ReflectionTestUtils.setField(guide,"recentHistoryEnabled",true);
        ReflectionTestUtils.setField(guide,"structuredSummaryEnabled",true);
        return new GuideApplication(guide,catalog,json);
    }

    private com.fasterxml.jackson.databind.node.ObjectNode run(GuideApplication app,Fixtures catalog,UUID id,Turn task) throws Exception {
        catalog.reads.clear();
        var bytes=new ByteArrayOutputStream();
        long start=System.nanoTime();
        app.chat(token,new GuideApplication.Question(task.question,id)).getBody().writeTo(bytes);
        long ms=(System.nanoTime()-start)/1000000;
        StringBuilder answer=new StringBuilder();
        var tools=json.createArrayNode();
        var refs=json.createArrayNode();
        boolean done=false,degraded=false;
        for(String event:bytes.toString(StandardCharsets.UTF_8).split("\n\n")) {
            String[] fields=event.split("\ndata: ",2);
            JsonNode data=json.readTree(fields[1]);
            switch(fields[0]) {
                case "event: text" -> answer.append(data.asText());
                case "event: tool" -> tools.add(data);
                case "event: citation" -> refs.add(data);
                case "event: done" -> done=true;
                case "event: degraded","event: error" -> degraded=true;
            }
        }
        boolean read=task.read.isEmpty()?catalog.reads.isEmpty():catalog.reads.stream().anyMatch(p->p.contains(task.read));
        boolean evidence=switch(task.question) {
            case "第二家有哪些券？","门店62券862的开瓶费具体多少钱？核对原文" -> refs.isEmpty();
            case "这张券允许带狗吗？请核对规则" -> refs.size()==1 && refs.get(0).path("conflict").asBoolean()
                    && refs.get(0).path("hits").size()==2;
            case "这张券包间最低消费是多少？" -> refs.toString().contains("360元");
            default -> true;
        };
        boolean ok=done && !degraded && read && evidence && answer.toString().matches("(?s).*("+task.expect+").*")
                && (task.exclude.isEmpty() || !answer.toString().contains(task.exclude));
        var row=json.createObjectNode().put("question",task.question).put("ms",ms).put("done",done)
                .put("degraded",degraded).put("pass",ok).put("answer",answer.toString());
        row.put("evidencePass",evidence);
        row.set("tools",tools);
        row.set("citations",refs);
        row.set("reads",json.valueToTree(catalog.reads));
        return row;
    }

    @Test void offlineRoundTripAndInvalidReference() throws Exception {
        var catalog=new Fixtures();
        var app=app(catalog,new ShoppingGuide(catalog,null,null),false);
        UUID id=UUID.randomUUID();
        var first=run(app,catalog,id,scripts.get(0).get(0));
        assertTrue(first.path("done").asBoolean());
        assertFalse(first.path("pass").asBoolean());
        assertTrue(run(app,catalog,id,new Turn("第三家有券吗","","指定一家有效","")).path("pass").asBoolean());
    }

    record Step(String name,String args,String requiredEvidence,String answer) {}
    private OpenAiChatModel scripted(int scenario) {
        var steps=new ArrayDeque<Step>();
        if (scenario==0) {
            steps.add(new Step("searchNearbyShops","{\"category\":\"美食\",\"keyword\":\"\",\"radiusMeters\":2000,\"people\":2,\"budgetYuan\":180}","听雨面馆","青禾小馆、听雨面馆"));
            steps.add(new Step("shopHours","{\"shopId\":62}","21:45","21:45打烊"));
            steps.add(new Step("listShopVouchers","{\"shopId\":62}","听雨双人券","听雨双人券"));
            steps.add(new Step("explainVoucherRules","{\"shopId\":62,\"voucherId\":862}","规则冲突","条款冲突，请核实"));
        } else {
            steps.add(new Step("explainVoucherRules","{\"shopId\":62,\"voucherId\":862}","规则未说明","开瓶费金额未说明"));
            steps.add(new Step("explainVoucherRules","{\"shopId\":62,\"voucherId\":862}","360元","包间最低消费360元"));
            steps.add(new Step("searchNearbyShops","{\"category\":\"美食\",\"keyword\":\"\",\"radiusMeters\":2000,\"people\":4,\"budgetYuan\":200}","青禾小馆","青禾小馆"));
            steps.add(new Step("shopHours","{\"shopId\":61}","09:15","09:15开门"));
        }
        var model=mock(OpenAiChatModel.class);
        when(model.stream(any(Prompt.class))).thenAnswer(invocation->{
            Prompt prompt=invocation.getArgument(0);
            var messages=prompt.getInstructions();
            Step step=steps.getFirst();
            AssistantMessage output;
            if (messages.get(messages.size()-1) instanceof ToolResponseMessage response) {
                String evidence=response.getResponses().get(0).responseData();
                assertTrue(evidence.contains(step.requiredEvidence),evidence);
                steps.removeFirst();
                output=new AssistantMessage(step.answer);
            } else {
                String summary=messages.get(messages.size()-2).getText();
                String question=messages.get(messages.size()-1).getText();
                if (question.startsWith("第二家")) assertTrue(summary.contains("指代门店：听雨面馆 门店ID=62"));
                if (question.startsWith("这张券")) assertTrue(summary.contains("门店ID=62 券ID=862"));
                if (question.startsWith("改成") || question.startsWith("那第一家"))
                    assertTrue(summary.contains("人数：4人；总预算：200元"));
                if (question.startsWith("那第一家")) {
                    assertTrue(summary.contains("指代门店：青禾小馆 门店ID=61"));
                    assertFalse(summary.contains("券ID=862"));
                }
                var call=new AssistantMessage.ToolCall(UUID.randomUUID().toString(),"function",step.name,step.args);
                output=AssistantMessage.builder().content("").toolCalls(List.of(call)).build();
            }
            return Flux.just(new ChatResponse(List.of(new Generation(output))));
        });
        return model;
    }

    @Test @EnabledIfEnvironmentVariable(named="GUIDE_DIALOG_EVAL",matches="live|scripted")
    void paired() throws Exception {
        boolean live="live".equals(System.getenv("GUIDE_DIALOG_EVAL"));
        if (live) assertFalse(System.getenv().getOrDefault("DEEPSEEK_API_KEY","").isBlank());
        Path folder=Path.of(System.getenv().getOrDefault("GUIDE_EVAL_WORKER","retrieval")).toAbsolutePath();
        var index=new RuleIndex(json,folder,4000);
        var result=json.createArrayNode();
        try {
            index.warmup();
            var limit=new GuideDeadline(Duration.ofSeconds(80));
            while(index.lookupBatch(List.of(),"预热",limit)==null) {
                assertTrue(limit.remaining().toSeconds()>5,"BGE worker unavailable");
                Thread.sleep(200);
            }
            for(int i=0;i<scripts.size();i++) for(int arm=0;arm<2;arm++) {
                boolean routed=(i+arm)%2==1;
                var catalog=new Fixtures();
                var guide=live ? new ShoppingGuide(catalog,index) : new ShoppingGuide(catalog,index,scripted(i));
                var app=app(catalog,guide,routed);
                var id=UUID.randomUUID();
                for(var task:scripts.get(i)) {
                    var row=run(app,catalog,id,task);
                    row.put("routed",routed).put("scenario",i+1).put("mode",live?"live":"scripted");
                    if (!live) assertTrue(row.path("pass").asBoolean(),row::toString);
                    result.add(row);
                }
            }
            assertEquals(2*scripts.stream().mapToInt(List::size).sum(),result.size());
            json.writerWithDefaultPrettyPrinter().writeValue(Path.of("../docs/evaluation",
                    live?"dialog.json":"dialog-scripted.json").toFile(),result);
        } finally { index.stop(); }
    }
}
