package com.glassehr.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.glassehr.payroll.WithholdingManualController;
import com.glassehr.payroll.WithholdingManualService;
import com.glassehr.tenant.TenantModuleOptions;
import java.lang.reflect.Method;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.RequestBuilder;

/** #561 수기 지급 원장 API: 원천세 옵션 해제·권한·세션 법인·캐시 금지·조회 로그 표시. */
@WebMvcTest(WithholdingManualController.class)
@Import(TestAuth.class)
class WithholdingManualGuardTest {
    @Autowired MockMvc mvc;
    @Autowired TestAuthUsers.TestTenantModules modules;
    @MockitoBean PrivacyLogService logs;
    @MockitoBean WithholdingManualService service;

    private static final String BASE = "/api/withholding-tax/manual";

    @AfterEach void reset() { modules.reset(); }

    private static List<RequestBuilder> all(String actor) {
        return List.of(
                get(BASE).param("from", "2027-01").param("to", "2027-03").header(AuthInterceptor.ACTOR_ID_HEADER, actor),
                get(BASE + "/1").header(AuthInterceptor.ACTOR_ID_HEADER, actor),
                post(BASE).contentType(MediaType.APPLICATION_JSON).content("{}").header(AuthInterceptor.ACTOR_ID_HEADER, actor),
                put(BASE + "/1").contentType(MediaType.APPLICATION_JSON).content("{}").header(AuthInterceptor.ACTOR_ID_HEADER, actor),
                post(BASE + "/1/correct").contentType(MediaType.APPLICATION_JSON).content("{}")
                        .header(AuthInterceptor.ACTOR_ID_HEADER, actor),
                post(BASE + "/1/approve").contentType(MediaType.APPLICATION_JSON).content("{\"lockNo\":0}")
                        .header(AuthInterceptor.ACTOR_ID_HEADER, actor),
                post(BASE + "/1/cancel").contentType(MediaType.APPLICATION_JSON).content("{\"lockNo\":0}")
                        .header(AuthInterceptor.ACTOR_ID_HEADER, actor));
    }

    @Test void 급여마감_권한이_없으면_403() throws Exception {
        for (RequestBuilder r : all("emp1")) {
            mvc.perform(r).andExpect(status().isForbidden());
        }
        verifyNoInteractions(service);
    }

    @Test void 원천세_옵션을_끄면_모든_원장_경로가_막힌다() throws Exception {
        modules.disableOption(TenantModuleOptions.WITHHOLDING_TAX);
        for (RequestBuilder r : all("payclose1")) {
            mvc.perform(r).andExpect(status().isForbidden());
        }
        verifyNoInteractions(service);
    }

    @Test void 세션_법인으로만_처리하고_캐시하지_않는다() throws Exception {
        mvc.perform(get(BASE + "/5").param("enterCd", "OTHER").header(AuthInterceptor.ACTOR_ID_HEADER, "payclose1"))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"));
        verify(service).detail(argThat(u -> "C001".equals(u.enterCd())), eq(5L), eq(BASE + "/5"));
        mvc.perform(post(BASE + "/5/approve").contentType(MediaType.APPLICATION_JSON)
                .content("{\"lockNo\":3,\"enterCd\":\"OTHER\"}").header(AuthInterceptor.ACTOR_ID_HEADER, "payclose1"))
                .andExpect(status().isOk());
        verify(service).approve(argThat(u -> "C001".equals(u.enterCd())), eq(5L), argThat(r -> r.lockNo() == 3L),
                eq(BASE + "/5/approve"));
        mvc.perform(get(BASE).param("from", "2027-01").param("to", "2027-03")
                .header(AuthInterceptor.ACTOR_ID_HEADER, "payclose1")).andExpect(status().isOk());
        verify(service).list(argThat(u -> "C001".equals(u.enterCd())), eq("2027-01"), eq("2027-03"), eq(BASE));
    }

    @Test void 사원별_금액을_돌려주는_원장_API는_모두_개인정보_조회_로그_대상() {
        int n = 0;
        for (Method m : WithholdingManualController.class.getDeclaredMethods()) {
            if (m.getReturnType().equals(ResponseEntity.class) && java.lang.reflect.Modifier.isPublic(m.getModifiers())) {
                PrivacyAudit a = m.getAnnotation(PrivacyAudit.class);
                assertThat(a).as(m.getName()).isNotNull();
                assertThat(a.item()).isEqualTo(PrivacyAccessLog.Item.PAY_INFO);
                n++;
            }
        }
        assertThat(n).isEqualTo(7);
    }
}
