package com.glassehr.code;

import java.util.Objects;

/**
 * 근태 구분 코드의 근무 인정 방식(#373, V116 attendance_type_detail.work_recognition). 회사가 코드마다 정한다
 * (예: 당직·숙직을 근로시간으로 볼지는 회사마다 다르다). 계산은 {@link #recognizedMinutes}.
 */
public enum WorkRecognition {
    /**
     * 근무일정대로 인정(간주). 근로기준법 제58조 제1항: 출장 등으로 사업장 밖에서 근로해 근로시간을 산정하기 어려우면
     * 소정근로시간을 근로한 것으로 본다. 출퇴근 기록과 관계없이 그날 근무일정 시간을 인정한다.
     */
    SCHEDULE,
    /** 출퇴근 기록대로. 기록한 근무 시간만 인정한다(외근·재택 등). */
    RECORD,
    /** 근무로 보지 않음. 근무 시간에 넣지 않는다. */
    NONE;

    /** 신청 단위. 반일은 그날 근무일정의 절반, 시간은 신청한 시작·끝. */
    public enum Unit { DAY, HALF_DAY, HOUR }

    /**
     * 이 근태 구분으로 그날(또는 신청 구간) 인정하는 근무 분.
     *
     * @param unit             신청 단위
     * @param scheduledMinutes 그날 근무일정(소정) 분. 휴게 제외
     * @param recordedMinutes  출퇴근 기록으로 계산한 근무 분(신청 구간 안). 기록이 없으면 null
     * @param requestedMinutes 시간 단위 신청의 시작~끝 분. 종일·반일이면 무시
     */
    public int recognizedMinutes(Unit unit, int scheduledMinutes, Integer recordedMinutes, int requestedMinutes) {
        Objects.requireNonNull(unit, "unit");
        if (scheduledMinutes < 0 || requestedMinutes < 0 || (recordedMinutes != null && recordedMinutes < 0)) {
            throw new IllegalArgumentException("분은 0 이상이어야 해요");
        }
        return switch (this) {
            case NONE -> 0;
            case RECORD -> recordedMinutes == null ? 0 : recordedMinutes;
            case SCHEDULE -> switch (unit) {
                case DAY -> scheduledMinutes;
                // 반일: 근무일정의 절반. 분 단위 정수로 내림(1분 미만은 버림, 근태 시간은 분 단위 정수 — AGENTS.md)
                case HALF_DAY -> scheduledMinutes / 2;
                // 시간: 신청 구간. 간주는 소정근로시간을 넘겨 인정하지 않는다(근로기준법 제58조 제1항 '소정근로시간')
                case HOUR -> Math.min(requestedMinutes, scheduledMinutes);
            };
        };
    }
}
