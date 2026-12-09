package com.glassehr.legalrate;

/**
 * 인사·근태 모듈이 쓰는 legal_rate 항목코드(#7). 코드·단위만 두고 값은 두지 않는다.
 *
 * <p>DB 등록은 {@code db/oracle/V003__legal_rate_items_hr_attendance.sql}과
 * {@code V005__legal_rate_items_hr_attendance_ext.sql}(추가 18개, 합계 47개),
 * {@code V010__legal_rate_item_record_retention.sql}(근로자 명부 보존 기간 1개),
 * {@code V011__legal_rate_item_fixed_term_limit.sql}(기간제 사용기간 상한 1개),
 * {@code V015__legal_rate_items_work_pattern.sql}(근로시간 한도·휴게·주휴일 7개, 합계 56개),
 * {@code V018__legal_rate_item_public_holiday_paid.sql}(공휴일 유급휴일 적용 규모 1개, 합계 57개),
 * {@code V022__retirement_process.sql}(해고 예고 2개, 합계 59개),
 * {@code V026__family_leave_request.sql}(육아휴직·단축·가족돌봄 자격·분할 8개, 합계 67개),
 * {@code V028__legal_rate_items_flexible_work.sql}(탄력적·선택적 근로시간제 12개, 합계 79개),
 * {@code V042__legal_rate_items_statutory_leave.sql}(법정휴가 유급 일수·난임치료휴가 6개, 합계 85개),
 * {@code V060__regular_headcount_calc.sql}(상시근로자 수 산정 2개)이며, 이 enum과 목록·단위가 같아야 한다
 * (LegalRateItemRegistrationTest). 근거 조문은 legal_rate_item.legal_basis 에 있다.
 * 값은 {@link LegalRateService#getEffective(LegalRateItem, java.time.LocalDate)}로 적용일 기준 조회한다.
 */
public enum LegalRateItem {

    // 근로기준법 제53조 제1항: 1주 연장근로 한도
    WEEKLY_OVERTIME_LIMIT_HOURS(LegalRateUnit.HOURS),

    // 근로기준법 제56조: 연장·야간·휴일 근로 가산
    OVERTIME_PREMIUM_RATE(LegalRateUnit.PERCENT),
    HOLIDAY_PREMIUM_RATE(LegalRateUnit.PERCENT),
    HOLIDAY_EXCESS_PREMIUM_RATE(LegalRateUnit.PERCENT),
    HOLIDAY_PREMIUM_THRESHOLD_HOURS(LegalRateUnit.HOURS),
    NIGHT_PREMIUM_RATE(LegalRateUnit.PERCENT),
    NIGHT_WORK_START_HOUR(LegalRateUnit.HOUR_OF_DAY),
    NIGHT_WORK_END_HOUR(LegalRateUnit.HOUR_OF_DAY),

    // 근로기준법 제60조: 연차 유급휴가
    ANNUAL_LEAVE_BASE_DAYS(LegalRateUnit.DAYS),
    ANNUAL_LEAVE_ATTENDANCE_RATE(LegalRateUnit.PERCENT),
    ANNUAL_LEAVE_MONTHLY_DAYS(LegalRateUnit.DAYS),
    ANNUAL_LEAVE_INCREMENT_BASE_YEARS(LegalRateUnit.YEARS),
    ANNUAL_LEAVE_INCREMENT_CYCLE_YEARS(LegalRateUnit.YEARS),
    ANNUAL_LEAVE_INCREMENT_DAYS(LegalRateUnit.DAYS),
    ANNUAL_LEAVE_MAX_DAYS(LegalRateUnit.DAYS),

    // 근로기준법 제73조: 생리휴가
    MENSTRUAL_LEAVE_DAYS_PER_MONTH(LegalRateUnit.DAYS),

    // 근로기준법 제74조 제1항: 출산전후휴가
    MATERNITY_LEAVE_DAYS(LegalRateUnit.DAYS),
    MATERNITY_LEAVE_MULTIPLE_DAYS(LegalRateUnit.DAYS),
    MATERNITY_LEAVE_POSTNATAL_MIN_DAYS(LegalRateUnit.DAYS),
    MATERNITY_LEAVE_POSTNATAL_MIN_MULTIPLE_DAYS(LegalRateUnit.DAYS),
    // 근로기준법 제74조 제1항: 미숙아 출산 시 출산전후휴가 일수 (V005)
    MATERNITY_LEAVE_PREMATURE_DAYS(LegalRateUnit.DAYS),

