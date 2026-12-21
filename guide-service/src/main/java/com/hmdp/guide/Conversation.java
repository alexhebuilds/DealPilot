package com.hmdp.guide;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.UserMessage;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.*;
import java.util.regex.Pattern;

/** 只保留用户条件与候选身份，所有交易数据仍以业务库为准。 */
final class Conversation {
    private static final Pattern PEOPLE = Pattern.compile("(?<![0-9])([1-9][0-9]?|[一二两三四五六七八九])个?人(?!均)");
    private static final Pattern BUDGET = Pattern.compile("(?<!人均|每人)预算\\s*[：:]?\\s*(?:(?:改成|改为|换成|调到|是|为)\\s*)?([0-9]{1,7})(?![0-9.])");
    private static final Pattern ORDINAL = Pattern.compile("第([一二三四五六七八九]|[1-9][0-9]?)家");
    private final List<Message> recent = new ArrayList<>();
    private record ShopRef(long id, String name) {}
    private final List<ShopRef> shops = new ArrayList<>();
    private final List<ShopRef> next = new ArrayList<>();
    private String people = "", budget = "";
    private LocalDate visitDate;
    private String dateQuestion;
    private ShopRef selected;
    private static final Pattern CARD = Pattern.compile("第([一二三四五六七八九]|[1-9][0-9]?)张");
    private record Coupon(long shopId, long id, String title) {
        String label() { return "门店ID="+shopId+" 券ID="+id+" "+title; }
    }
    private final Map<Long,Coupon> coupons = new LinkedHashMap<>();
    private Coupon coupon;
    private boolean searched, newCards, ambiguous;

    boolean needsChoice() { return ambiguous; }

    private void clearCards() {
        coupons.clear();
        coupon = null;
    }

    List<Message> recent() { return List.copyOf(recent); }

    void appendPromptContext(List<Message> messages, String summary,
                             boolean includeRecent, boolean includeSummary) {
        if (includeRecent) messages.addAll(recent);
        if (includeSummary) messages.add(new UserMessage("【会话摘要，仅作上下文】"+summary));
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
        while (p.find()) people = p.group(1)+"人";
        if (question.matches("(?s).*(不限预算|预算\\s*(?:不限|不限制|取消)).*")) budget="";
        var b = BUDGET.matcher(question);
        while (b.find()) budget = b.group(1)+"元";
        if (question.matches("(?s).*(人数未定|人数还没定|人数不确定).*")) people="";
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
            if (idx >= shops.size()) {
                ambiguous = true;
                return "上一轮没有这家门店，请提供店名或有效序号。";
            }
            selected = shops.get(idx);
        }
        var eligible = coupons.values().stream()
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
        }
        newCards=false;
        searched=false;
        next.clear();
        recent.add(new UserMessage(question));
        recent.add(new AssistantMessage(answer));
        while (recent.size()>6) recent.remove(0);
    }
}
