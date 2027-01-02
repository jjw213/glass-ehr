package com.glassehr.payroll;

import java.time.LocalDate;
import java.util.Arrays;
import java.util.List;

/**
 * 원천세·간이지급명세서 출력 판본(#557, docs/withholding-design.md 2장 표·3장 버전과 출력).
 * 공식 인쇄본은 {@link #approved} 판본만, 그리고 적용 시기에 맞을 때만 허용한다. 칸 정의·작성요령·출력 대조본은
 * 승인된 정답 자료 tests/legal-fixtures/withholding-forms/ (#586) 를 따른다. 기억으로 칸 배치·작성요령을 만들지 않는다.
 * <ul>
 *   <li>원천세: 소득세법 시행규칙 별지 제21호서식 2026.5.22. 개정본. 재정경제부령 제33호 부칙 제1조·제2조에 따라
 *       2026.5.22. 이후 신고분부터 쓴다. 그 전 신고용 종전 서식 판본은 미확보라 막는다.</li>
 *   <li>간이지급(반기): 같은 규칙 별지 제24호의4서식(1) — 2026년 지급분(지급 반기 6개월)만.</li>
 *   <li>간이지급(월별): 같은 서식 월별 칸 정의(기획재정부령 제966호 부칙 제1조제4호·제3조, 소득세법 제164조의3 제1항 제1호)
 *       — 2027.1.1. 이후 지급분(1개월)만.</li>
 *   <li>그 밖의 기간(2026년 이전 월별, 2027년 이후 반기 등)은 판본 미확보로 막는다. 반기 양식을 임의로 바꿔 쓰지 않는다.</li>
 * </ul>
 */
public enum FormEdition {
    /** 내부 검토본(가림·제출 불가). 법정 서식이 아니다. */
    INTERNAL_REVIEW(null, "내부 검토본", "제출 불가", true, null, null),
    WHT_21_20260522("WHT", "소득세법 시행규칙 별지 제21호서식(원천징수이행상황신고서)", "2026.5.22. 개정본", true, null,
            // 재정경제부령 제33호 부칙 제1조·제2조: 2026.5.22. 이후 신고 등부터 적용
            LocalDate.of(2026, 5, 22)),
    SPS_24_4_1_HALF_20230320("SPS", "소득세법 시행규칙 별지 제24호의4서식(1)(근로소득 간이지급명세서, 반기)",
            "2023.3.20. 개정본", true, null, null),
    SPS_24_4_1_MONTHLY_20230320("SPS", "소득세법 시행규칙 별지 제24호의4서식(1)(근로소득 간이지급명세서, 월별)",
            "2023.3.20. 개정본", true, null, null),
    SPS_UNAVAILABLE("SPS", "근로소득 간이지급명세서", "미확보", false,
            "이 기간에 쓸 서식 판본을 확보하지 못했어요. 반기 서식을 바꿔 쓰지 않아요.", null);

    /** 간이지급 월별 제출 시작(소득세법 제164조의3 제1항 제1호, 2027.1.1. 이후 지급분). */
    private static final String SPS_MONTHLY_FROM = "202701";

    public final String docKind;
    public final String title;
    public final String revision;
    public final boolean approved;
    public final String blockReason;
    /** 이 판본을 쓰는 신고일 시작(없으면 제한 없음). */
    final LocalDate filedFrom;

    FormEdition(String docKind, String title, String revision, boolean approved, String blockReason,
            LocalDate filedFrom) {
        this.docKind = docKind;
        this.title = title;
        this.revision = revision;
        this.approved = approved;
        this.blockReason = blockReason;
        this.filedFrom = filedFrom;
    }

    /** 신고(출력)일에 이 판본을 쓸 수 있는지. */
    boolean appliesOn(LocalDate filed) {
        return filedFrom == null || !filed.isBefore(filedFrom);
    }

    /** 문서 종류·대상 기간(yyyyMM)에 맞는 공식 판본. 원천세는 21호, 간이지급은 기간 길이·지급 연도로 반기·월별을 가른다. */
    static FormEdition officialFor(String docKind, String periodFrom, String periodTo) {
        if ("WHT".equals(docKind)) {
            return WHT_21_20260522;
        }
        int months = monthIndex(periodTo) - monthIndex(periodFrom) + 1;
        boolean from2027 = periodFrom.compareTo(SPS_MONTHLY_FROM) >= 0;
        if (months == 6 && !from2027 && periodFrom.startsWith("2026")) {
            return SPS_24_4_1_HALF_20230320;
        }
        if (months == 1 && from2027) {
            return SPS_24_4_1_MONTHLY_20230320;
        }
        return SPS_UNAVAILABLE;
    }

    static List<FormEdition> of(String docKind) {
        return Arrays.stream(values()).filter(e -> e.docKind == null || e.docKind.equals(docKind)).toList();
    }

    private static int monthIndex(String yyyymm) {
        return Integer.parseInt(yyyymm.substring(0, 4)) * 12 + Integer.parseInt(yyyymm.substring(4, 6));
    }
}
