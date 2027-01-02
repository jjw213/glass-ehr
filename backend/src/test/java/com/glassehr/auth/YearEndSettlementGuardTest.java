package com.glassehr.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.glassehr.dataimport.DataImportService;
import com.glassehr.payroll.YePrevWorkImportTarget;
import com.glassehr.payroll.YearEndSettlementController;
import com.glassehr.payroll.YearEndSettlementService;
import com.glassehr.tenant.TenantModuleOptions;
import java.lang.reflect.Method;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.RequestBuilder;

/** #563 연말정산 기준 관리·소득 대사 API: 연말정산 옵션 해제·급여 마감 권한·세션 법인·조회 로그 표시. */
@WebMvcTest(YearEndSettlementController.class)
@Import(TestAuth.class)
class YearEndSettlementGuardTest {
    @Autowired MockMvc mvc;
    @Autowired TestAuthUsers.TestTenantModules modules;
    @MockitoBean PrivacyLogService logs;
    @MockitoBean YearEndSettlementService service;
    @MockitoBean YePrevWorkImportTarget prevImport;
    @MockitoBean DataImportService imports;

    private static final String BASE = "/api/year-end-settlement";

    @AfterEach void reset() { modules.reset(); }

    private static List<RequestBuilder> all(String actor) {
        MockMultipartFile file = new MockMultipartFile("file", "a.csv", "text/csv", new byte[] {1});
        String h = AuthInterceptor.ACTOR_ID_HEADER;
        return List.of(
                get(BASE + "/2026/setting").header(h, actor),
                put(BASE + "/2026/setting").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"dependentSource\":\"LAST_YEAR\",\"periodBasis\":\"HIRE_DATE\"}").header(h, actor),
                get(BASE + "/2026/targets").header(h, actor),
                post(BASE + "/2026/targets/generate").header(h, actor),
                put(BASE + "/targets/1/exclusion").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"excluded\":true,\"reason\":\"x\"}").header(h, actor),
                get(BASE + "/2026/income").header(h, actor),
                get(BASE + "/2026/income/7").header(h, actor),
                get(BASE + "/2026/prev-works").header(h, actor),
                post(BASE + "/prev-works").contentType(MediaType.APPLICATION_JSON).content("{}").header(h, actor),
                delete(BASE + "/prev-works/3").header(h, actor),
                get(BASE + "/prev-works/import/template").header(h, actor),
                multipart(BASE + "/prev-works/import/preview").file(file).header(h, actor),
                multipart(BASE + "/prev-works/import/confirm").file(file).header(h, actor),
                get(BASE + "/prev-works/import/batches").header(h, actor),
                post(BASE + "/prev-works/import/batches/4/undo").header(h, actor));
    }

    @Test void 급여마감_권한이_없는_직원은_모든_경로가_403() throws Exception {
        for (RequestBuilder r : all("emp1")) {
            mvc.perform(r).andExpect(status().isForbidden());
        }
        verifyNoInteractions(service, imports);
    }

    @Test void 연말정산_옵션을_끄면_모든_경로가_403() throws Exception {
        modules.disableOption(TenantModuleOptions.YEAR_END_SETTLEMENT);
        for (RequestBuilder r : all("payclose1")) {
            mvc.perform(r).andExpect(status().isForbidden());
        }
        verifyNoInteractions(service, imports);
    }

    @Test void 다른_급여_옵션만_꺼도_연말정산은_열린다() throws Exception {
        modules.disableOption(TenantModuleOptions.SIMPLE_PAY_STMT);
        mvc.perform(get(BASE + "/2026/targets").header(AuthInterceptor.ACTOR_ID_HEADER, "payclose1"))
                .andExpect(status().isOk());
    }

    @Test void 세션_법인으로만_처리하고_금액_조회는_캐시하지_않는다() throws Exception {
        String h = AuthInterceptor.ACTOR_ID_HEADER;
        mvc.perform(get(BASE + "/2026/income/7").param("enterCd", "OTHER").header(h, "payclose1"))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"));
        verify(service).incomeDetail(argThat(u -> "C001".equals(u.enterCd())), eq(2026), eq(7L),
                eq(BASE + "/2026/income/7"));
        mvc.perform(get(BASE + "/2026/income").param("enterCd", "OTHER").header(h, "payclose1"))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"));
        verify(service).income(argThat(u -> "C001".equals(u.enterCd())), eq(2026), eq(BASE + "/2026/income"));
        mvc.perform(post(BASE + "/2026/targets/generate").param("enterCd", "OTHER").header(h, "payclose1"))
                .andExpect(status().isOk());
        verify(service).generate(argThat(u -> "C001".equals(u.enterCd())), eq(2026));
        mvc.perform(delete(BASE + "/prev-works/3").param("enterCd", "OTHER").header(h, "payclose1"))
                .andExpect(status().isNoContent());
        verify(service).deletePrevWork(argThat(u -> "C001".equals(u.enterCd())), eq(3L));
        mvc.perform(multipart(BASE + "/prev-works/import/confirm")
                .file(new MockMultipartFile("file", "a.csv", "text/csv", new byte[] {1}))
                .param("enterCd", "OTHER").header(h, "payclose1")).andExpect(status().isCreated());
        verify(imports).confirm(eq(prevImport), eq("C001"), any(), eq("a.csv"), any());
    }

    @Test void 금액을_돌려주는_API는_개인정보_조회_로그_대상() {
        List<String> names = List.of("income", "incomeDetail", "prevWorks", "importPreview");
        int found = 0;
        for (Method m : YearEndSettlementController.class.getMethods()) {
            if (names.contains(m.getName())) {
                PrivacyAudit a = m.getAnnotation(PrivacyAudit.class);
                assertThat(a).as(m.getName()).isNotNull();
                assertThat(a.item()).isEqualTo(PrivacyAccessLog.Item.PAY_INFO);
                found++;
            }
        }
        assertThat(found).isEqualTo(names.size());
    }
}
