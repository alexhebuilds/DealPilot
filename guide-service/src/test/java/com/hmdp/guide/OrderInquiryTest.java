package com.hmdp.guide;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class OrderInquiryTest {
    @Test void privateOrderBypassesModelAndHistory() throws Exception {
        var guide = mock(ShoppingGuide.class);
        var catalog = mock(Catalog.class);
        var app = new GuideApplication(guide,catalog,new ObjectMapper());
        String session = UUID.randomUUID().toString().replace("-", "");
        when(catalog.authenticated(session)).thenReturn(true);
        when(catalog.orderStatus(session,123456789012345678L)).thenReturn("SUCCESS");
        var q = new GuideApplication.Question("查订单123456789012345678",UUID.randomUUID());
        var output = new ByteArrayOutputStream();
        app.chat(session,q).getBody().writeTo(output);
        String events = output.toString(StandardCharsets.UTF_8);
        assertTrue(events.contains("领取成功"));
        assertTrue(events.contains("event: done"));
        assertFalse(events.contains(session));
        assertFalse(events.contains("123456789012345678"));
        verifyNoInteractions(guide);
    }

    @Test void ambiguousAndInvalidNumbersStayLocal() {
        var catalog = mock(Catalog.class);
        assertTrue(OrderInquiry.matches("123456789012345678"));
        assertFalse(OrderInquiry.matches("两人账单168元"));
        assertTrue(OrderInquiry.answer(catalog,"","查订单").contains("请提供"));
        assertTrue(OrderInquiry.answer(catalog,"","查订单12和13").contains("一个订单号"));
        assertTrue(OrderInquiry.answer(catalog,"","订单99999999999999999999").contains("核对"));
        verifyNoInteractions(catalog);
    }

    @Test void reviewAndMissingOrdersNeverReportSuccess() {
        var catalog = mock(Catalog.class);
        when(catalog.orderStatus(anyString(),eq(42L))).thenReturn("REVIEW_REQUIRED","UNKNOWN");
        assertTrue(OrderInquiry.answer(catalog,"","查订单42").contains("核查"));
        assertTrue(OrderInquiry.answer(catalog,"","查订单42").contains("不可查询"));
    }
}
