package com.hmdp.marketing;

import java.time.LocalDate;
import java.time.LocalDateTime;

public class CampaignDraft {
    public Long shopId, payValue, actualValue, minSpend;
    public Integer stock;
    public String title, rules, weekdays;
    public LocalDateTime beginTime, endTime;
    public LocalDate validFrom, validTo;

    public boolean valid() {
        return shopId != null && shopId > 0 && title != null && !title.trim().isEmpty()
                && title.length() <= 80 && rules != null && !rules.trim().isEmpty() && rules.length() <= 512
                && stock != null && stock > 0 && stock <= 1000000
                && payValue != null && payValue > 0 && actualValue != null && actualValue > payValue
                && actualValue <= 100000000 && minSpend != null && minSpend >= 0 && minSpend <= 100000000
                && beginTime != null && endTime != null && endTime.isAfter(LocalDateTime.now())
                && beginTime.withNano(0).isBefore(endTime.withNano(0))
                && validFrom != null && validTo != null && !validFrom.isAfter(validTo)
                && !validTo.isBefore(endTime.minusNanos(1).toLocalDate())
                && weekdays != null && weekdays.matches("[1-7]{1,7}")
                && weekdays.chars().distinct().count() == weekdays.length();
    }
}
