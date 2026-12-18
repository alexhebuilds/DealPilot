package com.hmdp.service.impl;

import com.hmdp.dto.UserDTO;
import com.hmdp.marketing.*;
import com.hmdp.service.IVoucherOrderService;
import com.hmdp.utils.UserHolder;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.core.io.ClassPathResource;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Collections;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

@EnabledIfSystemProperty(named = "phase1.mysqlPort", matches = "[0-9]+")
@EnabledIfSystemProperty(named = "redis.exe", matches = ".+")
class CampaignIntegrationTest extends VoucherOrderIntegrationTest {
    @Override
    void verifyFlow(ConfigurableApplicationContext ctx, JdbcTemplate sql) {
        new ResourceDatabasePopulator(new ClassPathResource("db/phase2.sql")).execute(sql.getDataSource());
        CampaignService service = ctx.getBean(CampaignService.class);
        CampaignPublisher publisher = ctx.getBean(CampaignPublisher.class);
        IVoucherOrderService orders = ctx.getBean(IVoucherOrderService.class);
        UserDTO user = new UserDTO();
        user.setId(42L);
        UserHolder.saveUser(user);
        CampaignDraft draft = new CampaignDraft();
        draft.shopId = 1L;
        draft.title = "双人餐";
        draft.rules = "仅限堂食";
        draft.payValue = 8000L;
        draft.actualValue = 10000L;
        draft.minSpend = 12000L;
        draft.stock = 2;
        draft.beginTime = LocalDateTime.now().minusMinutes(1);
        draft.endTime = LocalDateTime.now().plusHours(2);
        draft.validFrom = LocalDate.now();
        draft.validTo = LocalDate.now().plusDays(5);
        draft.weekdays = "" + LocalDate.now().getDayOfWeek().getValue();
        assertFalse(service.create(draft).getSuccess());
        sql.update("INSERT INTO merchant_shop(user_id,shop_id,role) VALUES (42,1,'OWNER')");
        Long id = (Long) service.create(draft).getData();
        assertFalse(orders.seckillVoucher(id).getSuccess());
        assertTrue(service.change(id, 1, "PUBLISHED").getSuccess());
        publisher.flush();
        assertFalse(service.change(id, 1, "PAUSED").getSuccess());
        assertEquals(1, service.batch(Collections.singletonList(1L)).size());
        Map<?, ?> cost = (Map<?, ?>) service.quote(id, 16800, LocalDate.now()).getData();
        assertEquals(14800L, cost.get("total"));
        assertEquals(2000L, cost.get("saving"));
        assertFalse(service.quote(id, 11999, LocalDate.now()).getSuccess());
        assertFalse(service.quote(id, 16800, LocalDate.now().plusDays(1)).getSuccess());
        assertTrue(orders.seckillVoucher(id).getSuccess());
        user.setId(43L);
        assertFalse(service.change(id, 2, "PAUSED").getSuccess());
        user.setId(42L);
        org.springframework.data.redis.core.StringRedisTemplate redis = ctx.getBean(org.springframework.data.redis.core.StringRedisTemplate.class);
        org.springframework.transaction.support.TransactionTemplate tx = ctx.getBean(org.springframework.transaction.support.TransactionTemplate.class);
        tx.executeWithoutResult(status -> {
            assertTrue(service.change(id, 2, "PAUSED").getSuccess());
            status.setRollbackOnly();
        });
        assertEquals("1", redis.opsForHash().get("seckill:activity:"+id,"status"));
        assertTrue(service.change(id, 2, "PAUSED").getSuccess());
        assertTrue(service.batch(Collections.singletonList(1L)).isEmpty());
        assertFalse(service.quote(id, 16800, LocalDate.now()).getSuccess());
        redis.opsForValue().set("seckill:blocked:"+id,"NO_STOCK");
        assertFalse(service.change(id, 3, "PUBLISHED").getSuccess());
        redis.delete("seckill:blocked:"+id);
        assertTrue(service.change(id, 3, "PUBLISHED").getSuccess());
        publisher.flush();
        user.setId(43L);
        assertTrue(orders.seckillVoucher(id).getSuccess());
        user.setId(44L);
        assertFalse(orders.seckillVoucher(id).getSuccess());
        user.setId(42L);
        assertTrue(service.change(id, 4, "ENDED").getSuccess());
        assertFalse(service.change(id, 5, "PUBLISHED").getSuccess());
    }
}
