package com.glassehr.target;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import java.util.List;

/**
 * 대상자 조건(docs/common-parts-design.md 1장). 그룹끼리는 OR, 그룹 안 규칙끼리는 AND 두 단계만 둔다(1.2).
 * 최종 대상 = (조건 결과 ∪ include) − exclude. 그룹이 없으면 "법인 전체 재직자".
 * 쓰는 쪽 테이블에 {@code target_rule CLOB}(JSON)로 저장한다(1.4) — {@link TargetEvaluator#toJson}/{@link TargetEvaluator#fromJson}.
 */
public record TargetRule(Integer version, List<Group> groups, List<Long> include, List<Long> exclude) {

    /** 현재 저장 형식 버전. 형식이 바뀌면 올린다(1.4). */
    public static final int VERSION = 1;

    public TargetRule {
        groups = groups == null ? List.of() : List.copyOf(groups);
        include = include == null ? List.of() : List.copyOf(include);
        exclude = exclude == null ? List.of() : List.copyOf(exclude);
    }

    @JsonAnySetter
    public void rejectUnknownProperty(String name, Object value) {
        throw new TargetRuleException("알 수 없는 대상자 조건 항목이에요: " + name);
    }

    /** 그룹 안 규칙은 모두 맞아야(AND) 그 그룹에 든다. */
    public record Group(List<Rule> rules) {
        public Group {
            rules = rules == null ? List.of() : List.copyOf(rules);
        }

        @JsonAnySetter
        public void rejectUnknownProperty(String name, Object value) {
            throw new TargetRuleException("알 수 없는 조건 묶음 항목이에요: " + name);
        }
    }

    /**
     * 규칙 하나. 코드형 항목은 {@code op}=IN/NOT_IN·{@code values}, 재직기간은 {@code op}=GTE/LT·{@code value}·{@code unit}.
     * {@code includeChildren}은 DEPT 에서만 쓴다(기준일 조직의 하위 부서 포함).
     */
    public record Rule(TargetField field, Op op, List<String> values, Integer value, TenureUnit unit,
            Boolean includeChildren) {
        public Rule {
            values = values == null ? null : List.copyOf(values);
        }

        @JsonAnySetter
        public void rejectUnknownProperty(String name, Object value) {
            throw new TargetRuleException("알 수 없는 규칙 항목이에요: " + name);
        }
    }

    public enum Op {
        IN, NOT_IN, GTE, LT
    }

    /** 재직기간 단위. 월·년은 {@link java.time.Period} 기준(입사일과 같은 날짜가 지나야 1개월, 1.3). */
    public enum TenureUnit {
        DAY, MONTH, YEAR
    }
}
