package com.hmdp.guide;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.ai.support.ToolCallbacks;
import java.time.LocalDate;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class GuideToolsTest {
    @Test void listingDoesNotSelectOneSideOfAConflict() throws Exception {
        var rows=mapper.readTree("[{\"id\":11,\"version\":3,\"rules\":\"允许携带宠物。禁止携带宠物。\"}]");
        when(catalog.get(anyString())).thenReturn(rows);
        var index=mock(RuleIndex.class);
        var guide=new GuideTools(catalog,(t,d)->events.add(t),index,"第二家有哪些券？");
        assertFalse(guide.listShopVouchers(1).get(0).has("rules"));
        assertEquals(List.of("voucher_card"),events);
        verifyNoInteractions(index);
        assertTrue(rows.get(0).has("rules"));
        var followup=new GuideTools(catalog,(t,d)->events.add(t),index,"这家有哪些券，能带狗吗？");
        assertEquals("规则冲突",followup.listShopVouchers(1).get(0).path("evidenceStatus").asText());
        assertEquals(List.of("voucher_card","voucher_card","citation"),events);
    }
    @Test void scopedExceptionsAreNotUnconditionalConflicts() {
        assertTrue(RuleConflict.find("工作日允许携带宠物。节假日禁止携带宠物。","可以带猫吗").isEmpty());
        assertTrue(RuleConflict.find("需要预约。无需预约。","停车免费吗").isEmpty());
        assertEquals(2,RuleConflict.find("需要预约；无需预约","有哪些规则").size());
        assertEquals(2,RuleConflict.find("支持外带。禁止外带。","能打包吗").size());
    }
    final ObjectMapper mapper = new ObjectMapper();
    final Catalog catalog = mock(Catalog.class);
    final List<String> events = new ArrayList<>();
    final GuideTools tools = new GuideTools(catalog,(type,data) -> events.add(type));

    @Test void conflictingRulesSurviveMissingOrOneSidedRetrieval() throws Exception {
        var rows=mapper.readTree("[{\"id\":11,\"version\":3,\"rules\":\"允许携带宠物。仅限堂食。禁止携带宠物。\"}]");
        when(catalog.get(anyString())).thenAnswer(i->rows.deepCopy());
        for (RuleIndex index : new RuleIndex[]{null,mock(RuleIndex.class)}) {
            if (index!=null) when(index.lookupBatch(anyList(),anyString(),any())).thenReturn(
                    mapper.readTree("{\"11\":[{\"text\":\"允许携带宠物\"}]}"));
            var refs=new ArrayList<Object>();
            var guide=new GuideTools(catalog,(type,data)->{if(type.equals("citation")) refs.add(data);},index,"可以带狗吗");
            var answer=guide.explainVoucherRules(1,11);
            assertEquals("规则冲突",answer.path("evidenceStatus").asText());
            assertEquals(2,answer.path("passages").size());
            assertEquals("商户规则第3条",answer.path("passages").get(1).path("section").asText());
            assertEquals(1,refs.size());
            assertTrue(mapper.valueToTree(refs.get(0)).path("conflict").asBoolean());
        }
    }

    @Test void noAnswerSuppressesUnrelatedCitationButKeepsCard() throws Exception {
        var rows = mapper.readTree("[{\"id\":11,\"version\":2,\"rules\":\"只限堂食\"}]");
        when(catalog.get("/voucher/batch?shopIds=1")).thenReturn(rows);
        var index = mock(RuleIndex.class);
        when(index.lookupBatch(anyList(),eq("停车吗"),any())).thenReturn(mapper.readTree("{\"11\":[]}"));
        var guide = new GuideTools(catalog,(type,data)->events.add(type),index,"停车吗");
        var answer = guide.explainVoucherRules(1,11);
        assertEquals("规则未说明",answer.path("evidenceStatus").asText());
        assertFalse(answer.has("rules"));
        assertEquals(List.of("voucher_card"),events);
    }

    @Test void explainOnlySelectedCard() throws Exception {
        var rows = mapper.readTree("[{\"id\":11},{\"id\":12}]");
        when(catalog.get("/voucher/batch?shopIds=1")).thenReturn(rows);
        var index = mock(RuleIndex.class);
        new GuideTools(catalog,(type,data)->events.add(type),index,"周末").explainVoucherRules(1,12);
        verify(index).lookupBatch(eq(List.of(rows.get(1))),eq("周末"),any(GuideDeadline.class));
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
