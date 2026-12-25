package com.glassehr.tenant;

import java.time.LocalDate;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 고객사가 오늘(Asia/Seoul) 쓸 수 있는 모듈(#154)과 모듈 하위 옵션(#283). 필수 모듈은 늘 들어 있다.
 * 모듈 상태는 켜짐 / 읽기 전용 / 꺼짐 3단계(#428). {@link #enabledModules}는 '켜짐'만 돌려준다 — 배치·웹훅·Open API·
 * 다른 모듈 판정은 읽기 전용을 꺼진 것으로 본다. 조회 허용은 {@link #readOnlyModules}를 따로 보는 곳(AuthInterceptor·메뉴)만 한다.
 */
@FunctionalInterface
public interface TenantModuleResolver {

    /** 켜진 모듈 ID({@link TenantModules#ALL} 순서). 고객사를 모르면 필수 모듈만. 읽기 전용 모듈은 빠진다. */
    Set<String> enabledModules(String tenantId);

    /**
     * 켜진 옵션 키({@link TenantModuleOptions#ALL} 순서). 부모 모듈이 꺼진 옵션은 빠진다(읽기 전용 부모도 꺼진 것). 고객사를
     * 모르면 빈 집합. 옵션을 모르는 구현(테스트 대역 등)은 옵션이 모두 꺼진 것으로 본다.
     */
    default Set<String> enabledOptions(String tenantId) {
        return Set.of();
    }

    /** 오늘 읽기 전용인 모듈 → 읽기 전용 마지막 날(#428). 읽기 전용을 모르는 구현은 없음. */
    default Map<String, LocalDate> readOnlyModules(String tenantId) {
        return Map.of();
    }

    /**
     * 모듈이 마지막으로 켜져 있던(종료 예약이면 켜져 있을) 날(#430). 끝이 없거나 모르면 null. 근태만 중간 해지한 고객사의
     * 마지막 달 마감·급여 연계 판정에 쓴다. 모르는 구현은 null.
     */
    default LocalDate lastOnDay(String tenantId, String moduleId) {
        return null;
    }

    /** 다시 구독하기 전 비어 있던 기간(#430, 오래된 순). 모르는 구현은 없음. */
    default List<ModuleGap> gaps(String tenantId, String moduleId) {
        return List.of();
    }

    /** 화면에 보이는 모듈 = 켜짐 + 읽기 전용({@link TenantModules#ALL} 순서). 메뉴용. */
    default Set<String> visibleModules(String tenantId) {
        Set<String> on = enabledModules(tenantId);
        Map<String, LocalDate> ro = readOnlyModules(tenantId);
        Set<String> out = new LinkedHashSet<>();
        for (String m : TenantModules.ALL) {
            if (on.contains(m) || ro.containsKey(m)) {
                out.add(m);
            }
        }
        return out;
    }
}
