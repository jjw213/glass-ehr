package com.glassehr.auth;

import java.util.Collection;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.Set;

/**
 * 계정의 실제 역할·권한 계산을 한 곳에 둔다. 로그인 해석({@link DbAuthUserResolver})과 사번별 권한 목록
 * ({@link TenantRoleService#users})이 같은 규칙을 쓴다(#253).
 * <ul>
 *   <li>부여 역할(app_user_role)에서 자동 역할 DEPT_HEAD 는 걸러 내고(DB 에 들어갈 수 없게 막았지만 한 번 더), EMPLOYEE 는 모두에게 붙인다.</li>
 *   <li>오늘 조직도에서 부서장이면 DEPT_HEAD 를 붙인다.</li>
 *   <li>권한은 역할 권한의 합. 서버 코드에 없는 권한 코드는 주지 않는다.</li>
 * </ul>
 * 개인정보 보호법 제29조·개인정보의 안전성 확보조치 기준: 접근 권한을 업무에 필요한 최소 범위로 차등 부여한다.
 */
public final class EffectiveRoles {

    private EffectiveRoles() {
    }

    public static Set<String> roles(Collection<String> granted, boolean deptHead) {
        Set<String> roles = new HashSet<>(granted);
        roles.remove(AuthUser.ROLE_DEPT_HEAD);
        roles.add(AuthUser.ROLE_EMPLOYEE);
        if (deptHead) {
            roles.add(AuthUser.ROLE_DEPT_HEAD);
        }
        return roles;
    }

    /** 코드에 있는 권한만. 모르는 코드는 무시한다. */
    public static Set<Permission> permissions(Collection<String> codes) {
        Set<Permission> perms = EnumSet.noneOf(Permission.class);
        for (String code : codes) {
            Permission p = known(code);
            if (p != null) {
                perms.add(p);
            }
        }
        return perms;
    }

    static Permission known(String code) {
        try {
            return code == null ? null : Permission.valueOf(code);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