    // 근로기준법 제74조 제3항, 같은 법 시행령 제43조: 유산·사산휴가 임신기간 구간별 일수 (V005)
    // TIER는 시행령 제43조 제3항의 호 번호. 해당 기준일에 유효한 구간의 다음 시작 전까지다.
    // 2025-02-23부터 제2호가 삭제되어 TIER2 값이 없다. 0으로 대체하거나 5개를 강제 조회하지 않는다.
    // 실제 임신기간별 휴가 계산은 별도 구현하며, 이 enum은 항목 조회만 제공한다.
    MISCARRIAGE_LEAVE_TIER1_FROM_WEEKS(LegalRateUnit.WEEKS),
    MISCARRIAGE_LEAVE_TIER1_DAYS(LegalRateUnit.DAYS),
    MISCARRIAGE_LEAVE_TIER2_FROM_WEEKS(LegalRateUnit.WEEKS),
    MISCARRIAGE_LEAVE_TIER2_DAYS(LegalRateUnit.DAYS),
    MISCARRIAGE_LEAVE_TIER3_FROM_WEEKS(LegalRateUnit.WEEKS),
    MISCARRIAGE_LEAVE_TIER3_DAYS(LegalRateUnit.DAYS),
    MISCARRIAGE_LEAVE_TIER4_FROM_WEEKS(LegalRateUnit.WEEKS),
    MISCARRIAGE_LEAVE_TIER4_DAYS(LegalRateUnit.DAYS),
    MISCARRIAGE_LEAVE_TIER5_FROM_WEEKS(LegalRateUnit.WEEKS),
    MISCARRIAGE_LEAVE_TIER5_DAYS(LegalRateUnit.DAYS),

    // 근로기준법 제74조 제7항: 임신기 근로시간 단축 (V005)
    PREGNANCY_REDUCED_HOURS_EARLY_WEEKS(LegalRateUnit.WEEKS),
    PREGNANCY_REDUCED_HOURS_LATE_FROM_WEEKS(LegalRateUnit.WEEKS),
    PREGNANCY_REDUCED_HOURS_PER_DAY(LegalRateUnit.HOURS),
    PREGNANCY_REDUCED_SHORT_DAY_THRESHOLD_HOURS(LegalRateUnit.HOURS),
    PREGNANCY_REDUCED_SHORT_DAY_TARGET_HOURS(LegalRateUnit.HOURS),

    // 남녀고용평등과 일ㆍ가정 양립 지원에 관한 법률 제18조의2: 배우자 출산휴가
    SPOUSE_MATERNITY_LEAVE_DAYS(LegalRateUnit.DAYS),
    SPOUSE_MATERNITY_LEAVE_CLAIM_DAYS(LegalRateUnit.DAYS),
    SPOUSE_MATERNITY_LEAVE_SPLIT_COUNT(LegalRateUnit.COUNT), // V005
    // 같은 조 제3항: 출산 전 사용 시작(출산예정일 전 일수) (V082, #36)
    SPOUSE_MATERNITY_LEAVE_PRENATAL_START_DAYS(LegalRateUnit.DAYS),

    // 같은 법 제19조: 육아휴직 (분할 사용은 제19조의4 제1항)
    PARENTAL_LEAVE_MAX_MONTHS(LegalRateUnit.MONTHS),
    PARENTAL_LEAVE_EXTENSION_MONTHS(LegalRateUnit.MONTHS),
    PARENTAL_LEAVE_SPLIT_COUNT(LegalRateUnit.COUNT), // V005

    // 같은 법 제19조의2: 육아기 근로시간 단축
    CHILDCARE_REDUCED_HOURS_MAX_MONTHS(LegalRateUnit.MONTHS),
    CHILDCARE_REDUCED_WEEKLY_HOURS_MIN(LegalRateUnit.HOURS),
    CHILDCARE_REDUCED_WEEKLY_HOURS_MAX(LegalRateUnit.HOURS),

    // 같은 법 제22조의2: 가족돌봄휴직·가족돌봄휴가
    FAMILY_CARE_LEAVE_OF_ABSENCE_DAYS_PER_YEAR(LegalRateUnit.DAYS),
    FAMILY_CARE_LEAVE_DAYS_PER_YEAR(LegalRateUnit.DAYS),

