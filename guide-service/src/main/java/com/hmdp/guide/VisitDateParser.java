package com.hmdp.guide;

import java.time.DateTimeException;
import java.time.LocalDate;
import java.util.LinkedHashSet;
import java.util.regex.Pattern;

final class VisitDateParser {
    private static final Pattern DATE = Pattern.compile(
            "(?<!\\d)\\d{4}-\\d{2}-\\d{2}(?!\\d)|(?<!\\d)(?:\\d{4}年)?\\d{1,2}月\\d{1,2}[日号]"
                    + "|(?:本|这|下)(?:周|星期)[一二三四五六日天]|大后天|今天|明天|后天");
    private static final Pattern CHANGE = Pattern.compile("改到|改成|改为|换到|换成|换为|推迟到|提前到");
    private static final Pattern NUMBERS = Pattern.compile("\\d+");

    private VisitDateParser() {}

    static LocalDate parse(String question, LocalDate today) {
        var change = CHANGE.matcher(question);
        int start = 0;
        while (change.find()) {
            if (DATE.matcher(question).region(change.end(), question.length()).lookingAt()) {
                start = change.end();
            }
        }
        var dates = new LinkedHashSet<LocalDate>();
        var tokens = DATE.matcher(question).region(start, question.length());
        while (tokens.find()) dates.add(resolve(tokens.group(), today));
        if (dates.size() > 1) throw new IllegalArgumentException("请确认要按哪一天到店。");
        return dates.stream().findFirst().orElse(null);
    }

    private static LocalDate resolve(String token, LocalDate today) {
        try {
            return switch (token) {
                case "今天" -> today;
                case "明天" -> today.plusDays(1);
                case "后天" -> today.plusDays(2);
                case "大后天" -> today.plusDays(3);
                default -> explicitDate(token,today);
            };
        } catch (DateTimeException invalid) {
            throw new IllegalArgumentException("请提供有效的到店日期。", invalid);
        }
    }

    private static LocalDate explicitDate(String token, LocalDate today) {
        if (token.contains("-")) return LocalDate.parse(token);
        if (token.contains("月")) {
            var numbers = NUMBERS.matcher(token);
            return token.contains("年")
                    ? LocalDate.of(number(numbers),number(numbers),number(numbers))
                    : LocalDate.of(today.getYear(),number(numbers),number(numbers));
        }
        char weekday = token.charAt(token.length()-1);
        int index = weekday == '天' ? 6 : "一二三四五六日".indexOf(weekday);
        return today.minusDays(today.getDayOfWeek().getValue()-1L)
                .plusDays(index + (token.startsWith("下") ? 7 : 0));
    }

    private static int number(java.util.regex.Matcher numbers) {
        if (!numbers.find()) throw new DateTimeException("Missing date component");
        return Integer.parseInt(numbers.group());
    }
}
