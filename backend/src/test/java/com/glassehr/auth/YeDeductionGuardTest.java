package com.glassehr.auth;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.glassehr.dataimport.DataImportService;
import com.glassehr.payroll.YeDeductionController;
import com.glassehr.payroll.YeDeductionImportTarget;
import com.glassehr.payroll.YeDeductionService;
import com.glassehr.payroll.YeDeductionStore.EvidenceFile;
import com.glassehr.payroll.YearEndSettlementStore.Target;
import com.glassehr.tenant.TenantModuleOptions;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.RequestBuilder;

/** #564 연말정산 공제 자료·증빙 API: 본인 경로는 세션 사원만, 관리자 경로는 급여 마감 권한, 옵션 해제 시 전부 막음. */
@WebMvcTest(YeDeductionController.class)
@Import(TestAuth.class)
class YeDeductionGuardTest {
    @Autowired MockMvc mvc;
    @Autowired TestAuthUsers.TestTenantModules modules;
    @MockitoBean PrivacyLogService logs;
    @MockitoBean YeDeductionService service;
    @MockitoBean YeDeductionImportTarget importTarget;
    @MockitoBean DataImportService imports;

    private static final String ME = "/api/me/year-end-settlement/2026";
    private static final String ADMIN = "/api/year-end-settlement/targets/1";
    private static final String IMPORT = "/api/year-end-settlement/deductions/import";
    private static final Target T = new Target(1, 2026, 7, "E7", "가짜칠", "CONTINUING", LocalDate.of(2026, 1, 1),
            LocalDate.of(2026, 12, 31), "DRAFT", false, null);

    @BeforeEach void setUp() {
        when(service.selfTarget(any(), eq(2026))).thenReturn(T);
        when(service.adminTarget(any(), eq(1L), any())).thenReturn(T);
        when(service.evidenceFile(any(), any(), eq(5L), any()))
                .thenReturn(new EvidenceFile("a.pdf", "application/pdf", new byte[] {1}));
        when(importTarget.templateFileName()).thenReturn("t.csv");
        when(imports.template(any())).thenReturn(new byte[] {1});
    }

    @AfterEach void reset() { modules.reset(); }

    private static MockMultipartFile evidence() {
        return new MockMultipartFile("file", "a.pdf", "application/pdf", new byte[] {1});
    }

    private static List<RequestBuilder> me(String actor) {
        String h = AuthInterceptor.ACTOR_ID_HEADER;
        return List.of(
                get(ME).header(h, actor),
                get(ME + "/history").header(h, actor),
                post(ME + "/dependents").contentType(MediaType.APPLICATION_JSON).content("{}").header(h, actor),
                put(ME + "/dependents/2").contentType(MediaType.APPLICATION_JSON).content("{}").header(h, actor),
                delete(ME + "/dependents/2").header(h, actor),
                post(ME + "/deductions").contentType(MediaType.APPLICATION_JSON).content("{}").header(h, actor),
                put(ME + "/deductions/3").contentType(MediaType.APPLICATION_JSON).content("{}").header(h, actor),
                delete(ME + "/deductions/3").header(h, actor),
                put(ME + "/deductions/3/distinct").contentType(MediaType.APPLICATION_JSON).content("{}")
                        .header(h, actor),
                multipart(ME + "/evidences").file(evidence()).param("issuerName", "가짜병원")
                        .param("totalAmount", "1000").header(h, actor),
                delete(ME + "/evidences/5").header(h, actor),
                get(ME + "/evidences/5/file").header(h, actor));
    }

