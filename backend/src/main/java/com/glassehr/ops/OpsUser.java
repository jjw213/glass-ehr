package com.glassehr.ops;

/** 요청한 운영자(#176). {@link OpsAuthInterceptor} 가 운영자 세션을 확인한 뒤 컨트롤러 인자로 넘긴다. */
public record OpsUser(String loginId) {
}
