package com.glassehr.attendance;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;

/** 연차 사용 촉진 통지 API 요청·응답(#35). */
public final class AnnualLeavePromotionDtos {

    private AnnualLeavePromotionDtos() {
    }

    /** 사용 시기 지정 최대 일수(요청 크기 보호용, 법정 수치 아님). */
    static final int MAX_DATES = 400;

    /**
     * 통지 발송. 2차(SECOND)는 회사가 지정하는 사용 시기(useDates)가 필요하다.
     *
     * @param track 1년 미만 촉구 후 발생분은 UNDER_ONE_YEAR_LATE
     */
    public record SendRequest(@NotNull Long empId, @NotNull AnnualLeavePromotionRules.Track track,
            @NotNull LocalDate useEndDate, @NotNull Stage stage, @NotNull DeliveryMethod deliveryMethod,
            @Size(max = MAX_DATES) List<LocalDate> useDates) {
    }

    /** 수신 확인. 서면(PAPER)은 인사담당이 수령일을 적고, 전자(ELECTRONIC)는 사원 본인이 확인한다(날짜 없음 = 지금). */
    public record ReceiptRequest(LocalDate receivedDate) {
    }

    /** 사원의 사용 시기 제출(1차 통지에 대한 회신). */
    public record PlanRequest(@NotNull @Size(min = 1, max = MAX_DATES) List<LocalDate> useDates) {
    }

    public enum Stage { FIRST, SECOND }

    public enum DeliveryMethod { PAPER, ELECTRONIC }

    public record NoticeView(long noticeId, long empId, String track, LocalDate useEndDate, String stage,
            String unusedDays, LocalDate deadlineFrom, LocalDate deadlineTo, String noticeText, String deliveryMethod,
            OffsetDateTime sentAt, String sentBy, OffsetDateTime receivedAt, String receiptRecordedBy,
            LocalDate replyDeadline, OffsetDateTime planSubmittedAt, List<LocalDate> useDates) {
    }

    /**
     * 사원의 촉진 대상 묶음(같은 사용기간·트랙) 하나와 통지 상태.
     *
     * @param overdue FIRST_NOT_SENT(1차 기한 지남·미통지) / SECOND_NOT_SENT(2차 기한 지남·미통보) / null
     */
    public record TargetView(long empId, String empNo, String name, String track, LocalDate useEndDate,
            String unusedDays, LocalDate firstNoticeFrom, LocalDate firstNoticeTo, LocalDate secondNoticeDeadline,
            NoticeView firstNotice, NoticeView secondNotice, boolean secondRequired, String overdue) {
    }
}
