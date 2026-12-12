package com.glassehr.overtime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.glassehr.approval.ApprovalException;
import com.glassehr.attendance.AgreementType;
import com.glassehr.attendance.DailyWorkSummaryRow;
import com.glassehr.attendance.LaborAgreementDtos.CheckResult;
import com.glassehr.attendance.LaborAgreementGuard;
import com.glassehr.attendance.WorkHoursCalculator;
import com.glassehr.attendance.WorkHoursLegalRules;
import com.glassehr.attendance.WorkHoursService;
import com.glassehr.attendance.WorkPolicyRules;
import com.glassehr.legalrate.LegalScope;
import com.glassehr.legalrate.LegalScopeKey;
import com.glassehr.overtime.OvertimeDtos.ExpiredCompLeaveView;
import com.glassehr.tenant.EnterSettingKey;
import com.glassehr.tenant.EnterSettingService;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

/** #161 연장근로 보상 방식: 합의 없는 법인은 보상휴가 불가, 2시간 연장 × 1.5 = 3시간, 기한 지난 미사용 목록. */
class OvertimeCompensationServiceTest {

    static final String ENTER = "C001";
    static final String SITE = "S01";
    static final LocalDate DAY = LocalDate.of(2099, 3, 10);
    static final Clock CLOCK = Clock.fixed(Instant.parse("2099-03-10T01:00:00Z"), ZoneId.of("Asia/Seoul"));
    /**
     * legal_rate 시드(seed/legal_rate_hr_current.sql, 근로기준법 제56조)와 같은 값: 연장·야간·휴일 50%, 휴일 8시간 초과 100%,
     * 기준시간 8시간, 야간 22시~06시. 계산기는 이 값을 legal_rate 에서 받아 쓴다.
     */
    static final WorkHoursLegalRules.Applied APPLIED = new WorkHoursLegalRules.Applied(
            new WorkHoursCalculator.Rules(480, 2400, 480, 22 * 60, 6 * 60),
            new WorkHoursLegalRules.Rates(BigDecimal.valueOf(50), BigDecimal.valueOf(50), BigDecimal.valueOf(50),
                    BigDecimal.valueOf(100)));

    EnterSettingService settings;
    LaborAgreementGuard guard;
    LegalScope scope;
    WorkHoursLegalRules legalRules;
    CompLeaveGrantRepository grants;
    OvertimeRequestRepository requests;
    OvertimeCompensationService service;

    @BeforeEach
    void setUp() {
        settings = mock(EnterSettingService.class);
        guard = mock(LaborAgreementGuard.class);
        scope = mock(LegalScope.class);
        legalRules = mock(WorkHoursLegalRules.class);
        grants = mock(CompLeaveGrantRepository.class);
        requests = mock(OvertimeRequestRepository.class);
        service = new OvertimeCompensationService(settings, guard, scope, legalRules, grants, requests, CLOCK);
        setting(EnterSettingKey.OVERTIME_COMP_DEFAULT_METHOD, 0);
        setting(EnterSettingKey.OVERTIME_COMP_EMP_CHOICE, 1);
        setting(EnterSettingKey.COMP_LEAVE_VALID_DAYS, 90);
        when(scope.applies(eq(LegalScopeKey.OVERTIME_PREMIUM), eq(ENTER), any())).thenReturn(true);
        when(legalRules.asOf(any())).thenReturn(APPLIED);
        when(grants.save(any())).thenAnswer(inv -> inv.getArgument(0));
        noAgreement(AgreementType.COMPENSATORY_LEAVE);
        noAgreement(AgreementType.HOLIDAY_SUBSTITUTION);
    }

    void setting(EnterSettingKey key, int value) {
        when(settings.value(eq(ENTER), eq(key), any())).thenReturn(value);
    }

    void noAgreement(AgreementType type) {
        when(guard.check(eq(ENTER), eq(type), any(), any(), any()))
                .thenReturn(new CheckResult(false, type, null, null, null, null, "서면합의가 없어요"));
    }

    void agreement(AgreementType type, long id) {
        when(guard.check(eq(ENTER), eq(type), any(), any(), any()))
                .thenReturn(new CheckResult(true, type, id, "합의서", DAY.minusYears(1), null, null));
    }

    static OvertimeRequest request(OvertimeRequest.Kind kind, LocalDateTime start, LocalDateTime end) {
        OvertimeRequest r = new OvertimeRequest(ENTER, 7L, kind, start, end, 0, "사유", start.minusDays(1));
        ReflectionTestUtils.setField(r, "requestId", 11L);
        return r;
    }

    @Test
    void 합의_없는_법인은_보상휴가를_고를_수_없다() {
        assertThatThrownBy(() -> service.decide(ENTER, SITE, OvertimeRequest.Kind.OVERTIME, DAY,
                CompensationMethod.COMP_LEAVE))
                .isInstanceOf(ApprovalException.class)
                .hasMessageContaining("서면합의");
        // 휴일대체도 HOLIDAY_SUBSTITUTION 합의가 없으면 안 된다.
        assertThatThrownBy(() -> service.decide(ENTER, SITE, OvertimeRequest.Kind.HOLIDAY, DAY,
                CompensationMethod.HOLIDAY_SUBSTITUTION))
                .isInstanceOf(ApprovalException.class);
    }

