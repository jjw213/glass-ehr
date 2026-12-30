package com.glassehr.ops;

import java.time.LocalDate;
import java.util.List;

/**
 * 데모 데이터 내용(시연·시험용, {@link DemoDataService}). 사람 이름은 흔한 한국 이름을 조합한 가상 인물이고 주소·계좌번호·
 * 학교·자격·은행 이름도 모두 지어낸 값이다(실존 인물·기관 아님). 주민등록번호 같은 고유식별정보는 넣지 않는다.
 * 금액은 시연용 값이며 법정 수치가 아니다(최저임금·보험 상하한 등은 계산할 때 legal_rate 로 검사된다).
 */
public final class DemoDataSet {

    private DemoDataSet() {
    }

    /** 부서. parent 는 상위 부서 code(없으면 최상위). */
    record Dept(String code, String name, String parent, int sort) {
    }

    /**
     * 발령 이력 한 건. kind: PROMOTION(직급)·TRANSFER(전보)·TITLE(직책)·LEAVE(휴직)·RETIRE(퇴직).
     * value: 직급·부서 code·직책 code·휴직 유형·퇴직 사유. until: 휴직 종료 예정일.
     */
    public record Event(String kind, LocalDate date, String value, String reason, LocalDate until) {
    }

    /**
     * 사원. 입사 때 부서·직급·직책(hireTitle 은 비면 직책 없음)과 그 뒤 발령 이력. empType: REGULAR·FIXED_TERM·PART_TIME.
     * annual: 연봉(원, 0 이면 시급 hourly 사용). family/child: 공제대상 가족 수·자녀 수(본인 포함 가족 수).
     */
    public record Emp(String name, String gender, LocalDate birth, String job, String family, String empType, int weeklyMin,
            LocalDate hire, String dept, String hireGrade, String hireTitle, List<Event> events, long annual, long hourly,
            int familyCount, int childCount, String login, String role) {
        public int index() {
            return EMPS.indexOf(this);
        }

        public String bankCode() {
            return BANKS.get(index() % BANKS.size())[0];
        }
    }

    record Family(String relation, String name, LocalDate birth, boolean live, boolean support) {
    }

    static LocalDate d(String s) {
        return LocalDate.parse(s);
    }

    static Event promo(String date, String grade) {
        return new Event("PROMOTION", d(date), grade, "정기 승진", null);
    }

    static Event move(String date, String dept, String reason) {
        return new Event("TRANSFER", d(date), dept, reason, null);
    }

    static Event title(String date, String title) {
        return new Event("TITLE", d(date), title, "조직 운영", null);
    }

    static final List<Dept> DEPTS = List.of(
            new Dept("CEO_OFFICE", "대표이사실", null, 10),
            new Dept("MGMT", "경영지원본부", null, 20),
            new Dept("HR", "인사팀", "MGMT", 21),
            new Dept("FIN", "재무회계팀", "MGMT", 22),
            new Dept("DEV", "개발본부", null, 30),
            new Dept("PLATFORM", "플랫폼개발팀", "DEV", 31),
            new Dept("SERVICE", "서비스개발팀", "DEV", 32),
            new Dept("QA", "품질관리팀", "DEV", 33),
            new Dept("SALES", "영업본부", null, 40),
            new Dept("DOMESTIC", "국내영업팀", "SALES", 41),
            new Dept("MARKETING", "마케팅팀", "SALES", 42));

    /** 부서장(조직도 표시). 부서 code → 사원 이름. */
    static final List<String[]> HEADS = List.of(
            new String[] {"CEO_OFFICE", "김도현"}, new String[] {"MGMT", "이서연"}, new String[] {"HR", "박지훈"},
            new String[] {"FIN", "정수빈"}, new String[] {"DEV", "최민준"}, new String[] {"PLATFORM", "강하준"},
            new String[] {"SERVICE", "윤서준"}, new String[] {"QA", "한지민"}, new String[] {"SALES", "오태윤"},
            new String[] {"DOMESTIC", "서지호"}, new String[] {"MARKETING", "임하은"});

    private static final List<Event> NONE = List.of();

