package com.glassehr.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.glassehr.payroll.FormPrintService;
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
    @MockitoBean FormPrintService prints;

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
                delete(BASE + "/cycle-grants/1").header(AuthInterceptor.ACTOR_ID_HEADER, actor),
                get(BASE + "/reports/1/forms").header(AuthInterceptor.ACTOR_ID_HEADER, actor),
                post(BASE + "/reports/1/print").contentType(MediaType.APPLICATION_JSON).content("{\"purpose\":\"REVIEW\"}")
                        .header(AuthInterceptor.ACTOR_ID_HEADER, actor),
                put(BASE + "/reports/1/receipt").contentType(MediaType.APPLICATION_JSON).content("{}")
                        .header(AuthInterceptor.ACTOR_ID_HEADER, actor),
                delete(BASE + "/reports/1/receipt").header(AuthInterceptor.ACTOR_ID_HEADER, actor),
                efile(1, actor));
    }

    private static RequestBuilder efile(long id, String actor) {
        return post(BASE + "/reports/" + id + "/efile").contentType(MediaType.APPLICATION_JSON)
                .content("{\"filingType\":\"REGULAR\",\"hometaxUserId\":\"fakeuser1\"}")
                .header(AuthInterceptor.ACTOR_ID_HEADER, actor);
    }

    @Test void 전자신고_파일은_신고_파일_옵션과_원천세_옵션이_모두_있어야_한다() throws Exception {
        modules.disableOption(TenantModuleOptions.FILING_FILE);
        mvc.perform(efile(5, "payclose1")).andExpect(status().isForbidden());
        // 원천세 신고서 다른 경로는 그대로 열린다.
        mvc.perform(get(BASE + "/cycle-grants").header(AuthInterceptor.ACTOR_ID_HEADER, "payclose1"))
                .andExpect(status().isOk());
        modules.reset();
        modules.disableOption(TenantModuleOptions.WITHHOLDING_TAX);
        mvc.perform(efile(5, "payclose1")).andExpect(status().isForbidden());
        modules.reset();
        mvc.perform(efile(5, "emp1")).andExpect(status().isForbidden());
        verifyNoInteractions(prints);
    }

    @Test void 전자신고_파일은_세션_법인으로_만들고_해시를_붙여_캐시하지_않는다() throws Exception {
        when(prints.efile(any(), anyLong(), any(), any()))
                .thenReturn(new FormPrintService.Efile("20270102C103900.01", new byte[] {0x32, 0x31}, false, "ab12"));
        mvc.perform(post(BASE + "/reports/5/efile").param("enterCd", "OTHER").contentType(MediaType.APPLICATION_JSON)
                .content("{\"filingType\":\"REGULAR\",\"hometaxUserId\":\"fakeuser1\",\"enterCd\":\"OTHER\"}")
                .header(AuthInterceptor.ACTOR_ID_HEADER, "payclose1"))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(header().string("Content-Type", "application/octet-stream"))
                .andExpect(header().string("X-File-Sha256", "ab12"))
                .andExpect(header().string("X-Reprint", "false"))
                .andExpect(header().string("Content-Disposition",
                        org.hamcrest.Matchers.containsString("20270102C103900.01")));
        verify(prints).efile(argThat(u -> "C001".equals(u.enterCd())), eq(5L),
                argThat(r -> "REGULAR".equals(r.filingType()) && "fakeuser1".equals(r.hometaxUserId())),
                eq(BASE + "/reports/5/efile"));
        PrivacyAudit a = WithholdingTaxController.class.getMethod("efile", long.class, FormPrintService.EfileReq.class,
                AuthUser.class, jakarta.servlet.http.HttpServletRequest.class).getAnnotation(PrivacyAudit.class);
        assertThat(a).isNotNull();
        assertThat(a.item()).isEqualTo(PrivacyAccessLog.Item.PAY_INFO);
    }

    @Test void 급여마감_권한이_없거나_원천세_옵션을_끄면_출력_경로도_서비스에_닿지_않는다() throws Exception {
        for (RequestBuilder r : all("emp1")) {
            mvc.perform(r).andExpect(status().isForbidden());
        }
        modules.disableOption(TenantModuleOptions.WITHHOLDING_TAX);
        for (RequestBuilder r : all("payclose1")) {
            mvc.perform(r).andExpect(status().isForbidden());
        }
        verifyNoInteractions(prints);
    }

    @Test void 출력은_세션_법인으로_PDF를_내려주고_캐시하지_않는다() throws Exception {
        when(prints.print(any(), any(), anyLong(), any(), any()))
                .thenReturn(new FormPrintService.Printed("withholding-report-5-v1-review.pdf", new byte[] {1}, true));
        mvc.perform(post(BASE + "/reports/5/print").param("enterCd", "OTHER").contentType(MediaType.APPLICATION_JSON)
                .content("{\"purpose\":\"REVIEW\"}").header(AuthInterceptor.ACTOR_ID_HEADER, "payclose1"))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(header().string("X-Reprint", "true"))
                .andExpect(header().string("Content-Type", "application/pdf"))
                .andExpect(header().string("Content-Disposition",
                        org.hamcrest.Matchers.containsString("withholding-report-5-v1-review.pdf")));
        verify(prints).print(argThat(u -> "C001".equals(u.enterCd())), eq("WHT"), eq(5L),
                argThat(r -> "REVIEW".equals(r.purpose())), eq(BASE + "/reports/5/print"));
        mvc.perform(get(BASE + "/reports/5/forms").header(AuthInterceptor.ACTOR_ID_HEADER, "payclose1"))
                .andExpect(status().isOk());
        verify(prints).forms(argThat(u -> "C001".equals(u.enterCd())), eq("WHT"), eq(5L));
    }

    @Test void 금액을_읽는_출력_API는_개인정보_조회_로그_대상() throws Exception {
        PrivacyAudit a = WithholdingTaxController.class.getMethod("print", long.class, FormPrintService.PrintReq.class,
                AuthUser.class, jakarta.servlet.http.HttpServletRequest.class).getAnnotation(PrivacyAudit.class);
        assertThat(a).isNotNull();
        assertThat(a.item()).isEqualTo(PrivacyAccessLog.Item.PAY_INFO);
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
