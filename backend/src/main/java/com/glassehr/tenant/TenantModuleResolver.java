package com.glassehr.tenant;

import java.util.Set;

/** 고객사가 오늘(Asia/Seoul) 쓸 수 있는 모듈(#154)과 모듈 하위 옵션(#283). 필수 모듈은 늘 들어 있다. */
@FunctionalInterface
public interface TenantModuleResolver {

    /** 켜진 모듈 ID({@link TenantModules#ALL} 순서). 고객사를 모르면 필수 모듈만. */
    Set<String> enabledModules(String tenantId);

    /**
     * 켜진 옵션 키({@link TenantModuleOptions#ALL} 순서). 부모 모듈이 꺼진 옵션은 빠진다. 고객사를 모르면 빈 집합.
     * 옵션을 모르는 구현(테스트 대역 등)은 옵션이 모두 꺼진 것으로 본다.
     */
    default Set<String> enabledOptions(String tenantId) {
        return Set.of();
    }
}
