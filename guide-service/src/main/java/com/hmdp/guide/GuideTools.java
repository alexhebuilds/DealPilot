package com.hmdp.guide;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;

import java.time.LocalDate;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.*;
import java.util.function.BiConsumer;

public class GuideTools {
    private final Catalog catalog;
    private final BiConsumer<String,Object> emit;
    private final RuleIndex index;
    private final String query;
    private final GuideDeadline deadline;
    private final Map<String,JsonNode> evidence = new HashMap<>();
    private final Set<String> sent = new HashSet<>();

    GuideTools(Catalog catalog, BiConsumer<String,Object> emit) {
        this(catalog,emit,null,"");
    }

    GuideTools(Catalog catalog, BiConsumer<String,Object> emit, RuleIndex index, String query) {
        this(catalog,emit,index,query,new GuideDeadline(Duration.ofSeconds(42)));
    }

    GuideTools(Catalog catalog, BiConsumer<String,Object> emit, RuleIndex index, String query, GuideDeadline deadline) {
        this.deadline = deadline;
        this.index = index;
        this.query = query;
        this.catalog = catalog;
        this.emit = emit;
    }

    public record Shop(long id, String name, int avgPrice, int meters, String address) {}

    public record Hours(long shopId, String name, String openHours) {}

    @Tool(description="按门店ID查询商户登记的营业时间，未登记时不得推测开门或打烊时间。")
    public Hours shopHours(@ToolParam(description="已查询到的门店ID，103茶餐厅为1") long shopId) {
        if (shopId <= 0) throw new IllegalArgumentException("门店编号无效");
        JsonNode row = deadline.tool().read(() -> catalog.get("/shop/" + shopId));
        if (row.path("id").asLong() != shopId) throw new IllegalArgumentException("门店信息不匹配");
        String hours = row.path("openHours").asText("").strip();
        return new Hours(shopId, row.path("name").asText(), hours.isEmpty() ? "未登记" : hours);
    }

    @Tool(description="以杭州103茶餐厅为演示中心，按直线距离升序搜索。预算按人均估算，未提供总预算传0。")
    public List<Shop> searchNearbyShops(
            @ToolParam(description="美食或KTV") String category,
            @ToolParam(description="仅店名关键词，如火锅或103；不限传空字符串") String keyword,
            @ToolParam(description="半径米，默认3000，最大10000") int radiusMeters,
            @ToolParam(description="人数，未说明传1") int people,
            @ToolParam(description="总预算，元，不限传0") int budgetYuan) {
        if (radiusMeters < 1 || radiusMeters > 10000 || people < 1 || people > 100 ||
                budgetYuan < 0 || keyword == null || keyword.length() > 50) throw new IllegalArgumentException("搜索条件无效");
        int type = switch(category) {
            case "美食" -> 1;
            case "KTV" -> 2;
            default -> throw new IllegalArgumentException("演示库只支持美食和KTV");
        };
        List<Shop> candidates = new ArrayList<>();
        var limit = deadline.tool();
        for (int page = 1; page <= 5; page++) {
            String path = "/shop/of/type?typeId="+type+"&current="+page;
            JsonNode rows = limit.read(() -> catalog.get(path));
            for (JsonNode row : rows) {
                int price = row.path("avgPrice").asInt();
                String name = row.path("name").asText();
                if (!name.contains(keyword.trim()) || (budgetYuan > 0 && (price <= 0 || (long)price * people > budgetYuan))) continue;
                int meters = distance(row.path("x").asDouble(),row.path("y").asDouble());
                if (meters <= radiusMeters) candidates.add(new Shop(row.path("id").asLong(),name,
                        price,meters,row.path("address").asText()));
            }
            if (rows.size() < 10) break;
        }
        List<Shop> result = candidates.stream().sorted(Comparator.comparingInt(Shop::meters)).limit(5).toList();
        for (Shop shop : result) if (sent.add("shop"+shop.id())) emit.accept("shop_card",shop);
        return result;
    }

    private int distance(double lon, double lat) {
        double a = Math.toRadians(lat - 30.316078), b = Math.toRadians(lon - 120.149192);
        double h = Math.pow(Math.sin(a/2),2) + Math.cos(Math.toRadians(30.316078)) *
                Math.cos(Math.toRadians(lat)) * Math.pow(Math.sin(b/2),2);
        return (int)Math.round(12742000 * Math.asin(Math.sqrt(h)));
    }

    @Tool(description="查询指定门店的结构化营销券，金额单位分。无结果仅代表无可试算的活动。")
    public JsonNode listShopVouchers(@ToolParam(description="门店ID，103茶餐厅为1") long shopId) {
        return vouchers(shopId,null);
    }

