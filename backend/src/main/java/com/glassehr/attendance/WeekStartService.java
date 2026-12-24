package com.glassehr.attendance;

import com.glassehr.attendance.WeekBoundary.WeekRange;
import com.glassehr.tenant.EnterSettingKey;
import com.glassehr.tenant.EnterSettingService;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * "그 법인(·사원)·그 날짜의 1주"를 돌려주는 공통 함수(#355). 근로시간 집계(1주 연장), 주 52시간 위젯, 연장근로 신청·한도
 * 검사가 모두 이것으로 같은 주 경계를 쓴다.
 *
 * <p>근로기준법 제2조 제1항 제7호: 1주란 휴일을 포함한 7일을 말한다. 시작 요일은 법이 정하지 않으므로 취업규칙에 따른 회사
 * 설정이다. 법인 기본값 {@link EnterSettingKey#WEEK_START_DAY}(적용시작일 이력 — 과거 날짜는 그때 값으로 다시 계산)와
 * 시작 요일을 바꾸는 주의 처리 {@link EnterSettingKey#WEEK_START_TRANSITION}, 근무유형 덮어쓰기(work_pattern.week_start_dow).
 * 경계 규칙: {@link WeekBoundary}.
 */
@Service
public class WeekStartService {

    /** 시작 요일을 바꾸는 주의 처리: 바꾼 날짜부터 새 주(기본). */
    static final int TRANSITION_FROM_CHANGE_DATE = 0;

    private final EnterSettingService settings;
    private final EmpWorkPatternRepository assignments;
    private final WorkPatternRepository patterns;

    public WeekStartService(EnterSettingService settings, EmpWorkPatternRepository assignments,
            WorkPatternRepository patterns) {
        this.settings = settings;
        this.assignments = assignments;
        this.patterns = patterns;
    }

    /** 법인 기준 1주(근무유형 덮어쓰기 없음). 법인 공통 화면(부서 주 52시간 표 머리 등)용. */
    @Transactional(readOnly = true)
    public WeekRange weekOf(String enterCd, LocalDate date) {
        return enterBoundary(enterCd).weekOf(date);
    }

    /** 그 사원의 1주(근무유형 덮어쓰기 포함). 사원은 enterCd 법인 사원이어야 한다(호출하는 쪽이 확인). */
    @Transactional(readOnly = true)
    public WeekRange weekOf(String enterCd, long empId, LocalDate date) {
        return boundary(enterCd, empId).weekOf(date);
    }

    /** [from, to]에 걸친 그 사원의 주들(날짜순, 양 끝 주는 바깥으로 넓어질 수 있다). */
    @Transactional(readOnly = true)
    public List<WeekRange> weeksCovering(String enterCd, long empId, LocalDate from, LocalDate to) {
        return boundary(enterCd, empId).weeksCovering(from, to);
    }

    /** 그 사원의 경계 계산기. 같은 사원의 여러 날을 볼 때 한 번 만들어 쓴다. */
    @Transactional(readOnly = true)
    public WeekBoundary boundary(String enterCd, long empId) {
        Objects.requireNonNull(enterCd, "enterCd");
        Map<Long, Integer> startByPattern = new HashMap<>();
        List<WeekBoundary.Override> overrides = new ArrayList<>();
        for (EmpWorkPattern a : assignments.findByEnterCdAndEmpIdOrderByValidFromAsc(enterCd, empId)) {
            Integer dow = startByPattern.computeIfAbsent(a.getPatternId(), id -> patterns
                    .findByEnterCdAndPatternId(enterCd, id).map(WorkPattern::getWeekStartDow).orElse(0));
            if (dow != null && dow != 0) {
                overrides.add(new WeekBoundary.Override(a.getValidFrom(), a.getValidTo(), DayOfWeek.of(dow)));
            }
        }
        EnterStarts e = enterStarts(enterCd);
        return new WeekBoundary(e.base(), e.switches(), overrides);
    }

    private WeekBoundary enterBoundary(String enterCd) {
        Objects.requireNonNull(enterCd, "enterCd");
        EnterStarts e = enterStarts(enterCd);
        return WeekBoundary.ofEnter(e.base(), e.switches());
    }

    private record EnterStarts(DayOfWeek base, TreeMap<LocalDate, DayOfWeek> switches) {
    }

    /** 법인 이력 → 전환일. 적용시작일의 처리 방식이 '다음 새 주 시작일부터'면 그 뒤 첫 새 시작 요일이 전환일이다. */
    private EnterStarts enterStarts(String enterCd) {
        DayOfWeek base = DayOfWeek.of(settings.defaultOf(EnterSettingKey.WEEK_START_DAY));
        TreeMap<LocalDate, DayOfWeek> switches = new TreeMap<>();
        DayOfWeek current = base;
        for (EnterSettingService.SettingEntry en : settings.entries(enterCd, EnterSettingKey.WEEK_START_DAY)) {
            DayOfWeek next = DayOfWeek.of(en.value());
            if (next == current) {
                continue;
            }
            int mode = settings.value(enterCd, EnterSettingKey.WEEK_START_TRANSITION, en.effectiveFrom());
            LocalDate at = mode == TRANSITION_FROM_CHANGE_DATE ? en.effectiveFrom()
                    : en.effectiveFrom().with(TemporalAdjusters.nextOrSame(next));
            // 뒤 이력이 앞 이력의 전환일보다 먼저 적용되면 앞 전환은 없던 것으로 본다.
            switches.tailMap(at, true).clear();
            switches.put(at, next);
            current = next;
        }
        return new EnterStarts(base, switches);
    }
}
