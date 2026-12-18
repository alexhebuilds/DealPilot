package com.hmdp.service.impl;

import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.hmdp.entity.VoucherOrder;
import com.hmdp.dto.UserDTO;
import com.hmdp.utils.UserHolder;
import com.hmdp.service.IVoucherOrderService.Outcome;
import com.hmdp.mapper.VoucherOrderMapper;
import com.hmdp.service.ISeckillVoucherService;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class VoucherOrderTest {
    private final VoucherOrderServiceImpl service = new VoucherOrderServiceImpl();
    private final VoucherOrderMapper mapper = mock(VoucherOrderMapper.class);
    private final ISeckillVoucherService stock = mock(ISeckillVoucherService.class);
    private final VoucherOrder order = new VoucherOrder();

    VoucherOrderTest() {
        ReflectionTestUtils.setField(service, "baseMapper", mapper);
        ReflectionTestUtils.setField(service, "seckillVoucherService", stock);
        when(mapper.findPurchase(33L, 22L)).thenReturn(null);
        order.setId(11L);
        order.setVoucherId(22L);
        order.setUserId(33L);
    }

    @Test
    void normalShutdownFinishesCurrentBatch() throws InterruptedException {
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch finished = new CountDownLatch(1);
        VoucherOrderConsumer consumer = new VoucherOrderConsumer(null, service) {
            @Override void recover(Duration idle) {}
            @Override void readBatch() {
                started.countDown();
                try {
                    Thread.sleep(150);
                    finished.countDown();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
        };
        consumer.start();
        try {
            assertTrue(started.await(3, TimeUnit.SECONDS));
        } finally {
            consumer.stop();
        }
        assertEquals(0, finished.getCount());
    }

    @Test
    void noStockMustNotInsert() {
        assertEquals(Outcome.NO_STOCK, service.createVoucherOrder(order));
        verify(mapper, never()).insert(any());
    }

    @Test
    void replayMustNotDeductAgain() {
        when(mapper.selectById(11L)).thenReturn(order);
        assertEquals(Outcome.SUCCESS, service.createVoucherOrder(order));
        verifyNoInteractions(stock);
        verify(mapper, never()).insert(any());
    }

    @Test
    void failedInsertMustRollBack() {
        when(stock.update(any(Wrapper.class))).thenReturn(true);
        assertThrows(IllegalStateException.class, () -> service.createVoucherOrder(order));
    }

    @Test
    void otherOrderForSameVoucherIsDuplicate() {
        when(mapper.findPurchase(33L, 22L)).thenReturn(77L);
        assertEquals(Outcome.DUPLICATE, service.createVoucherOrder(order));
        verifyNoInteractions(stock);
    }

    @Test
    void onlyOwnerCanSeeCommittedOrder() {
        when(mapper.selectById(11L)).thenReturn(order);
        UserDTO user = new UserDTO();
        UserHolder.saveUser(user);
        try {
            user.setId(33L);
            assertEquals("SUCCESS", service.orderStatus(11L).getData());
            user.setId(44L);
            assertFalse(service.orderStatus(11L).getSuccess());
        } finally {
            UserHolder.removeUser();
        }
    }
}
