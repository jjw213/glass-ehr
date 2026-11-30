package com.glassehr.tenant;

import java.util.Set;

/** 고객사가 오늘(Asia/Seoul) 쓸 수 있는 모듈(#154). 필수 모듈은 늘 들어 있다. */
@FunctionalInterface
public interface TenantModuleResolver {

    /** 켜진 모듈 ID({@link TenantModules#ALL} 순서). 고객사를 모르면 필수 모듈만. */
    Set<String> enabledModules(String tenantId);
}
