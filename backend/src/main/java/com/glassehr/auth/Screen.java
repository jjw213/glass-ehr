package com.glassehr.auth;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 이 API 를 쓰는 화면(#247, docs/menu-permission-design.md 5.1). {@link AuthInterceptor} 가 {@link RequiresPermission}
 * 검사 다음에, 사용자가 나열한 화면 중 하나라도 그 동작을 할 수 있는지 본다(둘 다 서버 검사).
 * 클래스에 붙이면 기본값, 메서드에 붙이면 그 메서드만({@link RequiresModule} 과 같은 방식).
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.METHOD, ElementType.TYPE})
public @interface Screen {

    /** com.glassehr.menu.ScreenCatalog 화면 id. 여러 화면이 쓰는 API 는 모두 나열한다. */
    String[] value();

    /** 여러 동작 중 하나만 허용돼도 통과한다. 생략하면 HTTP 메서드로 정한다(3.4). 저장 없는 POST 미리보기·취소 같은 예외는 꼭 적는다. */
    ScreenAction[] action() default ScreenAction.AUTO;
}
