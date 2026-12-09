package com.glassehr.attendance;

import com.glassehr.attendance.AnnualLeaveFiscalYear.LeaveDays;
import com.glassehr.attendance.LeaveRequest.SplitReason;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;

/**
 * 법정 모성보호·가족돌봄 휴가 규칙(#36). 순수 함수이며 수치는 모두 호출하는 쪽이 legal_rate 에서 읽어 넘긴다
 * ({@link StatutoryLeaveLegalRates}). 정답: tests/legal-fixtures/maternity-leave.csv·spouse-maternity-leave.csv·
 * menstrual-leave.csv·family-care-leave-day.csv.
 */
public final class StatutoryLeaveRules {

    private StatutoryLeaveRules() {
    }

    // ------------------------------------------------------------------ 출산전후휴가

    /**
     * 출산전후휴가 기준값(실제 출산일, 출산 전이면 출산예정일 기준).
     *
     * @param prematureTotalDays 미숙아 총일수. 시행(2025-02-23) 전이라 미등록이면 null
     */
    public record MaternityRates(int totalDays, int postnatalMinDays, int multipleTotalDays,
            int multiplePostnatalMinDays, Integer prematureTotalDays) {
    }

    /**
     * @param splitGuaranteed 산전 분할 보장 의무. 분할을 신청하지 않았으면 null
     */
    public record MaternityResult(int totalDays, int postnatalMinDays, boolean postnatalSatisfied,
            Boolean splitGuaranteed) {
    }

    /**
     * 근로기준법 제74조 제1항: 출산 전과 출산 후를 통하여 90일(한 번에 둘 이상 자녀를 임신한 경우 120일,
     * 미숙아를 출산한 경우 100일)의 출산전후휴가를 주되, 출산 후 휴가기간이 45일(다태아 60일) 이상이 되어야 한다.
     * 제2항·시행령 제43조 제1항 제1호~제3호: 유산·사산 경험, 청구 당시 만 40세 이상, 유산·사산 위험 진단서 제출이면
     * 출산 전 어느 때라도 나누어 사용할 수 있게 해야 한다.
     *
     * @param plannedPostnatalDays 출산(예정)일 다음 날부터 이어지는 휴가 달력일 수
     * @param split                산전 분할 사유. 분할을 신청하지 않으면 null
     */
    public static MaternityResult maternity(MaternityRates r, boolean multipleBirth, boolean premature,
            SplitReason split, int plannedPostnatalDays) {
        int total;
        int postnatalMin;
        if (multipleBirth) {
            total = r.multipleTotalDays();
            postnatalMin = r.multiplePostnatalMinDays();
        } else {
            total = premature && r.prematureTotalDays() != null ? r.prematureTotalDays() : r.totalDays();
            postnatalMin = r.postnatalMinDays();
        }
        Boolean guaranteed = split == null ? null : split != SplitReason.NONE;
        return new MaternityResult(total, postnatalMin, plannedPostnatalDays >= postnatalMin, guaranteed);
    }

    /** 산후 일수: 출산(예정)일 다음 날부터 휴가 마지막 날까지의 달력일(fixture 설명, docs/legal-rate-seed-sources.md). */
    public static int postnatalDays(LocalDate birthOrDue, LocalDate leaveEnd) {
        return (int) Math.max(0, ChronoUnit.DAYS.between(birthOrDue, leaveEnd));
    }

    // ------------------------------------------------------------------ 배우자 출산휴가

    /**
     * 배우자 출산휴가 기준값(사용 시작일 기준. 법률 제20521호 부칙 제2조: 시행 당시 청구기한이 남았으면 개정 규정 적용).
     *
     * @param prenatalStartDays 출산 전 사용을 허용하는 출산예정일 전 일수. 시행(2026-09-18) 전이라 미등록이면 null
     */
    public record SpouseRates(int days, int claimDays, int splitCount, Integer prenatalStartDays) {
    }

    public enum SpouseCheck {
        OK,
        /** 출산일·출산예정일이 모두 없다 */
        NO_BIRTH_INFO,
        /** 출산 전 사용을 허용하는 기준이 없거나 출산예정일이 없다 */
        PRENATAL_NOT_ALLOWED,
        /** 출산예정일 전 허용 일수보다 이르다 */
        PRENATAL_TOO_EARLY,
        /** 예정일이 지난 산후 사용인데 실제 출산일이 없다 */
        ACTUAL_BIRTH_REQUIRED,
        /** 출산일부터 청구 기한이 지났다 */
        CLAIM_EXPIRED,
        /** 나누어 쓸 수 있는 횟수를 넘었다 */
        SPLIT_EXCEEDED,
        /** 휴가 일수를 넘었다 */
        DAYS_EXCEEDED
    }

