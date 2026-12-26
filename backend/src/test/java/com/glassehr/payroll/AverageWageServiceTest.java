package com.glassehr.payroll;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.glassehr.appointment.AppointmentDtos.LeavePeriodView;
import com.glassehr.appointment.AppointmentService;
import com.glassehr.code.CodeGroups;
import com.glassehr.code.CommonCode;
import com.glassehr.code.CommonCodeRepository;
import com.glassehr.legalrate.LegalRateRow;
import com.glassehr.legalrate.LegalRateService;
import com.glassehr.payroll.AverageWageCalculator.Bonus;
import com.glassehr.payroll.AverageWageCalculator.Exclusion;
import com.glassehr.payroll.AverageWageCalculator.ExclusionReason;
import com.glassehr.payroll.AverageWageCalculator.Issue;
import com.glassehr.payroll.AverageWageCalculator.Result;
import com.glassehr.payroll.AverageWageCalculator.Source;
import com.glassehr.payroll.AverageWageCalculator.WageSegment;
import com.glassehr.payroll.AverageWageService.Proposal;
import com.glassehr.payroll.AverageWageService.Request;
import com.glassehr.payroll.PayCalcStore.WageResultRow;
import com.glassehr.payroll.PayEmpInfoStore.Emp;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

/** 평균임금 서비스의 출처 합치기·제외 기간 제안(#463). 금액은 가상 값, 3개월은 legal_rate 모의 값. */
class AverageWageServiceTest {

    private static final String ENTER = "E1";
    private static final LocalDate OCC = LocalDate.of(2025, 10, 1);

    private final PayEmpInfoStore empInfo = mock(PayEmpInfoStore.class);
    private final PayCalcStore results = mock(PayCalcStore.class);
    private final PayOpeningStore opening = mock(PayOpeningStore.class);
    private final AppointmentService appointments = mock(AppointmentService.class);
    private final LegalRateService legalRates = mock(LegalRateService.class);
    private final CommonCodeRepository codes = mock(CommonCodeRepository.class);
    private final AverageWageService service = new AverageWageService(empInfo, results, opening, appointments,
            legalRates, codes);

    private static CommonCode leaveType(String code, String processType) {
        CommonCode c = mock(CommonCode.class);
        when(c.getCode()).thenReturn(code);
        when(c.getProcessType()).thenReturn(processType);
        return c;
    }

    @BeforeEach
    void setUp() {
        when(empInfo.employee(ENTER, 7L)).thenReturn(Optional.of(new Emp(7L, "A001", "가상사원",
                LocalDate.of(2020, 1, 1), LocalDate.of(2025, 9, 30))));
        when(legalRates.findEffective(eq(AverageWageService.PERIOD_MONTHS_KEY), any())).thenReturn(Optional.of(
                new LegalRateRow(AverageWageService.PERIOD_MONTHS_KEY, LocalDate.of(2007, 4, 11), null,
                        BigDecimal.valueOf(3), "MONTHS", "근로기준법 제2조제1항제6호", null)));
        when(results.wageResults(anyString(), anyLong(), anyString(), anyString())).thenReturn(List.of());
        when(results.bonusResults(anyString(), anyLong(), any(), any())).thenReturn(List.of());
        when(opening.wagesOverlapping(anyString(), anyLong(), any(), any())).thenReturn(List.of());
        when(appointments.leavePeriods(anyString(), anyLong(), any(), any())).thenReturn(List.of());
    }

    private static WageResultRow row(long runId, String month, String kind, String mode, long wage) {
        return row(runId, month, kind, mode, wage, 0);
    }

    private static WageResultRow row(long runId, String month, String kind, String mode, long wage, int unmatched) {
        return new WageResultRow(runId, month, kind, mode, LocalDate.parse(month.substring(0, 4) + "-"
                + month.substring(4) + "-25"), wage, unmatched);
    }

