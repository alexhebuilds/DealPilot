package com.hmdp.guide;

import java.util.regex.Pattern;
import org.springframework.web.client.RestClientException;

/** 订单请求只走本机业务服务，不写入模型上下文。 */
final class OrderInquiry {
    private static final Pattern INTENT = Pattern.compile("订单|查单|单号|抢到没|抢券结果|抢券成功|[0-9]{15,}");
    private static final Pattern NUMBER = Pattern.compile("[0-9]+");

    private OrderInquiry() {}

    static boolean matches(String text) {
        return INTENT.matcher(text).find();
    }

    static String answer(Catalog catalog, String token, String text) {
        var numbers = NUMBER.matcher(text);
        if (!numbers.find()) return "请提供要查询的抢券订单号。";
        String value = numbers.group();
        if (numbers.find()) return "请每次只提供一个订单号。";
        try {
            long id = Long.parseLong(value);
            if (id <= 0) return "请核对订单号。";
            return switch (catalog.orderStatus(token,id)) {
                case "SUCCESS" -> "该订单已落单，领取成功。";
                case "PROCESSING" -> "订单已受理，正在处理，请稍后再查。";
                case "REVIEW_REQUIRED" -> "订单正在人工核查，请勿重复领取。";
                case "FAILED" -> "该订单领取失败。";
                default -> "订单暂不可查询，请核对订单号和当前登录账号。";
            };
        } catch (NumberFormatException invalid) {
            return "请核对订单号。";
        } catch (RestClientException unavailable) {
            return "订单服务暂时不可用，请稍后再查。";
        }
    }
}
