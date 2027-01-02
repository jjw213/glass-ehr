package com.glassehr.menu;

import com.glassehr.auth.Permission;
import com.glassehr.tenant.TenantModules;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;

/**
 * 서버가 아는 화면 id 목록 한 곳(#245, docs/menu-permission-design.md 3.1). 화면 = 프론트 {@code frontend/src/nav.ts}
 * 의 {@code NAV} 항목 하나. 코드에 없는 화면은 메뉴로 만들 수 없다. 순서·이름·모듈은 nav.ts 와 같다
 * ({@code ScreenCatalogNavSyncTest}). 모듈은 구독 단위라 화면을 다른 대메뉴로 옮겨도 바뀌지 않고,
 * 처음에는 같은 id 의 대메뉴(menu_group.icon_key)가 기본 대메뉴다.
 */
public final class ScreenCatalog {

    /**
     * 화면 하나. required = 숨길 수 없는 필수 화면(이동·이름 변경은 된다, 설계 2장).
     * rule = 첫 배포 화면 권한 초기값 규칙(#247, 설계 3.5). nav.ts 의 roles·permission 과 같다.
     */
    public record ScreenDef(String id, String label, String shortLabel, String module, boolean required, Rule rule) {
    }

    /**
     * 화면 권한 초기값 규칙(설계 3.5). nav.ts navFor 를 역할 하나에 적용한 것.
     * <ul>
     *   <li>조회: roles·perms 둘 다 비었으면 모든 역할, 아니면 roles 에 있는 역할이거나 perms 중 하나를 가진 역할</li>
     *   <li>저장·삭제: 조회가 되고, writePerm(그 화면 저장·삭제 API 가 지금 요구하는 작업 권한)이 없거나 그 권한을 가진 역할</li>
     * </ul>
     * V098 초기값 표(SCREEN_RULES)와 같아야 한다(MenuSchemaScriptTest).
     *
     * @param roles     nav.ts roles (쉼표 구분 원문은 {@link #rolesCsv()})
     * @param perms     nav.ts permission(배열이면 그중 하나)
     * @param writePerm 저장·삭제에 필요한 작업 권한. null = 조회와 같다
     */
    public record Rule(Set<String> roles, Set<Permission> perms, Permission writePerm) {
        public Rule {
            roles = Set.copyOf(roles);
            perms = perms.isEmpty() ? Set.of() : Set.copyOf(EnumSet.copyOf(perms));
        }

        public boolean view(Set<String> haveRoles, Set<Permission> havePerms) {
            if (roles.isEmpty() && perms.isEmpty()) {
                return true;
            }
            return roles.stream().anyMatch(haveRoles::contains) || perms.stream().anyMatch(havePerms::contains);
        }

        public boolean write(Set<String> haveRoles, Set<Permission> havePerms) {
            return view(haveRoles, havePerms) && (writePerm == null || havePerms.contains(writePerm));
        }

        public String rolesCsv() {
            return String.join(",", new TreeSet<>(roles));
        }

        public String permsCsv() {
            return String.join(",", perms.stream().map(Enum::name).sorted().toList());
        }
    }

    private static final Rule OPEN = new Rule(Set.of(), Set.of(), null);

    /** roles·perms 는 쉼표 구분(빈 문자열 = 없음). 모르는 권한 코드는 클래스 로딩에서 실패한다. */
    private static Rule r(String roles, String perms, Permission writePerm) {
        Set<Permission> ps = new LinkedHashSet<>();
        for (String p : perms.split(",")) {
            if (!p.isBlank()) {
                ps.add(Permission.valueOf(p.strip()));
            }
        }
        Set<String> rs = new LinkedHashSet<>();
        for (String x : roles.split(",")) {
            if (!x.isBlank()) {
                rs.add(x.strip());
            }
        }
        return new Rule(rs, ps, writePerm);
    }

    // 단계 적용용 미적용 컨트롤러 목록(PENDING_CONTROLLERS)은 #252 에서 모두 표시하고 없앴다(설계 5.1).
    // 이제 표시 없는 /api 메서드는 기본 거부이고, ControllerScreenCoverageTest 가 모든 컨트롤러를 검사한다.

    /** 첫 대메뉴(nav.ts MODULES): 모듈 id = 아이콘 키, 이름. 순서는 {@link TenantModules#ALL}. */
    public record GroupDef(String iconKey, String name) {
    }

    public static final List<GroupDef> DEFAULT_GROUPS = List.of(
            new GroupDef(TenantModules.HOME, "홈"),
            new GroupDef(TenantModules.HR, "인사관리"),
            new GroupDef(TenantModules.ATTENDANCE, "근태관리"),
            new GroupDef(TenantModules.PAYROLL, "급여관리"),
            new GroupDef(TenantModules.APPROVAL, "전자결재"),
            new GroupDef(TenantModules.MESSAGES, "메시지"),
            new GroupDef(TenantModules.SYSTEM, "시스템관리"),
            new GroupDef(TenantModules.SETTINGS, "설정"));

