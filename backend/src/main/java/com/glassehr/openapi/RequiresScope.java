package com.glassehr.openapi;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/** Open API 메서드가 요구하는 API 키 범위(#203). 없으면 {@link OpenApiKeyInterceptor} 가 403(빠뜨린 API 가 열리지 않게). */
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
public @interface RequiresScope {
    ApiKeyScope value();
}