    @Test
    void 기본_방식이_보상휴가여도_합의가_없는_날은_가산수당으로_돌아간다() {
        setting(EnterSettingKey.OVERTIME_COMP_DEFAULT_METHOD, 1);
        assertThat(service.decide(ENTER, SITE, OvertimeRequest.Kind.OVERTIME, DAY, null).method())
                .isEqualTo(CompensationMethod.PREMIUM);

        agreement(AgreementType.COMPENSATORY_LEAVE, 5L);
        OvertimeCompensationService.Decision d = service.decide(ENTER, SITE, OvertimeRequest.Kind.OVERTIME, DAY, null);
        assertThat(d.method()).isEqualTo(CompensationMethod.COMP_LEAVE);
        assertThat(d.agreementId()).isEqualTo(5L);
    }

    @Test
    void 제56조_미적용_규모면_보상휴가를_고를_수_없다() {
        agreement(AgreementType.COMPENSATORY_LEAVE, 5L);
        when(scope.applies(eq(LegalScopeKey.OVERTIME_PREMIUM), eq(ENTER), any())).thenReturn(false);
        assertThatThrownBy(() -> service.decide(ENTER, SITE, OvertimeRequest.Kind.OVERTIME, DAY,
                CompensationMethod.COMP_LEAVE)).isInstanceOf(ApprovalException.class);
    }

    @Test
    void 사원_선택이_막혀_있으면_기본과_다른_방식은_거부() {
        agreement(AgreementType.COMPENSATORY_LEAVE, 5L);
        setting(EnterSettingKey.OVERTIME_COMP_EMP_CHOICE, 0);
        assertThatThrownBy(() -> service.decide(ENTER, SITE, OvertimeRequest.Kind.OVERTIME, DAY,
                CompensationMethod.COMP_LEAVE)).isInstanceOf(ApprovalException.class)
                .hasMessageContaining("직접 고를 수 없어요");
        assertThat(service.decide(ENTER, SITE, OvertimeRequest.Kind.OVERTIME, DAY, CompensationMethod.PREMIUM))
                .isEqualTo(OvertimeCompensationService.Decision.PREMIUM);
    }

    @Test
    void 휴일대체는_휴일근로만() {
        agreement(AgreementType.HOLIDAY_SUBSTITUTION, 6L);
        assertThatThrownBy(() -> service.decide(ENTER, SITE, OvertimeRequest.Kind.OVERTIME, DAY,
                CompensationMethod.HOLIDAY_SUBSTITUTION)).isInstanceOf(ApprovalException.class);
        assertThat(service.decide(ENTER, SITE, OvertimeRequest.Kind.HOLIDAY, DAY,
                CompensationMethod.HOLIDAY_SUBSTITUTION).agreementId()).isEqualTo(6L);
    }

    @Test
    void 연장_2시간을_보상휴가로_승인하면_3시간이_발생한다() {
        agreement(AgreementType.COMPENSATORY_LEAVE, 5L);
        OvertimeRequest r = request(OvertimeRequest.Kind.OVERTIME, DAY.atTime(18, 0), DAY.atTime(20, 0));
        r.chooseCompensation(CompensationMethod.COMP_LEAVE, 5L);

        CompLeaveGrant g = service.onApproved(ENTER, r, SITE);

        assertThat(g.getWorkMinutes()).isEqualTo(120);
        assertThat(g.getGrantedMinutes()).isEqualTo(180);
        assertThat(g.getUsedMinutes()).isZero();
        assertThat(g.getExpiresOn()).isEqualTo(DAY.plusDays(90));
        assertThat(g.getAgreementId()).isEqualTo(5L);
    }

    @Test
    void 승인_때_합의가_없어졌으면_승인을_되돌리고_가산수당_신청은_발생_내역이_없다() {
        OvertimeRequest r = request(OvertimeRequest.Kind.OVERTIME, DAY.atTime(18, 0), DAY.atTime(20, 0));
        r.chooseCompensation(CompensationMethod.COMP_LEAVE, 5L);
        org.mockito.Mockito.doThrow(new com.glassehr.attendance.AttendanceException(
                        org.springframework.http.HttpStatus.UNPROCESSABLE_ENTITY, "연결된 합의서가 유효하지 않아요", List.of()))
                .when(guard).requireLinked(ENTER, 5L, AgreementType.COMPENSATORY_LEAVE, DAY, DAY, SITE);
        assertThatThrownBy(() -> service.onApproved(ENTER, r, SITE))
                .hasMessageContaining("연결된 합의서가 유효하지 않아요");

        OvertimeRequest premium = request(OvertimeRequest.Kind.OVERTIME, DAY.atTime(18, 0), DAY.atTime(20, 0));
        assertThat(service.onApproved(ENTER, premium, SITE)).isNull();
        verify(grants, never()).save(any());
    }

    @Test
    void 승인_때는_다른_합의서가_아니라_신청에_연결된_합의서를_검증한다() {
        OvertimeRequest r = request(OvertimeRequest.Kind.OVERTIME, DAY.atTime(18, 0), DAY.atTime(20, 0));
        r.chooseCompensation(CompensationMethod.COMP_LEAVE, 5L);

        service.onApproved(ENTER, r, SITE);

        verify(guard).requireLinked(ENTER, 5L, AgreementType.COMPENSATORY_LEAVE, DAY, DAY, SITE);
    }