    // 근로기준법 제42조: 근로자 명부 등 계약 서류 보존 기간(퇴직일부터) (V010, #14)
    EMPLOYEE_RECORD_RETENTION_YEARS(LegalRateUnit.YEARS),

    // 기간제 및 단시간근로자 보호 등에 관한 법률 제4조 제1항: 기간제근로자 사용기간(계속근로 총기간) 상한 (V011, #17)
    FIXED_TERM_MAX_USE_YEARS(LegalRateUnit.YEARS),

    // 근로기준법 제50조: 1주·1일 근로시간 한도 (V015, #25)
    WEEKLY_STANDARD_WORK_HOURS(LegalRateUnit.HOURS),
    DAILY_STANDARD_WORK_HOURS(LegalRateUnit.HOURS),

    // 근로기준법 제54조 제1항: 근로시간 구간별 최소 휴게시간 (V015, #25)
    BREAK_SHORT_THRESHOLD_HOURS(LegalRateUnit.HOURS),
    BREAK_SHORT_MIN_MINUTES(LegalRateUnit.MINUTES),
    BREAK_LONG_THRESHOLD_HOURS(LegalRateUnit.HOURS),
    BREAK_LONG_MIN_MINUTES(LegalRateUnit.MINUTES),

    // 근로기준법 제55조 제1항: 1주 유급휴일(주휴일) 최소 횟수 (V015, #25)
    WEEKLY_PAID_HOLIDAY_MIN_COUNT(LegalRateUnit.COUNT),

    // 근로기준법 제55조 제2항·부칙: 관공서 공휴일 유급휴일이 적용되는 상시근로자 수 하한(명, 시행일별) (V018, #26)
    PUBLIC_HOLIDAY_PAID_MIN_HEADCOUNT(LegalRateUnit.COUNT),

    // 근로기준법 제26조: 해고 예고 기간(일), 단서 제1호 적용 제외 계속근로기간(개월 미만) (V022, #18)
    DISMISSAL_NOTICE_DAYS(LegalRateUnit.DAYS),
    DISMISSAL_NOTICE_EXEMPT_SERVICE_MONTHS(LegalRateUnit.MONTHS),

    // 남녀고용평등과 일ㆍ가정 양립 지원에 관한 법률 제19조 제1항·제19조의2 제1항·제19조의2 제4항·제19조의4 제2항·
    // 제22조의2 제1항 단서·제4항 제1호, 시행령 제10조·제15조의2·제16조의3: 신청 자격·분할 기준 (V026, #37)
    PARENTAL_LEAVE_CHILD_MAX_AGE(LegalRateUnit.YEARS),
    PARENTAL_LEAVE_MIN_SERVICE_MONTHS(LegalRateUnit.MONTHS),
    CHILDCARE_REDUCED_CHILD_MAX_AGE(LegalRateUnit.YEARS),
    CHILDCARE_REDUCED_MIN_SERVICE_MONTHS(LegalRateUnit.MONTHS),
    CHILDCARE_REDUCED_UNUSED_LEAVE_MULTIPLIER(LegalRateUnit.COUNT),
    CHILDCARE_REDUCED_MIN_UNIT_MONTHS(LegalRateUnit.MONTHS),
    FAMILY_CARE_LEAVE_MIN_SERVICE_MONTHS(LegalRateUnit.MONTHS),
    FAMILY_CARE_LEAVE_MIN_UNIT_DAYS(LegalRateUnit.DAYS),

    // 근로기준법 제51조 제1항·제2항, 제51조의2 제1항·제2항 제1호: 탄력적 근로시간제 단위기간·상한·휴식 (V028, #38)
    FLEX_SHORT_UNIT_PERIOD_MAX_WEEKS(LegalRateUnit.WEEKS),
    FLEX_SHORT_WEEK_MAX_HOURS(LegalRateUnit.HOURS),
    FLEX_WRITTEN_UNIT_PERIOD_MAX_MONTHS(LegalRateUnit.MONTHS),
    FLEX_WRITTEN_WEEK_MAX_HOURS(LegalRateUnit.HOURS),
    FLEX_WRITTEN_DAY_MAX_HOURS(LegalRateUnit.HOURS),
    FLEX_LONG_UNIT_PERIOD_MAX_MONTHS(LegalRateUnit.MONTHS),
    FLEX_LONG_WEEK_MAX_HOURS(LegalRateUnit.HOURS),
    FLEX_LONG_DAY_MAX_HOURS(LegalRateUnit.HOURS),
    FLEX_LONG_DAILY_REST_MIN_HOURS(LegalRateUnit.HOURS),

