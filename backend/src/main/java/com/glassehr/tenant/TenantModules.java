package com.glassehr.tenant;

import java.util.List;
import java.util.Set;

/**
 * 고객사가 구독하는 모듈(대메뉴) 목록(#154, docs/saas-design.md 2.4). 값은 프론트 {@code frontend/src/nav.ts} 의
 * {@code ModuleId} 와 V054 {@code ck_tenant_module_id} 와 같다(TenantModulesTest 가 셋이 같은지 본다).
 */
public final class TenantModules {

    public static final String HOME = "home";
    public static final String HR = "hr";
    public static final String ATTENDANCE = "attendance";
    public static final String PAYROLL = "payroll";
    public static final String APPROVAL = "approval";
    public static final String MESSAGES = "messages";
    public static final String SYSTEM = "system";
    public static final String SETTINGS = "settings";

    /** 모든 모듈(대메뉴 순서). */
    public static final List<String> ALL = List.of(HOME, HR, ATTENDANCE, PAYROLL, APPROVAL, MESSAGES, SYSTEM, SETTINGS);

    /**
     * 끌 수 없는 필수 모듈. 인사·조직은 다른 모듈이 사원·조직 데이터를 쓰는 기본 모듈이고(2.4), 홈·설정·시스템관리는
     * 로그인·계정·회사 설정에 필요하다. V054 {@code ck_tenant_module_required} 도 같은 목록이다.
     */
    public static final Set<String> REQUIRED = Set.of(HOME, HR, SETTINGS, SYSTEM);

    private TenantModules() {
    }

    public static boolean isRequired(String moduleId) {
        return REQUIRED.contains(moduleId);
    }
}
