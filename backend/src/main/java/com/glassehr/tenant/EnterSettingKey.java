package com.glassehr.tenant;

import java.util.Arrays;
import java.util.Optional;

/**
 * 법인별 회사 설정 키(#131, docs/tenant-design.md 7장). 모두 법정 수치가 아니라 회사 운영 설정이다.
 * 법인에 값이 없으면 {@link #property} 의 application.yml 값을 기본값으로 쓴다(새 법인의 기본값).
 * {@link #property} 가 null 인 키는 기본값이 없다: 법인 값이 없으면 {@link EnterSettingMissingException}(409).
 * 범위(min·max)는 입력 검증용 운영 한계이고 법령 기준이 아니다.
 * 화면은 {@link #group} 으로 묶는다: '규모'(상시근로자 수)와 '운영 설정'(알림 일수·경고 기준 등, #172).
 */
public enum EnterSettingKey {
    /**
     * 그 법인(사업)의 상시근로자 수(명). 규모별 법령 적용({@link com.glassehr.legalrate.LegalScope})이 legal_scope 의
     * 적용 최소 상시근로자 수와 이 값을 비교한다. 서버 전역 기본값을 두지 않는다(#171): 기존 법인은 V057 이 30명으로 채웠고,
     * 새 법인은 만들 때 입력해야 한다. 값이 없는 날짜의 규모별 판정은 409 로 막는다(기본값으로 판정하지 않음).
     */
    WORKPLACE_REGULAR_HEADCOUNT(null, "상시근로자 수", "명", 1, 1_000_000, "규모", 1, false),
    /** 근로계약 만료 알림 일수(#17). */
    CONTRACT_EXPIRY_ALERT_DAYS("glassehr.contract.expiry-alert-days", "근로계약 만료 알림", "일", 0, 3650),
    /** 기간제 사용기간 상한 알림 일수(#17). 상한 자체(기간제법 제4조)는 legal_rate. */
    CONTRACT_FIXED_TERM_LIMIT_ALERT_DAYS("glassehr.contract.fixed-term-limit-alert-days", "기간제 사용기간 상한 알림",
            "일", 0, 3650),
    /** 근로자대표 서면합의서 만료 예정 알림 일수(#27). */
    AGREEMENT_EXPIRY_ALERT_DAYS("glassehr.agreement.expiry-alert-days", "서면합의서 만료 예정 알림", "일", 0, 3650),
    /** 주 52시간 한도까지 남은 분이 이 값 이하면 '한도 근접'(#31). 한도 자체(제50조·제53조)는 legal_rate. */
    WEEKLY_HOURS_WARN_REMAIN_MINUTES("glassehr.attendance.weekly-hours-warn-remain-minutes", "주 52시간 근접 경고 기준",
            "분", 0, 10_080),
    /**
     * 취소 발령 사유 필수 여부(#142, 1 = 필수, 0 = 선택). 법령 요구가 아니라 감사 기록용 회사 설정이다(기본 1).
     * 원 발령의 사유 규칙(근로기준법 제23조 제1항·제27조)과는 따로 본다.
     */
    APPOINTMENT_CANCEL_REASON_REQUIRED("glassehr.appointment.cancel-reason-required",
            "취소 발령 사유 필수(1=필수, 0=선택)", "", 0, 1),
    /**
     * 근로자대표 서면합의서 첨부파일 최대 크기(MB, #172). 서버 상한 glassehr.agreement.max-file-bytes 는 그대로 두고
     * 법인 값은 그 이하만 받는다. 기본값 = 서버 상한(바이트 ÷ 1MB, 내림) = 이 법인 값의 최대값({@link #capByDefault}).
     */
    AGREEMENT_MAX_FILE_MB("glassehr.agreement.max-file-bytes", "서면합의서 첨부파일 최대 크기", "MB", 1, 1024, "운영 설정",
            1024L * 1024L, true),
    /**
     * 연장·야간·휴일근로 기본 보상 방식(#161, 0 = 가산수당, 1 = 보상휴가). 1 은 근로기준법 제57조에 따라
     * 근로자대표와의 보상휴가 서면합의가 적용시작일에 유효해야 저장된다({@link EnterSettingValidator}).
     */
    OVERTIME_COMP_DEFAULT_METHOD("glassehr.overtime.comp-default-method", "연장근로 기본 보상 방식(0=가산수당, 1=보상휴가)",
            "", 0, 1),
    /** 사원이 연장·휴일근로를 신청할 때 보상 방식을 고를 수 있는지(#161, 1 = 허용, 0 = 법인 기본 방식만). */
    OVERTIME_COMP_EMP_CHOICE("glassehr.overtime.comp-emp-choice", "사원 신청 시 보상 방식 선택(1=허용, 0=불가)", "", 0, 1),
    /** 보상휴가 사용기한(#161, 근로일부터 일수). 법정 수치가 아니라 회사가 정한다. 기한이 지난 미사용분은 수당 지급 대상. */
    COMP_LEAVE_VALID_DAYS("glassehr.overtime.comp-leave-valid-days", "보상휴가 사용기한", "일", 1, 3650),
    /**
     * 비밀번호 최소 길이(#255, 저장소 주인 결정 2026-12-07). 관리자는 8 이상으로만 올릴 수 있다(8 미만 저장 거부).
     * 상한 64 는 BCrypt 72바이트 한도 안에서 영문으로 채울 수 있는 운영 한계다. 규칙 검사는 {@link com.glassehr.auth.PasswordPolicy}.
     */
    PASSWORD_MIN_LENGTH("glassehr.auth.password-min-length", "비밀번호 최소 길이", "자", 8, 64),
    /**
     * 근로계약서 전자 교부 미확인 재알림 최대 횟수(#296, 3일 간격). 0 이면 재알림하지 않는다. 법정 수치가 아니라 운영 설정이다.
     */
    CONTRACT_EDELIVERY_REMIND_MAX("glassehr.contract.e-delivery-remind-max", "근로계약서 미확인 재알림 최대 횟수", "회",
            0, 30),
    /**
     * 연장·휴일근로 신청 시점(#372, 0 = 사전 신청만, 1 = 사후 신청도 허용). 회사 운영 설정이다(기본 0).
     * 사후 신청도 당사자 합의(근로기준법 제53조 제1항)의 증빙이며, 1주 한도 검사는 사전과 똑같이 승인 때 한다.
     */
    OVERTIME_REQUEST_TIMING("glassehr.overtime.request-timing", "신청 시점(0=사전만, 1=사후도 허용)", "", 0, 1,
            Groups.OVERTIME, 1, false),
    /** 사후 신청 기한(#372): 근무일로부터 이 일수 이내. 0 이면 근무일 당일만. 회사 운영 설정이다(기본 7). */
    OVERTIME_POST_DEADLINE_DAYS("glassehr.overtime.post-deadline-days", "사후 신청 기한(근무일로부터)", "일", 0, 31,
            Groups.OVERTIME, 1, false),
    /** 출퇴근 기록이 없는 날의 사후 신청(#372, 0 = 거부, 1 = 허용하되 결재 화면에 "기록 없음" 경고). 기본 0. */
    OVERTIME_POST_NO_RECORD("glassehr.overtime.post-no-record", "기록 없는 날 사후 신청(0=거부, 1=허용·경고)", "", 0, 1,
            Groups.OVERTIME, 1, false),
    /**
     * 사후 신청 결재선(#372, 0 = 사전 신청과 같은 결재선, 1 = 사후 신청용 결재선). 1 이면 공통 결재의 결재선 지정에서
     * 신청 유형 '연장·휴일근로(사후)'에 정한 결재선을 쓴다. 기본 0.
     */
    OVERTIME_POST_APPROVAL_LINE("glassehr.overtime.post-approval-line", "사후 신청 결재선(0=사전과 같음, 1=사후용 따로)",
            "", 0, 1, Groups.OVERTIME, 1, false),
    /**
     * 외부 근태 가져오기(#356)에서 같은 날 직접 찍은 웹·모바일 기록과 가져온 기록이 함께 있을 때. 회사가 정하는 운영 설정이다.
     * 0 = 가져온 기록 사용(직접 찍은 기록은 남기고 집계에서 뺌), 1 = 직접 찍은 기록 우선(가져온 행 건너뜀), 2 = 그 행을 오류로 막음.
     */
    ATTENDANCE_IMPORT_PUNCH_CONFLICT("glassehr.attendance.import-punch-conflict",
            "가져온 출퇴근과 직접 찍은 기록이 겹칠 때(0=가져온 기록 사용, 1=직접 찍은 기록 우선, 2=오류)", "", 0, 2),
    /*
     * 외부 근태 가져오기 2(#357). 회사가 정하는 운영 설정이다(법정 수치 아님).
     * 연장 승인: 0 = 승인 열이 Y 면 승인된 연장·휴일근로 신청으로 함께 등록, 1 = 가져오지 않음(Glass HR 에서 따로 승인),
     *            2 = 신청은 만들지 않고 가져온 날은 연장 미승인 표시를 하지 않음.
     * 간주: 0 = 그 날만 간주로 인정(근무정책 무관), 1 = Glass HR 근무정책(실적 방식)이 간주인 사원만 허용.
     * 연차 잔여: 0 = 연차·회사 휴가 원장에서 차감, 1 = 차감 없이 기록만.
     * 잔여 부족: 0 = 그 행 거부, 1 = 경고 후 확정 허용(담을 수 있는 만큼만 차감).
     */
    ATTENDANCE_IMPORT_OVERTIME_APPROVAL("glassehr.attendance.import-overtime-approval",
            "가져온 연장·휴일근로 승인(0=승인 열 Y면 승인된 신청으로 등록, 1=가져오지 않음, 2=가져온 날은 미승인 표시 안 함)", "",
            0, 2),
    ATTENDANCE_IMPORT_DEEMED("glassehr.attendance.import-deemed",
            "가져온 간주 날(0=그 날만 간주 인정, 1=근무정책이 간주인 사원만 허용)", "", 0, 1),
    ATTENDANCE_IMPORT_LEAVE_DEDUCT("glassehr.attendance.import-leave-deduct",
            "가져온 휴가의 잔여(0=잔여에서 차감, 1=차감 없이 기록만)", "", 0, 1),
    ATTENDANCE_IMPORT_LEAVE_SHORTAGE("glassehr.attendance.import-leave-shortage",
            "가져온 휴가의 잔여가 모자랄 때(0=그 행 거부, 1=경고 후 확정 허용)", "", 0, 1),
    /**
     * 타각 위치 지도 표시(#448, 0 = 끔(기본), 1 = 켬). 켜면 타각 위치 창에 OpenStreetMap 지도와 카카오맵·네이버 지도 열기
     * 버튼을 보이고, 위치정보 동의 문안에 지도 제공자 전달 문장을 더한다({@code MobileGpsService#consent}).
     * 끄면 좌표가 외부로 나가지 않는다(복사 버튼만). 법령 요구가 아니라 회사 설정이다(사용자 결정 2026-12-25).
     */
    ATTENDANCE_PUNCH_MAP("glassehr.attendance.punch-map", "타각 위치 지도 표시(1=켬, 0=끔)", "", 0, 1),
    /**
     * 1주의 시작 요일(#355, ISO 요일 1 = 월 … 7 = 일, 기본 1). 근로기준법 제2조 제1항 제7호는 1주를 "휴일을 포함한 7일"로만
     * 정하고 시작 요일은 정하지 않으므로 취업규칙에 따른 회사 설정이다. 근무유형에서 덮어쓸 수 있다(work_pattern.week_start_dow).
     * 계산: {@link com.glassehr.attendance.WeekStartService}.
     */
    WEEK_START_DAY("glassehr.attendance.week-start-day", "1주 시작 요일(1=월 … 7=일)", "", 1, 7),
    /**
     * 시작 요일을 바꾸는 주의 처리(#355, 0 = 바꾼 날짜부터 새 주를 시작하고 직전 주는 짧은 주, 1 = 바꾼 날짜 뒤 첫 새 시작
     * 요일부터 적용). {@link #WEEK_START_DAY} 를 바꿀 때 같은 적용시작일로 함께 저장한다. 기본 0.
     */
    WEEK_START_TRANSITION("glassehr.attendance.week-start-transition",
            "시작 요일 변경 주 처리(0=바꾼 날짜부터 새 주, 1=다음 새 주 시작일부터)", "", 0, 1),
    /*
     * 문서 종류별 법인 로고·직인 표시(#371, 1 = 표시, 0 = 표시 안 함). 법령 요구가 아니라 회사 설정이다.
     * 이미지 칸이 있는 문서 종류({@code DocKind#logoSetting}·{@code DocKind#sealSetting})마다 한 쌍을 둔다 — 새 문서 종류가
     * 이미지 칸을 쓰면 여기 키를 더하고 그 종류에 연결한다. 기본: 증명서는 로고·직인 켬, 인사기록카드는 로고만 켬.
     */
    DOC_LOGO_EMPLOYMENT_CERT("glassehr.document-image.logo-employment-cert", "재직증명서 로고 표시(1=표시, 0=안 함)", "",
            0, 1, "문서 로고·직인"),
    DOC_SEAL_EMPLOYMENT_CERT("glassehr.document-image.seal-employment-cert", "재직증명서 직인 표시(1=표시, 0=안 함)", "",
            0, 1, "문서 로고·직인"),
    DOC_LOGO_CAREER_CERT("glassehr.document-image.logo-career-cert", "경력증명서 로고 표시(1=표시, 0=안 함)", "",
            0, 1, "문서 로고·직인"),
    DOC_SEAL_CAREER_CERT("glassehr.document-image.seal-career-cert", "경력증명서 직인 표시(1=표시, 0=안 함)", "",
            0, 1, "문서 로고·직인"),
    DOC_LOGO_USE_CERT("glassehr.document-image.logo-use-cert", "사용증명서 로고 표시(1=표시, 0=안 함)", "",
            0, 1, "문서 로고·직인"),
    DOC_SEAL_USE_CERT("glassehr.document-image.seal-use-cert", "사용증명서 직인 표시(1=표시, 0=안 함)", "",
            0, 1, "문서 로고·직인"),
    DOC_LOGO_HR_CARD("glassehr.document-image.logo-hr-card", "인사기록카드 로고 표시(1=표시, 0=안 함)", "",
            0, 1, "문서 로고·직인"),
    DOC_SEAL_HR_CARD("glassehr.document-image.seal-hr-card", "인사기록카드 직인 표시(1=표시, 0=안 함)", "",
            0, 1, "문서 로고·직인"),
    /** 사원 셀프 발급 문서에도 직인을 넣는지(#371, 1 = 포함, 0 = 담당자 발급에만). 위 종류별 직인 표시가 켜진 문서에만 적용. */
    DOC_SEAL_SELF_ISSUE("glassehr.document-image.seal-self-issue", "셀프 발급에 직인 포함(1=포함, 0=담당자 발급에만)", "",
            0, 1, "문서 로고·직인"),
    /*
     * 화면 디자인 회사 기본값(#390). 사용자가 자기 값을 정하지 않았으면 이 값, 고정이면 모든 사용자에게 이 값을 쓴다
     * ({@code com.glassehr.display.DisplayPrefService}). 법령 요구가 아니라 회사 설정이다.
     */
    DESIGN_SCENE("glassehr.design.scene", "기본 배경 장면(0=노을, 1=새벽, 2=밤)", "", 0, 2, "화면 디자인"),
    DESIGN_NIGHT("glassehr.design.night", "기본 야간 모드(1=켬, 0=끔)", "", 0, 1, "화면 디자인"),
    /** 기본 강조색(#392). RGB 를 한 정수(0xRRGGBB)로 둔다. 회사 설정 화면은 색 고르기로 보여 준다. */
    DESIGN_ACCENT("glassehr.design.accent", "기본 강조색", "", 0, 0xFFFFFF, "화면 디자인"),
    DESIGN_GLASS("glassehr.design.glass", "기본 유리 진하기(0=투명, 1=보통, 2=진하게)", "", 0, 2, "화면 디자인"),
    DESIGN_FONT_SIZE("glassehr.design.font-size", "기본 글자 크기(0=보통, 1=크게)", "", 0, 1, "화면 디자인"),
    DESIGN_PERSONAL_ALLOWED("glassehr.design.personal-allowed", "개인 변경 허용(1=허용, 0=회사 디자인으로 고정)", "",
            0, 1, "화면 디자인"),
    /**
     * 개인 배경 사진 허용(#391). 1=허용(기본), 0=장면 선택만 허용. 개인 변경 허용이 0(회사 디자인 고정)이면 이 값과 관계없이
     * 회사 배경을 쓴다({@code com.glassehr.display.BackgroundPhotoService}). 법령 요구가 아니라 회사 설정이다.
     */
    DESIGN_PHOTO_ALLOWED("glassehr.design.photo-allowed", "개인 배경 사진 허용(1=허용, 0=장면 선택만 허용)", "", 0, 1,
            "화면 디자인"),
    /**
     * 입사 시 로그인 계정 자동 만들기(#445, 1 = 켬(기본), 0 = 끔). 입사 발령 확정·인사정보 신규 등록 때 만든다
     * ({@code com.glassehr.auth.AccountAutoService}). 법령 요구가 아니라 회사 설정이다.
     */
    HR_ACCOUNT_AUTO_CREATE("glassehr.hr-account.auto-create", "입사 시 로그인 계정 자동 만들기(1=켬, 0=끔)", "", 0, 1,
            Groups.HR),
    /** 자동 계정 아이디 규칙(#445, 0 = 사번(기본), 1 = 회사 이메일 앞부분 — 회사 이메일이 없으면 사번). */
    HR_ACCOUNT_LOGIN_ID_RULE("glassehr.hr-account.login-id-rule", "자동 계정 아이디(0=사번, 1=회사 이메일 앞부분)", "", 0,
            1, Groups.HR),
    /** 퇴직 시 계정 처리(#445, 0 = 퇴직일 다음 날 사용 중지·세션 종료(기본), 1 = 관리자가 직접). */
    HR_ACCOUNT_RETIRE_ACTION("glassehr.hr-account.retire-action", "퇴직 시 계정(0=퇴직일 다음 날 사용 중지, 1=직접 처리)",
            "", 0, 1, Groups.HR),
    /**
     * 퇴직 발령일 기준(2026-12-26 저장소 주인 결정: 회사마다 달라 설정으로). 0 = 발령일이 퇴직일(마지막 근무일)이고 다음 날부터
     * 퇴직(기본), 1 = 발령일부터 퇴직이고 퇴직일은 발령일 전날. 퇴직 발령을 확정할 때의 값으로 근로자 명부 퇴직일을 정하고
     * ({@code AppointmentService#confirm}), 바꿔도 이미 확정된 발령의 퇴직일은 다시 계산하지 않는다.
     */
    HR_RETIRE_APPT_DATE_MODE("glassehr.appointment.retire-date-mode", "퇴직 발령일 기준(0=발령일이 퇴직일, 1=발령일부터 퇴직)",
            "", 0, 1, Groups.HR),
    /**
     * 통상임금 산정 월 기준시간(분, #417). 월급 통상임금 → 시간급 환산의 나눗수(근로기준법 시행령 제6조 제2항 제4호의
     * "월의 통상임금 산정 기준시간 수")로, 소정근로시간·유급 처리 시간에 따라 회사가 정한다. 근무유형에는 월 기준시간 칸이
     * 없어 법인 설정만 쓴다. 기본값을 두지 않는다: 값이 없으면 가산수당 항목은 0 대신 경고로 남긴다.
     */
    PAY_MONTHLY_STD_MINUTES(null, "통상임금 산정 월 기준시간", "분", 1, 44_640, "급여", 1, false),
    /** 중도 입·퇴사·무급 휴직 일할 방식(#417, 1 = 달력 일수, 설계 4.3 D5 추천안). 회사 운영 설정이다. */
    PAY_PRORATION_METHOD("glassehr.payroll.proration-method", "일할 방식(1=달력 일수)", "", 1, 1, "급여"),
    /**
     * 통상임금 산정 1일 소정근로시간(분, #426). 일급 통상임금 = 시간급 × 1일 소정근로시간(근로기준법 시행령 제6조 제2항
     * 제2호·제4호). 소정근로시간은 회사·근로계약이 정해 기본값을 두지 않는다(없으면 연차 미사용 수당을 경고로 남김).
     */
    PAY_DAILY_STD_MINUTES(null, "통상임금 산정 1일 소정근로시간", "분", 1, 1_440, "급여", 1, false),
    /**
     * 연차 미사용 수당의 1일 임금(#426). 근로기준법 제60조 제5항: 연차 유급휴가 기간은 취업규칙 등에서 정하는 통상임금 또는
     * 평균임금을 지급한다 — 회사가 정하므로 기본값을 두지 않는다. 1 = 통상임금, 2 = 평균임금(AverageWageService).
     */
    PAY_ANNUAL_LEAVE_DAILY_WAGE(null, "연차 미사용 수당 1일 임금(1=통상임금, 2=평균임금)", "", 1, 2, "급여", 1, false),
    /**
     * 고용보험 고용안정·직업능력개발 사업주 보험료율 구간(#418). 고용산재보험료징수법 시행령 제12조제1항제1호 가~라목은
     * 상시근로자 수와 우선지원대상기업 여부·국가/지자체 여부로 나뉘어 상시근로자 수만으로 정할 수 없다 — 회사가 고른다.
     * 1 = 150명 미만(LT150), 2 = 150명 이상 우선지원대상기업(PRIORITY_GE150), 3 = 150명 이상 1천명 미만(150_999),
     * 4 = 1천명 이상·국가/지자체(GE1000_PUBLIC). 기본값 없음: 없으면 고용보험을 경고로 남긴다.
     */
    PAY_EI_STABILITY_TIER(null, "고용안정·직업능력개발 보험료 구간(1=150명 미만, 2=150명 이상 우선지원대상, "
            + "3=150~999명, 4=1천명 이상·국가/지자체)", "", 1, 4, "급여", 1, false),
    /**
     * 급여대장 확정 전 점검(#420): 사원 지급 합계가 지난 정기 차수보다 이 비율(%)을 넘게 다르면 경고한다(막지 않음).
     * 법정 수치가 아닌 회사 운영 설정이다.
     */
    PAY_LEDGER_DIFF_PCT("glassehr.payroll.ledger-diff-pct", "급여대장 지난 정기 차수 대비 차이 경고 기준", "%", 1, 1_000,
            "급여"),
    /**
     * 4대보험 공제 방식(2026-12-27). 0 = 신고 기준 금액으로 계산(기본, 값이 없을 때도), 1 = 공단 고지 금액(4대보험 관리 › 고지 금액에
     * 올린 귀속월 금액)을 그대로 공제. 회사가 고른다.
     */
    PAY_INSURANCE_NOTICE_MODE(null, "4대보험 공제 방식(0=기준 금액으로 계산, 1=공단 고지 금액)", "", 0, 1, "급여", 1, false),
    /**
     * 보험별 근로자 공제 기준(2026-12-30 사용자 요청). 1 = 신고 기준 금액(기본, 값이 없을 때도), 2 = 그 달 과세 급여(요율 공제·과세총액
     * 방식). 2 면 지급액이 바뀌면 그 보험 공제액도 따라 바뀌고, 공단 고지와의 차이는 예수금 화면·연말/퇴직 정산으로 맞춘다.
     * 국민연금 기준소득월액 상·하한, 건강보험료 상·하한은 지금처럼 법령 기준값으로 적용한다. 공단 고지 금액 공제(위 설정)가 켜져 있으면 그쪽이 먼저다.
     * 법정 수치가 아닌 회사 운영 설정이다.
     */
    PAY_INS_BASIS_PENSION(null, "국민연금 공제 기준(1=신고 기준소득월액, 2=그 달 과세 급여)", "", 1, 2, "급여", 1, false),
    PAY_INS_BASIS_HEALTH(null, "건강보험·장기요양 공제 기준(1=신고 보수월액, 2=그 달 과세 급여)", "", 1, 2, "급여", 1, false),
    PAY_INS_BASIS_EMPLOYMENT(null, "고용보험 공제 기준(1=신고 보수, 신고 없으면 과세 급여, 2=그 달 과세 급여)", "", 1, 2, "급여", 1, false),
    /** 신청일의 법정 한도는 legal_rate로 제한한다. 회사 설정이 없으면 일괄 납부한다. */
    PAY_LEAVE_INSTALLMENTS(null, "복직 보험료 정산 희망 회차(1=일괄)", "회", 1, Integer.MAX_VALUE, "급여", 1, false),
    /**
     * 휴직 발령 시 4대보험 휴직 처리(#493). 1 = 자동 등록(기본, 값이 없을 때도), 2 = 제안만(담당자가 확인해 적용), 0 = 사용 안 함.
     * 회사 운영 설정이다.
     */
    PAY_INSURANCE_LEAVE_MODE(null, "휴직 발령 시 4대보험 휴직 처리(1=자동 등록, 2=제안만, 0=사용 안 함)", "", 0, 2, "급여", 1,
            false),
    /**
     * 외부 급여 결과 대조표의 허용 오차(원, #423). 외부 값과 우리 계산의 차이가 이 값 이하이면 '허용'으로 표시한다(숨기지 않음).
     * 법정 수치가 아닌 회사 운영 설정이다. 기본 0원.
     */
    PAY_EXT_RECON_TOLERANCE("glassehr.payroll.ext-recon-tolerance", "외부 급여 대조 허용 오차", "원", 0, 1_000_000, "급여"),
    PAY_ITEM_INCLUDE_FIRST(null, "급여항목 겹침(0=제외 우선, 1=포함·금액 우선)", "", 0, 1, "급여", 1, false),
    PAY_ITEM_CONDITION_FIRST(null, "급여항목 대상(0=사원 예외 우선, 1=조건 제외 우선)", "", 0, 1, "급여", 1, false);