    @Test
    void 같은_날_휴일근로를_나눠_승인해도_기준시간_초과분을_합산한다() {
        OvertimeRequest prior = request(OvertimeRequest.Kind.HOLIDAY, DAY.atTime(9, 0), DAY.atTime(15, 0));
        ReflectionTestUtils.setField(prior, "requestId", 10L);
        ReflectionTestUtils.setField(prior, "status", OvertimeRequest.Status.APPROVED);
        OvertimeRequest current = request(OvertimeRequest.Kind.HOLIDAY, DAY.atTime(15, 0), DAY.atTime(19, 0));
        current.chooseCompensation(CompensationMethod.COMP_LEAVE, 5L);
        ReflectionTestUtils.setField(current, "status", OvertimeRequest.Status.APPROVED);
        when(requests.findByEnterCdAndEmpIdAndWorkDateAndWorkKindAndStatus(ENTER, 7L, DAY,
                OvertimeRequest.Kind.HOLIDAY, OvertimeRequest.Status.APPROVED)).thenReturn(List.of(prior, current));

        CompLeaveGrant grant = service.onApproved(ENTER, current, SITE);

        // 앞선 6시간 뒤의 4시간 중 2시간은 기준시간 이내, 2시간은 초과 구간이다.
        assertThat(grant.getGrantedMinutes()).isEqualTo(420);
    }

    @Test
    void 보상휴가_시간_계산_야간과_휴일_8시간_초과() {
        // 연장 21시~23시: 120분 × 1.5 + 야간 60분 × 0.5 = 210분
        assertThat(CompLeaveCalculator.minutes(OvertimeRequest.Kind.OVERTIME, DAY.atTime(21, 0), DAY.atTime(23, 0),
                120, APPLIED)).isEqualTo(210);
        // 휴일 10시간(09~19시, 휴게 없음 가정): 8시간 × 1.5 + 2시간 × 2.0 = 960분
        assertThat(CompLeaveCalculator.minutes(OvertimeRequest.Kind.HOLIDAY, DAY.atTime(9, 0), DAY.atTime(19, 0),
                600, APPLIED)).isEqualTo(960);
        // 자정을 넘는 야간: 23시~다음 날 07시 중 야간은 23~06시 420분
        assertThat(CompLeaveCalculator.nightMinutes(DAY.atTime(23, 0), DAY.plusDays(1).atTime(7, 0), 22 * 60, 6 * 60))
                .isEqualTo(420);
        // 1분 미만 끝수는 올림: 1분 × 1.5 = 1.5 → 2분
        assertThat(CompLeaveCalculator.minutes(OvertimeRequest.Kind.OVERTIME, DAY.atTime(18, 0), DAY.atTime(18, 1),
                1, APPLIED)).isEqualTo(2);
    }

    @Test
    void 기한이_지난_미사용_보상휴가_목록() {
        agreement(AgreementType.COMPENSATORY_LEAVE, 5L);
        OvertimeRequest r = request(OvertimeRequest.Kind.OVERTIME, DAY.atTime(18, 0), DAY.atTime(20, 0));
        r.chooseCompensation(CompensationMethod.COMP_LEAVE, 5L);
        CompLeaveGrant g = service.onApproved(ENTER, r, SITE);
        ReflectionTestUtils.setField(g, "grantId", 3L);
        ReflectionTestUtils.setField(g, "usedMinutes", 60);
        LocalDate asOf = DAY.plusDays(91);
        when(grants.findExpiredUnused(ENTER, asOf)).thenReturn(List.of(g));

        List<ExpiredCompLeaveView> list = service.expiredUnused(ENTER, asOf);

        assertThat(list).containsExactly(new ExpiredCompLeaveView(3L, 7L, 11L, DAY, 120, 180, 60, 120,
                DAY.plusDays(90)));
    }

    @Test
    void 보상휴가로_처리한_신청은_가산수당_계산_대상에서_빠진다() {
        service.premiumPayable(ENTER, 7L, DAY, DAY);
        verify(requests).findByEnterCdAndEmpIdAndWorkDateBetweenAndStatusAndCompMethodNotOrderByWorkDateAscStartAtAsc(
                ENTER, 7L, DAY, DAY, OvertimeRequest.Status.APPROVED, CompensationMethod.COMP_LEAVE);
    }

    @Test
    void 보상휴가로_대체한_승인_신청을_조회한다() {
        service.compLeaveReplaced(ENTER, 7L, DAY, DAY);

        verify(requests).findByEnterCdAndEmpIdAndWorkDateBetweenAndStatusAndCompMethodOrderByWorkDateAscStartAtAsc(
                ENTER, 7L, DAY, DAY, OvertimeRequest.Status.APPROVED, CompensationMethod.COMP_LEAVE);
    }

    /** 근태 집계 한 행. overtime·holiday·excess 는 WorkHoursCalculator 가 그 날 분류한 분 수. */
    static DailyWorkSummaryRow actual(LocalDate date, String kind, LocalDateTime start, LocalDateTime end,
            int overtime, int holiday, int excess) {
        return new DailyWorkSummaryRow(7L, date, kind, 1L, 480, null, 0, start, end, 0, 0, 0, 0, overtime, 0,
                holiday, excess, null, null, null, null, null, "T", null);
    }

