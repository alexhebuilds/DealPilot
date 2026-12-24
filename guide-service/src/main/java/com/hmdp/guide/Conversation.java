package com.hmdp.guide;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.core.JsonProcessingException;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.UserMessage;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.*;
import java.util.regex.Pattern;

/** 只保留用户条件与候选身份，所有交易数据仍以业务库为准。 */
final class Conversation {
    private static final Pattern PEOPLE = Pattern.compile(
            "人数(?:未定|还没定|不确定)|(?<![第十0-9.])([1-9][0-9]?|[一二两三四五六七八九])\\s*(?:个?人(?!均)|位(?!数|置))");
    private static final String CHANGE = "(?:改成|改为|改到|换成|调到|调整为)";
    private static final Pattern BUDGET = Pattern.compile(
            "(?:(人均|每人)\\s*)?(?:不限预算|预算\\s*[：:]?\\s*(?:不限|不限制|取消|"
            + "(?:(?:从\\s*)?[0-9]{1,7}\\s*元?\\s*" + CHANGE + "|" + CHANGE + "|是|为)?\\s*"
            + "([0-9]{1,7})(?![0-9.])))");
    private static final Pattern SHOP_REFERENCE = Pattern.compile("这家|那家|该店|这间店|那间店");
    private static final Pattern ORDINAL = Pattern.compile("第([一二三四五六七八九]|[1-9][0-9]?)家");
    private final List<Message> recent = new ArrayList<>();
    private record ShopRef(long id, String name) {}
    private final List<ShopRef> shops = new ArrayList<>();
    private final List<ShopRef> next = new ArrayList<>();
    private String people = "", budget = "";
    private java.util.concurrent.CompletableFuture<String> older =
            java.util.concurrent.CompletableFuture.completedFuture("");

    String snapshot() { return people+"|"+budget; }

    void restore(String saved) {
        if (saved == null || saved.isBlank()) return;
        String[] parts = saved.split("\\|",-1);
        if (parts.length != 2 || !parts[0].matches("(([1-9][0-9]?|[一二两三四五六七八九])人)?")
                || !parts[1].matches("([0-9]{1,7}元)?")) return;
        people=parts[0];
        budget=parts[1];
    }

    // Compress only user interests. Never carry assistant claims or transaction data forward.
    private static String compress(String previous,String question) {
        var topics = new LinkedHashSet<String>();
        for (String topic : List.of("美食","火锅","烤肉","寿司","KTV","堂食","外带","停车","包间","预约","营业时间"))
            if (previous.contains(topic) || question.contains(topic)) topics.add(topic);
        return String.join("、",topics);
    }
    private LocalDate visitDate;
    private String dateQuestion;
    private ShopRef selected;
    private boolean awaitingShop;
    private static final Pattern CARD = Pattern.compile("第([一二三四五六七八九]|[1-9][0-9]?)张");
    private record Coupon(long shopId, long id, String title) {
        String label() { return "门店ID="+shopId+" 券ID="+id+" "+title; }
    }
    private final Map<Long,Coupon> coupons = new LinkedHashMap<>();
    private Coupon coupon;
    private boolean searched, newCards, ambiguous;

    private record Snapshot(int version,String preferences,String date,List<ShopRef> shops,
                            Long selectedId,boolean awaitingShop,List<Coupon> coupons,Long couponId,
                            List<String> recent,String topics) {}

    String encode(ObjectMapper mapper) {
        var state=new Snapshot(1,snapshot(),visitDate==null?null:visitDate.toString(),List.copyOf(shops),
                selected==null?null:selected.id(),awaitingShop,List.copyOf(coupons.values()),
                coupon==null?null:coupon.id(),recent.stream().map(Message::getText).toList(),older.join());
        try { return mapper.writeValueAsString(state); }
        catch (JsonProcessingException e) { throw new IllegalStateException("会话编码失败",e); }
    }

    static Conversation decode(ObjectMapper mapper,String data) {
        Snapshot state;
        try { state=mapper.readValue(data,Snapshot.class); }
        catch (JsonProcessingException e) { throw new IllegalArgumentException("会话格式无效",e); }
        if (state==null || state.version()!=1 || state.recent()==null || state.recent().size()>6
                || state.recent().size()%2!=0 || state.shops()==null || state.coupons()==null
                || state.topics()==null) throw new IllegalArgumentException("会话版本或内容无效");
        var result=new Conversation();
        result.restore(state.preferences());
        if (state.date()!=null) result.visitDate=LocalDate.parse(state.date());
        result.shops.addAll(state.shops());
        if (state.selectedId()!=null) result.selected=result.shops.stream()
                .filter(s->s.id()==state.selectedId()).findFirst().orElseThrow();
        result.awaitingShop=state.awaitingShop();
        for (Coupon c:state.coupons()) result.coupons.put(c.id(),c);
        if (state.couponId()!=null) result.coupon=Objects.requireNonNull(result.coupons.get(state.couponId()));
        for (int i=0;i<state.recent().size();i+=2) {
            result.recent.add(new UserMessage(state.recent().get(i)));
            result.recent.add(new AssistantMessage(state.recent().get(i+1)));
        }
        result.older=java.util.concurrent.CompletableFuture.completedFuture(state.topics());
        return result;
    }

