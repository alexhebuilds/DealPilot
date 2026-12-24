package com.hmdp.guide;

import com.fasterxml.jackson.databind.*;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.ai.support.ToolCallbacks;
import org.springframework.ai.openai.*;
import org.springframework.ai.openai.api.OpenAiApi;
import org.springframework.ai.chat.prompt.Prompt;
import static org.junit.jupiter.api.Assertions.*;

class ToolRoutingEvaluationTest {
    record Case(String question,String tool,String arg,Object expected) {}
    final List<Case> cases=List.of(
        new Case("附近三公里找一家KTV","searchNearbyShops","category","KTV"),
        new Case("附近1500米内有哪些美食店","searchNearbyShops","radiusMeters",1500),
        new Case("附近适合5个人的美食店","searchNearbyShops","people",5),
        new Case("门店31有哪些券","listShopVouchers","shopId",31),
        new Case("店号8有优惠吗","listShopVouchers","shopId",8),
        new Case("门店号27现在发什么代金券","listShopVouchers","shopId",27),
        new Case("门店9的券72可以外带吗","explainVoucherRules","voucherId",72),
        new Case("想看门店6券89的使用规则","explainVoucherRules","voucherId",89),
        new Case("店号15几点打烊","shopHours","shopId",15),
        new Case("门店5营业时间","shopHours","shopId",5),
        new Case("券31账单199元，2026-12-25试算","calculateVoucherCost","billFen",19900),
        new Case("2026-12-26券64账单200元要付多少","calculateVoucherCost","voucherId",64)
    );

    @Test void paired() throws Exception {
        assertTrue(GuideToolRouter.combined("你好","shopHours").isEmpty());
        assertFalse(GuideToolRouter.combined("附近","writeOrder").contains("writeOrder"));
        if (!"1".equals(System.getenv("GUIDE_ROUTE_EVAL"))) return;
        var mapper=new ObjectMapper();
        var callbacks=List.of(ToolCallbacks.from(new GuideTools(new Catalog(),(t,d)->{})));
        assertEquals(5,callbacks.size());
        var descriptions=new LinkedHashMap<String,String>();
        for(var cb:callbacks) descriptions.put(cb.getToolDefinition().name(),cb.getToolDefinition().description());
        String key=System.getenv("DEEPSEEK_API_KEY");
        var model=key==null || key.isBlank()?null:OpenAiChatModel.builder().openAiApi(OpenAiApi.builder()
                .baseUrl("https://api.deepseek.com").completionsPath("/chat/completions").apiKey(key).build()).build();
        var rows=mapper.createArrayNode();
        var builder=new ProcessBuilder("node","evaluate-tools.mjs").directory(Path.of("retrieval").toFile())
                .redirectError(ProcessBuilder.Redirect.INHERIT);
        builder.environment().remove("DEEPSEEK_API_KEY");
        Process node=builder.start();
        try(var out=node.outputWriter(StandardCharsets.UTF_8);var in=node.inputReader(StandardCharsets.UTF_8)) {
            for (int i=-1;i<cases.size();i++) {
                Case c=cases.get(Math.max(0,i));
                for(int j=0;j<2;j++) {
                    boolean routed=(i+j)%2==0;
                    if(i<0 && !routed) continue;
                    long start=System.nanoTime();
                    Set<String> names=Set.of();
                    if(routed && !GuideToolRouter.candidates(c.question).isEmpty()) {
                        out.write(mapper.writeValueAsString(Map.of("tools",descriptions,"question",c.question)));
                        out.newLine(); out.flush();
                        names=GuideToolRouter.combined(c.question,mapper.readTree(in.readLine()).path("tool").asText());
                    }
                    if(i<0) continue;
                    var chosen=new ArrayList<>(callbacks);
                    if(!names.isEmpty()) for(var cb:callbacks) if(!names.contains(cb.getToolDefinition().name())) chosen.remove(cb);
                    var schemas=mapper.createArrayNode();
                    for(var cb:chosen) {
                        var def=cb.getToolDefinition();
                        schemas.addObject().put("type","function").putObject("function").put("name",def.name())
                            .put("description",def.description()).set("parameters",mapper.readTree(def.inputSchema()));
                    }
                    var row=rows.addObject().put("question",c.question).put("expectedTool",c.tool)
                            .put("arg",c.arg).put("expected",c.expected.toString()).put("routed",routed)
                            .put("covered",names.isEmpty() || names.contains(c.tool))
                            .put("schemaEstimate",(mapper.writeValueAsBytes(schemas).length+2)/3)
                            .put("prepareUs",(System.nanoTime()-start)/1000);
                    row.putPOJO("offered",chosen.stream().map(cb->cb.getToolDefinition().name()).toList());
                    if(model!=null) {
                        var options=OpenAiChatOptions.builder().model(System.getenv().getOrDefault("DEEPSEEK_MODEL","deepseek-flash"))
                                .internalToolExecutionEnabled(false).temperature(0.0).maxTokens(300)
                                .extraBody(Map.of("thinking",Map.of("type","disabled"))).toolCallbacks(chosen).build();
                        var prompt=new Prompt("只调用一个合适的只读工具，金额单位为分。"+c.question,options);
                        boolean correct=false;
                        try {
                            var reply=model.stream(prompt).filter(r->r.getResult()!=null && r.getResult().getOutput().hasToolCalls())
                                    .next().block(java.time.Duration.ofSeconds(20));
                            if(reply!=null) {
                                var calls=reply.getResult().getOutput().getToolCalls();
                                var call=calls.get(0);
                                row.put("actualTool",call.name());
                                correct=calls.size()==1 && c.tool.equals(call.name()) &&
                                        c.expected.toString().equals(mapper.readTree(call.arguments()).path(c.arg).asText());
                            }
                        } catch(Exception e) { row.put("error",e.getClass().getSimpleName()); }
                        row.put("correct",correct).put("selectionMs",(System.nanoTime()-start)/1000000);
                    }
                }
            }
        } finally { node.destroy(); }
        mapper.writerWithDefaultPrettyPrinter().writeValue(Path.of("../docs/evaluation/tool-routing.json").toFile(),rows);
    }
}
