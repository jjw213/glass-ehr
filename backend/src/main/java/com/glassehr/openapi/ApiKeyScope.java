package com.glassehr.openapi;

import com.glassehr.tenant.TenantModules;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * API 키 권한 범위(#203). 키는 고른 범위의 Open API 만 부를 수 있다(범위 밖은 403, 응답에 나오지 않음).
 * 값은 V065 {@code tenant_api_key.scopes} 에 쉼표로 이어 저장한다. {@link #module} 이 꺼진 고객사는 범위가 있어도 403.
 */
public enum ApiKeyScope {
    /** 사원 기본 정보(사번·이름·부서·직급·직책·고용형태·입사·퇴사일). 주민번호·연락처·주소·생년월일은 어떤 범위로도 내주지 않는다. */
    EMPLOYEE_READ("사원 기본 정보 읽기", TenantModules.HR),
    /** 부서(조직) 목록 */
    ORG_READ("조직 읽기", TenantModules.HR),
    /** 사원별 월 근태 집계(분 단위) */
    ATTENDANCE_READ("근태 집계 읽기", TenantModules.ATTENDANCE);

    private final String label;
    private final String module;

    ApiKeyScope(String label, String module) {
        this.label = label;
        this.module = module;
    }

    public String label() {
        return label;
    }

    /** 이 범위의 API 가 속한 모듈(TenantModules). */
    public String module() {
        return module;
    }

    /** 저장 형식(쉼표 구분)으로. 순서는 enum 순서. */
    static String join(Set<ApiKeyScope> scopes) {
        return EnumSet.copyOf(scopes).stream().map(Enum::name).collect(Collectors.joining(","));
    }

    /** 저장 형식에서. 모르는 코드는 버린다(서버에서 범위를 없앤 경우 그 범위를 주지 않는다). */
    static Set<ApiKeyScope> parse(String stored) {
        Set<ApiKeyScope> out = new LinkedHashSet<>();
        if (stored == null) {
            return out;
        }
        for (String s : stored.split(",")) {
            Arrays.stream(values()).filter(v -> v.name().equals(s.strip())).findFirst().ifPresent(out::add);
        }
        return out;
    }
}
