package com.glassehr.dataimport;

/**
 * 가져오기 양식의 한 열.
 *
 * @param label       머리글 이름(파일에서 이 이름으로 찾는다)
 * @param required    필수 여부(머리글에 '*' 표시)
 * @param description 양식 설명 행에 넣는 설명
 * @param example     양식 예시 행에 넣는 값(명백한 가짜 값만)
 * @param shown       미리보기 표에 행 확인용으로 보여 줄 열인가. 고유식별정보·주소 등은 false
 */
public record ImportColumn(String label, boolean required, String description, String example, boolean shown) {

    public String headerText() {
        return required ? label + "*" : label;
    }
}
