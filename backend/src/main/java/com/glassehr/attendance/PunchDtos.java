package com.glassehr.attendance;

import jakarta.validation.constraints.NotNull;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.List;

/** 출퇴근 기록 API(#28) 요청·응답. 시각은 Asia/Seoul 오프셋(+09:00)을 붙여 돌려준다. */
public final class PunchDtos {

    static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");

    private PunchDtos() {
    }

    static OffsetDateTime seoul(LocalDateTime t) {
        return t == null ? null : t.atZone(SEOUL).toOffsetDateTime();
    }

    /**
     * @param type       IN(출근) / OUT(퇴근)
     * @param clientTime 단말 시각(선택, 참고용으로만 저장 — 기록 시각은 서버 시각)
     */
    public record PunchRequest(@NotNull(message = "출근(IN)인지 퇴근(OUT)인지 보내 주세요") AttendancePunch.Type type,
            OffsetDateTime clientTime, AttendancePunch.Source source, Location location, Boolean mocked,
            String locationError, Boolean retried) {

        /** 기존 웹 버튼(#28) 요청: 위치 없이 WEB 으로 기록. */
        public PunchRequest(AttendancePunch.Type type, OffsetDateTime clientTime) {
            this(type, clientTime, null, null, null, null, null);
        }
    }

    /**
     * 휴대폰 GPS 측정값(#73). 화면은 위도·경도·정확도·측정 시각만 보낸다. 반경 판정은 서버가 한다.
     * 동의가 없으면 화면은 위치를 요청하지 않고 이 값을 보내지 않는다(보내도 서버가 버린다).
     *
     * @param accuracy   단말이 보고한 정확도(m, 68% 신뢰 반경)
     * @param measuredAt 단말 측정 시각(참고용)
     */
    public record Location(Double latitude, Double longitude, Double accuracy, OffsetDateTime measuredAt) {
    }

    /**
     * geoStatus·distanceM·accuracyM: 휴대폰 GPS 판정(#73). 웹 기록은 null. geoMessage 는 관리자 확인 대상일 때 안내.
     */
    public record PunchView(long punchId, AttendancePunch.Type type, OffsetDateTime punchedAt, LocalDate workDate,
            AttendancePunch.Check check, String checkMessage, AttendancePunch.Source source,
            AttendancePunch.GeoStatus geoStatus, Integer distanceM, Integer accuracyM, String geoMessage) {

        static PunchView of(AttendancePunch p) {
            return new PunchView(p.getPunchId(), p.getType(), seoul(p.getPunchedAt()), p.getWorkDate(), p.getCheck(),
                    PunchRules.message(p.getCheck()), p.getSource(), p.getGeoStatus(), p.getDistanceM(),
                    p.getAccuracyM(), MobileGpsService.message(p.getGeoStatus()));
        }

        /** 웹 기록(위치 판정 없음). */
        public PunchView(long punchId, AttendancePunch.Type type, OffsetDateTime punchedAt, LocalDate workDate,
                AttendancePunch.Check check, String checkMessage) {
            this(punchId, type, punchedAt, workDate, check, checkMessage, AttendancePunch.Source.WEB, null, null, null,
                    null);
        }
    }

    /**
     * 정확도가 기준보다 나빠 기록하지 않고 재측정을 안내한다(#73, HTTP 202). 다시 잴 때 retried=true 로 보내면
     * 그때도 나쁘면 UNCERTAIN 으로 기록한다.
     */
    public record RetryView(boolean retry, int accuracyM, int limitM, String message) {
    }

    /**
     * 휴대폰 GPS 출퇴근 상태(#73). enabled = 오늘 적용 정책이 타각 + 휴대폰 GPS 사용. consented = 현재 문안에 동의함
     * (화면은 동의했을 때만 위치를 요청한다). 이 정책인 사원은 휴대폰 화면에서만 출퇴근 버튼을 본다.
     */
    public record MobileGpsView(boolean enabled, boolean consented, String consentVersion, Integer accuracyLimitM,
            boolean outsideAllowed) {
    }

    /** 시각 구간 [start, end). */
    public record Span(OffsetDateTime start, OffsetDateTime end) {
    }

    /**
     * 오늘 적용 실적 방식이 간주(SCHEDULE, #285)일 때 근태 집계와 같은 규칙으로 정한 오늘 근무 구간(#333, 저장하지 않음).
     * 화면은 출퇴근 기록 대신 works 에서 breaks 를 뺀 구간을 serverNow 까지 세어 경과 시간으로 보인다.
     *
     * @param workday         소정근로일이고 근무 구간이 있는지(휴일·휴무일·종일 휴가면 false — 화면은 '근무일 아님')
     * @param works           근무일정 구간(승인된 반차·근태 예외 반영, 승인된 연장·휴일근로 구간 포함)
     * @param breaks          그날 휴게 구간
     * @param contractMinutes 그날 소정근로 분(근무유형)
     */
    public record DeemedView(boolean workday, List<Span> works, List<Span> breaks, int contractMinutes) {
    }

    /**
     * 오늘(서버 날짜) 내 출퇴근 요약. 화면은 {@code serverNow}로 단말 시계 차이를 보정해 경과 시간을 센다.
     *
     * @param elapsedMinutes 첫 출근부터 serverNow(근무 중) 또는 마지막 퇴근까지의 분. 표시용(휴게 미공제, 근로시간 산정값 아님)
     */
    public record TodayView(OffsetDateTime serverNow, LocalDate workDate, OffsetDateTime firstInAt,
            OffsetDateTime lastOutAt, boolean working, Long elapsedMinutes, List<PunchView> punches,
            MobileGpsView mobileGps, DeemedView deemed) {

        /** 오늘 적용 실적 방식이 타각(또는 정책 없음)인 사원. */
        public TodayView(OffsetDateTime serverNow, LocalDate workDate, OffsetDateTime firstInAt,
                OffsetDateTime lastOutAt, boolean working, Long elapsedMinutes, List<PunchView> punches,
                MobileGpsView mobileGps) {
            this(serverNow, workDate, firstInAt, lastOutAt, working, elapsedMinutes, punches, mobileGps, null);
        }

        /** 휴대폰 GPS 를 쓰지 않는 사원. */
        public TodayView(OffsetDateTime serverNow, LocalDate workDate, OffsetDateTime firstInAt,
                OffsetDateTime lastOutAt, boolean working, Long elapsedMinutes, List<PunchView> punches) {
            this(serverNow, workDate, firstInAt, lastOutAt, working, elapsedMinutes, punches,
                    new MobileGpsView(false, false, MobileGpsService.CONSENT_VERSION, null, true));
        }
    }
}
