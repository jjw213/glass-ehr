package com.glassehr.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.glassehr.payroll.PayPaymentDataService;
import com.glassehr.payroll.WithholdingReportService;
import com.glassehr.payroll.WithholdingTaxController;
import com.glassehr.tenant.TenantModuleOptions;
import java.lang.reflect.Method;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.RequestBuilder;

/** #555 원천징수이행상황신고서·반기 승인 API: 원천세 옵션 해제·권한·세션 법인·조회 로그 표시. */
@WebMvcTest(WithholdingTaxController.class)
@Import(TestAuth.class)
class WithholdingReportGuardTest {
    @Autowired MockMvc mvc;
    @Autowired TestAuthUsers.TestTenantModules modules;
    @MockitoBean PrivacyLogService logs;
    @MockitoBean PayPaymentDataService payments;
    @MockitoBean WithholdingReportService service;

    private static final String BASE = "/api/withholding-tax";

    @AfterEach void reset() { modules.reset(); }

    private static List<RequestBuilder> all(String actor) {
        String lock = "{\"lockNo\":0}";
        return List.of(
                get(BASE + "/reports").param("from", "2027-01").param("to", "2027-03").header(AuthInterceptor.ACTOR_ID_HEADER, actor),
                get(BASE + "/reports/1").header(AuthInterceptor.ACTOR_ID_HEADER, actor),
                post(BASE + "/reports").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"siteCode\":\"S01\",\"cycle\":\"MONTHLY\",\"period\":\"2027-03\"}")
                        .header(AuthInterceptor.ACTOR_ID_HEADER, actor),
                post(BASE + "/reports/1/refresh").contentType(MediaType.APPLICATION_JSON).content(lock)
                        .header(AuthInterceptor.ACTOR_ID_HEADER, actor),
                post(BASE + "/reports/1/adjustments").contentType(MediaType.APPLICATION_JSON).content(lock)
                        .header(AuthInterceptor.ACTOR_ID_HEADER, actor),
                delete(BASE + "/reports/1/adjustments/2").param("lockNo", "0").header(AuthInterceptor.ACTOR_ID_HEADER, actor),
                post(BASE + "/reports/1/verify").contentType(MediaType.APPLICATION_JSON).content(lock)
                        .header(AuthInterceptor.ACTOR_ID_HEADER, actor),
                post(BASE + "/reports/1/close").contentType(MediaType.APPLICATION_JSON).content(lock)
                        .header(AuthInterceptor.ACTOR_ID_HEADER, actor),
                get(BASE + "/cycle-grants").header(AuthInterceptor.ACTOR_ID_HEADER, actor),
                post(BASE + "/cycle-grants").contentType(MediaType.APPLICATION_JSON).content("{}")
                        .header(AuthInterceptor.ACTOR_ID_HEADER, actor),
                delete(BASE + "/cycle-grants/1").header(AuthInterceptor.ACTOR_ID_HEADER, actor));
    }

    @Test void 급여마감_권한이_없으면_403() throws Exception {
        for (RequestBuilder r : all("emp1")) {
            mvc.perform(r).andExpect(status().isForbidden());
        }
        verifyNoInteractions(service);
    }

    @Test void 원천세_옵션을_끄면_모든_신고서_경로가_막힌다() throws Exception {
        modules.disableOption(TenantModuleOptions.WITHHOLDING_TAX);
        for (RequestBuilder r : all("payclose1")) {
            mvc.perform(r).andExpect(status().isForbidden());
        }
        verifyNoInteractions(service);
    }

    @Test void 간이지급명세서_옵션만_꺼도_신고서는_열린다() throws Exception {
        modules.disableOption(TenantModuleOptions.SIMPLE_PAY_STMT);
        mvc.perform(get(BASE + "/cycle-grants").header(AuthInterceptor.ACTOR_ID_HEADER, "payclose1"))
                .andExpect(status().isOk());
    }

    @Test void 세션_법인으로만_처리하고_상세는_캐시하지_않는다() throws Exception {
        mvc.perform(get(BASE + "/reports/5").param("enterCd", "OTHER").header(AuthInterceptor.ACTOR_ID_HEADER, "payclose1"))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"));
        verify(service).detail(argThat(u -> "C001".equals(u.enterCd())), eq(5L), eq(BASE + "/reports/5"));
        mvc.perform(post(BASE + "/reports/5/close").contentType(MediaType.APPLICATION_JSON)
                .content("{\"lockNo\":3,\"enterCd\":\"OTHER\"}").header(AuthInterceptor.ACTOR_ID_HEADER, "payclose1"))
                .andExpect(status().isOk());
        verify(service).close(argThat(u -> "C001".equals(u.enterCd())), eq(5L),
                argThat(r -> r.lockNo() == 3L), eq(BASE + "/reports/5/close"));
        mvc.perform(get(BASE + "/reports").param("from", "2027-01").param("to", "2027-03")
                .header(AuthInterceptor.ACTOR_ID_HEADER, "payclose1")).andExpect(status().isOk());
        verify(service).list(argThat(u -> "C001".equals(u.enterCd())), eq("2027-01"), eq("2027-03"));
        mvc.perform(get(BASE + "/cycle-grants").header(AuthInterceptor.ACTOR_ID_HEADER, "payclose1"))
                .andExpect(status().isOk());
        verify(service).grants(any());
    }

    @Test void 사원별_금액을_돌려주는_신고서_API는_개인정보_조회_로그_대상() {
        for (Method m : WithholdingTaxController.class.getMethods()) {
            if (m.getReturnType().equals(org.springframework.http.ResponseEntity.class)
                    && List.of("report", "createReport", "refresh", "addAdjustment", "deleteAdjustment", "verify", "close")
                            .contains(m.getName())) {
                PrivacyAudit a = m.getAnnotation(PrivacyAudit.class);
                assertThat(a).as(m.getName()).isNotNull();
                assertThat(a.item()).isEqualTo(PrivacyAccessLog.Item.PAY_INFO);
            }
        }
    }
}
