package com.glassehr.attendance;

import com.glassehr.attendance.WorkHoursCalculator.LeaveKind;
import com.glassehr.code.YnConverter;
import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Table;
import java.io.Serializable;
import java.time.LocalDate;
import java.util.Objects;

/**
 * 휴가 신청의 휴가일 하루(#34, V080 leave_request_day). 기간 중 소정근로일만 행이 있다(휴일·휴무일은 휴가일이 아니다).
 * 유급 여부는 출산전후휴가 승인 시 현재 유효한 선행 신청을 기준으로 다시 배분할 수 있다.
 */
@Entity
@Table(name = "leave_request_day")
@IdClass(LeaveRequestDay.Key.class)
public class LeaveRequestDay {

    @Id
    @Column(name = "enter_cd", nullable = false, updatable = false)
    private String enterCd;

    @Id
    @Column(name = "request_id", nullable = false, updatable = false)
    private Long requestId;

    @Id
    @Column(name = "leave_date", nullable = false, updatable = false)
    private LocalDate leaveDate;

    @Enumerated(EnumType.STRING)
    @Column(name = "leave_kind", nullable = false, updatable = false)
    private LeaveKind leaveKind;

    /** 휴가로 인정하는 소정근로 분(반차면 절반). 근로시간 집계(#29)가 쓴다. */
    @Column(name = "leave_minutes", nullable = false, updatable = false)
    private Integer leaveMinutes;

    @Column(name = "days_num", nullable = false, updatable = false)
    private Long daysNum;

    @Column(name = "days_den", nullable = false, updatable = false)
    private Long daysDen;

    /** 그날 유급 여부(V082). 법정휴가는 legal_rate 유급 일수까지만 유급이라 날마다 둔다(#36). */
    @Convert(converter = YnConverter.class)
    @Column(name = "paid_yn", nullable = false)
    private Boolean paid;

    protected LeaveRequestDay() {
    }

    public LeaveRequestDay(String enterCd, long requestId, LocalDate leaveDate, LeaveKind leaveKind, int leaveMinutes,
            long daysNum, long daysDen, boolean paid) {
        this.enterCd = enterCd;
        this.requestId = requestId;
        this.leaveDate = leaveDate;
        this.leaveKind = leaveKind;
        this.leaveMinutes = leaveMinutes;
        this.daysNum = daysNum;
        this.daysDen = daysDen;
        this.paid = paid;
    }

    /** 유급 휴가일(테스트 편의). */
    LeaveRequestDay(String enterCd, long requestId, LocalDate leaveDate, LeaveKind leaveKind, int leaveMinutes,
            long daysNum, long daysDen) {
        this(enterCd, requestId, leaveDate, leaveKind, leaveMinutes, daysNum, daysDen, true);
    }

    public String getEnterCd() { return enterCd; }
    public Long getRequestId() { return requestId; }
    public LocalDate getLeaveDate() { return leaveDate; }
    public LeaveKind getLeaveKind() { return leaveKind; }
    public int getLeaveMinutes() { return leaveMinutes; }
    public long getDaysNum() { return daysNum; }
    public long getDaysDen() { return daysDen; }
    public boolean isPaid() { return Boolean.TRUE.equals(paid); }

    void setPaid(boolean paid) { this.paid = paid; }

    public static class Key implements Serializable {
        private String enterCd;
        private Long requestId;
        private LocalDate leaveDate;

        protected Key() {
        }

        public Key(String enterCd, Long requestId, LocalDate leaveDate) {
            this.enterCd = enterCd;
            this.requestId = requestId;
            this.leaveDate = leaveDate;
        }

        @Override
        public boolean equals(Object o) {
            return o instanceof Key k && Objects.equals(enterCd, k.enterCd) && Objects.equals(requestId, k.requestId)
                    && Objects.equals(leaveDate, k.leaveDate);
        }

        @Override
        public int hashCode() {
            return Objects.hash(enterCd, requestId, leaveDate);
        }
    }
}
