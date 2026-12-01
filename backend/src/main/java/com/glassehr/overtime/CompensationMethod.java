package com.glassehr.overtime;

/** 연장·야간·휴일근로 보상 방식(#161). 값은 V058 ck_overtime_request_comp 와 같다. */
public enum CompensationMethod {
    /** 근로기준법 제56조: 가산임금 지급(기본). */
    PREMIUM,
    /** 근로기준법 제57조: 근로자대표 서면합의에 따라 가산임금을 갈음해 휴가를 준다. */
    COMP_LEAVE,
    /** 근로기준법 제55조 제2항 단서: 근로자대표 서면합의에 따라 휴일을 다른 근로일로 대체(휴일근로만). */
    HOLIDAY_SUBSTITUTION
}