    /**
     * 화면 묶음 이름(#372 연장·휴일근로 신청). enum 상수 인자에서 쓸 수 있도록 중첩 클래스에 둔다
     * (enum 자신의 static 필드는 상수보다 뒤에 선언돼 앞에서 참조할 수 없다).
     */
    static final class Groups {
        static final String OVERTIME = "연장·휴일근로 신청";
        static final String HR = "인사";

        private Groups() {
        }
    }

    final String property;
    final String label;
    final String unit;
    final int min;
    final int max;
    final String group;
    /** 서버 설정값을 이 값으로 나눠(내림) 기본값으로 쓴다(바이트 → MB). */
    final long propertyScale;
    /** true 면 서버 설정값(기본값)이 법인 값의 상한이다. */
    final boolean capByDefault;

    EnterSettingKey(String property, String label, String unit, int min, int max) {
        this(property, label, unit, min, max, "운영 설정", 1, false);
    }

    EnterSettingKey(String property, String label, String unit, int min, int max, String group) {
        this(property, label, unit, min, max, group, 1, false);
    }

    EnterSettingKey(String property, String label, String unit, int min, int max, String group, long propertyScale,
            boolean capByDefault) {
        this.property = property;
        this.label = label;
        this.unit = unit;
        this.min = min;
        this.max = max;
        this.group = group;
        this.propertyScale = propertyScale;
        this.capByDefault = capByDefault;
    }

    boolean inRange(long value) {
        return value >= min && value <= max;
    }

    static Optional<EnterSettingKey> parse(String name) {
        return Arrays.stream(values()).filter(k -> k.name().equals(name)).findFirst();
    }
}
