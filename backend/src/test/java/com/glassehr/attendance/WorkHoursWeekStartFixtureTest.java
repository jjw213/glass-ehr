package com.glassehr.attendance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.glassehr.attendance.WeekBoundary.WeekRange;
import com.glassehr.attendance.WorkHoursCalculator.DayInput;
import com.glassehr.attendance.WorkHoursCalculator.DayResult;
import com.glassehr.attendance.WorkHoursCalculator.Interval;
import com.glassehr.legalrate.LegalRateRow;
import com.glassehr.tenant.EnterSettingKey;
import com.glassehr.tenant.EnterSettingRepository;
import com.glassehr.tenant.EnterSettingTestSupport;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * 법인별 1주 시작 요일(#355)을 tests/legal-fixtures/work-hours-week-start-cases.csv 정답(Codex 법령 데이터 PR #404, 사람
 * 승인)으로 검증한다. 근로기준법 제2조 제1항 제7호: 1주는 휴일을 포함한 7일(시작 요일은 법이 정하지 않음),
 * 제50조 제1항: 1주 40시간, 제56조 제1항: 연장근로 가산.
 *
 * <p>fixture 의 '주_누적_평일실근로분'은 정답으로 받지 않고, 같은 사례 묶음의 앞 행들을 {@link WeekStartService}가 정한
 * 같은 주끼리 모아 {@link WorkHoursCalculator#calculateWeek}로 계산한다(집계와 같은 경로). 계산된 누계가 fixture 값과 같은지도
 * 확인해 주 경계가 정답의 가정과 같음을 본다. 전환 주 입력(work-hours-week-start-transition-pending.csv)은 기대값이 미확인이라
 * 주 경계(누계)만 확인하고 연장분은 단언하지 않는다.
 */
class WorkHoursWeekStartFixtureTest {

    private static final String FIXTURE = "tests/legal-fixtures/work-hours-week-start-cases.csv";
    private static final String PENDING = "tests/legal-fixtures/work-hours-week-start-transition-pending.csv";
    private static final List<String> SEEDS = List.of(
            "backend/src/main/resources/db/oracle/seed/legal_rate_hr_current.sql",
            "backend/src/main/resources/db/oracle/seed/legal_rate_work_pattern.sql");
    private static final List<String> HEADER = List.of("case_id", "근무일",
            "날_성격(WORKDAY|OFF_DAY|WEEKLY_HOLIDAY|PUBLIC_HOLIDAY|COMPANY_HOLIDAY)", "다음날_성격", "소정근로분",
            "출근시각", "퇴근시각(다음 날이면 날짜 포함 ISO)", "휴게구간(시작~종료;여러 개는 |로 구분)", "휴가분",
            "주_누적_평일실근로분(그날 전까지)", "기대_실근로분", "기대_소정분", "기대_연장분", "기대_야간분",
            "기대_휴일8h이내분", "기대_휴일8h초과분", "주_시작요일(MON|SUN)", "출처", "검증일");

    /** 가짜 법인: 월요일 시작(값 없음 = 기본), 일요일 시작, 2026-11-04 월→일 변경(바꾼 날짜부터 / 다음 새 주부터). */
    private static final String MON = "TMON";
    private static final String SUN = "TSUN";
    private static final String CHANGE_NOW = "TCHG0";
    private static final String CHANGE_NEXT = "TCHG1";
    private static final LocalDate CHANGE_DATE = LocalDate.of(2026, 11, 4);

    private WeekStartService weekStarts;
    private WorkHoursLegalRules legalRules;

    private record Row(String caseId, List<String> c, boolean verified) {
        LocalDate date() {
            return LocalDate.parse(c.get(1));
        }

        int col(int i) {
            return Integer.parseInt(c.get(i));
        }
    }

    private static EnterSettingRepository.Entry entry(EnterSettingKey key, LocalDate from, int value) {
        return new EnterSettingRepository.Entry(key.name(), from, value, "tester", LocalDateTime.of(2020, 1, 1, 0, 0));
    }

    @BeforeEach
    void setUp() throws IOException {
        EnterSettingRepository repo = mock(EnterSettingRepository.class);
        when(repo.findByEnterCd(SUN))
                .thenReturn(List.of(entry(EnterSettingKey.WEEK_START_DAY, LocalDate.of(2020, 1, 1), 7)));
        when(repo.findByEnterCd(CHANGE_NOW)).thenReturn(List.of(entry(EnterSettingKey.WEEK_START_DAY, CHANGE_DATE, 7),
                entry(EnterSettingKey.WEEK_START_TRANSITION, CHANGE_DATE, 0)));
        when(repo.findByEnterCd(CHANGE_NEXT)).thenReturn(List.of(entry(EnterSettingKey.WEEK_START_DAY, CHANGE_DATE, 7),
                entry(EnterSettingKey.WEEK_START_TRANSITION, CHANGE_DATE, 1)));
        when(repo.findEffective(eq(CHANGE_NOW), eq(EnterSettingKey.WEEK_START_TRANSITION.name()), any()))
                .thenAnswer(inv -> ((LocalDate) inv.getArgument(2)).isBefore(CHANGE_DATE) ? Optional.empty()
                        : Optional.of(0));
        when(repo.findEffective(eq(CHANGE_NEXT), eq(EnterSettingKey.WEEK_START_TRANSITION.name()), any()))
                .thenAnswer(inv -> ((LocalDate) inv.getArgument(2)).isBefore(CHANGE_DATE) ? Optional.empty()
                        : Optional.of(1));
        weekStarts = new WeekStartService(EnterSettingTestSupport.withRepo(repo, Map.of()),
                mock(EmpWorkPatternRepository.class), mock(WorkPatternRepository.class));
        List<LegalRateRow> seeds = WorkHoursFixtureTest.seedRows(SEEDS);
        legalRules = new WorkHoursLegalRules(WorkHoursFixtureTest.seededRates(seeds));
    }

    private static List<Row> read(String path, boolean verified) throws IOException {
        List<String> lines = Files.readAllLines(WorkHoursFixtureTest.repoFile(path), StandardCharsets.UTF_8);
        assertThat(WorkHoursFixtureTest.parseCsvLine(lines.get(0))).containsExactlyElementsOf(HEADER);
        List<Row> out = new ArrayList<>();
        for (String l : lines.subList(1, lines.size())) {
            if (!l.isBlank()) {
                List<String> c = WorkHoursFixtureTest.parseCsvLine(l);
                out.add(new Row(c.get(0), c, verified));
            }
        }
        return out;
    }

    /** 사례 묶음 → 법인. 같은 묶음의 행은 같은 사원의 연속된 기록이다. */
    private static String enterOf(String caseId) {
        if (caseId.startsWith("compare_mon_")) {
            return MON;
        }
        if (caseId.startsWith("change_immediate_")) {
            return CHANGE_NOW;
        }
        if (caseId.startsWith("change_next_")) {
            return CHANGE_NEXT;
        }
        return SUN; // compare_sun_*, sun_month_*(월말 야간 → 다음 달 첫 일요일), sun_leap_day
    }

    private DayInput input(Row r) {
        LocalDate d = r.date();
        LocalDateTime start = d.atTime(LocalTime.parse(r.c().get(5)));
        LocalDateTime end = WorkHoursFixtureTest.endTime(d, r.c().get(6));
        assertThat(r.col(8)).as(r.caseId() + " 휴가 없는 사례만").isZero();
        return new DayInput(d, WorkHoursFixtureTest.dayKind(r.c().get(2)), r.col(4), List.of(new Interval(start, end)),
                WorkHoursFixtureTest.breaks(d, start, r.c().get(7)), null, legalRules.asOf(d).rules());
    }

    @Test
    void 법인별_주_시작_요일로_계산한_1주_연장이_fixture_정답과_같다() throws IOException {
        List<Row> rows = new ArrayList<>(read(FIXTURE, true));
        rows.addAll(read(PENDING, false));
        // 법인 → 주 → 행(날짜순)
        Map<String, Map<WeekRange, List<Row>>> byEnterWeek = new LinkedHashMap<>();
        rows.stream().sorted((a, b) -> a.date().compareTo(b.date())).forEach(r -> {
            String enter = enterOf(r.caseId());
            assertThat(r.c().get(16)).as(r.caseId() + " 그날 적용되는 주 시작 요일")
                    .isEqualTo(weekStarts.boundary(enter, 1L).startDayOn(r.date()).name().substring(0, 3));
            byEnterWeek.computeIfAbsent(enter, k -> new LinkedHashMap<>())
                    .computeIfAbsent(weekStarts.weekOf(enter, r.date()), k -> new ArrayList<>()).add(r);
        });
        Map<String, DayResult> results = new HashMap<>();
        for (Map<WeekRange, List<Row>> weeks : byEnterWeek.values()) {
            for (List<Row> week : weeks.values()) {
                Row first = week.get(0);
                if (first.col(9) > 0) {
                    // 앞날 기록이 fixture 에 없는 행(윤년 2월 29일): 누계를 입력으로 받는다. 그 주에 혼자여야 한다.
                    assertThat(week).as(first.caseId() + " 누계 입력 행은 그 주에 혼자").hasSize(1);
                    results.put(first.caseId(), WorkHoursCalculator.applyWeekly(
                            WorkHoursCalculator.calculateDay(input(first)), first.col(9),
                            legalRules.asOf(first.date()).rules().weeklyStandardMinutes()));
                    continue;
                }
                List<DayResult> calc = WorkHoursCalculator.calculateWeek(week.stream().map(this::input).toList());
                int cumulative = 0;
                for (int i = 0; i < week.size(); i++) {
                    Row r = week.get(i);
                    assertThat(cumulative).as(r.caseId() + " 그 주 앞날 평일 실근로 누계(주 경계)").isEqualTo(r.col(9));
                    results.put(r.caseId(), calc.get(i));
                    cumulative += WorkHoursCalculator.calculateDay(input(r)).withinStandardMinutes();
                }
            }
        }
        for (Row r : rows) {
            if (!r.verified()) {
                continue; // 전환 주 짧은 주의 기준시간은 미확인(PR #404) — 주 경계만 위에서 확인.
            }
            DayResult d = results.get(r.caseId());
            assertThat(d.workedMinutes()).as(r.caseId() + " 실근로").isEqualTo(r.col(10));
            assertThat(d.regularMinutes()).as(r.caseId() + " 소정").isEqualTo(r.col(11));
            assertThat(d.overtimeMinutes()).as(r.caseId() + " 연장").isEqualTo(r.col(12));
            assertThat(d.nightMinutes()).as(r.caseId() + " 야간").isEqualTo(r.col(13));
            assertThat(d.holidayMinutes()).as(r.caseId() + " 휴일 8h 이내").isEqualTo(r.col(14));
            assertThat(d.holidayExcessMinutes()).as(r.caseId() + " 휴일 8h 초과").isEqualTo(r.col(15));
            assertThat(r.c().get(17)).as(r.caseId() + " 출처").isNotBlank();
            assertThat(LocalDate.parse(r.c().get(18))).as(r.caseId() + " 검증일").isNotNull();
        }
        // 같은 기록, 다른 법인: 월요일 시작은 11-08(일)에, 일요일 시작은 11-06(금)에 1주 40시간 초과 연장이 생긴다.
        assertThat(results.get("compare_mon_1106").overtimeMinutes()).isZero();
        assertThat(results.get("compare_sun_1106").overtimeMinutes()).isEqualTo(480);
        assertThat(results.get("compare_mon_1108").overtimeMinutes()).isEqualTo(480);
        assertThat(results.get("compare_sun_1108").overtimeMinutes()).isZero();
    }

    @Test
    void 전환_주는_설정한_처리_방식대로_나뉜다() {
        LocalDate d2 = LocalDate.of(2026, 11, 2);
        // 바꾼 날짜부터 새 주: 11-02~11-03 짧은 주, 11-04~11-07, 11-08부터 일요일 시작.
        assertThat(weekStarts.weekOf(CHANGE_NOW, d2)).isEqualTo(new WeekRange(d2, d2.plusDays(1)));
        assertThat(weekStarts.weekOf(CHANGE_NOW, CHANGE_DATE)).isEqualTo(new WeekRange(CHANGE_DATE, d2.plusDays(5)));
        // 다음 새 주 시작일부터: 11-02~11-07, 11-08부터 일요일 시작.
        assertThat(weekStarts.weekOf(CHANGE_NEXT, CHANGE_DATE)).isEqualTo(new WeekRange(d2, d2.plusDays(5)));
        assertThat(weekStarts.weekOf(CHANGE_NEXT, d2.plusDays(6))).isEqualTo(new WeekRange(d2.plusDays(6),
                d2.plusDays(12)));
        // 다른 법인 설정이 섞이지 않는다.
        assertThat(weekStarts.weekOf(MON, CHANGE_DATE)).isEqualTo(new WeekRange(d2, d2.plusDays(6)));
        assertThat(weekStarts.weekOf(SUN, CHANGE_DATE)).isEqualTo(new WeekRange(d2.minusDays(1), d2.plusDays(5)));
    }
}