    /**
     * 근태 집계 행의 출퇴근을 그대로 집계 구간으로 쓰는 WorkSpan 목록. 인정 정책은 시스템 기본(1분 단위)이라 행의 분이
     * 그대로 인정 전 분류다. 야간은 구간에서 센다(테스트 휴게는 야간이 아님).
     */
    static Map<LocalDate, WorkHoursService.WorkSpan> spans(Map<LocalDate, DailyWorkSummaryRow> rows,
            WorkHoursCalculator.Interval... breaks) {
        Map<LocalDate, WorkHoursService.WorkSpan> out = new HashMap<>();
        rows.forEach((d, r) -> {
            WorkHoursCalculator.Interval work = r.workEnd() == null ? null
                    : new WorkHoursCalculator.Interval(r.workStart(), r.workEnd());
            out.put(d, span(work, List.of(breaks), WorkPolicyRules.SYSTEM_DEFAULT,
                    WorkHoursCalculator.DayKind.valueOf(r.dayKind()), r.overtimeMinutes(), r.holidayMinutes(),
                    r.holidayExcessMinutes()));
        });
        return out;
    }

    /** 근무 구간과 인정 전 분류(연장·휴일 이내·휴일 초과 분)로 만든 WorkSpan. 실근로·야간은 구간에서 센다. */
    static WorkHoursService.WorkSpan span(WorkHoursCalculator.Interval work, List<WorkHoursCalculator.Interval> breaks,
            WorkPolicyRules.Policy policy, WorkHoursCalculator.DayKind kind, int overtime, int holiday, int excess) {
        int worked = 0;
        int night = 0;
        if (work != null) {
            worked = (int) java.time.Duration.between(work.start(), work.end()).toMinutes();
            for (WorkHoursCalculator.Interval b : breaks) {
                worked -= (int) java.time.Duration.between(b.start(), b.end()).toMinutes();
            }
            night = CompLeaveCalculator.nightMinutes(work.start(), work.end(), 22 * 60, 6 * 60);
        }
        WorkHoursCalculator.DayResult raw = new WorkHoursCalculator.DayResult(DAY, kind, 480, null, 0, 0, worked,
                0, 0, overtime, night, holiday, excess);
        return new WorkHoursService.WorkSpan(work, breaks, raw, policy, 480);
    }

    @Test
    void 보상휴가_신청_구간과_실제_근로가_겹친_시간만_차감한다() {
        LocalDate d1 = DAY;
        LocalDate d2 = DAY.plusDays(1);
        LocalDate d3 = DAY.plusDays(2);
        // 1일: 18~22시 240분 신청했지만 18시에 퇴근(실연장 없음). 2일: 18~22시 신청, 20시 퇴근(120분만 겹침).
        // 3일: 21~23시 신청, 그대로 근로(연장 120분, 야간 60분).
        when(requests.findByEnterCdAndEmpIdAndWorkDateBetweenAndStatusAndCompMethodOrderByWorkDateAscStartAtAsc(
                ENTER, 7L, d1.minusDays(1), d3.plusDays(1), OvertimeRequest.Status.APPROVED,
                CompensationMethod.COMP_LEAVE)).thenReturn(List.of(
                request(OvertimeRequest.Kind.OVERTIME, d1.atTime(18, 0), d1.atTime(22, 0)),
                request(OvertimeRequest.Kind.OVERTIME, d2.atTime(18, 0), d2.atTime(22, 0)),
                request(OvertimeRequest.Kind.OVERTIME, d3.atTime(21, 0), d3.atTime(23, 0))));

        Map<LocalDate, DailyWorkSummaryRow> rows = Map.of(
                d1, actual(d1, "WORKDAY", d1.atTime(9, 0), d1.atTime(18, 0), 60, 0, 0),
                d2, actual(d2, "WORKDAY", d2.atTime(9, 0), d2.atTime(20, 0), 180, 0, 0),
                d3, actual(d3, "WORKDAY", d3.atTime(9, 0), d3.atTime(23, 0), 360, 0, 0));
        List<OvertimeCompensationService.PayrollDeduction> list = service.compLeavePayrollDeductions(ENTER, 7L, d1,
                d3, rows, spans(rows));

        assertThat(list).containsExactly(
                new OvertimeCompensationService.PayrollDeduction(d2, 120, 0, 0, 0),
                new OvertimeCompensationService.PayrollDeduction(d3, 120, 60, 0, 0));
    }