    static final List<Emp> EMPS = List.of(
            new Emp("김도현", "M", d("1972-04-18"), "회사 경영 총괄", "MANAGEMENT", "REGULAR", 2400, d("2015-03-02"),
                    "CEO_OFFICE", "DIRECTOR", "CEO", NONE, 120_000_000L, 0, 3, 1, null, null),
            new Emp("이서연", "F", d("1978-09-03"), "경영지원 총괄", "MANAGEMENT", "REGULAR", 2400, d("2015-03-02"),
                    "MGMT", "GENERAL_MANAGER", "TEAM_LEADER",
                    List.of(promo("2019-01-01", "DIRECTOR"), title("2019-01-01", "DIVISION_HEAD")),
                    96_000_000L, 0, 4, 2, null, null),
            new Emp("박지훈", "M", d("1983-11-27"), "인사·노무 운영", "MANAGEMENT", "REGULAR", 2400, d("2016-07-01"),
                    "HR", "MANAGER", "MEMBER",
                    List.of(promo("2020-01-01", "DEPUTY_GENERAL_MANAGER"), title("2020-01-01", "TEAM_LEADER")),
                    78_000_000L, 0, 3, 1, "hr", "HR"),
            new Emp("송유진", "F", d("1991-02-14"), "채용·교육", "MANAGEMENT", "REGULAR", 2400, d("2019-03-04"),
                    "HR", "STAFF", "MEMBER", List.of(promo("2022-01-01", "SENIOR_STAFF"), promo("2025-01-01", "ASSISTANT_MANAGER")),
                    52_000_000L, 0, 1, 0, null, null),
            new Emp("정수빈", "F", d("1985-06-09"), "재무·회계 총괄", "MANAGEMENT", "REGULAR", 2400, d("2017-02-01"),
                    "FIN", "MANAGER", "MEMBER",
                    List.of(promo("2021-01-01", "DEPUTY_GENERAL_MANAGER"), title("2021-01-01", "TEAM_LEADER")),
                    74_000_000L, 0, 2, 1, null, null),
            new Emp("조민재", "M", d("1993-08-21"), "급여·4대보험", "MANAGEMENT", "REGULAR", 2400, d("2020-09-01"),
                    "FIN", "STAFF", "MEMBER", List.of(promo("2023-01-01", "SENIOR_STAFF")),
                    46_000_000L, 0, 1, 0, "payroll", "PAYROLL"),
            new Emp("최민준", "M", d("1980-12-02"), "개발 총괄", "ENGINEERING", "REGULAR", 2400, d("2015-08-03"),
                    "DEV", "MANAGER", "TEAM_LEADER",
                    List.of(promo("2018-01-01", "GENERAL_MANAGER"), promo("2022-01-01", "DIRECTOR"),
                            title("2022-01-01", "DIVISION_HEAD")),
                    105_000_000L, 0, 4, 2, null, null),
            new Emp("강하준", "M", d("1986-05-30"), "플랫폼 아키텍처", "ENGINEERING", "REGULAR", 2400, d("2017-05-02"),
                    "SERVICE", "ASSISTANT_MANAGER", "MEMBER",
                    List.of(promo("2019-01-01", "MANAGER"), move("2021-03-01", "PLATFORM", "플랫폼 조직 신설"),
                            title("2021-03-01", "TEAM_LEADER"), promo("2024-01-01", "DEPUTY_GENERAL_MANAGER")),
                    82_000_000L, 0, 3, 1, "head", null),
            new Emp("노은서", "F", d("1990-10-11"), "백엔드 개발", "ENGINEERING", "REGULAR", 2400, d("2018-04-02"),
                    "PLATFORM", "SENIOR_STAFF", "MEMBER", List.of(promo("2021-01-01", "ASSISTANT_MANAGER"), promo("2025-01-01", "MANAGER")),
                    64_000_000L, 0, 2, 0, null, null),
            new Emp("백승우", "M", d("1994-03-08"), "인프라 운영", "ENGINEERING", "REGULAR", 2400, d("2021-01-04"),
                    "PLATFORM", "STAFF", "MEMBER", List.of(promo("2024-01-01", "SENIOR_STAFF")),
                    50_000_000L, 0, 1, 0, null, null),
            new Emp("문가은", "F", d("1997-07-25"), "백엔드 개발", "ENGINEERING", "REGULAR", 2400, d("2024-07-01"),
                    "PLATFORM", "STAFF", "MEMBER", NONE, 42_000_000L, 0, 1, 0, null, null),
            new Emp("윤서준", "M", d("1987-01-19"), "서비스 개발 리드", "ENGINEERING", "REGULAR", 2400, d("2016-11-01"),
                    "SERVICE", "ASSISTANT_MANAGER", "MEMBER",
                    List.of(promo("2019-01-01", "MANAGER"), title("2021-03-01", "TEAM_LEADER")),
                    76_000_000L, 0, 3, 1, null, null),
            new Emp("장예린", "F", d("1992-12-30"), "프론트엔드 개발", "ENGINEERING", "REGULAR", 2400, d("2019-08-01"),
                    "SERVICE", "STAFF", "MEMBER",
                    List.of(promo("2022-01-01", "SENIOR_STAFF"), promo("2025-01-01", "ASSISTANT_MANAGER"),
                            new Event("LEAVE", d("2026-10-01"), "PARENTAL_LEAVE", "육아휴직(자녀 양육)", d("2027-09-30"))),
                    55_000_000L, 0, 2, 1, null, null),
            new Emp("권도윤", "M", d("1995-04-04"), "모바일 앱 개발", "ENGINEERING", "REGULAR", 2400, d("2022-03-02"),
                    "SERVICE", "STAFF", "MEMBER", List.of(promo("2025-01-01", "SENIOR_STAFF")),
                    48_000_000L, 0, 1, 0, "emp", null),
            new Emp("황지우", "F", d("1999-09-17"), "프론트엔드 개발", "ENGINEERING", "REGULAR", 2400, d("2025-03-04"),
                    "SERVICE", "STAFF", "MEMBER", NONE, 40_000_000L, 0, 1, 0, null, null),
            new Emp("한지민", "F", d("1988-08-08"), "품질 관리", "ENGINEERING", "REGULAR", 2400, d("2018-01-02"),
                    "QA", "ASSISTANT_MANAGER", "MEMBER", List.of(promo("2021-01-01", "MANAGER"), title("2022-07-01", "TEAM_LEADER")),
                    66_000_000L, 0, 2, 0, null, null),
            new Emp("배준혁", "M", d("1996-06-12"), "테스트 자동화", "ENGINEERING", "FIXED_TERM", 2400, d("2026-03-03"),
                    "QA", "STAFF", "MEMBER", NONE, 38_000_000L, 0, 1, 0, null, null),
            new Emp("오태윤", "M", d("1979-03-22"), "영업 총괄", "SALES", "REGULAR", 2400, d("2015-10-01"),
                    "SALES", "GENERAL_MANAGER", "TEAM_LEADER",
                    List.of(promo("2020-01-01", "DIRECTOR"), title("2020-01-01", "DIVISION_HEAD")),
                    92_000_000L, 0, 4, 2, null, null),
            new Emp("서지호", "M", d("1984-07-07"), "법인 영업", "SALES", "REGULAR", 2400, d("2017-09-01"),
                    "DOMESTIC", "ASSISTANT_MANAGER", "MEMBER",
                    List.of(promo("2020-01-01", "MANAGER"), title("2022-01-01", "TEAM_LEADER")),
                    70_000_000L, 0, 3, 1, null, null),
            new Emp("안수아", "F", d("1993-05-15"), "영업 관리", "SALES", "REGULAR", 2400, d("2020-02-03"),
                    "DOMESTIC", "STAFF", "MEMBER", List.of(promo("2023-01-01", "SENIOR_STAFF")),
                    47_000_000L, 0, 1, 0, null, null),
            new Emp("류건우", "M", d("1990-11-03"), "법인 영업", "SALES", "REGULAR", 2400, d("2019-06-03"),
                    "MARKETING", "STAFF", "MEMBER",
                    List.of(move("2021-07-01", "DOMESTIC", "영업 인력 보강"), promo("2022-01-01", "SENIOR_STAFF"),
                            promo("2025-01-01", "ASSISTANT_MANAGER")),
                    56_000_000L, 0, 3, 1, null, null),
            new Emp("임하은", "F", d("1989-02-26"), "마케팅 총괄", "SALES", "REGULAR", 2400, d("2018-09-03"),
                    "MARKETING", "ASSISTANT_MANAGER", "MEMBER",
                    List.of(promo("2021-01-01", "MANAGER"), title("2021-07-01", "TEAM_LEADER")),
                    68_000_000L, 0, 2, 1, null, null),
            new Emp("신채원", "F", d("1998-01-09"), "콘텐츠 마케팅", "SALES", "REGULAR", 2400, d("2023-07-03"),
                    "MARKETING", "STAFF", "MEMBER", NONE, 41_000_000L, 0, 1, 0, null, null),
            new Emp("고은지", "F", d("2000-04-21"), "고객 응대 지원", "SALES", "PART_TIME", 1200, d("2025-09-01"),
                    "MARKETING", "STAFF", null, NONE, 0, 11_500L, 1, 0, null, null),
            new Emp("홍성민", "M", d("1991-09-09"), "법인 영업", "SALES", "REGULAR", 2400, d("2019-01-02"),
                    "DOMESTIC", "STAFF", "MEMBER",
                    List.of(promo("2022-01-01", "SENIOR_STAFF"),
                            new Event("RETIRE", d("2025-06-30"), "VOLUNTARY", "개인 사정으로 퇴사", null)),
                    50_000_000L, 0, 1, 0, null, null),
            new Emp("남궁현", "M", d("1997-12-01"), "데이터 분석", "ENGINEERING", "REGULAR", 2400, d("2026-11-02"),
                    "PLATFORM", "STAFF", "MEMBER", NONE, 43_000_000L, 0, 1, 0, null, null));

