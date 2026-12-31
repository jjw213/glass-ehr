package com.glassehr.payroll;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.glassehr.auth.AuthUser;
import com.glassehr.auth.Permission;
import com.glassehr.auth.PrivacyAccessLogger;
import com.glassehr.auth.ScreenAction;
import com.glassehr.dataimport.DataImportException;
import com.glassehr.dataimport.DataImportService;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockMultipartFile;
import com.glassehr.dataimport.DataImportService.Confirmed;
import com.glassehr.dataimport.DataImportService.Preview;
import com.glassehr.dataimport.ImportBatchStore;
import com.glassehr.employee.RequestActor;
import com.glassehr.payroll.PayEmpInfoStore.Emp;
import com.glassehr.payroll.PayEmpInfoStore.Insurance;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/** 4대보험 관리(2026-12-27): 보수월액 일괄 업로드(앞 이력 자동 닫기)와 공단 고지 금액 업로드. 금액은 가짜 값. */
class PayInsuranceImportTargetsTest {

    private static final String ENTER = "C001";
    private static final RequestActor ACTOR = new RequestActor("pay1", RequestActor.Role.HR, "127.0.0.1", ENTER);
    private static final LocalDate JAN = LocalDate.of(2026, 1, 1);

    private PayEmpInfoStore store;
    private InsuranceNoticeStore notices;
    private PayInsuranceBaseImportTarget bases;
    private PayInsuranceNoticeImportTarget noticeTarget;
    private final DataImportService svc = new DataImportService(mock(ImportBatchStore.class));

    @BeforeEach
    void setUp() {
        store = mock(PayEmpInfoStore.class);
        notices = mock(InsuranceNoticeStore.class);
        PayEmpInfoService info = new PayEmpInfoService(store, mock(PayItemStore.class));
        bases = new PayInsuranceBaseImportTarget(store, info);
        noticeTarget = new PayInsuranceNoticeImportTarget(store, notices);
        when(store.empIdByNo(ENTER, "2026001")).thenReturn(Optional.of(1L));
        when(store.empIdByNo(ENTER, "2026002")).thenReturn(Optional.of(2L));
        when(store.empIdByNo(ENTER, "NOPE")).thenReturn(Optional.empty());
        for (long id = 1; id <= 2; id++) {
            when(store.employee(ENTER, id)).thenReturn(Optional.of(new Emp(id, "202600" + id, "예시사원0" + id, JAN, null)));
        }
        when(store.insertInsurance(eq(ENTER), any(), eq("pay1"))).thenReturn(50L);
        when(store.insurance(ENTER, 50L)).thenReturn(Optional.of(new Insurance(50L, 1L, "HEALTH", "ACQUIRED", 1L, JAN, JAN,
                null, null)));
    }

    private static byte[] csv(String header, String... rows) {
        return ("\uFEFF" + header + "\r\n" + String.join("\r\n", rows) + "\r\n").getBytes(StandardCharsets.UTF_8);
    }

    @Test
    void 정산_원본은_보험과_부담별로_나누고_미리보기에서_금액을_숨긴다() {
        var target = new InsuranceAdjustmentImport(mock(org.springframework.jdbc.core.JdbcTemplate.class), store);
        String header = "원본번호,구분,사번,발생월,대상시작일,대상종료일,보험,부담,정산액,확정일정";
        String prefix = "TEST-504,연말정산,2026001,2026-04,2025-01-01,2025-12-31,";
        String health = prefix + "건강보험,근로자,123456,2026-04:N123456";
        var preview = svc.preview(target, ENTER, csv(header, health,
                prefix + "장기요양,근로자,-12345,2026-04:-12345",
                prefix + "건강보험,사업주,123456,2026-04:123456",
                "TEST-505,일반,2026002,2026-04,2026-02-01,2026-02-28,고용보험,사업주,-321,2026-05:-321"));
        assertThat(preview.confirmable()).isTrue();
        assertThat(preview.toString()).doesNotContain("123456", "-12345");
        assertThat(svc.preview(target, ENTER, csv(header, health, health,
                prefix + "고용보험,근로자,100,2026-04:100")).errorRows()).isEqualTo(2);
    }

    private static final String BASE_HEADER = "사번,보험,상태,신고기준금액,신고일,적용시작일,사유";

