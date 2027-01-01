package com.glassehr.payroll;

import java.util.Arrays;
import java.util.List;

/**
 * 원천세·간이지급명세서 출력 판본(#557, docs/withholding-design.md 2장 표·3장 버전과 출력).
 * 공식 인쇄본은 {@link #approved} 판본만 허용한다. 판본 승인은 적용 시기별 본표·부표·수정 작성요령과 출력 대조본이
 * 승인된 정답 자료(tests/legal-fixtures/)로 들어온 뒤에만 바꾼다. 기억으로 칸 배치·작성요령을 만들지 않는다.
 * <ul>
 *   <li>원천세: 소득세법 시행규칙 별지 제21호서식 2026.5.22. 개정본 — 원문 확보, 작성요령·대조본 미승인.</li>
 *   <li>간이지급(반기): 같은 규칙 별지 제24호의4서식(1) 2023.3.20. 개정본 — 원문 확보, 작성요령·대조본 미승인.
 *       반기(6개월) 명세서에만 해당한다.</li>
 *   <li>간이지급(월별): 2027.1.1. 이후 지급분(소득세법 제164조의3 제1항 제1호) 월별 전환용 판본 미확보.
 *       반기 양식을 임의로 바꿔 쓰지 않는다.</li>
 * </ul>
 */
public enum FormEdition {
    /** 내부 검토본(가림·제출 불가). 법정 서식이 아니다. */
    INTERNAL_REVIEW(null, "내부 검토본", "제출 불가", true, null),
    WHT_21_20260522("WHT", "소득세법 시행규칙 별지 제21호서식(원천징수이행상황신고서)", "2026.5.22. 개정본", false,
            "적용 시기별 본표·부표·수정 신고 작성요령과 출력 대조본이 승인되지 않았어요."),
    SPS_24_4_1_HALF_20230320("SPS", "소득세법 시행규칙 별지 제24호의4서식(1)(근로소득 간이지급명세서, 반기)",
            "2023.3.20. 개정본", false, "반기 서식의 작성요령과 출력 대조본이 승인되지 않았어요."),
    SPS_MONTHLY_UNAVAILABLE("SPS", "근로소득 간이지급명세서(월별)", "미확보", false,
            "월별 제출용 서식 판본을 확보하지 못했어요. 반기 서식을 바꿔 쓰지 않아요.");

    public final String docKind;
    public final String title;
    public final String revision;
    public final boolean approved;
    public final String blockReason;

    FormEdition(String docKind, String title, String revision, boolean approved, String blockReason) {
        this.docKind = docKind;
        this.title = title;
        this.revision = revision;
        this.approved = approved;
        this.blockReason = blockReason;
    }

    /** 문서 종류·대상 기간(yyyyMM)에 맞는 공식 판본. 원천세는 21호, 간이지급은 기간 길이로 반기·월별을 가른다. */
    static FormEdition officialFor(String docKind, String periodFrom, String periodTo) {
        if ("WHT".equals(docKind)) {
            return WHT_21_20260522;
        }
        int months = monthIndex(periodTo) - monthIndex(periodFrom) + 1;
        return months == 6 ? SPS_24_4_1_HALF_20230320 : SPS_MONTHLY_UNAVAILABLE;
    }

    static List<FormEdition> of(String docKind) {
        return Arrays.stream(values()).filter(e -> e.docKind == null || e.docKind.equals(docKind)).toList();
    }

    private static int monthIndex(String yyyymm) {
        return Integer.parseInt(yyyymm.substring(0, 4)) * 12 + Integer.parseInt(yyyymm.substring(4, 6));
    }
}