    @Test
    void itemWithoutVersionIsReview() {
        when(results.wageResults(ENTER, 7L, "202507", "202509")).thenReturn(List.of(
                row(10, "202507", "REGULAR", "INTERNAL", 3100000),
                row(11, "202508", "REGULAR", "INTERNAL", 3100000, 1),
                row(12, "202509", "REGULAR", "INTERNAL", 3000000)));

        Result r = service.calculate(ENTER, 7L, request(List.of(), List.of()));

        assertThat(r.needsReview()).isTrue();
        assertThat(r.issues()).extracting(Issue::code).containsExactly("ITEM_UNMATCHED");
        assertThat(r.periodWage()).isEqualTo(9200000);
    }

    @Test
    void openingDaysShorterThanCalendarIsReview() {
        when(opening.wagesOverlapping(ENTER, 7L, LocalDate.of(2025, 7, 1), LocalDate.of(2025, 9, 30)))
                .thenReturn(List.of(new PayOpeningStore.Wage(7L, LocalDate.of(2025, 7, 1),
                        LocalDate.of(2025, 7, 31), 21, 2100000)));
        when(results.wageResults(ENTER, 7L, "202507", "202509")).thenReturn(List.of(
                row(11, "202508", "REGULAR", "INTERNAL", 3100000),
                row(12, "202509", "REGULAR", "INTERNAL", 3000000)));

        Result r = service.calculate(ENTER, 7L, request(List.of(), List.of()));

        assertThat(r.needsReview()).isTrue();
        assertThat(r.issues()).extracting(Issue::code).containsExactly("OPENING_DAYS_MISMATCH");
        assertThat(service.propose(ENTER, 7L, OCC).issues()).extracting(Issue::code)
                .containsExactly("OPENING_DAYS_MISMATCH");
    }

    private static Request request(List<Exclusion> ex, List<Bonus> bonuses) {
        return new Request(OCC, ex, null, bonuses, List.of(), BigDecimal.valueOf(95000));
    }

    @Test
    void mergesConfirmedRunsExternalAndOpeningWage() {
        when(opening.wagesOverlapping(ENTER, 7L, LocalDate.of(2025, 7, 1), LocalDate.of(2025, 9, 30)))
                .thenReturn(List.of(new PayOpeningStore.Wage(7L, LocalDate.of(2025, 7, 1),
                        LocalDate.of(2025, 7, 31), 31, 3100000)));
        when(results.wageResults(ENTER, 7L, "202507", "202509")).thenReturn(List.of(
                row(11, "202508", "REGULAR", "EXTERNAL", 3100000),
                row(12, "202509", "REGULAR", "INTERNAL", 2800000),
                row(13, "202509", "OTHER", "INTERNAL", 200000)));

        Result r = service.calculate(ENTER, 7L, request(List.of(), List.of()));

        assertThat(r.issues()).isEmpty();
        assertThat(r.periodWage()).isEqualTo(9200000);
        assertThat(r.averageDaily()).isEqualByComparingTo("100000");
        assertThat(r.wages()).extracting(l -> l.segment().source(), l -> l.segment().amount())
                .containsExactlyInAnyOrder(org.assertj.core.groups.Tuple.tuple(Source.OPENING, 3100000L),
                        org.assertj.core.groups.Tuple.tuple(Source.EXTERNAL, 3100000L),
                        org.assertj.core.groups.Tuple.tuple(Source.CALC, 3000000L));
    }

    @Test
    void differentSourcesInSameMonthAreReview() {
        when(results.wageResults(ENTER, 7L, "202507", "202509")).thenReturn(List.of(
                row(10, "202507", "REGULAR", "INTERNAL", 3100000),
                row(11, "202508", "REGULAR", "INTERNAL", 3100000),
                row(12, "202509", "REGULAR", "INTERNAL", 3000000),
                row(13, "202509", "REGULAR", "EXTERNAL", 3000000)));

        Result r = service.calculate(ENTER, 7L, request(List.of(), List.of()));

        assertThat(r.needsReview()).isTrue();
        assertThat(r.issues()).extracting(Issue::code).containsExactly("OVERLAP");
    }