    @Test
    void 겹치는_근로_구간은_합친_뒤_보상휴가의_야간을_차감한다() {
        LocalDate next = DAY.plusDays(1);
        when(requests.findByEnterCdAndEmpIdAndWorkDateBetweenAndStatusAndCompMethodOrderByWorkDateAscStartAtAsc(
                ENTER, 7L, DAY.minusDays(1), DAY.plusDays(1), OvertimeRequest.Status.APPROVED,
                CompensationMethod.COMP_LEAVE)).thenReturn(List.of(
                request(OvertimeRequest.Kind.OVERTIME, DAY.atTime(21, 0), DAY.atTime(23, 0))));

        WorkHoursCalculator.Interval scheduled = new WorkHoursCalculator.Interval(
                DAY.atTime(14, 0), DAY.atTime(23, 0));
        WorkHoursCalculator.Interval compLeave = new WorkHoursCalculator.Interval(
                DAY.atTime(21, 0), DAY.atTime(23, 0));
        WorkHoursCalculator.Interval premium = new WorkHoursCalculator.Interval(
                DAY.atTime(23, 0), next.atTime(1, 0));
        List<WorkHoursCalculator.Interval> breaks =
                List.of(new WorkHoursCalculator.Interval(DAY.atTime(18, 0), DAY.atTime(19, 0)));
        WorkHoursCalculator.DayResult raw = new WorkHoursCalculator.DayResult(DAY,
                WorkHoursCalculator.DayKind.WORKDAY, 480, null, 0, 0, 600, 0, 0, 120, 180, 0, 0);
        WorkHoursService.WorkSpan span = new WorkHoursService.WorkSpan(
                List.of(scheduled, compLeave, premium), breaks, raw, WorkPolicyRules.SYSTEM_DEFAULT, 480);
        Map<LocalDate, DailyWorkSummaryRow> rows =
                Map.of(DAY, actual(DAY, "WORKDAY", DAY.atTime(14, 0), next.atTime(1, 0), 120, 0, 0));

        assertThat(service.compLeavePayrollDeductions(ENTER, 7L, DAY, DAY, rows, Map.of(DAY, span)))
                .containsExactly(new OvertimeCompensationService.PayrollDeduction(DAY, 0, 60, 0, 0));
    }

    @Test
    void 휴일근로_보상휴가는_그_날_실제로_먼저_한_근로를_기준시간에서_뺀다() {
        // 9~17시 근로 후 17~19시 보상휴가 신청: 기준 8시간(480분)을 이미 채워 120분 모두 초과분.
        when(requests.findByEnterCdAndEmpIdAndWorkDateBetweenAndStatusAndCompMethodOrderByWorkDateAscStartAtAsc(
                ENTER, 7L, DAY.minusDays(1), DAY.plusDays(1), OvertimeRequest.Status.APPROVED,
                CompensationMethod.COMP_LEAVE)).thenReturn(List.of(
                request(OvertimeRequest.Kind.HOLIDAY, DAY.atTime(17, 0), DAY.atTime(19, 0))));

        Map<LocalDate, DailyWorkSummaryRow> rows =
                Map.of(DAY, actual(DAY, "HOLIDAY", DAY.atTime(9, 0), DAY.atTime(19, 0), 0, 480, 120));
        List<OvertimeCompensationService.PayrollDeduction> list = service.compLeavePayrollDeductions(ENTER, 7L, DAY,
                DAY, rows, spans(rows));

        assertThat(list).containsExactly(new OvertimeCompensationService.PayrollDeduction(DAY, 0, 0, 0, 120));
    }

    @Test
    void 휴일근로_보상휴가는_휴게시간을_뺀_실근로로_기준시간_이내와_초과를_나눈다() {
        // 9~19시 근로, 12~13시 휴게: 집계는 기준 이내 480분·초과 60분. 17~19시 신청은 60분씩 해당한다.
        when(requests.findByEnterCdAndEmpIdAndWorkDateBetweenAndStatusAndCompMethodOrderByWorkDateAscStartAtAsc(
                ENTER, 7L, DAY.minusDays(1), DAY.plusDays(1), OvertimeRequest.Status.APPROVED,
                CompensationMethod.COMP_LEAVE)).thenReturn(List.of(
                request(OvertimeRequest.Kind.HOLIDAY, DAY.atTime(17, 0), DAY.atTime(19, 0))));

        Map<LocalDate, DailyWorkSummaryRow> rows =
                Map.of(DAY, actual(DAY, "HOLIDAY", DAY.atTime(9, 0), DAY.atTime(19, 0), 0, 480, 60));
        List<OvertimeCompensationService.PayrollDeduction> list = service.compLeavePayrollDeductions(ENTER, 7L, DAY,
                DAY, rows, spans(rows, new WorkHoursCalculator.Interval(DAY.atTime(12, 0), DAY.atTime(13, 0))));

        assertThat(list).containsExactly(new OvertimeCompensationService.PayrollDeduction(DAY, 0, 0, 60, 60));
    }

    @Test
    void 기준시간_이내로_분류된_신청_구간은_연장수당에서_빼지_않는다() {
        // 실제 13~23시 근로(휴게 없음), 연장은 21~23시 120분. 18~20시 신청 구간은 기준시간 이내 근로.
        when(requests.findByEnterCdAndEmpIdAndWorkDateBetweenAndStatusAndCompMethodOrderByWorkDateAscStartAtAsc(
                ENTER, 7L, DAY.minusDays(1), DAY.plusDays(1), OvertimeRequest.Status.APPROVED,
                CompensationMethod.COMP_LEAVE)).thenReturn(List.of(
                request(OvertimeRequest.Kind.OVERTIME, DAY.atTime(18, 0), DAY.atTime(20, 0))));

        Map<LocalDate, DailyWorkSummaryRow> rows =
                Map.of(DAY, actual(DAY, "WORKDAY", DAY.atTime(13, 0), DAY.atTime(23, 0), 120, 0, 0));
        List<OvertimeCompensationService.PayrollDeduction> list = service.compLeavePayrollDeductions(ENTER, 7L, DAY,
                DAY, rows, spans(rows));

        assertThat(list).containsExactly(new OvertimeCompensationService.PayrollDeduction(DAY, 0, 0, 0, 0));
    }

