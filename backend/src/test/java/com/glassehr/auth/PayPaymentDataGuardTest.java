package com.glassehr.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.glassehr.payroll.PayPaymentDataService;
import com.glassehr.payroll.SimplePayStmtController;
import com.glassehr.payroll.WithholdingTaxController;
import com.glassehr.tenant.TenantModuleOptions;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

/** #554 원천세·간이지급 공통 지급 자료 API: 옵션 해제·권한·세션 법인·조회 로그 표시. */
@WebMvcTest({WithholdingTaxController.class, SimplePayStmtController.class})
@Import(TestAuth.class)
class PayPaymentDataGuardTest {
    @Autowired MockMvc mvc;
    @Autowired TestAuthUsers.TestTenantModules modules;
    @MockitoBean PrivacyLogService logs;
    @MockitoBean PayPaymentDataService service;
    @MockitoBean com.glassehr.payroll.WithholdingReportService reports;
    @MockitoBean com.glassehr.payroll.SimplePayStmtService statements;
    @MockitoBean com.glassehr.payroll.FormPrintService prints;

    private static final Map<String, String> OPTION = Map.of(
            "/api/withholding-tax", TenantModuleOptions.WITHHOLDING_TAX,
            "/api/simple-pay-stmt", TenantModuleOptions.SIMPLE_PAY_STMT);

    @AfterEach void reset() { modules.reset(); }

    @Test void 급여마감_권한이_없으면_403() throws Exception {
        for (String base : OPTION.keySet()) {
            mvc.perform(get(base + "/payments").param("from", "2027-01").param("to", "2027-01")
                    .header(AuthInterceptor.ACTOR_ID_HEADER, "emp1")).andExpect(status().isForbidden());
            mvc.perform(get(base + "/payer-maps").header(AuthInterceptor.ACTOR_ID_HEADER, "emp1"))
                    .andExpect(status().isForbidden());
            mvc.perform(get(base + "/payer-maps/sites").header(AuthInterceptor.ACTOR_ID_HEADER, "emp1"))
                    .andExpect(status().isForbidden());
        }
        verifyNoInteractions(service);
    }

    @Test void 사업장_선택지도_옵션과_세션_법인을_따른다() throws Exception {
        modules.disableOption(TenantModuleOptions.WITHHOLDING_TAX);
        mvc.perform(get("/api/withholding-tax/payer-maps/sites").header(AuthInterceptor.ACTOR_ID_HEADER, "payclose1"))
                .andExpect(status().isForbidden());
        verifyNoInteractions(service);
        mvc.perform(get("/api/simple-pay-stmt/payer-maps/sites").param("enterCd", "OTHER")
                .header(AuthInterceptor.ACTOR_ID_HEADER, "payclose1")).andExpect(status().isOk());
        verify(service).sites(argThat(u -> "C001".equals(u.enterCd())));
    }

    @Test void 옵션을_끄면_그_업무의_경로만_막힌다() throws Exception {
        modules.disableOption(TenantModuleOptions.WITHHOLDING_TAX);
        mvc.perform(get("/api/withholding-tax/payments").param("from", "2027-01").param("to", "2027-01")
                .header(AuthInterceptor.ACTOR_ID_HEADER, "payclose1"))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.error").value("구독하지 않은 기능이에요"));
        mvc.perform(get("/api/withholding-tax/payer-maps").header(AuthInterceptor.ACTOR_ID_HEADER, "payclose1"))
                .andExpect(status().isForbidden());
        verifyNoInteractions(service);
        mvc.perform(get("/api/simple-pay-stmt/payer-maps").header(AuthInterceptor.ACTOR_ID_HEADER, "payclose1"))
                .andExpect(status().isOk());
        modules.reset();
        modules.disableOption(TenantModuleOptions.SIMPLE_PAY_STMT);
        mvc.perform(get("/api/simple-pay-stmt/payments").param("from", "2027-01").param("to", "2027-01")
                .header(AuthInterceptor.ACTOR_ID_HEADER, "payclose1")).andExpect(status().isForbidden());
    }

    @Test void 세션_법인으로만_조회하고_캐시하지_않는다() throws Exception {
        for (String base : OPTION.keySet()) {
            mvc.perform(get(base + "/payments").param("from", "2027-01").param("to", "2027-02")
                    .param("enterCd", "OTHER").header(AuthInterceptor.ACTOR_ID_HEADER, "payclose1"))
                    .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"));
            verify(service).payments(argThat(u -> "C001".equals(u.enterCd())), isNull(), eq("2027-01"), eq("2027-02"),
                    isNull(), eq(base + "/payments"));
        }
    }

    @Test void 지급_자료_조회는_개인정보_조회_로그_대상() throws Exception {
        for (Class<?> c : java.util.List.of(WithholdingTaxController.class, SimplePayStmtController.class)) {
            PrivacyAudit audit = c.getMethod("payments", String.class, String.class, String.class, String.class,
                    AuthUser.class, jakarta.servlet.http.HttpServletRequest.class).getAnnotation(PrivacyAudit.class);
            assertThat(audit.item()).isEqualTo(PrivacyAccessLog.Item.PAY_INFO);
            assertThat(audit.action()).isEqualTo(PrivacyAccessLog.Action.VIEW);
        }
        assertThat(WithholdingTaxController.class.getAnnotation(Screen.class).value()).containsExactly("withholdingTax");
        assertThat(SimplePayStmtController.class.getAnnotation(Screen.class).value()).containsExactly("simplePayStmt");
    }
}