    @Test
    void noDataIsReviewResultNotException() {
        Result r = service.calculate(ENTER, 7L, request(List.of(), List.of()));

        assertThat(r.needsReview()).isTrue();
        assertThat(r.issues()).extracting(Issue::code).contains("MISSING_WAGE", "NO_WAGE");
    }

    @Test
    void manualWagesReplaceSources() {
        when(results.wageResults(anyString(), anyLong(), anyString(), anyString()))
                .thenReturn(List.of(row(10, "202507", "REGULAR", "INTERNAL", 999)));
        List<WageSegment> manual = List.of(
                new WageSegment(LocalDate.of(2025, 7, 1), LocalDate.of(2025, 9, 30), 9200000, Source.MANUAL, "직접"));

        Result r = service.calculate(ENTER, 7L, new Request(OCC, List.of(), manual, List.of(), List.of(), null));

        assertThat(r.periodWage()).isEqualTo(9200000);
        assertThat(r.issues()).extracting(Issue::code).containsExactly("ORDINARY_MISSING");
    }

    @Test
    void unconfirmedBonusRunIsReview() {
        when(results.wageResults(ENTER, 7L, "202507", "202509")).thenReturn(List.of(
                row(10, "202507", "REGULAR", "INTERNAL", 3100000),
                row(11, "202508", "REGULAR", "INTERNAL", 3100000),
                row(12, "202509", "REGULAR", "INTERNAL", 3000000)));
        when(results.bonusResults(ENTER, 7L, LocalDate.of(2024, 10, 1), LocalDate.of(2025, 9, 30)))
                .thenReturn(List.of(row(20, "202501", "BONUS", "INTERNAL", 3680000)));

        Result r = service.calculate(ENTER, 7L, request(List.of(), null));

        assertThat(r.issues()).extracting(Issue::code).containsExactly("BONUS_UNCONFIRMED");
        assertThat(r.averageDaily()).isEqualByComparingTo("100000");
    }

    @Test
    void proposesExclusionsFromLeaveHistoryAndBonusCandidates() {
        List<CommonCode> types = List.of(leaveType("PARENTAL_LEAVE", "PARENTAL_LEAVE"),
                leaveType("PERSONAL", "PERSONAL"));
        when(codes.findByEnterCdAndGroupCodeOrderBySortOrderAscCodeAsc(ENTER, CodeGroups.LEAVE_OF_ABSENCE_TYPE))
                .thenReturn(types);
        when(appointments.leavePeriods(ENTER, 7L, LocalDate.of(2020, 1, 1), LocalDate.of(2025, 9, 30)))
                .thenReturn(List.of(
                        new LeavePeriodView(7L, 101L, LocalDate.of(2025, 7, 1), LocalDate.of(2025, 12, 31),
                                LocalDate.of(2025, 12, 31), null, "육아", "PARENTAL_LEAVE"),
                        new LeavePeriodView(7L, 102L, LocalDate.of(2025, 3, 1), LocalDate.of(2025, 3, 31),
                                LocalDate.of(2025, 3, 31), null, "개인", "PERSONAL")));
        when(results.bonusResults(anyString(), anyLong(), any(), any()))
                .thenReturn(List.of(row(20, "202501", "BONUS", "INTERNAL", 3680000)));

        Proposal p = service.propose(ENTER, 7L, OCC);

        assertThat(p.exclusions()).hasSize(1);
        assertThat(p.exclusions().get(0).exclusion()).isEqualTo(new Exclusion(LocalDate.of(2025, 7, 1),
                LocalDate.of(2025, 9, 30), ExclusionReason.CHILDCARE_LEAVE));
        // 육아휴직이 기간 전부를 덮어 최초일(07-01)을 사유 발생일로 본 기간(특례 고시 제1조제1항)
        assertThat(p.period().from()).isEqualTo(LocalDate.of(2025, 4, 1));
        assertThat(p.period().to()).isEqualTo(LocalDate.of(2025, 6, 30));
        assertThat(p.bonusCandidates()).extracting(Bonus::amount).containsExactly(3680000L);
        assertThat(p.bonusCandidates().get(0).targetFrom()).isNull();
    }