    private JsonNode vouchers(long shopId, Long selected) {
        if (shopId <= 0) throw new IllegalArgumentException("门店编号无效");
        boolean listing = selected == null && query.strip().matches(
                "(?:请问|帮我看看|看看)?(?:第[一二三四五六七八九十0-9]+家|这家|那家|门店\\s*\\d+|店号\\s*\\d+)?"
                + "(?:现在|目前)?(?:有哪些|有什么|有)(?:优惠券|代金券|券|优惠)(?:吗|呢)?[？?。]*");
        var limit = deadline.tool();
        JsonNode rows = limit.read(() -> catalog.get("/voucher/batch?shopIds="+shopId));
        var filtered = com.fasterxml.jackson.databind.node.JsonNodeFactory.instance.arrayNode();
        List<JsonNode> pending = new ArrayList<>();
        for (JsonNode row : rows) {
            if (selected != null && row.path("id").asLong() != selected) continue;
            filtered.add(row.deepCopy());
            String key = row.path("id").asLong()+":"+row.path("version").asInt();
            if (!evidence.containsKey(key) && pending.size()<10) pending.add(row);
        }
        if (!listing && index != null && !pending.isEmpty()) {
            JsonNode batch = index.lookupBatch(pending,query,limit);
            for (JsonNode row : pending) {
                String id = row.path("id").asText();
                JsonNode hits = batch == null ? null : batch.get(id);
                if (hits != null && hits.isArray())
                    evidence.put(id+":"+row.path("version").asInt(),hits);
            }
        }
        for (JsonNode row : filtered) {
            for (String field : List.of("beginTime", "endTime")) {
                if (row instanceof ObjectNode obj && obj.hasNonNull(field)) {
                    var local = OffsetDateTime.parse(obj.get(field).asText())
                            .atZoneSameInstant(ZoneId.of("Asia/Shanghai"));
                    obj.put(field, local.format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")));
                }
            }
            long id = row.path("id").asLong();
            if (sent.add("voucher"+id)) emit.accept("voucher_card",row.deepCopy());
            if (row instanceof ObjectNode obj) {
                // Keep full terms on the voucher card. A list request has no rule to rank.
                if (listing) {
                    obj.remove("rules");
                    continue;
                }
                String revision = id + ":" + row.path("version").asInt();
                var conflict = RuleConflict.find(row.path("rules").asText(""),query);
                if (!conflict.isEmpty()) {
                    obj.set("passages",conflict);
                    obj.put("evidenceStatus","规则冲突");
                    obj.remove("rules");
                    if (sent.add("source"+revision)) emit.accept("citation",Map.of("id",id,
                            "version",row.path("version").asInt(),"hits",conflict,"conflict",true));
                    continue;
                }
                JsonNode hits = evidence.get(revision);
                if (hits != null) {
                    obj.set("passages",hits);
                    if (hits.isEmpty()) {
                        obj.remove("rules");
                        obj.put("evidenceStatus","规则未说明");
                        continue;
                    }
                    if (row.path("rules").asText().length() > 160) obj.remove("rules");
                    if (sent.add("source"+revision)) emit.accept("citation",Map.of("id",id,
                            "version",row.path("version").asInt(),"hits",hits));
                }
            }
        }
        return filtered;
    }

    @Tool(description="按店和券ID读取规则原文、门槛和日期。weekdays的1至7代表周一到周日。")
    public JsonNode explainVoucherRules(long shopId,long voucherId) {
        for (JsonNode row : vouchers(shopId,voucherId)) {
            if (row.path("id").asLong() == voucherId) {
                if (!row.has("passages")) emit.accept("citation",Map.of("id",voucherId,"rules",row.path("rules").asText()));
                return row;
            }
        }
        throw new IllegalArgumentException("没有找到该店的这张券");
    }

    @Tool(description="按整单抵扣、单张券试算，返回单位分。账单须来自用户。日期默认今天。")
    public JsonNode calculateVoucherCost(long voucherId,
            @ToolParam(description="整单账单金额，分，例如168元传16800") long billFen,
            @ToolParam(description="到店日期 yyyy-MM-dd") String date) {
        if (voucherId <= 0 || billFen < 1 || billFen > 100000000) throw new IllegalArgumentException("金额或券编号无效");
        String path = "/voucher/"+voucherId+"/quote?bill="+billFen+"&date="+LocalDate.parse(date);
        JsonNode result = deadline.tool().read(() -> catalog.get(path));
        emit.accept("quote",result);
        return result;
    }
}