    @Test
    void 신청_구간이_연장근로에_일부만_걸치면_걸친_분만_뺀다() {
        // 실제 9~20시 근로, 12~13시 휴게: 실근로 600분, 연장 120분(18~20시). 17~19시 신청 중 18~19시 60분만 연장.
        when(requests.findByEnterCdAndEmpIdAndWorkDateBetweenAndStatusAndCompMethodOrderByWorkDateAscStartAtAsc(
                ENTER, 7L, DAY.minusDays(1), DAY.plusDays(1), OvertimeRequest.Status.APPROVED,
                CompensationMethod.COMP_LEAVE)).thenReturn(List.of(
                request(OvertimeRequest.Kind.OVERTIME, DAY.atTime(17, 0), DAY.atTime(19, 0))));

        Map<LocalDate, DailyWorkSummaryRow> rows =
                Map.of(DAY, actual(DAY, "WORKDAY", DAY.atTime(9, 0), DAY.atTime(20, 0), 120, 0, 0));
        List<OvertimeCompensationService.PayrollDeduction> list = service.compLeavePayrollDeductions(ENTER, 7L, DAY,
                DAY, rows, spans(rows, new WorkHoursCalculator.Interval(DAY.atTime(12, 0), DAY.atTime(13, 0))));

        assertThat(list).containsExactly(new OvertimeCompensationService.PayrollDeduction(DAY, 60, 0, 0, 0));
    }

    @Test
    void 자정_넘긴_야간근무의_다음_날_신청은_출근일_행에서_뺀다() {
        // 월말(DAY 를 마감 범위 끝으로) 21시~다음 날 08시 근로, 다음 날 05~08시 보상휴가 신청(근로일은 다음 날로 저장).
        // 근태 집계는 이 근로를 출근일 행에 붙인다: 연장 180분(05~08시), 그 중 05~06시는 야간.
        LocalDate next = DAY.plusDays(1);
        when(requests.findByEnterCdAndEmpIdAndWorkDateBetweenAndStatusAndCompMethodOrderByWorkDateAscStartAtAsc(
                ENTER, 7L, DAY.minusDays(1), next, OvertimeRequest.Status.APPROVED,
                CompensationMethod.COMP_LEAVE)).thenReturn(List.of(
                request(OvertimeRequest.Kind.OVERTIME, next.atTime(5, 0), next.atTime(8, 0))));

        Map<LocalDate, DailyWorkSummaryRow> rows =
                Map.of(DAY, actual(DAY, "WORKDAY", DAY.atTime(21, 0), next.atTime(8, 0), 180, 0, 0));
        List<OvertimeCompensationService.PayrollDeduction> list = service.compLeavePayrollDeductions(ENTER, 7L, DAY,
                DAY, rows, spans(rows));

        assertThat(list).containsExactly(new OvertimeCompensationService.PayrollDeduction(DAY, 180, 60, 0, 0));
    }

    @Test
    void 휴일에_시작한_야간근무의_다음_날_연장_신청은_휴일근로_초과분에서_뺀다() {
        // 휴일 21시~다음 날(평일) 08시 660분: 근태 집계는 출근일 휴일근로로 분류(이내 480분, 초과 180분 05~08시).
        // 다음 날 06~08시를 연장(OVERTIME)으로 신청해도 실제 분류인 휴일 기준 초과분 120분을 뺀다.
        LocalDate next = DAY.plusDays(1);
        when(requests.findByEnterCdAndEmpIdAndWorkDateBetweenAndStatusAndCompMethodOrderByWorkDateAscStartAtAsc(
                ENTER, 7L, DAY.minusDays(1), next, OvertimeRequest.Status.APPROVED,
                CompensationMethod.COMP_LEAVE)).thenReturn(List.of(
                request(OvertimeRequest.Kind.OVERTIME, next.atTime(6, 0), next.atTime(8, 0))));

        Map<LocalDate, DailyWorkSummaryRow> rows =
                Map.of(DAY, actual(DAY, "HOLIDAY", DAY.atTime(21, 0), next.atTime(8, 0), 0, 480, 180));
        List<OvertimeCompensationService.PayrollDeduction> list = service.compLeavePayrollDeductions(ENTER, 7L, DAY,
                DAY, rows, spans(rows));

        assertThat(list).containsExactly(new OvertimeCompensationService.PayrollDeduction(DAY, 0, 0, 0, 120));
    }

    @Test
    void 평일에_시작한_야간근무의_다음_날_휴일_신청은_연장에서_뺀다() {
        // 평일 21시~다음 날(휴일) 08시: 근태 집계는 출근일 평일 근로로 분류(연장 180분 05~08시).
        // 다음 날 06~08시를 휴일(HOLIDAY)로 신청해도 실제 분류인 연장 120분을 뺀다.
        LocalDate next = DAY.plusDays(1);
        when(requests.findByEnterCdAndEmpIdAndWorkDateBetweenAndStatusAndCompMethodOrderByWorkDateAscStartAtAsc(
                ENTER, 7L, DAY.minusDays(1), next, OvertimeRequest.Status.APPROVED,
                CompensationMethod.COMP_LEAVE)).thenReturn(List.of(
                request(OvertimeRequest.Kind.HOLIDAY, next.atTime(6, 0), next.atTime(8, 0))));

        Map<LocalDate, DailyWorkSummaryRow> rows =
                Map.of(DAY, actual(DAY, "WORKDAY", DAY.atTime(21, 0), next.atTime(8, 0), 180, 0, 0));
        List<OvertimeCompensationService.PayrollDeduction> list = service.compLeavePayrollDeductions(ENTER, 7L, DAY,
                DAY, rows, spans(rows));

        assertThat(list).containsExactly(new OvertimeCompensationService.PayrollDeduction(DAY, 120, 0, 0, 0));
    }