    @Test
    void 적용일_금액은_급여정보_조회자만_보고_보험료는_월말_기준값이_있을_때만_보인다() throws Exception {
        when(store.insurances(ENTER, 1L)).thenReturn(List.of(
                new Insurance(7L, 1L, "HEALTH", "ACQUIRED", 2000000L, JAN, JAN, null, null)));
        var file = new MockMultipartFile("file", csv(BASE_HEADER, "2026001,건강보험,취득,3000000,2026-06-30,2026-07-01,"));
        var user = mock(AuthUser.class);
        when(user.enterCd()).thenReturn(ENTER);
        when(user.has(Permission.PAYROLL_CLOSE)).thenReturn(true);
        var service = mock(SocialInsuranceAdminService.class);
        var controller = new SocialInsuranceAdminController(service, svc, bases, noticeTarget,
                mock(PrivacyAccessLogger.class), null, null, null, null);
        var http = new MockHttpServletRequest();
        var masked = controller.importPreview("bases", file, user, http).getBody();
        assertThat(masked.rows().get(0).values()).containsEntry("변경 여부", "변경");
        assertThat(masked.toString()).doesNotContain("2000000", "3000000", "1000000", "귀속월");
        verify(store, never()).insuranceProfiles(any());
        when(user.can("payEmpInfo", ScreenAction.VIEW)).thenReturn(true);
        LocalDate day = LocalDate.of(2026, 7, 31);
        var rates = SocialInsuranceFixtureTest.seedRates().stream().filter(r -> r.covers(day))
                .map(r -> new SocialInsuranceAdminService.RateView("", r.key(), "", r.value(), "", r.from(), null,
                        "", "", "")).toList();
        when(service.rates(user, day)).thenReturn(new SocialInsuranceAdminService.RatesView(day, null, rates, List.of()),
                new SocialInsuranceAdminService.RatesView(day, null, List.of(), List.of()));
        var visible = controller.importPreview("bases", file, user, http).getBody();
        assertThat(visible.rows().get(0).values()).containsEntry("변경 전", "2000000").containsEntry("변경 후", "3000000")
                .containsEntry("증감", "1000000").containsEntry("반영 예정 귀속월", "2026-07")
                .containsKey("예상 보험료 증감(근로자)");
        assertThat(controller.importPreview("bases", file, user, http).getBody().rows().get(0).values())
                .doesNotContainKey("예상 보험료 증감(근로자)");
    }

    @Test
    void 원본_행번호로_선택하고_중복과_검사_후_변경된_기간을_재검사한다() {
        byte[] file = csv(BASE_HEADER, "2026001,건강보험,취득,3000000,2026-07-01,,", "",
                "2026002,건강보험,취득,2500000,2026-07-01,,", "2026002,건강보험,취득,7000000,2026-07-01,,");
        assertThat(svc.preview(bases, ENTER, file).errorRows()).isOne();
        when(store.insurances(ENTER, 1L)).thenReturn(List.of(
                new Insurance(7L, 1L, "HEALTH", "ACQUIRED", 1234567L, JAN, JAN.plusMonths(6), null, null)));
        for (int row : List.of(2, 5)) {
            assertThatThrownBy(() -> svc.confirm(bases, ENTER, file, "x.csv", ACTOR, List.of(row)))
                    .isInstanceOfSatisfying(DataImportService.NotConfirmableException.class, e ->
                            assertThat(e.preview().toString()).doesNotContain("1234567", "3000000", "7000000"));
        }
        for (List<Integer> selection : List.of(List.<Integer>of(), List.of(4, 4), List.of(3), List.of(99))) {
            assertThatThrownBy(() -> svc.confirm(bases, ENTER, file, "x.csv", ACTOR, selection))
                    .isInstanceOf(DataImportException.class);
        }
        verify(store, never()).insertInsurance(any(), any(), any());
        var result = svc.confirm(bases, ENTER, file, "x.csv", ACTOR, List.of(4));
        assertThat(result.created()).isOne();
        assertThat(result.labels()).containsExactly("2026002 HEALTH 2026-07-01");
    }

    @Test
    void 보수월액_변경은_같은_보험의_열린_이력을_새_시작일_전날로_닫고_넣는다() {
        when(store.insurances(ENTER, 1L)).thenReturn(List.of(
                new Insurance(7L, 1L, "HEALTH", "ACQUIRED", 2_000_000L, JAN, JAN, null, null),
                new Insurance(8L, 1L, "EMPLOYMENT", "ACQUIRED", 2_000_000L, JAN, JAN, null, null)));
        byte[] f = csv(BASE_HEADER, "2026001,건강보험,취득,3000000,2026-07-01,,정기 결정",
                "2026002,NATIONAL_PENSION,acquired,2500000,2026-07-01,2026-07-01,");
        Preview p = svc.preview(bases, ENTER, f);
        assertThat(p.confirmable()).as("%s", p.rows()).isTrue();
        assertThat(p.rows().toString()).doesNotContain("3000000");
        Confirmed c = svc.confirm(bases, ENTER, f, "base.csv", ACTOR);
        assertThat(c.labels()).hasSize(2);
        ArgumentCaptor<Insurance> closed = ArgumentCaptor.forClass(Insurance.class);
        verify(store).updateInsurance(eq(ENTER), closed.capture(), eq("pay1"));
        assertThat(closed.getValue().id()).isEqualTo(7L);
        assertThat(closed.getValue().effectiveTo()).isEqualTo(LocalDate.of(2026, 6, 30));
        ArgumentCaptor<Insurance> added = ArgumentCaptor.forClass(Insurance.class);
        verify(store, org.mockito.Mockito.times(2)).insertInsurance(eq(ENTER), added.capture(), eq("pay1"));
        assertThat(added.getAllValues().get(0)).satisfies(i -> {
            assertThat(i.insurance()).isEqualTo("HEALTH");
            assertThat(i.baseAmount()).isEqualTo(3_000_000L);
            assertThat(i.effectiveFrom()).isEqualTo(LocalDate.of(2026, 7, 1));
            assertThat(i.reason()).isEqualTo("정기 결정");
        });
        assertThat(added.getAllValues().get(1).insurance()).isEqualTo("NATIONAL_PENSION");
    }

