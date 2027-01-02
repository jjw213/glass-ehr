package com.glassehr.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.glassehr.payroll.FormPrintService;
import com.glassehr.payroll.PayPaymentDataService;
import com.glassehr.payroll.SimplePayStmtController;
import com.glassehr.payroll.SimplePayStmtService;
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

/** #556 근로소득 간이지급명세서 API: 간이지급명세서 옵션 해제·권한·세션 법인·조회 로그 표시. */
@WebMvcTest(SimplePayStmtController.class)
@Import(TestAuth.class)
class SimplePayStmtGuardTest {
    @Autowired MockMvc mvc;
    @Autowired TestAuthUsers.TestTenantModules modules;
    @MockitoBean PrivacyLogService logs;
    @MockitoBean PayPaymentDataService payments;
    @MockitoBean SimplePayStmtService service;
    @MockitoBean FormPrintService prints;

    private static final String BASE = "/api/simple-pay-stmt/statements";

    @AfterEach void reset() { modules.reset(); }

    private static List<RequestBuilder> all(String actor) {
        String lock = "{\"lockNo\":0}";
        return List.of(
                get(BASE).param("period", "2027-02").header(AuthInterceptor.ACTOR_ID_HEADER, actor),
                get(BASE + "/1").header(AuthInterceptor.ACTOR_ID_HEADER, actor),
                get(BASE + "/1/history").header(AuthInterceptor.ACTOR_ID_HEADER, actor),
                post(BASE).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"submitterBizNo\":\"0000000002\",\"period\":\"2027-02\"}")
                        .header(AuthInterceptor.ACTOR_ID_HEADER, actor),
                post(BASE + "/1/refresh").contentType(MediaType.APPLICATION_JSON).content(lock)
                        .header(AuthInterceptor.ACTOR_ID_HEADER, actor),
                post(BASE + "/1/acks").contentType(MediaType.APPLICATION_JSON).content(lock)
                        .header(AuthInterceptor.ACTOR_ID_HEADER, actor),
                delete(BASE + "/1/acks/2").param("lockNo", "0").header(AuthInterceptor.ACTOR_ID_HEADER, actor),
                post(BASE + "/1/verify").contentType(MediaType.APPLICATION_JSON).content(lock)
                        .header(AuthInterceptor.ACTOR_ID_HEADER, actor),
                post(BASE + "/1/close").contentType(MediaType.APPLICATION_JSON).content(lock)
                        .header(AuthInterceptor.ACTOR_ID_HEADER, actor),
                get(BASE + "/1/forms").header(AuthInterceptor.ACTOR_ID_HEADER, actor),
                post(BASE + "/1/print").contentType(MediaType.APPLICATION_JSON).content("{\"purpose\":\"REVIEW\"}")
                        .header(AuthInterceptor.ACTOR_ID_HEADER, actor),
                put(BASE + "/1/receipt").contentType(MediaType.APPLICATION_JSON).content("{}")
                        .header(AuthInterceptor.ACTOR_ID_HEADER, actor),
                delete(BASE + "/1/receipt").header(AuthInterceptor.ACTOR_ID_HEADER, actor));
    }

    @Test void 급여마감_권한이_없거나_간이지급_옵션을_끄면_출력_경로도_서비스에_닿지_않는다() throws Exception {
        for (RequestBuilder r : all("emp1")) {
            mvc.perform(r).andExpect(status().isForbidden());
        }
        modules.disableOption(TenantModuleOptions.SIMPLE_PAY_STMT);
        for (RequestBuilder r : all("payclose1")) {
            mvc.perform(r).andExpect(status().isForbidden());
        }
        verifyNoInteractions(prints);
    }

    @Test void 출력과_접수_근거는_세션_법인으로만_처리한다() throws Exception {
        when(prints.print(any(), any(), anyLong(), any(), any()))
                .thenReturn(new FormPrintService.Printed("simple-pay-stmt-3-v1-review.pdf", new byte[] {1}, false));
        mvc.perform(post(BASE + "/3/print").param("enterCd", "OTHER").contentType(MediaType.APPLICATION_JSON)
                .content("{\"purpose\":\"REVIEW\"}").header(AuthInterceptor.ACTOR_ID_HEADER, "payclose1"))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"));
        verify(prints).print(argThat(u -> "C001".equals(u.enterCd())), eq("SPS"), eq(3L), any(),
                eq(BASE + "/3/print"));
        mvc.perform(put(BASE + "/3/receipt").contentType(MediaType.APPLICATION_JSON)
                .content("{\"receiptNo\":\"R1\",\"receiptDate\":\"2027-01-02\",\"enterCd\":\"OTHER\"}")
                .header(AuthInterceptor.ACTOR_ID_HEADER, "payclose1")).andExpect(status().isOk());
        verify(prints).saveReceipt(argThat(u -> "C001".equals(u.enterCd())), eq("SPS"), eq(3L),
                argThat(r -> "R1".equals(r.receiptNo())));
    }

    @Test void 금액을_읽는_출력_API는_개인정보_조회_로그_대상() throws Exception {
        PrivacyAudit a = SimplePayStmtController.class.getMethod("print", long.class, FormPrintService.PrintReq.class,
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

    @Test void 간이지급명세서_옵션을_끄면_모든_명세서_경로가_막힌다() throws Exception {
        modules.disableOption(TenantModuleOptions.SIMPLE_PAY_STMT);
        for (RequestBuilder r : all("payclose1")) {
            mvc.perform(r).andExpect(status().isForbidden());
        }
        verifyNoInteractions(service);
    }

    @Test void 원천세_옵션만_꺼도_명세서는_열린다() throws Exception {
        modules.disableOption(TenantModuleOptions.WITHHOLDING_TAX);
        mvc.perform(get(BASE).param("period", "2027-02").header(AuthInterceptor.ACTOR_ID_HEADER, "payclose1"))
                .andExpect(status().isOk());
    }

    @Test void 세션_법인으로만_처리하고_상세는_캐시하지_않는다() throws Exception {
        mvc.perform(get(BASE + "/5").param("enterCd", "OTHER").header(AuthInterceptor.ACTOR_ID_HEADER, "payclose1"))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"));
        verify(service).detail(argThat(u -> "C001".equals(u.enterCd())), eq(5L), eq(BASE + "/5"));
        mvc.perform(post(BASE + "/5/close").contentType(MediaType.APPLICATION_JSON)
                .content("{\"lockNo\":3,\"enterCd\":\"OTHER\"}").header(AuthInterceptor.ACTOR_ID_HEADER, "payclose1"))
                .andExpect(status().isOk());
        verify(service).close(argThat(u -> "C001".equals(u.enterCd())), eq(5L), argThat(r -> r.lockNo() == 3L),
                eq(BASE + "/5/close"));
        mvc.perform(get(BASE).param("period", "2027-02").param("enterCd", "OTHER")
                .header(AuthInterceptor.ACTOR_ID_HEADER, "payclose1")).andExpect(status().isOk());
        verify(service).units(argThat(u -> "C001".equals(u.enterCd())), eq("2027-02"));
    }

    @Test void 소득자별_금액을_돌려주는_명세서_API는_개인정보_조회_로그_대상() {
        List<String> names = List.of("statement", "create", "refresh", "addAck", "deleteAck", "verify", "close");
        int found = 0;
        for (Method m : SimplePayStmtController.class.getMethods()) {
            if (m.getReturnType().equals(org.springframework.http.ResponseEntity.class) && names.contains(m.getName())
                    && m.getParameterTypes().length > 0 && m.getParameterTypes()[0] != com.glassehr.payroll.PayPaymentDataService.MapSave.class) {
                PrivacyAudit a = m.getAnnotation(PrivacyAudit.class);
                assertThat(a).as(m.getName()).isNotNull();
                assertThat(a.item()).isEqualTo(PrivacyAccessLog.Item.PAY_INFO);
                found++;
            }
        }
        assertThat(found).isEqualTo(names.size());
    }
}
