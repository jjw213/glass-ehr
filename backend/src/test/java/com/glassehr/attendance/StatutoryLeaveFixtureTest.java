package com.glassehr.attendance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.glassehr.attendance.AnnualLeaveFiscalYear.LeaveDays;
import com.glassehr.attendance.LeaveRequest.SplitReason;
import com.glassehr.attendance.StatutoryLeaveRules.MaternityResult;
import com.glassehr.attendance.StatutoryLeaveRules.SpouseCheck;
import com.glassehr.attendance.StatutoryLeaveRules.Verdict;
import com.glassehr.legalrate.LegalRateMapper;
import com.glassehr.legalrate.LegalRateRow;
import com.glassehr.legalrate.LegalRateService;
import java.io.IOException;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * 법정 모성보호·가족돌봄 휴가 규칙(#36)을 사람이 승인한 정답(tests/legal-fixtures/maternity-leave.csv·
 * spouse-maternity-leave.csv·menstrual-leave.csv·family-care-leave-day.csv)과 legal_rate 시드
 * (legal_rate_hr_current.sql·legal_rate_statutory_leave.sql·legal_rate_spouse_leave_prenatal.sql)로 대조한다.
 * 기준값은 실제 {@link StatutoryLeaveLegalRates} 조회 경로로 읽는다.
 */
class StatutoryLeaveFixtureTest {

    private static final String SEED_DIR = "backend/src/main/resources/db/oracle/seed/";
    private static StatutoryLeaveLegalRates rates;

    @BeforeAll
    static void loadRates() throws IOException {
        List<LegalRateRow> rows = AnnualLeaveFixtures.seedRows(SEED_DIR + "legal_rate_hr_current.sql",
                SEED_DIR + "legal_rate_statutory_leave.sql", SEED_DIR + "legal_rate_spouse_leave_prenatal.sql");
        LegalRateMapper mapper = mock(LegalRateMapper.class);
        when(mapper.findEffective(anyString(), any())).thenAnswer(inv -> {
            String code = inv.getArgument(0);
            LocalDate asOf = inv.getArgument(1);
            return rows.stream().filter(r -> r.itemCode().equals(code) && r.isEffectiveOn(asOf)).toList();
        });
        rates = new StatutoryLeaveLegalRates(new LegalRateService(mapper));
    }

    private static Stream<Arguments> rows(String file, int columns) throws IOException {
        List<List<String>> rows = AnnualLeaveFixtures.readCsv("tests/legal-fixtures/" + file);
        assertThat(rows.get(0)).hasSize(columns);
        assertThat(rows.get(0).subList(columns - 2, columns)).containsExactly("출처", "검증일");
        return rows.stream().skip(1).map(c -> Arguments.of(c.get(0), c));
    }

    static Stream<Arguments> maternityRows() throws IOException {
        return rows("maternity-leave.csv", 13);
    }

    static Stream<Arguments> spouseRows() throws IOException {
        return rows("spouse-maternity-leave.csv", 12);
    }

    static Stream<Arguments> menstrualRows() throws IOException {
        return rows("menstrual-leave.csv", 8);
    }

