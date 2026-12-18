package com.glassehr.auth;

/**
 * 화면 권한의 동작(#247, docs/menu-permission-design.md 3.4). 저장·삭제는 조회를 포함한다.
 * {@link #AUTO} 는 {@link Screen} 표시에서만 쓰며 HTTP 메서드로 정한다(GET·HEAD·OPTIONS = 조회, DELETE = 삭제, 나머지 = 저장).
 */
public enum ScreenAction {
    AUTO, VIEW, WRITE, DELETE;

    /** AUTO 를 HTTP 메서드로 바꾼다. AUTO 가 아니면 그대로. */
    public ScreenAction resolve(String httpMethod) {
        if (this != AUTO) {
            return this;
        }
        return switch (httpMethod == null ? "" : httpMethod) {
            case "GET", "HEAD", "OPTIONS" -> VIEW;
            case "DELETE" -> DELETE;
            default -> WRITE;
        };
    }
}
