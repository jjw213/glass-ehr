package com.glassehr.support;

import com.glassehr.auth.AuthUser;
import com.glassehr.auth.Permission;
import java.util.Collections;
import java.util.EnumSet;
import java.util.Optional;
import java.util.Set;

/**
 * 누가 누구로 지원 전환할 수 있나(#197, docs/support-login-design.md 1장). 시작할 때와 전환 중 매 요청에서 같은 검사를 쓴다.
 * <ul>
 *   <li>관리자: {@link Permission#USER_SUPPORT_LOGIN}, 사원 연결 계정, 다른 법인으로 전환하지 않은 상태(1차는 같은 법인만, 1.4)</li>
 *   <li>항상 금지하는 대상(1.3): 자기 자신, 사원 미연결·퇴사, GROUP_ADMIN·ADMIN 역할, 전환·권한·법인 관리·기록 열람 권한 보유자</li>
 *   <li>더 낮은 권한(1.2): 대상자 권한 집합이 관리자 권한 집합의 <b>진부분집합</b>(범위 권한 포함 규칙 적용 후). 같으면 거부</li>
 * </ul>
 * 역할 sort_order 는 화면 순서일 뿐이라(고객사가 역할을 바꿀 수 있음, #180) 비교에 쓰지 않는다.
 */
public final class SupportLoginPolicy {

    /** 거부 이유. 화면 문구는 {@link #message}. */
    public enum Denial {
        ACTOR_NOT_ALLOWED, ACTOR_NO_EMP, ACTOR_SWITCHED_ENTER, FORBIDDEN_TARGET, NOT_LOWER
    }

    /** 이 역할을 가진 계정은 대상이 될 수 없다(1.3). ADMIN 이 이 저장소의 고객사 관리자다. */
    static final Set<String> FORBIDDEN_ROLES = Set.of(AuthUser.ROLE_GROUP_ADMIN, AuthUser.ROLE_ADMIN);
    /** 이 권한 중 하나라도 가진 계정은 대상이 될 수 없다(전환 연쇄·기록 열람자 보호, 1.3). */
    static final Set<Permission> FORBIDDEN_PERMS = Collections.unmodifiableSet(EnumSet.of(Permission.USER_SUPPORT_LOGIN,
            Permission.ROLE_MANAGE, Permission.ENTER_COMPANY_MANAGE, Permission.PRIVACY_LOG_READ));

    private SupportLoginPolicy() {
    }

    /**
     * 범위 권한 포함 규칙(1.2)을 적용한 권한 집합. 전체 조회는 부서·본인 조회를 포함한다
     * (안 그러면 관리자가 부서장·일반 사원보다 "낮지 않음"으로 나온다).
     */
    static Set<Permission> effective(Set<Permission> perms) {
        Set<Permission> out = perms.isEmpty() ? EnumSet.noneOf(Permission.class) : EnumSet.copyOf(perms);
        if (out.contains(Permission.EMP_READ_ALL)) {
            out.add(Permission.EMP_READ_DEPT);
            out.add(Permission.EMP_READ_SELF);
        }
        return out;
    }

    /**
     * @param actor          관리자 본인(지원 전환 정보 없는 값)
     * @param subject        대상자(관리자 현재 법인에서 찾은 값)
     * @param subjectRetired 대상자 사원이 퇴사했거나 사원을 찾을 수 없으면 true
     * @return 거부하면 이유, 허용하면 빈 값
     */
    public static Optional<Denial> check(AuthUser actor, AuthUser subject, boolean subjectRetired) {
        Optional<Denial> self = checkActor(actor);
        if (self.isPresent()) {
            return self;
        }
        // 1차는 관리자 사원과 대상자 사원이 같은 법인일 때만(메신저 방이 법인 단위, 1.4).
        if (!actor.homeEnterCd().equals(subject.homeEnterCd())) {
            return Optional.of(Denial.ACTOR_SWITCHED_ENTER);
        }
        if (actor.loginId().equals(subject.loginId()) || subject.empId() == null || subjectRetired
                || actor.empId().equals(subject.empId())) {
            return Optional.of(Denial.FORBIDDEN_TARGET);
        }
        if (subject.roles().stream().anyMatch(FORBIDDEN_ROLES::contains)
                || subject.permissions().stream().anyMatch(FORBIDDEN_PERMS::contains)) {
            return Optional.of(Denial.FORBIDDEN_TARGET);
        }
        Set<Permission> a = effective(actor.permissions());
        Set<Permission> s = effective(subject.permissions());
        if (!a.containsAll(s) || a.size() == s.size()) {
            return Optional.of(Denial.NOT_LOWER);
        }
        return Optional.empty();
    }

    /**
     * 대상자와 상관없이 관리자 본인이 전환을 시작할 수 있는지(#243 검색 전 자격 확인). {@link #check} 의 앞부분과 같다.
     *
     * @return 거부하면 이유(ACTOR_* 중 하나), 허용하면 빈 값
     */
    public static Optional<Denial> checkActor(AuthUser actor) {
        if (!actor.has(Permission.USER_SUPPORT_LOGIN)) {
            return Optional.of(Denial.ACTOR_NOT_ALLOWED);
        }
        if (actor.empId() == null) {
            return Optional.of(Denial.ACTOR_NO_EMP);
        }
        if (!actor.enterCd().equals(actor.homeEnterCd())) {
            return Optional.of(Denial.ACTOR_SWITCHED_ENTER);
        }
        return Optional.empty();
    }

    /** 관리자 자격 거부 때 화면에 함께 보일 다음 할 일 한 줄(#243). 대상자 거부 이유는 null. */
    public static String nextStep(Denial d) {
        return switch (d) {
            case ACTOR_NOT_ALLOWED -> "권한 관리에서 내 역할에 '사용자 지원 전환' 권한이 있는지 확인해 주세요";
            case ACTOR_NO_EMP -> "관리자 계정에 사원을 연결하려면 운영 담당자에게 이 계정의 사원 연결을 요청해 주세요";
            case ACTOR_SWITCHED_ENTER -> "법인 전환을 내 소속 법인으로 되돌린 뒤 다시 열어 주세요";
            case FORBIDDEN_TARGET, NOT_LOWER -> null;
        };
    }

    /** 거부 이유의 화면 문구. */
    public static String message(Denial d) {
        return switch (d) {
            case ACTOR_NOT_ALLOWED -> "이 기능을 쓸 권한이 없어요";
            case ACTOR_NO_EMP -> "사원과 연결된 계정만 지원 전환을 할 수 있어요";
            case ACTOR_SWITCHED_ENTER -> "로그인한 회사의 사용자로만 지원 전환을 할 수 있어요";
            case FORBIDDEN_TARGET -> "지원 전환을 할 수 없는 계정이에요";
            case NOT_LOWER -> "나보다 낮은 권한의 계정으로만 지원 전환을 할 수 있어요";
        };
    }

    /** 기록용 권한 코드 목록(쉼표, 정렬). */
    static String codes(Set<Permission> perms) {
        return String.join(",", perms.stream().map(Enum::name).sorted().toList());
    }
}
