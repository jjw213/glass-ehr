package com.glassehr.attendance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.glassehr.attendance.WeekBoundary.WeekRange;
import com.glassehr.tenant.EnterSettingKey;
import com.glassehr.tenant.EnterSettingRepository;
import com.glassehr.tenant.EnterSettingTestSupport;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** 법인·사원별 1주 경계(#355): 적용시작일 이력, 변경 주 처리 방식, 근무유형 덮어쓰기, 법인 격리. 값은 가짜 예시. */
class WeekStartServiceTest {

    private static final String SUN_ENTER = "TSUN";
    private static final String MON_ENTER = "TMON";
    private static final LocalDateTime AT = LocalDateTime.of(2026, 1, 1, 0, 0);

    private EnterSettingRepository repo;
    private EmpWorkPatternRepository assignments;
    private WorkPatternRepository patterns;
    private WeekStartService service;

    private static LocalDate d(int day) {
        return LocalDate.of(2026, 11, day);
    }

    private static EnterSettingRepository.Entry entry(EnterSettingKey key, LocalDate from, int value) {
        return new EnterSettingRepository.Entry(key.name(), from, value, "tester", AT);
    }

    @BeforeEach
    void setUp() {
        repo = mock(EnterSettingRepository.class);
        assignments = mock(EmpWorkPatternRepository.class);
        patterns = mock(WorkPatternRepository.class);
        // TSUN 법인만 2026-01-01부터 일요일 시작. TMON 법인은 값이 없어 기본(월요일).
        when(repo.findByEnterCd(SUN_ENTER))
                .thenReturn(List.of(entry(EnterSettingKey.WEEK_START_DAY, LocalDate.of(2026, 1, 1), 7)));
        service = new WeekStartService(EnterSettingTestSupport.withRepo(repo, Map.of()), assignments, patterns);
    }

    @Test
    void 법인마다_자기_시작_요일을_쓰고_다른_법인_설정이_섞이지_않는다() {
        assertThat(service.weekOf(SUN_ENTER, d(4))).isEqualTo(new WeekRange(d(1), d(7)));
        assertThat(service.weekOf(MON_ENTER, d(4))).isEqualTo(new WeekRange(d(2), d(8)));
        assertThat(service.weekOf(SUN_ENTER, 1L, d(4))).isEqualTo(new WeekRange(d(1), d(7)));
        assertThat(service.weekOf(MON_ENTER, 1L, d(4))).isEqualTo(new WeekRange(d(2), d(8)));
    }

    @Test
    void 적용시작일_전_날짜는_그때_값_월요일로_계산한다() {
        LocalDate before = LocalDate.of(2025, 12, 24); // 수요일
        assertThat(service.weekOf(SUN_ENTER, before))
                .isEqualTo(new WeekRange(LocalDate.of(2025, 12, 22), LocalDate.of(2025, 12, 28)));
    }

    @Test
    void 다음_새_주_시작일부터_적용하면_새_시작_요일까지_이전_경계를_쓴다() {
        when(repo.findByEnterCd(MON_ENTER)).thenReturn(List.of(entry(EnterSettingKey.WEEK_START_DAY, d(4), 7),
                entry(EnterSettingKey.WEEK_START_TRANSITION, d(4), 1)));
        when(repo.findEffective(eq(MON_ENTER), eq(EnterSettingKey.WEEK_START_TRANSITION.name()), any()))
                .thenAnswer(inv -> ((LocalDate) inv.getArgument(2)).isBefore(d(4)) ? Optional.empty()
                        : Optional.of(1));
        assertThat(service.weekOf(MON_ENTER, d(4))).isEqualTo(new WeekRange(d(2), d(7)));
        assertThat(service.weekOf(MON_ENTER, d(8))).isEqualTo(new WeekRange(d(8), d(14)));
    }

    @Test
    void 바꾼_날짜부터_새_주가_기본이다() {
        when(repo.findByEnterCd(MON_ENTER)).thenReturn(List.of(entry(EnterSettingKey.WEEK_START_DAY, d(4), 7)));
        assertThat(service.weekOf(MON_ENTER, d(3))).isEqualTo(new WeekRange(d(2), d(3)));
        assertThat(service.weekOf(MON_ENTER, d(4))).isEqualTo(new WeekRange(d(4), d(7)));
    }

    @Test
    void 근무유형_덮어쓰기는_그_법인의_근무유형에서만_읽는다() {
        EmpWorkPattern a = mock(EmpWorkPattern.class);
        when(a.getPatternId()).thenReturn(10L);
        when(a.getValidFrom()).thenReturn(LocalDate.of(2026, 1, 1));
        when(assignments.findByEnterCdAndEmpIdOrderByValidFromAsc(MON_ENTER, 5L)).thenReturn(List.of(a));
        WorkPattern sundayPattern = mock(WorkPattern.class);
        when(sundayPattern.getWeekStartDow()).thenReturn(7);
        when(patterns.findByEnterCdAndPatternId(MON_ENTER, 10L)).thenReturn(Optional.of(sundayPattern));

        assertThat(service.weekOf(MON_ENTER, 5L, d(4))).isEqualTo(new WeekRange(d(1), d(7)));
        // 법인 기준(근무유형 없음) 주와 다른 사원은 그대로 월요일 시작.
        assertThat(service.weekOf(MON_ENTER, d(4))).isEqualTo(new WeekRange(d(2), d(8)));
        assertThat(service.weekOf(MON_ENTER, 6L, d(4))).isEqualTo(new WeekRange(d(2), d(8)));
        // 같은 사원 번호라도 다른 법인에서는 이 근무유형을 읽지 않는다.
        assertThat(service.weekOf(SUN_ENTER, 5L, d(4))).isEqualTo(new WeekRange(d(1), d(7)));
        assertThat(service.weekOf("TOTHER", 5L, d(4))).isEqualTo(new WeekRange(d(2), d(8)));
    }
}