    @Test
    void 퇴근_누락을_정책으로_인정한_구간도_보상휴가를_뺀다() {
        // 22시 출근, 퇴근 누락. 정책(SCHEDULED_END)이 종업 07시로 인정해 집계: 연장 60분(06~07시). 행의 퇴근은 null.
        LocalDate next = DAY.plusDays(1);
        when(requests.findByEnterCdAndEmpIdAndWorkDateBetweenAndStatusAndCompMethodOrderByWorkDateAscStartAtAsc(
                ENTER, 7L, DAY.minusDays(1), DAY.plusDays(1), OvertimeRequest.Status.APPROVED,
                CompensationMethod.COMP_LEAVE)).thenReturn(List.of(
                request(OvertimeRequest.Kind.OVERTIME, next.atTime(5, 0), next.atTime(7, 0))));

        Map<LocalDate, DailyWorkSummaryRow> rows =
                Map.of(DAY, actual(DAY, "WORKDAY", DAY.atTime(22, 0), null, 60, 0, 0));
        Map<LocalDate, WorkHoursService.WorkSpan> spans = Map.of(DAY, span(
                new WorkHoursCalculator.Interval(DAY.atTime(22, 0), next.atTime(7, 0)), List.of(),
                WorkPolicyRules.SYSTEM_DEFAULT, WorkHoursCalculator.DayKind.WORKDAY, 60, 0, 0));
        List<OvertimeCompensationService.PayrollDeduction> list = service.compLeavePayrollDeductions(ENTER, 7L, DAY,
                DAY, rows, spans);

        // 신청 120분 중 기준 초과로 분류된 06~07시 60분만 연장, 겹친 실근로 중 05~06시 60분은 야간.
        assertThat(list).containsExactly(new OvertimeCompensationService.PayrollDeduction(DAY, 60, 60, 0, 0));
    }

    /** 15분 단위 올림 인정 정책. */
    static final WorkPolicyRules.Policy UNIT15_UP = new WorkPolicyRules.Policy(WorkPolicyRules.Allowance.UNLIMITED,
            WorkPolicyRules.Allowance.UNLIMITED, WorkPolicyRules.Allowance.UNLIMITED, true, 15, 0,
            WorkPolicyRules.Rounding.UP, 0, 0, true, WorkPolicyRules.MissingOut.IN_ONLY, true);

    @Test
    void 인정_단위로_올림한_연장에서_기준시간_이내_신청_구간을_빼지_않는다() {
        // 9~18:07 근로, 12~13시 휴게: 실제 연장 7분(18:00~18:07), 15분 올림 인정으로 집계 행은 15분.
        // 17:55~18:00 신청은 기준시간 이내라 연장수당에서 빼지 않는다.
        when(requests.findByEnterCdAndEmpIdAndWorkDateBetweenAndStatusAndCompMethodOrderByWorkDateAscStartAtAsc(
                ENTER, 7L, DAY.minusDays(1), DAY.plusDays(1), OvertimeRequest.Status.APPROVED,
                CompensationMethod.COMP_LEAVE)).thenReturn(List.of(
                request(OvertimeRequest.Kind.OVERTIME, DAY.atTime(17, 55), DAY.atTime(18, 0))));
        WorkHoursCalculator.Interval work = new WorkHoursCalculator.Interval(DAY.atTime(9, 0), DAY.atTime(18, 7));
        List<WorkHoursCalculator.Interval> breaks =
                List.of(new WorkHoursCalculator.Interval(DAY.atTime(12, 0), DAY.atTime(13, 0)));
        Map<LocalDate, DailyWorkSummaryRow> rows =
                Map.of(DAY, actual(DAY, "WORKDAY", DAY.atTime(9, 0), DAY.atTime(18, 7), 15, 0, 0));
        Map<LocalDate, WorkHoursService.WorkSpan> spans =
                Map.of(DAY, span(work, breaks, UNIT15_UP, WorkHoursCalculator.DayKind.WORKDAY, 7, 0, 0));

        assertThat(service.compLeavePayrollDeductions(ENTER, 7L, DAY, DAY, rows, spans))
                .containsExactly(new OvertimeCompensationService.PayrollDeduction(DAY, 0, 0, 0, 0));
    }