    @Test
    void classifiesExclusionsByProcessTypeNotCode() {
        // 법인이 만든 코드도 처리방식으로 분류하고, 기본 코드 이름이라도 처리방식이 다르면 제외하지 않는다.
        List<CommonCode> types = List.of(leaveType("CHILDCARE_A", "PARENTAL_LEAVE"),
                leaveType("INJURY_X", "WORK_INJURY"), leaveType("PARENTAL_LEAVE", "PERSONAL"));
        when(codes.findByEnterCdAndGroupCodeOrderBySortOrderAscCodeAsc(ENTER, CodeGroups.LEAVE_OF_ABSENCE_TYPE))
                .thenReturn(types);
        when(appointments.leavePeriods(ENTER, 7L, LocalDate.of(2020, 1, 1), LocalDate.of(2025, 9, 30)))
                .thenReturn(List.of(
                        new LeavePeriodView(7L, 201L, LocalDate.of(2025, 9, 1), LocalDate.of(2025, 9, 10),
                                LocalDate.of(2025, 9, 10), null, "육아A", "CHILDCARE_A"),
                        new LeavePeriodView(7L, 202L, LocalDate.of(2025, 8, 1), LocalDate.of(2025, 8, 5),
                                LocalDate.of(2025, 8, 5), null, "재해", "INJURY_X"),
                        new LeavePeriodView(7L, 203L, LocalDate.of(2025, 7, 1), LocalDate.of(2025, 7, 3),
                                LocalDate.of(2025, 7, 3), null, "개인", "PARENTAL_LEAVE")));

        Proposal p = service.propose(ENTER, 7L, OCC);

        assertThat(p.exclusions()).extracting(e -> e.exclusion().reason()).containsExactly(
                ExclusionReason.CHILDCARE_LEAVE, ExclusionReason.OCCUPATIONAL_INJURY);
        assertThat(p.exclusions()).extracting(e -> e.leaveTypeCode()).containsExactly("CHILDCARE_A", "INJURY_X");
    }

    @Test
    void missingLegalRateIsReview() {
        when(legalRates.findEffective(eq(AverageWageService.PERIOD_MONTHS_KEY), any())).thenReturn(Optional.empty());

        Result r = service.calculate(ENTER, 7L, request(List.of(), List.of()));

        assertThat(r.issues()).extracting(Issue::code).containsExactly("RATE_MISSING");
        assertThat(r.averageDaily()).isNull();
    }

    @Test
    void unknownEmployeeIsNotFound() {
        assertThatThrownBy(() -> service.calculate(ENTER, 99L, request(List.of(), List.of())))
                .isInstanceOfSatisfying(PayrollInputException.class,
                        e -> assertThat(e.status()).isEqualTo(HttpStatus.NOT_FOUND));
    }

    @Test
    void 퇴직월_계산중인_임금을_같은달_확정분과_합산한다() {
        when(results.wageResults(ENTER, 7L, "202507", "202509")).thenReturn(List.of(
                row(10, "202507", "REGULAR", "INTERNAL", 3100000),
                row(11, "202508", "REGULAR", "INTERNAL", 3100000),
                row(12, "202509", "OTHER", "INTERNAL", 100000)));
        Result r = service.calculate(ENTER, 7L, request(List.of(), List.of()),
                row(13, "202509", "REGULAR", "INTERNAL", 2900000));
        assertThat(r.periodWage()).isEqualTo(9200000);
        assertThat(r.issues()).extracting(Issue::code).doesNotContain("MISSING_WAGE", "OVERLAP");
    }
}