    /**
     * 남녀고용평등법 제18조의2 제1항(휴가 일수, 일수는 소정근로일로 센다), 제3항(출산한 날부터 기한 안에 청구,
     * 2026-09-18부터 출산예정일 전 일수부터 사용 가능), 제4항(나누어 사용 횟수 = 구간 수 - 1).
     * 사용기한은 출산일 다음 날부터 달력일로 센다(고용노동부 해석, fixture).
     *
     * @param usedDays     같은 출산의 결재 중·승인 사용 일수
     * @param usedSegments 같은 출산의 결재 중·승인 사용 구간 수
     * @param requested    이번 신청의 소정근로일 수
     */
    public static SpouseCheck spouse(SpouseRates r, LocalDate dueDate, LocalDate birthDate, LocalDate start,
            LocalDate end, LeaveDays usedDays, int usedSegments, LeaveDays requested) {
        if (dueDate == null && birthDate == null) {
            return SpouseCheck.NO_BIRTH_INFO;
        }
        boolean prenatal = birthDate == null || start.isBefore(birthDate);
        if (prenatal) {
            if (dueDate == null || r.prenatalStartDays() == null) {
                return SpouseCheck.PRENATAL_NOT_ALLOWED;
            }
            if (ChronoUnit.DAYS.between(start, dueDate) > r.prenatalStartDays()) {
                return SpouseCheck.PRENATAL_TOO_EARLY;
            }
            if (end.isAfter(dueDate)) {
                return SpouseCheck.ACTUAL_BIRTH_REQUIRED;
            }
        }
        if (birthDate != null && ChronoUnit.DAYS.between(birthDate, end) > r.claimDays()) {
            return SpouseCheck.CLAIM_EXPIRED;
        }
        if (usedSegments + 1 > r.splitCount() + 1) {
            return SpouseCheck.SPLIT_EXCEEDED;
        }
        if (usedDays.plus(requested).minus(LeaveDays.of(r.days())).signum() > 0) {
            return SpouseCheck.DAYS_EXCEEDED;
        }
        return SpouseCheck.OK;
    }

    // ------------------------------------------------------------------ 생리휴가·가족돌봄휴가

    public enum Verdict {
        OK,
        /** 대상 근로자가 아니다(생리휴가: 여성) */
        NOT_ELIGIBLE,
        /** 기간(월·연) 한도를 넘었다 */
        LIMIT_EXCEEDED,
        /** 가족돌봄휴직과 합친 연간 한도를 넘었다 */
        COMBINED_LIMIT_EXCEEDED,
        /** 일 단위가 아니다(법정 부여 의무는 일 단위. 반일은 회사 약정이 있을 때만) */
        NOT_WHOLE_DAY
    }

    /**
     * 근로기준법 제73조: 사용자는 여성 근로자가 청구하면 월 1일의 생리휴가를 주어야 한다(일 단위 부여, 근기 68207-1204).
     *
     * @param usedInMonth 같은 달의 결재 중·승인 생리휴가 일수
     * @param requested   이번 신청 중 그 달 일수
     */
    public static Verdict menstrual(int daysPerMonth, boolean female, LeaveDays usedInMonth, LeaveDays requested) {
        if (!female) {
            return Verdict.NOT_ELIGIBLE;
        }
        if (usedInMonth.plus(requested).minus(LeaveDays.of(daysPerMonth)).signum() > 0) {
            return Verdict.LIMIT_EXCEEDED;
        }
        return requested.denominator() == 1 ? Verdict.OK : Verdict.NOT_WHOLE_DAY;
    }

    /**
     * 남녀고용평등법 제22조의2 제2항·제4항 제2호: 가족돌봄휴가는 연간 최장 10일, 일 단위로 사용하며 가족돌봄휴직 기간에
     * 포함된다. 제4항 제1호: 가족돌봄휴직은 연간 최장 90일. 연간은 1월 1일~12월 31일로 센다(고용노동부 기산일 해석, fixture).
     *
     * @param usedInYear      그해 결재 중·승인 가족돌봄휴가 일수
     * @param leaveOfAbsence  그해 가족돌봄휴직 일수(휴가 제외)
     */
    public static Verdict familyCare(int daysPerYear, int leaveOfAbsenceDaysPerYear, LeaveDays usedInYear,
            int leaveOfAbsence, LeaveDays requested) {
        LeaveDays after = usedInYear.plus(requested);
        if (after.minus(LeaveDays.of(daysPerYear)).signum() > 0) {
            return Verdict.LIMIT_EXCEEDED;
        }
        if (after.plus(LeaveDays.of(leaveOfAbsence)).minus(LeaveDays.of(leaveOfAbsenceDaysPerYear)).signum() > 0) {
            return Verdict.COMBINED_LIMIT_EXCEEDED;
        }
        return requested.denominator() == 1 ? Verdict.OK : Verdict.NOT_WHOLE_DAY;
    }
}