    /** 모든 화면(nav.ts NAV 순서). */
    public static final List<ScreenDef> ALL = List.of(
            s("home", "홈", "홈", TenantModules.HOME, true, OPEN),
            s("people", "인사정보", "인사", TenantModules.HR, false, r("", "", Permission.EMP_WRITE)),
            s("org", "조직도", "조직", TenantModules.HR, false, r("", "", Permission.ORG_WRITE)),
            s("appointments", "인사발령", "발령", TenantModules.HR, false, r("HR,ADMIN", "EMP_WRITE", Permission.EMP_WRITE)),
            s("retirements", "퇴직 처리", "퇴직", TenantModules.HR, false, r("HR,ADMIN", "EMP_WRITE", Permission.EMP_WRITE)),
            s("hrStats", "인원현황", "인원", TenantModules.HR, false, r("", "EMP_READ_ALL,EMP_READ_DEPT", null)),
            s("certificates", "증명서 발급", "증명서", TenantModules.HR, false, OPEN),
            s("attendance", "오늘 근무", "근태", TenantModules.ATTENDANCE, false, OPEN),
            s("attendanceStatus", "근태 현황", "근태현황", TenantModules.ATTENDANCE, false, OPEN),
            s("leaves", "휴가 신청", "휴가", TenantModules.ATTENDANCE, false, OPEN),
            s("leavePromotion", "연차 사용 촉진", "연차촉진", TenantModules.ATTENDANCE, false, OPEN),
            s("overtime", "연장·휴일근로 신청", "연장근로", TenantModules.ATTENDANCE, false, OPEN),
            s("attendanceExceptions", "근태 예외 신청", "근태예외", TenantModules.ATTENDANCE, false, OPEN),
            s("flexWork", "근무계획", "근무계획", TenantModules.ATTENDANCE, false, OPEN),
            s("holidays", "휴일 달력", "휴일", TenantModules.ATTENDANCE, false, r("", "", Permission.EMP_WRITE)),
            s("familyLeaves", "육아·가족돌봄 휴직", "육아휴직", TenantModules.ATTENDANCE, false,
                    r("HR,ADMIN", "EMP_WRITE", Permission.EMP_WRITE)),
            s("workPatterns", "근무유형 관리", "근무유형", TenantModules.ATTENDANCE, false,
                    r("HR,ADMIN", "EMP_WRITE", Permission.EMP_WRITE)),
            s("agreements", "서면합의서 관리", "합의서", TenantModules.ATTENDANCE, false,
                    r("HR,ADMIN", "EMP_WRITE", Permission.EMP_WRITE)),
            s("attendanceClosing", "근태 마감", "근태마감", TenantModules.ATTENDANCE, false,
                    r("", "ATTENDANCE_CLOSE,ATTENDANCE_CLOSE_REVERT,EMP_READ_ALL", null)),
            // 휴가 발생 규칙·회사 휴가 원장(#343). 행은 V111(V098 초기값 표 다음에 생긴 화면)
            s("leaveGrants", "휴가 부여 관리", "휴가부여", TenantModules.ATTENDANCE, false,
                    r("", "LEAVE_GRANT_MANAGE", null)),
            s("attendanceCodes", "근태코드 관리", "근태코드", TenantModules.ATTENDANCE, false,
                    r("HR,ADMIN", "CODE_WRITE", Permission.CODE_WRITE)),
            s("payroll", "급여명세서", "급여", TenantModules.PAYROLL, false, OPEN),
            s("payrollInputs", "급여 입력 원장", "입력원장", TenantModules.PAYROLL, false, r("", "PAYROLL_CLOSE", null)),
            // 급여항목(지급·공제) 마스터(#297). 행은 V124(V098 초기값 표 다음에 생긴 화면)
            s("payItems", "급여항목 관리", "급여항목", TenantModules.PAYROLL, false, r("", "PAYROLL_CLOSE", null)),
            // 사원 급여 정보(임금·계좌·가족 수·보험 이력, #415). 행은 V130(V098 초기값 표 다음에 생긴 화면)
            s("payEmpInfo", "사원 급여 정보", "급여정보", TenantModules.PAYROLL, false, r("", "PAYROLL_CLOSE", null)),
            // 급여 차수와 단계(#416). 행은 V131
            s("payRuns", "급여 차수", "급여차수", TenantModules.PAYROLL, false, r("", "PAYROLL_CLOSE", null)),
            // 4대보험 관리(요율 조회·사업장 산재 요율, 2026-12-27). 행은 V146
            s("socialInsurance", "4대보험 관리", "4대보험", TenantModules.PAYROLL, false, r("", "PAYROLL_CLOSE", null)),
            // 원천세 신고·간이지급명세서(#554). 각 하위 옵션을 켠 고객사만. 행은 V171
            s("withholdingTax", "원천세 신고", "원천세", TenantModules.PAYROLL, false, r("", "PAYROLL_CLOSE", null)),
            s("simplePayStmt", "간이지급명세서", "간이지급", TenantModules.PAYROLL, false, r("", "PAYROLL_CLOSE", null)),
            // 연말정산 기준 관리·소득 대사(#563). 연말정산 하위 옵션을 켠 고객사만. 행은 V178
            s("yearEndSettlement", "연말정산", "연말정산", TenantModules.PAYROLL, false, r("", "PAYROLL_CLOSE", null)),
            // 인건비 통계(#516). 행은 V181
            s("payLaborCost", "인건비 통계", "인건비", TenantModules.PAYROLL, false, r("", "PAYROLL_CLOSE", null)),
            s("approvals", "전자결재", "결재", TenantModules.APPROVAL, false, OPEN),
            s("formRequests", "신청서", "신청서", TenantModules.APPROVAL, false, OPEN),
            s("forms", "신청서 양식 관리", "양식", TenantModules.APPROVAL, false, r("HR,ADMIN", "CODE_WRITE", Permission.CODE_WRITE)),
            s("messages", "메시지", "메시지", TenantModules.MESSAGES, false, OPEN),
            s("codes", "공통코드 관리", "코드", TenantModules.SYSTEM, false, r("HR,ADMIN", "CODE_WRITE", Permission.CODE_WRITE)),
            s("enterSettings", "회사 설정", "회사설정", TenantModules.SYSTEM, false,
                    r("HR,ADMIN", "EMP_WRITE", Permission.EMP_WRITE)),
            s("enterCompanies", "법인 관리", "법인", TenantModules.SYSTEM, false, r("", "ENTER_COMPANY_MANAGE", null)),
            s("tenantRoles", "역할·권한", "역할", TenantModules.SYSTEM, true, r("", "ROLE_MANAGE", null)),
            // 로그인 계정 관리(#444). 역할·권한과 같은 권한. 행은 V133
            s("appUsers", "로그인 계정", "계정", TenantModules.SYSTEM, false, r("", "ROLE_MANAGE", null)),
            s("attendanceRecordPolicies", "근태 실적 기준", "실적기준", TenantModules.SYSTEM, false,
                    r("", "ATTENDANCE_RECORD_POLICY_ADMIN", null)),
            s("workSiteGeofences", "사업장 좌표·반경", "사업장좌표", TenantModules.SYSTEM, false,
                    r("", "ATTENDANCE_RECORD_POLICY_ADMIN", null)),
            s("targetRules", "대상자 조건 미리보기", "대상자", TenantModules.SYSTEM, false, r("", "EMP_WRITE", null)),
            s("apiKeys", "API 키", "API키", TenantModules.SYSTEM, false, r("", "API_KEY_MANAGE", null)),
            s("sso", "회사 계정 로그인(SSO)", "SSO", TenantModules.SYSTEM, false, r("", "ENTER_COMPANY_MANAGE", null)),
            s("privacyLogs", "개인정보 조회 로그", "로그", TenantModules.SYSTEM, false, r("ADMIN", "PRIVACY_LOG_READ", null)),
            // 메뉴 관리(#246). V097 뒤에 생긴 화면이라 법인 menu_item 행이 없으면 시스템관리 끝에 보인다(설계 2장).
            s("menus", "메뉴 관리", "메뉴", TenantModules.SYSTEM, true, r("", "ROLE_MANAGE", null)),
            s("settings", "설정", "설정", TenantModules.SETTINGS, true, OPEN));

    private static final Map<String, ScreenDef> BY_ID = index();

    private ScreenCatalog() {
    }

    private static ScreenDef s(String id, String label, String shortLabel, String module, boolean required, Rule rule) {
        return new ScreenDef(id, label, shortLabel, module, required, rule);
    }

    private static Map<String, ScreenDef> index() {
        Map<String, ScreenDef> m = new LinkedHashMap<>();
        for (ScreenDef d : ALL) {
            if (m.put(d.id(), d) != null) {
                throw new IllegalStateException("화면 id 중복: " + d.id());
            }
        }
        return Map.copyOf(m);
    }

    public static Optional<ScreenDef> find(String screenId) {
        return Optional.ofNullable(screenId == null ? null : BY_ID.get(screenId));
    }

    public static boolean contains(String screenId) {
        return screenId != null && BY_ID.containsKey(screenId);
    }
}