    boolean needsChoice() { return ambiguous; }

    private void clearCards() {
        coupons.clear();
        coupon = null;
    }

    List<Message> recent() { return List.copyOf(recent); }

    void appendPromptContext(List<Message> messages, String summary,
                             boolean includeRecent, boolean includeSummary) {
        if (includeRecent) messages.addAll(recent);
        if (includeSummary) messages.add(new UserMessage("【会话摘要，仅作上下文】"+summary
                +"；早期咨询主题（不代表当前要求）："+older.getNow("")));
    }

    void observe(String type,Object data) {
        if ("tool".equals(type) && "searchNearbyShops".equals(data)) {
            searched = true;
            clearCards();
        }
        if (data instanceof GuideTools.Shop s) {
            searched = true;
            next.add(new ShopRef(s.id(),s.name()));
        }
        if ("voucher_card".equals(type) && data instanceof JsonNode v) {
            if (!newCards) clearCards();
            newCards = true;
            long id = v.path("id").asLong();
            coupons.put(id,new Coupon(v.path("shopId").asLong(),id,v.path("title").asText("")));
            coupon = coupons.size()==1 ? coupons.get(id) : null;
        }
    }

    private void preferences(String question) {
        var p = PEOPLE.matcher(question);
        while (p.find()) people = p.group(1) == null ? "" : p.group(1)+"人";
        var b = BUDGET.matcher(question);
        while (b.find()) {
            if (b.group(1) == null) budget = b.group(2) == null ? "" : b.group(2)+"元";
        }
        if (question.matches("(?s).*(日期未定|日期还没定|日期不确定|取消到店日期).*")) visitDate=null;
        dateQuestion = null;
        try {
            LocalDate date = VisitDateParser.parse(question, LocalDate.now(ZoneId.of("Asia/Shanghai")));
            if (date != null) visitDate = date;
        } catch (IllegalArgumentException invalid) {
            dateQuestion = invalid.getMessage();
        }
    }

    private static int ordinalIndex(String number) {
        int index = "一二三四五六七八九".indexOf(number);
        return index >= 0 ? index : Integer.parseInt(number)-1;
    }

    private String askForShop() {
        selected = null;
        coupon = null;
        awaitingShop = true;
        ambiguous = true;
        return shops.isEmpty() ? "上一轮没有可指代的门店，请先查找门店。" : "请按最近展示的门店顺序，指定一家有效的门店。";
    }

    String context(String question) {
        preferences(question);
        ambiguous = false;
        if (dateQuestion != null) {
            ambiguous = true;
            return dateQuestion;
        }
        var m = ORDINAL.matcher(question);
        if (m.find()) {
            int idx = ordinalIndex(m.group(1));
            if (idx >= shops.size() || m.find()) return askForShop();
            selected = shops.get(idx);
            awaitingShop = false;
        } else if (selected == null && SHOP_REFERENCE.matcher(question).find()) {
            if (awaitingShop || shops.size() != 1) return askForShop();
            selected = shops.get(0);
        }
        var eligible = coupons.values().stream()
                .filter(v -> !awaitingShop)
                .filter(v -> selected == null || v.shopId() == selected.id()).toList();
        if (coupon != null && !eligible.contains(coupon)) coupon = null;
        if (eligible.size() == 1) coupon = eligible.get(0);
        var card = CARD.matcher(question);
        if (card.find()) {
            int i = ordinalIndex(card.group(1));
            coupon = i < eligible.size() ? eligible.get(i) : null;
            ambiguous = coupon == null;
        } else if (coupon == null && question.matches("(?s).*(这张|那张|该券|这个券).*")) {
            ambiguous = true;
        }
        if (ambiguous) return "请澄清要使用第几张券，或提供券号。";
        return "人数："+people+"；总预算："+budget+"；到店日期："+(visitDate == null ? "" : visitDate)+
                "；上一轮门店卡片顺序："+shops.stream().map(Conversation::shopLabel).toList()+
                "；指代门店："+(selected == null ? "" : shopLabel(selected))+
                "；最近查看："+(coupon == null ? "" : coupon.label());
    }

    private static String shopLabel(ShopRef shop) {
        return shop.name()+" 门店ID="+shop.id();
    }

    void finish(String question,String answer) {
        preferences(question);
        if (searched) {
            shops.clear();
            shops.addAll(next);
            selected = null;
            awaitingShop = false;
        }
        newCards=false;
        searched=false;
        next.clear();
        recent.add(new UserMessage(question));
        recent.add(new AssistantMessage(answer));
        if (recent.size()>6) {
            String questionToCompress = recent.remove(0).getText();
            recent.remove(0);
            older = older.thenApplyAsync(previous -> compress(previous,questionToCompress));
        }
    }
}