    // 근로기준법 제52조 제1항·제2항 제1호: 선택적 근로시간제 정산기간 한도·휴식 (V028, #38)
    SELECTIVE_SETTLEMENT_MAX_MONTHS(LegalRateUnit.MONTHS),
    SELECTIVE_SETTLEMENT_RND_MAX_MONTHS(LegalRateUnit.MONTHS),
    SELECTIVE_RND_DAILY_REST_MIN_HOURS(LegalRateUnit.HOURS),

    // 법정휴가 유급 일수(근로기준법 제74조, 남녀고용평등법 제18조의2·제22조의2)와
    // 난임치료휴가(남녀고용평등법 제18조의3) 일수 (V042, #143)
    MATERNITY_LEAVE_PAID_DAYS(LegalRateUnit.DAYS),
    MATERNITY_LEAVE_MULTIPLE_PAID_DAYS(LegalRateUnit.DAYS),
    SPOUSE_MATERNITY_LEAVE_PAID_DAYS(LegalRateUnit.DAYS),
    FAMILY_CARE_LEAVE_PAID_DAYS(LegalRateUnit.DAYS),
    INFERTILITY_TREATMENT_LEAVE_DAYS_PER_YEAR(LegalRateUnit.DAYS),
    INFERTILITY_TREATMENT_LEAVE_PAID_DAYS(LegalRateUnit.DAYS),

    // 근로기준법 제18조 제3항: 초단시간근로자 기준(4주 평균 1주 소정근로시간 미만이면 제55조·제60조 미적용)과
    // 평균을 내는 주 수 (V044, #158)
    SHORT_TIME_WORKER_WEEKLY_HOURS_THRESHOLD(LegalRateUnit.HOURS),
    SHORT_TIME_WORKER_AVERAGE_WEEKS(LegalRateUnit.WEEKS),

    // 근로기준법 제11조 제3항, 시행령 제7조의2 제1항·제2항: 상시근로자 수 산정 기간과 미달 일수 비율 (V060, #173)
    REGULAR_HEADCOUNT_CALC_PERIOD_MONTHS(LegalRateUnit.MONTHS),
    REGULAR_HEADCOUNT_UNDER_DAYS_RATIO(LegalRateUnit.RATIO),

    // 근로기준법 제61조 제1항(제60조 제1항·제2항·제4항 휴가): 1차 촉구 기준 개월·통지 가능 일수, 근로자 회신 일수,
    // 2차 지정 통보 기준 개월 (V081, #35)
    ANNUAL_LEAVE_PROMO_1ST_BEFORE_MONTHS(LegalRateUnit.MONTHS),
    ANNUAL_LEAVE_PROMO_1ST_WINDOW_DAYS(LegalRateUnit.DAYS),
    ANNUAL_LEAVE_PROMO_EMPLOYEE_REPLY_DAYS(LegalRateUnit.DAYS),
    ANNUAL_LEAVE_PROMO_2ND_BEFORE_MONTHS(LegalRateUnit.MONTHS),
    // 근로기준법 제61조 제2항(1년 미만 근로자의 제60조 제2항 휴가, 법률 제17185호 부칙 제2조: 2020-03-31 이후 발생분)
    // 본문·각 호 단서(촉구 후 발생한 휴가) (V081, #35)
    ANNUAL_LEAVE_PROMO_U1Y_1ST_BEFORE_MONTHS(LegalRateUnit.MONTHS),
    ANNUAL_LEAVE_PROMO_U1Y_1ST_LATE_BEFORE_MONTHS(LegalRateUnit.MONTHS),
    ANNUAL_LEAVE_PROMO_U1Y_1ST_LATE_WINDOW_DAYS(LegalRateUnit.DAYS),
    ANNUAL_LEAVE_PROMO_U1Y_2ND_BEFORE_MONTHS(LegalRateUnit.MONTHS),
    ANNUAL_LEAVE_PROMO_U1Y_2ND_LATE_BEFORE_DAYS(LegalRateUnit.DAYS);

    private final String unit;

    LegalRateItem(String unit) {
        this.unit = unit;
    }

    /** legal_rate.item_code 값. */
    public String code() {
        return name();
    }

    /** 이 항목 값 행이 가져야 하는 단위({@link LegalRateUnit}). */
    public String unit() {
        return unit;
    }
}
