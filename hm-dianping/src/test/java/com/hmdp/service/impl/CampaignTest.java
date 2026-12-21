package com.hmdp.service.impl;

import com.hmdp.controller.VoucherController;
import com.hmdp.dto.UserDTO;
import com.hmdp.marketing.CampaignService;
import com.hmdp.entity.Voucher;
import com.hmdp.service.IVoucherService;
import com.hmdp.utils.UserHolder;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class CampaignTest {
    @Test
    void authorizedMerchantCannotPublishThroughLegacyRoute() {
        VoucherController controller = new VoucherController();
        IVoucherService vouchers = mock(IVoucherService.class);
        CampaignService campaigns = mock(CampaignService.class);
        when(campaigns.canManage(1L)).thenReturn(true);
        ReflectionTestUtils.setField(controller, "voucherService", vouchers);
        ReflectionTestUtils.setField(controller, "campaigns", campaigns);
        Voucher voucher = new Voucher();
        voucher.setShopId(1L);
        UserHolder.saveUser(new UserDTO());
        try {
            assertFalse(controller.addSeckillVoucher(voucher).getSuccess());
            verifyNoInteractions(vouchers);
        } finally {
            UserHolder.removeUser();
        }
    }

    @Test
    void consumerDemoRejectsMerchantAccount() {
        com.hmdp.marketing.LocalMerchantDemo demo = new com.hmdp.marketing.LocalMerchantDemo();
        org.springframework.jdbc.core.JdbcTemplate db = mock(org.springframework.jdbc.core.JdbcTemplate.class);
        ReflectionTestUtils.setField(demo, "db", db);
        ReflectionTestUtils.setField(demo, "consumerId", 1010L);
        org.springframework.mock.web.MockHttpServletRequest req = new org.springframework.mock.web.MockHttpServletRequest();
        req.setRemoteAddr("127.0.0.1");
        req.addHeader("Origin", "http://127.0.0.1:8080");
        req.addHeader("X-Hmdp-Demo", "demo");
        assertFalse(demo.consumer(req).getSuccess());
        verify(db).queryForObject(contains("NOT EXISTS"), eq(Integer.class), eq(1010L));
    }

    @Test
    void anonymousCannotCreateVouchersThroughOldRoutes() {
        UserHolder.removeUser();
        VoucherController controller = new VoucherController();
        IVoucherService vouchers = mock(IVoucherService.class);
        ReflectionTestUtils.setField(controller, "voucherService", vouchers);
        Voucher v = new Voucher();
        v.setShopId(1L);
        assertFalse(controller.addVoucher(v).getSuccess());
        assertFalse(controller.addSeckillVoucher(v).getSuccess());
        verifyNoInteractions(vouchers);
    }
}