    /** 가족(사원 이름 → 가족). 공제대상 가족 수와 맞게 둔다. */
    static List<Family> family(Emp e) {
        String surname = e.name().substring(0, 1);
        int age = 2026 - e.birth().getYear();
        if (e.familyCount() <= 1) {
            return age >= 50 ? List.of(new Family("MOTHER", "정순자", e.birth().minusYears(28), false, false)) : List.of();
        }
        boolean male = "M".equals(e.gender());
        String spouse = male ? "이미경" : "김정훈";
        if (surname.equals(male ? "이" : "김")) {
            spouse = male ? "박미경" : "최정훈";
        }
        java.util.ArrayList<Family> out = new java.util.ArrayList<>();
        // 공제대상 가족 수 = 본인 + 배우자(자녀 수로 다 차지 않으면) + 자녀 + 부모
        boolean married = e.familyCount() - 1 > e.childCount();
        if (married) {
            out.add(new Family("SPOUSE", spouse, e.birth().plusYears(male ? 2 : -2), true, true));
        }
        String[] kids = {surname + "서윤", surname + "하준", surname + "지아"};
        for (int i = 0; i < e.childCount(); i++) {
            out.add(new Family("CHILD", kids[i], e.birth().plusYears(31 + i * 3).withDayOfYear(100 + i * 40), true, true));
        }
        for (int i = 1 + (married ? 1 : 0) + e.childCount(); i < e.familyCount(); i++) {
            out.add(new Family(i % 2 == 0 ? "FATHER" : "MOTHER", i % 2 == 0 ? surname + "영수" : "박영희",
                    e.birth().minusYears(29 + i), false, true));
        }
        return out;
    }