    static Stream<Arguments> familyCareRows() throws IOException {
        return rows("family-care-leave-day.csv", 9);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("maternityRows")
    void 출산전후휴가_일수와_산후_최소일수가_fixture와_같다(String name, List<String> c) {
        LocalDate birth = LocalDate.parse(c.get(2));
        boolean multiple = switch (c.get(3)) {
            case "다태아" -> true;
            case "단태아" -> false;
            default -> throw new IllegalArgumentException("태아구분: " + c.get(3));
        };
        SplitReason split = switch (c.get(5)) {
            case "" -> null;
            case "유산경험" -> SplitReason.MISCARRIAGE_HISTORY;
            case "청구시만40세" -> SplitReason.AGE_40_OR_OVER;
            case "유산위험진단서제출" -> SplitReason.MISCARRIAGE_RISK_DIAGNOSIS;
            case "법정사유없음" -> SplitReason.NONE;
            default -> throw new IllegalArgumentException("분할사유: " + c.get(5));
        };

        MaternityResult r = StatutoryLeaveRules.maternity(rates.maternity(birth), multiple, yn(c.get(4)), split,
                Integer.parseInt(c.get(6)));

        assertThat(r.totalDays()).as(name).isEqualTo(Integer.parseInt(c.get(7)));
        assertThat(r.postnatalMinDays()).as(name).isEqualTo(Integer.parseInt(c.get(8)));
        assertThat(r.postnatalSatisfied()).as(name).isEqualTo(yn(c.get(9)));
        assertThat(r.splitGuaranteed()).as(name).isEqualTo(c.get(10).isEmpty() ? null : yn(c.get(10)));
    }

    @Test
    void 산후_일수는_출산_다음_날부터_센다() {
        // maternity-leave.csv 설명: 산후 일수는 실제 출산 다음 날부터 연속한 달력일이다.
        assertThat(StatutoryLeaveRules.postnatalDays(LocalDate.of(2024, 2, 29), LocalDate.of(2024, 4, 14))).isEqualTo(45);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("spouseRows")
    void 배우자_출산휴가_승인_가능_여부가_fixture와_같다(String name, List<String> c) {
        LocalDate due = date(c.get(1));
        LocalDate birth = date(c.get(2));
        LocalDate start = LocalDate.parse(c.get(3));
        LocalDate end = LocalDate.parse(c.get(4));
        StatutoryLeaveRules.SpouseRates r = rates.spouse(start);

        SpouseCheck check = StatutoryLeaveRules.spouse(r, due, birth, start, end, days(c.get(5)),
                Integer.parseInt(c.get(6)), days(c.get(7)));

        assertThat(r.days()).as(name).isEqualTo(Integer.parseInt(c.get(8)));
        assertThat(check == SpouseCheck.OK).as(name + " " + check).isEqualTo(yn(c.get(9)));
    }

    @Test
    void 예정일만_입력하면_예정일이_지난_산후_휴가를_신청할_수_없다() {
        LocalDate due = LocalDate.of(2026, 11, 1);
        StatutoryLeaveRules.SpouseRates r = new StatutoryLeaveRules.SpouseRates(20, 120, 3, 50);

        assertThat(StatutoryLeaveRules.spouse(r, due, null, due.plusDays(1), due.plusDays(1),
                LeaveDays.ZERO, 0, LeaveDays.of(1))).isEqualTo(SpouseCheck.ACTUAL_BIRTH_REQUIRED);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("menstrualRows")
    void 생리휴가_법정_부여_의무가_fixture와_같다(String name, List<String> c) {
        LocalDate date = LocalDate.parse(c.get(1));
        boolean female = switch (c.get(2)) {
            case "여성" -> true;
            case "남성" -> false;
            default -> throw new IllegalArgumentException("신청자: " + c.get(2));
        };
        LocalDate last = date(c.get(3));
        LeaveDays used = last != null && YearMonth.from(last).equals(YearMonth.from(date)) ? LeaveDays.of(1)
                : LeaveDays.ZERO;

        Verdict v = StatutoryLeaveRules.menstrual(rates.menstrualDaysPerMonth(date), female, used, days(c.get(4)));

        assertThat(v == Verdict.OK).as(name + " " + v).isEqualTo(yn(c.get(5)));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("familyCareRows")
    void 가족돌봄휴가_법정_부여_의무가_fixture와_같다(String name, List<String> c) {
        LocalDate date = LocalDate.parse(c.get(1));
        // 전년도 휴가일수(c[2])는 연도가 바뀌면 세지 않는다(1월 1일 기산).

        Verdict v = StatutoryLeaveRules.familyCare(rates.familyCareDaysPerYear(date),
                rates.familyCareLeaveOfAbsenceDaysPerYear(date), days(c.get(3)), Integer.parseInt(c.get(4)),
                days(c.get(5)));

        assertThat(v == Verdict.OK).as(name + " " + v).isEqualTo(yn(c.get(6)));
    }

    @Test
    void 필수_경계_사례가_fixture에_있다() throws IOException {
        assertThat(maternityRows().map(a -> (String) a.get()[0])).contains("윤일_단태아_하루부족", "지연출산_실제출산후44일",
                "다태아_시행일_하루부족", "미숙아_시행일", "산전분할_법정사유없음");
        assertThat(spouseRows().map(a -> (String) a.get()[0])).contains("120일째", "121일째", "4회분할_5번째구간",
                "개정후_종전청구기한내_기사용자", "시행일_예정일51일전", "시행일_예정일50일전");
        assertThat(menstrualRows().map(a -> (String) a.get()[0])).contains("윤년월말", "같은월두번째", "법정대상밖");
        assertThat(familyCareRows().map(a -> (String) a.get()[0])).contains("연도변경_첫근로일", "휴직합산91일",
                "반일_별도약정없음");
    }

    private static boolean yn(String v) {
        return switch (v) {
            case "Y" -> true;
            case "N" -> false;
            default -> throw new IllegalArgumentException("Y/N: " + v);
        };
    }

    private static LocalDate date(String v) {
        return v.isBlank() ? null : LocalDate.parse(v);
    }

    private static LeaveDays days(String v) {
        return LeaveService.fromDecimal(new BigDecimal(v));
    }
}
