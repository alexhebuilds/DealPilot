package com.hmdp.guide;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.ai.support.ToolCallbacks;
import java.time.LocalDate;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class GuideToolsTest {
    final ObjectMapper mapper = new ObjectMapper();
    final Catalog catalog = mock(Catalog.class);
    final List<String> events = new ArrayList<>();
    final GuideTools tools = new GuideTools(catalog,(type,data) -> events.add(type));

    @Test void explainOnlySelectedCard() throws Exception {
        var rows = mapper.readTree("[{\"id\":11},{\"id\":12}]");
        when(catalog.get("/voucher/batch?shopIds=1")).thenReturn(rows);
        var index = mock(RuleIndex.class);
        new GuideTools(catalog,(type,data)->events.add(type),index,"周末").explainVoucherRules(1,12);
        verify(index).lookupBatch(List.of(rows.get(1)),"周末");
        assertEquals(List.of("voucher_card","citation"),events);
    }

    @Test void locationAndBudget() throws Exception {
        when(catalog.get("/shop/of/type?typeId=1&current=1")).thenReturn(mapper.readTree("""
            [{"id":1,"name":"茶餐厅","avgPrice":80,"x":120.149192,"y":30.316078},
             {"id":2,"name":"火锅","avgPrice":90,"x":121,"y":30},
             {"id":3,"name":"牛排","avgPrice":120,"x":120.149192,"y":30.316078}]
            """));
        var shops = tools.searchNearbyShops("美食","",2000,2,180);
        assertEquals(1,shops.size());
        assertEquals(1,shops.get(0).id());
        assertEquals(0,shops.get(0).meters());
        assertEquals(List.of("shop_card"),events);
        assertThrows(IllegalArgumentException.class,()->tools.searchNearbyShops("美食","",0,2,180));
    }

    @Test void priceComesFromBackend() throws Exception {
        String date = LocalDate.now().toString();
        when(catalog.get("/voucher/11/quote?bill=16800&date="+date)).thenReturn(mapper.readTree(
                "{\"pay\":8000,\"balance\":6800,\"total\":14800,\"saving\":2000}"));
        assertEquals(14800,tools.calculateVoucherCost(11,16800,date).get("total").asInt());
        assertThrows(IllegalArgumentException.class,()->tools.calculateVoucherCost(0,16800,date));
        assertEquals(List.of("quote"),events);
    }

    @Test void ruleMustBelongToShop() throws Exception {
        when(catalog.get("/voucher/batch?shopIds=1")).thenReturn(mapper.readTree(
                "[{\"id\":11,\"shopId\":1,\"rules\":\"仅限堂食\"}]"));
        assertEquals("仅限堂食",tools.explainVoucherRules(1,11).path("rules").asText());
        assertThrows(IllegalArgumentException.class,()->tools.explainVoucherRules(1,12));
        assertEquals(5,ToolCallbacks.from(tools).length);
    }

    @Test void openingHoursAreReadFromTheRequestedShop() throws Exception {
        when(catalog.get("/shop/1")).thenReturn(mapper.readTree(
                "{\"id\":1,\"name\":\"茶餐厅\",\"openHours\":\"09:00-21:00\"}"));
        when(catalog.get("/shop/2")).thenReturn(mapper.readTree("{\"id\":2}"));
        assertEquals("09:00-21:00", tools.shopHours(1).openHours());
        assertEquals("未登记", tools.shopHours(2).openHours());
        assertThrows(IllegalArgumentException.class, () -> tools.shopHours(0));
        assertEquals(Set.of("shopHours"),GuideToolRouter.afterSuccess("附近哪家几点打烊","searchNearbyShops"));
    }

    @Test void voucherTimesUseShanghaiClock() throws Exception {
        when(catalog.get("/voucher/batch?shopIds=1")).thenReturn(mapper.readTree(
                "[{\"id\":11,\"endTime\":\"2026-12-24T04:59:21.000+00:00\"}]"));
        assertEquals("2026-12-24 12:59:21",tools.listShopVouchers(1).get(0).path("endTime").asText());
    }
}
