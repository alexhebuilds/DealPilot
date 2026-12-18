package com.hmdp.guide;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.UserMessage;

import java.util.*;
import java.util.regex.Pattern;

/** 只保留用户条件与候选身份，所有交易数据仍以业务库为准。 */
final class Conversation {
    private static final Pattern PEOPLE = Pattern.compile("([1-9][0-9]?|[一二两三四五六七八九])个?人");
    private static final Pattern BUDGET = Pattern.compile("(?:总预算|预算|总共预算|预算改为)\\s*(?:改成|改为|是|为)?\\s*([0-9]{1,7})");
    private static final Pattern ORDINAL = Pattern.compile("第([一二三四五12345])家");
    private final List<Message> recent = new ArrayList<>();
    private final List<String> shops = new ArrayList<>();
    private final List<String> next = new ArrayList<>();
    private String people = "", budget = "", coupon = "", selected = "";
    private static final Pattern CARD = Pattern.compile("第([一二三四五六七八九]|[1-9][0-9]?)张");
    private final Map<Long,String> coupons = new LinkedHashMap<>();
    private boolean searched, newCards, ambiguous;

    boolean needsChoice() { return ambiguous; }

    private void clearCards() {
        coupons.clear();
        coupon = "";
    }

    List<Message> recent() { return List.copyOf(recent); }

    void observe(String type,Object data) {
        if ("tool".equals(type) && "searchNearbyShops".equals(data)) {
            searched = true;
            clearCards();
        }
        if (data instanceof GuideTools.Shop s) {
            searched = true;
            next.add(s.name()+" 门店ID="+s.id());
        }
        if ("voucher_card".equals(type) && data instanceof JsonNode v) {
            if (!newCards) clearCards();
            newCards = true;
            long id = v.path("id").asLong();
            coupons.put(id,"门店ID="+v.path("shopId").asLong()+" 券ID="+id+" "+v.path("title").asText(""));
            coupon = coupons.size()==1 ? coupons.get(id) : "";
        }
    }

    private void preferences(String question) {
        var p = PEOPLE.matcher(question);
        while (p.find()) people = p.group(1)+"人";
        if (question.contains("不限预算") || question.contains("预算不限")) budget="";
        var b = BUDGET.matcher(question);
        while (b.find()) budget = b.group(1)+"元";
    }

    String context(String question) {
        preferences(question);
        var m = ORDINAL.matcher(question);
        if (m.find()) {
            String n = m.group(1);
            int idx = "一二三四五".indexOf(n);
            if (idx < 0) idx = Integer.parseInt(n)-1;
            selected = idx < shops.size() ? shops.get(idx) : "没有该序号，请澄清";
            clearCards();
        }
        ambiguous = false;
        var card = CARD.matcher(question);
        if (card.find()) {
            String number = card.group(1);
            int i = "一二三四五六七八九".indexOf(number);
            if (i < 0) i = Integer.parseInt(number)-1;
            coupon = i < coupons.size() ? new ArrayList<>(coupons.values()).get(i) : "";
            ambiguous = coupon.isEmpty();
        } else if (coupons.size()>1 && coupon.isEmpty() && question.matches(".*(这张|那张|该券|这个券).*")) {
            ambiguous = true;
        }
        if (ambiguous) return "请澄清要使用第几张券，或提供券号。";
        return "人数："+people+"；总预算："+budget+"；上一轮门店卡片顺序："+shops+
                "；指代门店："+selected+"；最近查看："+coupon;
    }

    void finish(String question,String answer) {
        preferences(question);
        if (searched) {
            shops.clear();
            shops.addAll(next);
            selected = "";
        }
        newCards=false;
        searched=false;
        next.clear();
        recent.add(new UserMessage(question));
        recent.add(new AssistantMessage(answer));
        while (recent.size()>6) recent.remove(0);
    }
}
