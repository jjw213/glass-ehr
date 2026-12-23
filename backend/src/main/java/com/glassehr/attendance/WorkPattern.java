package com.glassehr.attendance;

import com.glassehr.code.YnConverter;
import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.LocalDateTime;

/**
 * 근무유형(시업·종업, 휴게, 요일 구분, 1일·1주 소정근로시간). 테이블: V012__work_pattern.sql.
 * 시각은 자정부터의 분. 소정근로시간은 {@link WorkPatternRules}가 계산한 값을 저장한다.
 */
@Entity
@Table(name = "work_pattern")
public class WorkPattern {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "pattern_id", nullable = false, updatable = false)
    private Long patternId;

    /** 법인 코드(#125). PK 는 DB 에서 (enter_cd, pattern_id). pattern_id 는 전체에서 유일하므로 JPA 식별자는 pattern_id 로 둔다. */
    @Column(name = "enter_cd", nullable = false, updatable = false)
    private String enterCd;

    @Column(name = "pattern_code", nullable = false, updatable = false)
    private String patternCode;

    @Column(name = "pattern_name", nullable = false)
    private String patternName;

    @Column(name = "work_start_min", nullable = false)
    private Integer workStartMin;

    @Column(name = "work_end_min", nullable = false)
    private Integer workEndMin;

    @Column(name = "break_start_min")
    private Integer breakStartMin;

    @Column(name = "break_minutes", nullable = false)
    private Integer breakMinutes;

    @Column(name = "day_types", nullable = false)
    private String dayTypes;

    @Column(name = "daily_contract_minutes", nullable = false)
    private Integer dailyContractMinutes;

    @Column(name = "weekly_contract_minutes", nullable = false)
    private Integer weeklyContractMinutes;

    /** 적용 근로자 유형(#158, V044). V044 전에 만든 근무유형은 null(미지정). */
    @Enumerated(EnumType.STRING)
    @Column(name = "worker_type_code")
    private WorkerType workerType;

    /** 통상근로자 비교 기준으로 관리자가 지정한 근무유형(#158, V045). 판정 결과와 독립된 입력값이다. */
    @Convert(converter = YnConverter.class)
    @Column(name = "full_time_baseline_yn", nullable = false)
    private Boolean fullTimeBaseline;

    @Convert(converter = YnConverter.class)
    @Column(name = "use_yn", nullable = false)
    private Boolean active;

    /** 1주 시작 요일 덮어쓰기(#355, V112, ISO 1=월~7=일). null 이면 법인 기본값(EnterSettingKey.WEEK_START_DAY). */
    @Column(name = "week_start_dow")
    private Integer weekStartDow;

    @Column(name = "note")
    private String note;

    @Column(name = "created_at", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    @Column(name = "updated_at", nullable = false)
    private LocalDateTime updatedAt;

    protected WorkPattern() {
    }

    public WorkPattern(String enterCd, String patternCode, String patternName, WorkPatternRules.Spec spec,
            WorkPatternRules.Result computed, WorkerType workerType, boolean active, String note, LocalDateTime now) {
        this(enterCd, patternCode, patternName, spec, computed, workerType, false, active, note, now);
    }

    public WorkPattern(String enterCd, String patternCode, String patternName, WorkPatternRules.Spec spec,
            WorkPatternRules.Result computed, WorkerType workerType, boolean fullTimeBaseline, boolean active,
            String note, LocalDateTime now) {
        this.enterCd = enterCd;
        this.workerType = workerType;
        this.fullTimeBaseline = fullTimeBaseline;
        this.patternCode = patternCode;
        this.patternName = patternName;
        applySpec(spec, computed);
        this.active = active;
        this.note = note;
        this.createdAt = now;
        this.updatedAt = now;
    }

    void applySpec(WorkPatternRules.Spec spec, WorkPatternRules.Result computed) {
        this.workStartMin = spec.workStartMin();
        this.workEndMin = spec.workEndMin();
        this.breakStartMin = spec.breakStartMin();
        this.breakMinutes = spec.breakMinutes();
        this.dayTypes = spec.dayTypes();
        this.dailyContractMinutes = computed.dailyContractMinutes();
        this.weeklyContractMinutes = computed.weeklyContractMinutes();
    }

    public Integer getWeekStartDow() {
        return weekStartDow;
    }

    void changeWeekStartDow(Integer weekStartDow) {
        if (weekStartDow != null && (weekStartDow < 1 || weekStartDow > 7)) {
            throw new IllegalArgumentException("1주 시작 요일은 1(월)~7(일)이어야 해요: " + weekStartDow);
        }
        this.weekStartDow = weekStartDow;
    }

    void changeWorkerType(WorkerType workerType) {
        this.workerType = workerType;
    }

    void changeFullTimeBaseline(boolean fullTimeBaseline) {
        this.fullTimeBaseline = fullTimeBaseline;
    }

    void rename(String name, boolean active, String note, LocalDateTime now) {
        this.patternName = name;
        this.active = active;
        this.note = note;
        this.updatedAt = now;
    }

    public WorkPatternRules.Spec spec() {
        return new WorkPatternRules.Spec(workStartMin, workEndMin, breakStartMin, breakMinutes, dayTypes);
    }

    public Long getPatternId() {
        return patternId;
    }

    public String getEnterCd() {
        return enterCd;
    }

    public String getPatternCode() {
        return patternCode;
    }

    public String getPatternName() {
        return patternName;
    }

    public int getDailyContractMinutes() {
        return dailyContractMinutes;
    }

    public int getWeeklyContractMinutes() {
        return weeklyContractMinutes;
    }

    public WorkerType getWorkerType() {
        return workerType;
    }

    public boolean isFullTimeBaseline() {
        return Boolean.TRUE.equals(fullTimeBaseline);
    }

    public boolean isActive() {
        return Boolean.TRUE.equals(active);
    }

    public String getNote() {
        return note;
    }
}
