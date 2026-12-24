package com.hmdp.guide;

import java.util.regex.Pattern;

final class FavoriteInquiry {
    private static final Pattern QUERY = Pattern.compile(
            "(?:请|帮我)?(?:查看|查一下|看看|查查|显示|列出)?(?:我的|我)?收藏(?:的)?(?:门店|店铺|商家|夹|列表)?(?:有哪些|有哪几家)?(?:第([0-9]{1,5})页)?[？?。！!]*");

    static String answer(Catalog catalog, String token, String text) {
        var match = QUERY.matcher(text.replaceAll("\\s+", ""));
        if (!match.matches()) return "仅支持查看本人收藏，请输入“我的收藏”。添加或取消收藏请到门店详情页操作。";
        int page = match.group(1) == null ? 1 : Integer.parseInt(match.group(1));
        if (page < 1 || page > 10000) return "请输入有效页码。";
        try {
            var shops = catalog.favorites(token,page);
            if (!shops.isArray()) return "暂时无法查询收藏，请稍后重试。";
            if (shops.isEmpty()) return page == 1 ? "还没有收藏，可以在门店详情页添加。" : "这一页没有收藏。";
            var result = new StringBuilder("我的收藏（第" + page + "页）");
            for (var shop : shops) {
                result.append("\n").append(shop.path("name").asText())
                        .append("（门店 ID ").append(shop.path("id").asText()).append("）");
            }
            if (shops.size() == 10 && page < 10000) result.append("\n可输入“我的收藏第").append(page+1).append("页”继续查询。");
            return result.toString();
        } catch (RuntimeException e) {
            return "暂时无法查询收藏，请稍后重试。";
        }
    }
}