    @Test
    void 실제_연장을_모두_보상휴가로_갈음하면_인정_단위로_올린_연장도_모두_뺀다() {
        // 같은 근로에서 18:00~18:07 신청: 실제 연장 7분을 모두 갈음 → 남은 실제 연장 0분이라 인정 15분 모두 차감.
        when(requests.findByEnterCdAndEmpIdAndWorkDateBetweenAndStatusAndCompMethodOrderByWorkDateAscStartAtAsc(
                ENTER, 7L, DAY.minusDays(1), DAY.plusDays(1), OvertimeRequest.Status.APPROVED,
                CompensationMethod.COMP_LEAVE)).thenReturn(List.of(
                request(OvertimeRequest.Kind.OVERTIME, DAY.atTime(18, 0), DAY.atTime(18, 7))));
        WorkHoursCalculator.Interval work = new WorkHoursCalculator.Interval(DAY.atTime(9, 0), DAY.atTime(18, 7));
        List<WorkHoursCalculator.Interval> breaks =
                List.of(new WorkHoursCalculator.Interval(DAY.atTime(12, 0), DAY.atTime(13, 0)));
        Map<LocalDate, DailyWorkSummaryRow> rows =
                Map.of(DAY, actual(DAY, "WORKDAY", DAY.atTime(9, 0), DAY.atTime(18, 7), 15, 0, 0));
        Map<LocalDate, WorkHoursService.WorkSpan> spans =
                Map.of(DAY, span(work, breaks, UNIT15_UP, WorkHoursCalculator.DayKind.WORKDAY, 7, 0, 0));

        assertThat(service.compLeavePayrollDeductions(ENTER, 7L, DAY, DAY, rows, spans))
                .containsExactly(new OvertimeCompensationService.PayrollDeduction(DAY, 15, 0, 0, 0));
    }

    @Test
    void 휴일근로_앞부분을_갈음해도_남은_근로의_기준시간_초과_분류는_유지한다() {
        // 휴일 9~19시(휴게 없음) 600분: 이내 480분·초과 120분. 9~11시 신청은 기준 이내 120분만 갈음한다.
        when(requests.findByEnterCdAndEmpIdAndWorkDateBetweenAndStatusAndCompMethodOrderByWorkDateAscStartAtAsc(
                ENTER, 7L, DAY.minusDays(1), DAY.plusDays(1), OvertimeRequest.Status.APPROVED,
                CompensationMethod.COMP_LEAVE)).thenReturn(List.of(
                request(OvertimeRequest.Kind.HOLIDAY, DAY.atTime(9, 0), DAY.atTime(11, 0))));
        Map<LocalDate, DailyWorkSummaryRow> rows =
                Map.of(DAY, actual(DAY, "HOLIDAY", DAY.atTime(9, 0), DAY.atTime(19, 0), 0, 480, 120));

        assertThat(service.compLeavePayrollDeductions(ENTER, 7L, DAY, DAY, rows, spans(rows)))
                .containsExactly(new OvertimeCompensationService.PayrollDeduction(DAY, 0, 0, 120, 0));
    }

    @Test
    void 휴일_인정_단위_보정이_초과분으로_옮겨_가면_음수_차감으로_보존한다() {
        // 휴일 9:00~17:07(휴게 없음) 487분: 실제 이내 480·초과 7, 15분 올림 인정으로 집계 행은 480·15.
        // 9:00~9:05 갈음 → 남은 실제 475·7(482분)은 인정 495분, 이내 475·초과 20. 차감은 이내 5·초과 -5.
        when(requests.findByEnterCdAndEmpIdAndWorkDateBetweenAndStatusAndCompMethodOrderByWorkDateAscStartAtAsc(
                ENTER, 7L, DAY.minusDays(1), DAY.plusDays(1), OvertimeRequest.Status.APPROVED,
                CompensationMethod.COMP_LEAVE)).thenReturn(List.of(
                request(OvertimeRequest.Kind.HOLIDAY, DAY.atTime(9, 0), DAY.atTime(9, 5))));
        WorkHoursCalculator.Interval work = new WorkHoursCalculator.Interval(DAY.atTime(9, 0), DAY.atTime(17, 7));
        Map<LocalDate, DailyWorkSummaryRow> rows =
                Map.of(DAY, actual(DAY, "HOLIDAY", DAY.atTime(9, 0), DAY.atTime(17, 7), 0, 480, 15));
        Map<LocalDate, WorkHoursService.WorkSpan> spans =
                Map.of(DAY, span(work, List.of(), UNIT15_UP, WorkHoursCalculator.DayKind.HOLIDAY, 0, 480, 7));

        assertThat(service.compLeavePayrollDeductions(ENTER, 7L, DAY, DAY, rows, spans))
                .containsExactly(new OvertimeCompensationService.PayrollDeduction(DAY, 0, 0, 5, -5));
    }

    @Test
    void 합의_없이_기본_방식을_보상휴가로_저장할_수_없다() {
        OvertimeCompSettingValidator v = new OvertimeCompSettingValidator(guard, scope);
        assertThatThrownBy(() -> v.validate(ENTER, EnterSettingKey.OVERTIME_COMP_DEFAULT_METHOD, DAY, 1))
                .isInstanceOf(EnterSettingService.SettingException.class);
        v.validate(ENTER, EnterSettingKey.OVERTIME_COMP_DEFAULT_METHOD, DAY, 0);

        agreement(AgreementType.COMPENSATORY_LEAVE, 5L);
        v.validate(ENTER, EnterSettingKey.OVERTIME_COMP_DEFAULT_METHOD, DAY, 1);
        // 법인 전체 기본값이라 회사 전체(사업장 null) 기준으로 합의서를 본다.
        verify(guard, times(2)).check(ENTER, AgreementType.COMPENSATORY_LEAVE, DAY, DAY, null);
    }
}
