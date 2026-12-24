package com.hmdp.guide;

import java.util.Set;
import java.util.regex.Pattern;

final class GuideToolRouter {
    private static final Pattern SEARCH = Pattern.compile("附近|找店|几公里|[0-9]+公里");
    private static final Pattern VOUCHERS = Pattern.compile("有什么券|有哪些券|有券吗|有优惠吗");
    private static final Pattern RULES = Pattern.compile("规则|能用吗|能不能用|外带|堂食");
    private static final Pattern QUOTE = Pattern.compile("试算|实付|付多少|账单");
    private static final Pattern HOURS = Pattern.compile("营业|开门|关门|打烊|闭店");

    private GuideToolRouter() {}

    static Set<String> combined(String question,String semantic) {
        Set<String> lexical=candidates(question);
        if (lexical.isEmpty() || semantic==null || semantic.isBlank()) return lexical;
        var result=new java.util.LinkedHashSet<>(lexical);
        if (Set.of("searchNearbyShops","shopHours","listShopVouchers","explainVoucherRules","calculateVoucherCost")
                .contains(semantic)) result.add(semantic);
        return Set.copyOf(result);
    }

    // An empty set keeps all tools available when intent is unclear.
    static Set<String> candidates(String question) {
        boolean search = SEARCH.matcher(question).find();
        boolean vouchers = VOUCHERS.matcher(question).find();
        boolean rules = RULES.matcher(question).find();
        boolean quote = QUOTE.matcher(question).find();
        if (search) return Set.of("searchNearbyShops");
        if (HOURS.matcher(question).find()) {
            if (quote || rules || vouchers || question.contains("券")) return Set.of();
            return Set.of("searchNearbyShops", "shopHours");
        }
        if (quote && rules) return Set.of();
        if (quote) return Set.of("listShopVouchers", "calculateVoucherCost");
        if (rules) return Set.of("listShopVouchers", "explainVoucherRules");
        if (vouchers) return Set.of("listShopVouchers");
        return Set.of();
    }

    static Set<String> afterSuccess(String question, String tool) {
        boolean rules = RULES.matcher(question).find()
                || question.matches("(?s).*(周[一二三四五六日天]|周末).*(能用|可用).*");
        boolean quote = QUOTE.matcher(question).find();
        if ("searchNearbyShops".equals(tool)) {
            if (HOURS.matcher(question).find()) {
                if (rules || quote || question.contains("券") || question.contains("优惠")) return Set.of();
                return Set.of("shopHours");
            }
            if (rules || quote || VOUCHERS.matcher(question).find()
                    || question.contains("券") || question.contains("优惠") || question.contains("划算")) {
                return Set.of("listShopVouchers");
            }
        }
        if ("listShopVouchers".equals(tool) || "explainVoucherRules".equals(tool)) {
            if (rules && quote) return Set.of("listShopVouchers", "explainVoucherRules", "calculateVoucherCost");
            if (rules) return Set.of("listShopVouchers", "explainVoucherRules");
            if (quote) return Set.of("listShopVouchers", "calculateVoucherCost");
        }
        return Set.of();
    }
}
