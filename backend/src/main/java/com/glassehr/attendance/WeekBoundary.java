package com.glassehr.attendance;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.List;
import java.util.NavigableMap;
import java.util.Objects;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * 한 사원(또는 법인)의 1주 경계를 정하는 순수 계산(#355). 근로기준법 제2조 제1항 제7호는 1주를 "휴일을 포함한 7일"로만
 * 정하고 시작 요일은 정하지 않으므로, 시작 요일은 취업규칙에 따른 회사 설정이다.
 *
 * <ul>
 *   <li>법인 기준: {@code enterStarts} = 전환일 → 시작 요일. 전환일부터 새 주가 시작하고, 전환일 직전 주는 전환일 전날에서
 *       끝나는 짧은 주가 된다. 전환일은 설정의 적용시작일(바꾼 날짜부터) 또는 그 뒤 첫 새 시작 요일(다음 새 주부터)이다.</li>
 *   <li>근무유형 덮어쓰기: {@code overrides} = 근무유형 배정 구간 [from, toExclusive)의 시작 요일. 주 중간에 근무유형이
 *       바뀌면 그 주는 바뀌기 전 경계를 끝까지 쓰고, 다음 날부터 새 경계를 쓴다(새 경계의 첫 주는 짧을 수 있다).</li>
 * </ul>
 * 주는 항상 7일 이하이다.
 */
public final class WeekBoundary {

    /** 1주 구간(양 끝 포함). */
    public record WeekRange(LocalDate start, LocalDate end) {
        public WeekRange {
            Objects.requireNonNull(start, "start");
            Objects.requireNonNull(end, "end");
            if (end.isBefore(start) || end.isAfter(start.plusDays(6))) {
                throw new IllegalArgumentException("1주는 1~7일이어야 해요: " + start + "~" + end);
            }
        }

        public boolean contains(LocalDate d) {
            return !d.isBefore(start) && !d.isAfter(end);
        }

        /**
         * 7일 미만 주(시작 요일 전환·근무유형 변경으로 생김). 근로기준법 제2조 제1항 제7호의 "1주 = 7일"과 달라 제50조 제1항
         * 1주 기준시간·제53조 제1항 1주 연장 한도를 어떻게 적용할지 미확인이다
         * (tests/legal-fixtures/work-hours-week-start-transition-pending.csv 기대값 비어 있음). 확인 전에는 집계 저장·연장 승인을 막는다.
         */
        public boolean isShort() {
            return end.isBefore(start.plusDays(6));
        }
    }

    /** 짧은 주 안내 문구(집계·연장 승인 차단에 함께 쓴다). */
    public static String shortWeekMessage(WeekRange w) {
        return w.start() + " ~ " + w.end() + " 은 주 시작 요일 변경으로 생긴 7일 미만 주예요. 이 주의 1주 기준시간·연장 한도"
                + " 적용 기준이 아직 확인되지 않아 근무 집계와 연장근로 승인을 할 수 없어요. 관리자에게 문의해 주세요";
    }

    /** 근무유형 배정 구간의 시작 요일 덮어쓰기. toExclusive 가 null 이면 끝이 없다. */
    public record Override(LocalDate from, LocalDate toExclusive, DayOfWeek startDay) {
        public Override {
            Objects.requireNonNull(from, "from");
            Objects.requireNonNull(startDay, "startDay");
        }

        boolean covers(LocalDate d) {
            return !from.isAfter(d) && (toExclusive == null || d.isBefore(toExclusive));
        }
    }

    private final NavigableMap<LocalDate, DayOfWeek> enterStarts;
    private final List<Override> overrides;
    /** 그날의 시작 요일이 전날과 달라지는 날. */
    private final TreeSet<LocalDate> events = new TreeSet<>();

    /**
     * @param baseStartDay 이력이 없을 때(첫 전환일 전) 법인 시작 요일
     * @param enterSwitches 법인 전환일 → 시작 요일
     * @param overrides 근무유형 덮어쓰기 구간(겹치지 않음)
     */
    public WeekBoundary(DayOfWeek baseStartDay, NavigableMap<LocalDate, DayOfWeek> enterSwitches,
            List<Override> overrides) {
        Objects.requireNonNull(baseStartDay, "baseStartDay");
        this.enterStarts = new TreeMap<>(enterSwitches);
        this.enterStarts.put(LocalDate.MIN, baseStartDay);
        this.overrides = List.copyOf(overrides);
        TreeSet<LocalDate> candidates = new TreeSet<>(enterSwitches.keySet());
        for (Override o : this.overrides) {
            candidates.add(o.from());
            if (o.toExclusive() != null) {
                candidates.add(o.toExclusive());
            }
        }
        for (LocalDate c : candidates) {
            if (c.isAfter(LocalDate.MIN) && startDayOn(c) != startDayOn(c.minusDays(1))) {
                events.add(c);
            }
        }
    }

    /** 법인 기준만 있는 경계(근무유형 덮어쓰기 없음). */
    public static WeekBoundary ofEnter(DayOfWeek baseStartDay, NavigableMap<LocalDate, DayOfWeek> enterSwitches) {
        return new WeekBoundary(baseStartDay, enterSwitches, List.of());
    }

    /** 그날 적용되는 시작 요일(근무유형 덮어쓰기 → 법인 기준). */
    public DayOfWeek startDayOn(LocalDate d) {
        for (Override o : overrides) {
            if (o.covers(d)) {
                return o.startDay();
            }
        }
        return enterStarts.floorEntry(d).getValue();
    }

    /** 법인 설정 전환으로 생긴 변화(그날과 전날 모두 근무유형 덮어쓰기가 없음)면 그날부터 새 주. */
    private boolean isEnterSwitch(LocalDate c) {
        return enterStarts.containsKey(c) && !overridden(c) && !overridden(c.minusDays(1));
    }

    private boolean overridden(LocalDate d) {
        return overrides.stream().anyMatch(o -> o.covers(d));
    }

    /** {@code d}가 속한 1주. */
    public WeekRange weekOf(LocalDate d) {
        Objects.requireNonNull(d, "d");
        LocalDate last = events.floor(d);
        LocalDate switchDate = LocalDate.MIN;
        if (last != null) {
            if (isEnterSwitch(last)) {
                switchDate = last;
            } else {
                // 근무유형 변경: 바뀌기 전 경계의 그 주를 끝까지 쓴다.
                WeekRange before = weekOf(last.minusDays(1));
                if (!d.isAfter(before.end())) {
                    return before;
                }
                switchDate = before.end().plusDays(1);
            }
        }
        LocalDate natural = d.with(TemporalAdjusters.previousOrSame(startDayOn(d)));
        LocalDate start = natural.isBefore(switchDate) ? switchDate : natural;
        LocalDate end = natural.plusDays(6);
        // 주 안에서 법인 설정이 바뀌면(바꾼 날짜부터 새 주) 그 전날에서 끝나는 짧은 주.
        for (LocalDate e : events.subSet(d, false, end, true)) {
            if (isEnterSwitch(e)) {
                end = e.minusDays(1);
                break;
            }
        }
        return new WeekRange(start, end);
    }

    /** [from, to]에 걸친 주들(날짜순, 첫 주는 from 이전, 마지막 주는 to 이후로 넓어질 수 있다). */
    public List<WeekRange> weeksCovering(LocalDate from, LocalDate to) {
        if (to.isBefore(from)) {
            throw new IllegalArgumentException("기간이 거꾸로예요: " + from + "~" + to);
        }
        List<WeekRange> out = new ArrayList<>();
        for (LocalDate d = from; !d.isAfter(to); ) {
            WeekRange w = weekOf(d);
            out.add(w);
            d = w.end().plusDays(1);
        }
        return out;
    }
}