    /** 학력 [학교 종류, 학교 이름, 전공, 입학, 졸업]. 학교 이름은 가상. */
    static List<String[]> education(Emp e) {
        int y = e.birth().getYear();
        String major = switch (e.family()) {
            case "ENGINEERING" -> "컴퓨터공학";
            case "SALES" -> "경영학";
            default -> "경영학";
        };
        String[] universities = {"한빛대학교", "새솔대학교", "가람대학교", "누리대학교", "다온대학교"};
        String uni = universities[Math.abs(e.name().hashCode()) % universities.length];
        java.util.ArrayList<String[]> out = new java.util.ArrayList<>();
        out.add(new String[] {"HIGH", "푸른고등학교", "", (y + 16) + "-03", (y + 19) + "-02"});
        if (!"PART_TIME".equals(e.empType())) {
            out.add(new String[] {"UNIVERSITY", uni, major, (y + 19) + "-03", (y + 25) + "-02"});
        }
        if (y < 1985 && "ENGINEERING".equals(e.family())) {
            out.add(new String[] {"GRADUATE_SCHOOL", uni + " 대학원", "소프트웨어공학", (y + 25) + "-03", (y + 27) + "-02"});
        }
        return out;
    }

    /** 자격 [자격 종류, 자격 이름, 발급 기관, 취득일]. */
    static List<String[]> licenses(Emp e) {
        int y = Math.max(e.birth().getYear() + 23, 2010);
        return switch (e.family()) {
            case "ENGINEERING" -> List.<String[]>of(new String[] {"NATIONAL_TECHNICAL", "정보처리기사", "(예시)기술자격 시행기관", y + "-06-15"},
                    new String[] {"LANGUAGE", "영어 말하기 시험 IH", "(예시)어학평가원", (y + 3) + "-11-02"});
            case "SALES" -> List.<String[]>of(new String[] {"LICENSE", "1종 보통 운전면허", "(예시)운전면허 발급기관", y + "-03-10"});
            default -> "HR".equals(e.dept()) || "FIN".equals(e.dept())
                    ? List.<String[]>of(new String[] {"NATIONAL_OFFICIAL", "HR 실무 자격(예시)", "(예시)인사협회", y + "-09-20"},
                            new String[] {"NATIONAL_TECHNICAL", "전산회계 1급(예시)", "(예시)세무사회", (y + 1) + "-05-30"})
                    : List.<String[]>of();
        };
    }

    /** 가상 은행(공통코드 PAY_BANK 에 없으면 넣는다). */
    static final List<String[]> BANKS = List.of(new String[] {"BANK_GARAM", "가람은행(예시)"},
            new String[] {"BANK_HANBIT", "한빛은행(예시)"}, new String[] {"BANK_NURI", "누리은행(예시)"});

    /** 거리 이름(주소, 가상). */
    static final String[] STREETS = {"가상시 예시구 샘플로", "가상시 연습구 시험대로", "가상시 모의구 견본길"};
}
