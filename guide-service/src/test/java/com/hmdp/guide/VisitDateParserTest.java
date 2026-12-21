package com.hmdp.guide;

import org.junit.jupiter.api.Test;
import java.time.LocalDate;
import static org.junit.jupiter.api.Assertions.*;

class VisitDateParserTest {
    private final LocalDate today = LocalDate.of(2026,12,31);

    @Test void resolvesChineseDatesAndWeekdaysAcrossYears() {
        assertEquals(LocalDate.of(2027,1,2), VisitDateParser.parse("本周六到店",today));
        assertEquals(LocalDate.of(2027,1,4), VisitDateParser.parse("下周一到店",today));
        assertEquals(LocalDate.of(2027,1,5), VisitDateParser.parse("2027年1月5号到店",today));
        assertEquals(LocalDate.of(2026,12,31), VisitDateParser.parse("12月31日到店",today));
    }

    @Test void asksForOneDateUnlessUserExplicitlyChangesIt() {
        assertThrows(IllegalArgumentException.class, () -> VisitDateParser.parse("今天还是明天",today));
        assertThrows(IllegalArgumentException.class, () -> VisitDateParser.parse("2027年2月29日",today));
        assertEquals(LocalDate.of(2027,1,1), VisitDateParser.parse("原定今天，改到明天",today));
        assertNull(VisitDateParser.parse("周末能用吗",today));
    }
}