    private static List<RequestBuilder> admin(String actor) {
        MockMultipartFile csv = new MockMultipartFile("file", "a.csv", "text/csv", new byte[] {1});
        String h = AuthInterceptor.ACTOR_ID_HEADER;
        return List.of(
                get(ADMIN + "/sheet").header(h, actor),
                get(ADMIN + "/history").header(h, actor),
                post(ADMIN + "/dependents").contentType(MediaType.APPLICATION_JSON).content("{}").header(h, actor),
                put(ADMIN + "/dependents/2").contentType(MediaType.APPLICATION_JSON).content("{}").header(h, actor),
                delete(ADMIN + "/dependents/2").header(h, actor),
                post(ADMIN + "/deductions").contentType(MediaType.APPLICATION_JSON).content("{}").header(h, actor),
                put(ADMIN + "/deductions/3").contentType(MediaType.APPLICATION_JSON).content("{}").header(h, actor),
                delete(ADMIN + "/deductions/3").header(h, actor),
                put(ADMIN + "/deductions/3/distinct").contentType(MediaType.APPLICATION_JSON).content("{}")
                        .header(h, actor),
                multipart(ADMIN + "/evidences").file(evidence()).param("issuerName", "가짜병원")
                        .param("totalAmount", "1000").header(h, actor),
                delete(ADMIN + "/evidences/5").header(h, actor),
                get(ADMIN + "/evidences/5/file").header(h, actor),
                get(IMPORT + "/template").header(h, actor),
                multipart(IMPORT + "/preview").file(csv).header(h, actor),
                multipart(IMPORT + "/confirm").file(csv).header(h, actor),
                get(IMPORT + "/batches").header(h, actor),
                post(IMPORT + "/batches/4/undo").header(h, actor));
    }

    @Test void 급여마감_권한이_없는_직원은_관리자_경로가_모두_403() throws Exception {
        for (RequestBuilder r : admin("emp1")) {
            mvc.perform(r).andExpect(status().isForbidden());
        }
        verifyNoInteractions(service, imports);
    }

    @Test void 연말정산_옵션을_끄면_본인_관리자_경로가_모두_403() throws Exception {
        modules.disableOption(TenantModuleOptions.YEAR_END_SETTLEMENT);
        for (RequestBuilder r : me("emp1")) {
            mvc.perform(r).andExpect(status().isForbidden());
        }
        for (RequestBuilder r : admin("payclose1")) {
            mvc.perform(r).andExpect(status().isForbidden());
        }
        verifyNoInteractions(service, imports);
    }

    @Test void 급여_구독을_끄면_본인_경로도_403() throws Exception {
        modules.disable(com.glassehr.tenant.TenantModules.PAYROLL);
        for (RequestBuilder r : me("emp1")) {
            mvc.perform(r).andExpect(status().isForbidden());
        }
        verifyNoInteractions(service);
    }

    @Test void 본인_경로는_세션_사원으로만_대상을_찾고_캐시하지_않는다() throws Exception {
        String h = AuthInterceptor.ACTOR_ID_HEADER;
        mvc.perform(get(ME).param("enterCd", "OTHER").param("empId", "999").header(h, "emp1"))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"));
        verify(service).selfTarget(argThat(u -> "C001".equals(u.enterCd()) && u.empId() != null
                && u.empId() != 999L), eq(2026));
        verify(service).sheet(any(), eq(T), eq(true), eq(ME));
        mvc.perform(get(ME + "/evidences/5/file").header(h, "emp1")).andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"));
        verify(service).evidenceFile(any(), eq(T), eq(5L), eq(ME + "/evidences/5/file"));
        mvc.perform(post(ME + "/deductions").contentType(MediaType.APPLICATION_JSON).content("{}").header(h, "emp1"))
                .andExpect(status().isCreated());
        verify(service).saveDeduction(any(), eq(T), eq(true), isNull(), any());
        verify(service, never()).adminTarget(any(), any(Long.class), any());
    }

    @Test void 관리자_경로는_세션_법인으로_대리_등록한다() throws Exception {
        String h = AuthInterceptor.ACTOR_ID_HEADER;
        mvc.perform(get(ADMIN + "/sheet").param("enterCd", "OTHER").header(h, "payclose1"))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"));
        verify(service).adminTarget(argThat(u -> "C001".equals(u.enterCd())), eq(1L), eq(ADMIN + "/sheet"));
        verify(service).sheet(any(), eq(T), eq(false), eq(ADMIN + "/sheet"));
        mvc.perform(delete(ADMIN + "/deductions/3").header(h, "payclose1")).andExpect(status().isNoContent());
        verify(service).deleteDeduction(any(), eq(T), eq(false), eq(3L));
        mvc.perform(multipart(IMPORT + "/confirm").file(new MockMultipartFile("file", "a.csv", "text/csv",
                new byte[] {1})).param("enterCd", "OTHER").header(h, "payclose1")).andExpect(status().isCreated());
        verify(imports).confirm(eq(importTarget), eq("C001"), any(), eq("a.csv"), any());
    }
}
