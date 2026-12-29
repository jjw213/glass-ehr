package com.glassehr.auth;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.glassehr.attendance.WorkPatternController;
import com.glassehr.attendance.WorkPatternService;
import com.glassehr.attendance.WorkerTypeService;
import com.glassehr.tenant.TenantModules;
import com.glassehr.payroll.PayRunController;
import com.glassehr.payroll.PayRunService;
import com.glassehr.payroll.PaySlipController;
import com.glassehr.payroll.PaySlipService;
import com.glassehr.payroll.PayArchiveController;
import com.glassehr.payroll.PayLedgerService;
import com.glassehr.payroll.PayCalcService;
import java.time.LocalDate;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

/**
 * 읽기 전용 모듈(#428): 해지 뒤 정책 기간에는 조회(GET·{@link ReadOnlyQuery})만 되고 쓰기는 403 + 안내 문구.
 * 로그인 직후 데이터는 modules(켜짐)에서 빼고 readOnlyModules 에 마지막 날을 준다. 기간 판정은 ModuleReadOnlyPeriodTest·
 * TenantModuleOracleTest.
 */
@WebMvcTest(controllers = {WorkPatternController.class, AuthController.class,
        PaySlipController.class, PayRunController.class, PayArchiveController.class})
@Import(TestAuth.class)
class ModuleReadOnlyGuardTest {

    private static final LocalDate LAST = LocalDate.of(2027, 1, 31);

    @Autowired
    private MockMvc mvc;

    @Autowired
    private TestAuthUsers.TestTenantModules modules;

    @MockitoBean
    private WorkPatternService service;

    @MockitoBean
    private WorkerTypeService workerTypes;

    @MockitoBean
    private PrivacyLogService logs;

    @AfterEach
    void reset() {
        modules.reset();
    }

    @Test
    void 읽기_전용이면_조회는_되고_쓰기는_안내_문구와_403() throws Exception {
        modules.readOnly(TenantModules.ATTENDANCE, LAST);
        mvc.perform(get("/api/attendance/work-patterns")).andExpect(status().isOk());
        // GET 이 아닌 조회(@ReadOnlyQuery)는 통과 — 본문이 비어 검증 400 까지 간다(모듈 가드에 막히지 않음)
        mvc.perform(post("/api/attendance/work-patterns/check").contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/attendance/work-patterns").contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value(AuthInterceptor.MODULE_READ_ONLY_REJECT));
        mvc.perform(delete("/api/attendance/work-patterns/1"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value(AuthInterceptor.MODULE_READ_ONLY_REJECT));
        verify(service, never()).create(any(), any());
    }

    @Test
    void 읽기_전용_모듈은_me_의_modules_에서_빠지고_readOnlyModules_에_마지막_날이_있다() throws Exception {
        modules.readOnly(TenantModules.ATTENDANCE, LAST);
        mvc.perform(get("/api/auth/me"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.modules").value(Matchers.not(Matchers.hasItem("attendance"))))
                .andExpect(jsonPath("$.readOnlyModules.attendance").value("2027-01-31"));
    }

    @Test
    void 기간이_끝나_꺼지면_조회도_구독하지_않은_기능() throws Exception {
        modules.disable(TenantModules.ATTENDANCE);
        mvc.perform(get("/api/attendance/work-patterns"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value(AuthInterceptor.MODULE_REJECT));
        mvc.perform(get("/api/auth/me")).andExpect(jsonPath("$.readOnlyModules").isEmpty());
    }

    @Test
    void 재구독하면_쓰기도_된다() throws Exception {
        modules.readOnly(TenantModules.ATTENDANCE, LAST);
        modules.reset(); // 운영자가 다시 켬(데이터는 그대로)
        mvc.perform(post("/api/attendance/work-patterns").contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isBadRequest()); // 모듈 가드를 지나 본문 검증까지 간다
    }

    @MockitoBean private PayRunService runs;
    @MockitoBean private PayCalcService calc;
    @MockitoBean private PaySlipService slips;
    @MockitoBean private PayLedgerService ledger;

    @Test
    void 급여_읽기_전용은_본인_명세서와_확정_대장만_허용한다() throws Exception {
        modules.readOnly(TenantModules.PAYROLL, LAST);
        org.mockito.Mockito.when(slips.mine(any())).thenReturn(java.util.List.of(
                new PaySlipService.MyItem(7, "2026-12", "REGULAR", "정기", LocalDate.of(2026, 12, 25))));
        mvc.perform(get("/api/me/payslips").header("X-Actor-Id", "emp1"))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].runId").value(7));
        mvc.perform(get("/api/pay-runs/7/results").header("X-Actor-Id", "admin1")).andExpect(status().isForbidden());
        mvc.perform(post("/api/pay-runs/7/advance").header("X-Actor-Id", "admin1")
                .contentType(MediaType.APPLICATION_JSON).content("{}")).andExpect(status().isForbidden());
        String url = "/api/pay-runs/archive?from=2026-12&to=2026-12";
        mvc.perform(get(url).header("X-Actor-Id", "emp1")).andExpect(status().isForbidden());
        mvc.perform(get(url).header("X-Actor-Id", "admin1")).andExpect(status().isNotFound());
        modules.reset();
        modules.disable(TenantModules.PAYROLL);
        mvc.perform(get(url).header("X-Actor-Id", "admin1")).andExpect(status().isForbidden());
        mvc.perform(get("/api/me/payslips").header("X-Actor-Id", "emp1")).andExpect(status().isForbidden());
    }

    @Test
    void 담당자는_구독중과_읽기전용_모두_비동기로_내려받는다() throws Exception {
        var month = java.time.YearMonth.of(2026, 12);
        var run = new com.glassehr.payroll.PayRunStore.Run(7, month, 1, "REGULAR", "정기", month.atEndOfMonth(),
                "INTERNAL", "PAID", null, null);
        org.mockito.Mockito.when(runs.list(any(), any(), any())).thenReturn(java.util.List.of(run));
        var totals = new PayLedgerService.Totals(0, 0, 0, 0, 0, 0, null, null, java.util.List.of());
        var book = new PayLedgerService.Ledger(7, "202612", "REGULAR", "정기", month.atEndOfMonth(), "PAID",
                true, 1, null, null, null, null, java.util.List.of(), java.util.List.of(), totals, java.util.List.of());
        org.mockito.Mockito.when(ledger.ledger(any(), org.mockito.ArgumentMatchers.eq(7L), any(), any(),
                org.mockito.ArgumentMatchers.eq(true))).thenReturn(book);
        for (boolean readOnly : new boolean[]{false, true}) {
            if (readOnly) modules.readOnly(TenantModules.PAYROLL, LAST);
            var result = mvc.perform(get("/api/pay-runs/archive?from=2026-12&to=2026-12")
                    .header("X-Actor-Id", "admin1"))
                    .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.request().asyncStarted())
                    .andReturn();
            mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch(result))
                    .andExpect(status().isOk())
                    .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.header()
                            .string("Cache-Control", "no-store"));
        }
    }
}