    @Test
    void 보수월액_행별_오류() {
        when(store.insurances(ENTER, 1L)).thenReturn(List.of(
                new Insurance(7L, 1L, "HEALTH", "ACQUIRED", 2_000_000L, LocalDate.of(2026, 8, 1), LocalDate.of(2026, 8, 1),
                        null, null)));
        Preview p = svc.preview(bases, ENTER, csv(BASE_HEADER,
                "NOPE,건강보험,취득,1,2026-07-01,,",          // 없는 사번
                "2026002,치과보험,취득,1,2026-07-01,,",       // 없는 보험
                "2026002,고용보험,변경,1,2026-07-01,,",       // 없는 상태
                "2026002,고용보험,취득,,2026-07-01,,",        // 취득인데 금액 없음
                "2026001,건강보험,취득,1,2026-07-01,,",       // 뒤에 시작하는 이력과 겹침(닫을 수 없음)
                "2026002,산재보험,취득,1,2026-07-01,,",
                "2026002,산재보험,상실,,2026-09-01,,"));      // 같은 사번·보험 두 번
        assertThat(p.confirmable()).isFalse();
        assertThat(p.errorRows()).isEqualTo(6);
        assertThat(p.rows().toString()).contains("없는 사번", "보험은", "상태는", "신고기준금액", "겹쳐요", "두 번");
        verify(store, never()).insertInsurance(any(), any(), any());
    }

    private static final String NOTICE_HEADER = "귀속월,사번,보험,근로자부담,사업주부담";

    @Test
    void 고지_금액은_귀속월_사원_보험별로_넣고_이미_있으면_바꾼다고_알린다() {
        YearMonth dec = YearMonth.of(2026, 12);
        when(notices.find(ENTER, dec, 2L, "HEALTH")).thenReturn(Optional.of(3L));
        byte[] f = csv(NOTICE_HEADER, "2026-12,2026001,국민연금,120000,120000", "2026-12,2026002,건강보험,90000,90000");
        Preview p = svc.preview(noticeTarget, ENTER, f);
        assertThat(p.confirmable()).as("%s", p.rows()).isTrue();
        assertThat(p.rows().toString()).contains("새 값으로 바꿔요").doesNotContain("120000");
        svc.confirm(noticeTarget, ENTER, f, "notice.csv", ACTOR);
        verify(notices).upsert(ENTER, dec, 1L, "NATIONAL_PENSION", 120_000L, 120_000L, "pay1");
        verify(notices).upsert(ENTER, dec, 2L, "HEALTH", 90_000L, 90_000L, "pay1");
    }

    @Test
    void 고지에_포함한_정산액은_근로자부담_범위를_검사해_별도로_저장한다() {
        String header = NOTICE_HEADER + ",고지포함정산액";
        byte[] f = csv(header, "2026-12,2026002,건강보험,90000,90000,1000");
        svc.confirm(noticeTarget, ENTER, f, "notice.csv", ACTOR);
        verify(notices).upsert(ENTER, YearMonth.of(2026, 12), 2L, "HEALTH", 90000L, 90000L, 1000L, "pay1");
        assertThat(svc.preview(noticeTarget, ENTER, csv(header, "2026-12,2026002,건강보험,1,1,2")).confirmable()).isFalse();
    }

    @Test
    void 고지_금액_행별_오류() {
        Preview p = svc.preview(noticeTarget, ENTER, csv(NOTICE_HEADER,
                "2026/12,2026001,국민연금,1,1",
                "2026-12,NOPE,국민연금,1,1",
                "2026-12,2026001,모름,1,1",
                "2026-12,2026001,국민연금,,1",
                "2026-12,2026002,고용보험,1,1",
                "2026-12,2026002,EMPLOYMENT,1,1"));
        assertThat(p.errorRows()).isEqualTo(5);
        assertThat(p.rows().toString()).contains("YYYY-MM", "없는 사번", "보험은", "0 이상", "두 번");
    }
}
