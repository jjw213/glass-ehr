package com.glassehr.auth;

import com.glassehr.employee.RequestActor;
import java.util.Collections;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * 요청한 로그인 사용자. 역할·권한은 DB(app_user_role·app_role_permission)에서 읽는다(요청 헤더의 역할은 믿지 않음).
 *
 * @param tenantId       현재 고객사 = 주체 법인이 속한 고객사(#151, docs/saas-design.md 2.3). 현재 법인도 같은 고객사다
 * @param enterCd        현재 법인. 모든 업무 조회·수정의 법인 조건은 이 값만 쓴다(docs/tenant-design.md 4.2)
 * @param homeEnterCd    주체 법인 = 로그인한 법인. loginId·empId·역할은 이 법인의 계정 기준
 * @param loginId        로그인 ID(주체 법인 안에서 유일)
 * @param empId          연결된 사원(없으면 null — 시스템 관리자 계정 등)
 * @param roles          역할 코드(부여 역할 + 자동 역할 DEPT_HEAD·EMPLOYEE)
 * @param permissions    역할 권한의 합
 * @param managedDeptIds 부서장으로 맡은 부서와 모든 하위부서(오늘 기준). 부서장이 아니면 빈 집합
 * @param clientIp       접속 IP(로그용)
 * @param support        사용자 지원 전환 중이면 관리자 정보(#197). 이때 나머지 값은 모두 대상자 기준이다. 평소엔 null
 * @param screens        현재 법인에서 할 수 있는 화면별 동작(#247, role_screen_perm 역할 합, 숨긴 화면 제외).
 *                       화면 id → {VIEW, WRITE, DELETE} 일부. 없는 화면은 권한 없음
 */
public record AuthUser(String tenantId, String enterCd, String homeEnterCd, String loginId, Long empId,
        Set<String> roles, Set<Permission> permissions, Set<Long> managedDeptIds, String clientIp, SupportContext support,
        Map<String, Set<ScreenAction>> screens) {

    /** 지원 전환이 아닌 평소 사용자. 화면 권한은 첫 배포 초기값 규칙(역할·권한 → 화면)으로 정한다. */
    public AuthUser(String tenantId, String enterCd, String homeEnterCd, String loginId, Long empId,
            Set<String> roles, Set<Permission> permissions, Set<Long> managedDeptIds, String clientIp) {
        this(tenantId, enterCd, homeEnterCd, loginId, empId, roles, permissions, managedDeptIds, clientIp, null);
    }

    /** 화면 권한을 첫 배포 초기값 규칙({@link ScreenPermissions#defaultsForUser})으로 정한 사용자. */
    public AuthUser(String tenantId, String enterCd, String homeEnterCd, String loginId, Long empId,
            Set<String> roles, Set<Permission> permissions, Set<Long> managedDeptIds, String clientIp, SupportContext support) {
        this(tenantId, enterCd, homeEnterCd, loginId, empId, roles, permissions, managedDeptIds, clientIp, support,
                ScreenPermissions.defaultsForUser(roles, permissions));
    }

    /** 같은 사용자에 지원 전환 정보를 붙인 값. */
    public AuthUser withSupport(SupportContext ctx) {
        return new AuthUser(tenantId, enterCd, homeEnterCd, loginId, empId, roles, permissions, managedDeptIds, clientIp, ctx,
                screens);
    }

    /** 나열한 화면 중 하나라도 그 동작을 할 수 있나(여러 화면이 쓰는 API, 설계 5.1). */
    public boolean canAny(String[] screenIds, ScreenAction action) {
        for (String s : screenIds) {
            if (can(s, action)) {
                return true;
            }
        }
        return false;
    }

    public boolean can(String screenId, ScreenAction action) {
        Set<ScreenAction> acts = screens.get(screenId);
        return acts != null && acts.contains(action);
    }

    public static final String ROLE_ADMIN = "ADMIN";
    public static final String ROLE_HR = "HR";
    public static final String ROLE_PAYROLL = "PAYROLL";
    public static final String ROLE_DEPT_HEAD = "DEPT_HEAD";
    public static final String ROLE_EMPLOYEE = "EMPLOYEE";
    /** 그룹 관리자: 법인을 전환해 다른 법인 데이터를 본다(V033). */
    public static final String ROLE_GROUP_ADMIN = "GROUP_ADMIN";

    public AuthUser {
        roles = Collections.unmodifiableSet(new TreeSet<>(roles));
        permissions = permissions.isEmpty() ? Collections.unmodifiableSet(EnumSet.noneOf(Permission.class))
                : Collections.unmodifiableSet(EnumSet.copyOf(permissions));
        managedDeptIds = Collections.unmodifiableSet(new LinkedHashSet<>(managedDeptIds));
        Map<String, Set<ScreenAction>> sc = new TreeMap<>();
        (screens == null ? Map.<String, Set<ScreenAction>>of() : screens).forEach((k, v) -> {
            if (v != null && !v.isEmpty()) {
                sc.put(k, Collections.unmodifiableSet(EnumSet.copyOf(v)));
            }
        });
        screens = Collections.unmodifiableMap(sc);
    }

    public boolean has(Permission p) {
        return permissions.contains(p);
    }

    public boolean hasAny(Permission... ps) {
        for (Permission p : ps) {
            if (has(p)) {
                return true;
            }
        }
        return false;
    }

    public boolean isSelf(long otherEmpId) {
        return empId != null && empId == otherEmpId;
    }

    /**
     * 사원 데이터 범위 안인가. 전체 조회 권한, 부서장 범위(현재 소속 부서가 맡은 부서·하위부서), 본인 중 하나.
     */
    public boolean canSeeEmployee(long targetEmpId, Long targetDeptId) {
        if (has(Permission.EMP_READ_ALL)) {
            return true;
        }
        if (has(Permission.EMP_READ_DEPT) && targetDeptId != null && managedDeptIds.contains(targetDeptId)) {
            return true;
        }
        return has(Permission.EMP_READ_SELF) && isSelf(targetEmpId);
    }

    /** 인적사항 원문을 볼 수 있는가. 권한이 있거나 본인이면 볼 수 있다. */
    public boolean canSeePersonal(long targetEmpId) {
        return has(Permission.EMP_PERSONAL_VIEW) || isSelf(targetEmpId);
    }

    /** 로그에 남길 역할 목록(쉼표 구분, 200자 이내). */
    public String rolesText() {
        String s = String.join(",", roles);
        return s.length() > 200 ? s.substring(0, 200) : s;
    }

    /**
     * 기존 사원 서비스가 받는 요청자 형식으로 바꾼다. 역할은 하나만 들어가므로 인사 &gt; 급여 &gt; 관리자 &gt; 일반 순으로 고른다
     * (주민등록번호 원문 권한이 있는 역할을 앞에 둬 RrnService 의 역할 검사와 RRN_REVEAL 권한이 어긋나지 않게 함).
     */
    public RequestActor toActor() {
        RequestActor.Role r;
        if (roles.contains(ROLE_HR)) {
            r = RequestActor.Role.HR;
        } else if (roles.contains(ROLE_PAYROLL)) {
            r = RequestActor.Role.PAYROLL;
        } else if (has(Permission.RRN_REVEAL)) {
            // 사용자 정의 역할과 편집 가능한 기본 역할도 서비스의 기존 원문 조회 검사까지 통과시킨다.
            r = RequestActor.Role.HR;
        } else if (roles.contains(ROLE_ADMIN)) {
            r = RequestActor.Role.ADMIN;
        } else {
            r = RequestActor.Role.EMPLOYEE;
        }
        // 지원 전환 중이면 관리자·전환 id 를 함께 넘겨 주민등록번호 열람 로그에 남긴다(#198, 설계 4.3).
        return support == null ? new RequestActor(loginId, r, clientIp, homeEnterCd)
                : new RequestActor(loginId, r, clientIp, homeEnterCd, support.supportId(), support.actorLoginId());
    }
}
