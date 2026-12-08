package com.glassehr.openapi;

import java.util.Set;

/**
 * Open API 를 부른 API 키(#203). 고객사·법인은 키에서만 정한다(요청으로 받지 않는다, docs/saas-design.md 2.3).
 *
 * @param keyId           키 ID
 * @param tenantId        키를 발급한 고객사
 * @param enterCd         키를 발급한 법인. 모든 조회의 법인 조건은 이 값만 쓴다
 * @param scopes          허용 범위
 * @param rateLimitPerMin 분당 호출 한도
 */
public record ApiKeyPrincipal(long keyId, String tenantId, String enterCd, Set<ApiKeyScope> scopes, int rateLimitPerMin) {

    public ApiKeyPrincipal {
        scopes = Set.copyOf(scopes);
    }
}
