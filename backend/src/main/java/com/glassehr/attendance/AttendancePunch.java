package com.glassehr.attendance;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 출퇴근 원시 기록(#28, docs/attendance-punch-design.md). 테이블: V021__attendance_punch.sql.
 * 근로기준법 제48조(임금대장)·시행령 제27조의 근로시간 기재의 원자료가 되므로 추가만 한다.
 * 모든 칼럼이 {@code updatable = false} 이고 setter 가 없다. 정정은 별도 정정 행으로 한다(별도 이슈).
 * 시각은 서버 시각(Asia/Seoul, 시간대 없는 지역 시각)이다.
 */
@Entity
@Table(name = "attendance_punch")
public class AttendancePunch {

    /** 출근·퇴근. V021 ck_punch_type 과 같다. */
    public enum Type { IN, OUT }

    /** 기록 당시 판정(막지 않고 저장, 관리자 확인 대상). V021 ck_punch_check 와 같다. null 은 정상. */
    public enum Check { DUPLICATE_IN, OUT_WITHOUT_IN }

    /**
     * 기록 경로. V095 ck_punch_source 와 같다. WEB = 기존 웹 버튼, MOBILE_WEB = 휴대폰 브라우저 GPS(#73),
     * IOS·ANDROID = 나중의 앱(API 칸만 두고 지금은 받지 않는다). 관리자 대리 입력은 정정 이슈에서 추가한다.
     * IMPORT = 외부 근태 가져오기(#356, V113). 가져오기 확정으로만 저장하고 출퇴근 요청으로는 받지 않는다.
     */
    public enum Source { WEB, MOBILE_WEB, IOS, ANDROID, IMPORT }

    /**
     * 휴대폰 GPS 판정(#73, V095 ck_punch_geo_status). WEB 기록은 null.
     * INSIDE 반경 안 / OUTSIDE 반경 밖 / UNCERTAIN 정확도 기준 미달(재측정 후에도) / NO_CONSENT 위치 동의 없음
     * / UNAVAILABLE 권한 거부·측정 실패 / NO_SITE 사업장 좌표 미등록. INSIDE 밖은 모두 관리자 확인 대상.
     */
    public enum GeoStatus { INSIDE, OUTSIDE, UNCERTAIN, NO_CONSENT, UNAVAILABLE, NO_SITE }

    /** 위치 판정 결과(좌표 원문은 담지 않는다 — 좌표는 attendance_punch_location 에만). */
    public record Geo(String siteCode, GeoStatus status, Integer distanceM, Integer accuracyM,
            LocalDateTime measuredAt, boolean mocked) {
    }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "punch_id", nullable = false, updatable = false)
    private Long punchId;

    /** 법인 코드(#126). 사원과 같은 법인. PK 는 DB 에서 (enter_cd, punch_id). */
    @Column(name = "enter_cd", nullable = false, updatable = false)
    private String enterCd;

    @Column(name = "emp_id", nullable = false, updatable = false)
    private Long empId;

    @Enumerated(EnumType.STRING)
    @Column(name = "punch_type", nullable = false, updatable = false)
    private Type type;

    @Column(name = "punched_at", nullable = false, updatable = false)
    private LocalDateTime punchedAt;

    @Column(name = "work_date", nullable = false, updatable = false)
    private LocalDate workDate;

    @Column(name = "client_time", updatable = false)
    private LocalDateTime clientTime;

    @Enumerated(EnumType.STRING)
    @Column(name = "punch_check", updatable = false)
    private Check check;

    @Enumerated(EnumType.STRING)
    @Column(name = "source", nullable = false, updatable = false)
    private Source source;

    @Column(name = "created_by", nullable = false, updatable = false)
    private String createdBy;

    @Column(name = "created_at", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    @Column(name = "site_code", updatable = false)
    private String siteCode;

    @Enumerated(EnumType.STRING)
    @Column(name = "geo_status", updatable = false)
    private GeoStatus geoStatus;

    @Column(name = "distance_m", updatable = false)
    private Integer distanceM;

    @Column(name = "accuracy_m", updatable = false)
    private Integer accuracyM;

    @Column(name = "measured_at", updatable = false)
    private LocalDateTime measuredAt;

    @Column(name = "mocked_yn", nullable = false, updatable = false)
    private String mockedYn = "N";

    protected AttendancePunch() {
    }

    /** 휴대폰 GPS 기록(#73). geo 는 판정 결과만(좌표 원문 제외). */
    public AttendancePunch(String enterCd, long empId, Type type, LocalDateTime serverNow, LocalDateTime clientTime,
            Check check, Source source, String createdBy, Geo geo) {
        this(enterCd, empId, type, serverNow, clientTime, check, source, createdBy);
        this.siteCode = geo.siteCode();
        this.geoStatus = geo.status();
        this.distanceM = geo.distanceM();
        this.accuracyM = geo.accuracyM();
        this.measuredAt = geo.measuredAt();
        this.mockedYn = geo.mocked() ? "Y" : "N";
    }

    public AttendancePunch(String enterCd, long empId, Type type, LocalDateTime serverNow, LocalDateTime clientTime,
            Check check, Source source, String createdBy) {
        this.enterCd = enterCd;
        this.empId = empId;
        this.type = type;
        this.punchedAt = serverNow;
        this.workDate = serverNow.toLocalDate();
        this.clientTime = clientTime;
        this.check = check;
        this.source = source;
        this.createdBy = createdBy;
        this.createdAt = serverNow;
    }

    public Long getPunchId() { return punchId; }
    public String getEnterCd() { return enterCd; }
    public Long getEmpId() { return empId; }
    public Type getType() { return type; }
    public LocalDateTime getPunchedAt() { return punchedAt; }
    public LocalDate getWorkDate() { return workDate; }
    public LocalDateTime getClientTime() { return clientTime; }
    public Check getCheck() { return check; }
    public Source getSource() { return source; }
    public String getCreatedBy() { return createdBy; }
    public String getSiteCode() { return siteCode; }
    public GeoStatus getGeoStatus() { return geoStatus; }
    public Integer getDistanceM() { return distanceM; }
    public Integer getAccuracyM() { return accuracyM; }
    public LocalDateTime getMeasuredAt() { return measuredAt; }
    public boolean isMocked() { return "Y".equals(mockedYn); }
}
