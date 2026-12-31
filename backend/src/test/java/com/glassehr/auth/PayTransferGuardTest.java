package com.glassehr.auth;

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.glassehr.payroll.PayTransferController;
import com.glassehr.payroll.PayTransferService;
import com.glassehr.tenant.TenantModuleOptions;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(PayTransferController.class)
@Import(TestAuth.class)
class PayTransferGuardTest {
    @Autowired MockMvc mvc;
    @Autowired TestAuthUsers.TestTenantModules modules;
    @MockitoBean PrivacyLogService logs;
    @MockitoBean PayTransferService service;
    private static final String BASE = "/api/pay-runs/7/transfers/";

    @AfterEach void reset() { modules.reset(); }

    @Test void 옵션과_급여마감권한_필수() throws Exception {
        for (String name : Set.of("preview", "export")) {
            mvc.perform(post(BASE + name).header(AuthInterceptor.ACTOR_ID_HEADER, "emp1"))
                    .andExpect(status().isForbidden());
        }
        modules.disableOption(TenantModuleOptions.BANK_TRANSFER);
        for (String name : Set.of("preview", "export")) {
            mvc.perform(post(BASE + name).header(AuthInterceptor.ACTOR_ID_HEADER, "payclose1"))
                    .andExpect(status().isForbidden()).andExpect(jsonPath("$.error").value("구독하지 않은 기능이에요"));
        }
        verifyNoInteractions(service);
    }

    @Test void 급여마감_세션_법인으로_조회() throws Exception {
        mvc.perform(post(BASE + "preview").contentType("application/json").content("[]")
                .header(AuthInterceptor.ACTOR_ID_HEADER, "payclose1").param("enterCd", "OTHER"))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"));
        verify(service).preview(argThat(u -> "C001".equals(u.enterCd())), eq(7L), eq(Set.of()), anyString());
    }
}
