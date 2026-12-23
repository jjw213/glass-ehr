package com.glassehr.attendance;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/**
 * 연차 사용 촉진 통지 기록(V081). SQL: resources/mapper/attendance/AnnualLeavePromotionMapper.xml
 * 모든 SQL 에 법인(enterCd) 조건을 건다(#126). 행은 지우지 않는다.
 */
@Mapper
public interface AnnualLeavePromotionMapper {

    /** 한 사원의 통지, 사용기간 마지막 날·차수 순. */
    List<NoticeRow> findByEmp(@Param("enterCd") String enterCd, @Param("empId") long empId);

    /** 사용기간 마지막 날이 from 이후인 법인 전체 통지(대상·미통지자 목록용). */
    List<NoticeRow> findFrom(@Param("enterCd") String enterCd, @Param("from") LocalDate from);

    Optional<NoticeRow> findNotice(@Param("enterCd") String enterCd, @Param("noticeId") long noticeId);

    /** 행 잠금(수신 확인·사용 시기 제출 동시 처리 방지). */
    Optional<NoticeRow> findByIdForUpdate(@Param("enterCd") String enterCd, @Param("noticeId") long noticeId);

    Optional<NoticeRow> findOne(@Param("enterCd") String enterCd, @Param("empId") long empId,
            @Param("track") String track, @Param("useEndDate") LocalDate useEndDate, @Param("stage") String stage);

    int insert(@Param("enterCd") String enterCd, @Param("row") NoticeRow row);

    /** 수신 기록. 이미 수신 기록이 있으면 0. */
    int markReceived(@Param("enterCd") String enterCd, @Param("noticeId") long noticeId,
            @Param("receivedAt") LocalDateTime receivedAt, @Param("recordedBy") String recordedBy,
            @Param("replyDeadline") LocalDate replyDeadline);

    /** 사용 시기 제출 기록. 이미 제출했으면 0. */
    int markPlanSubmitted(@Param("enterCd") String enterCd, @Param("noticeId") long noticeId,
            @Param("submittedAt") LocalDateTime submittedAt);

    /** 통지문 PDF 보관본 연결(#303, V109). 이미 연결돼 있으면 0(바꾸지 않는다). */
    int setDocIssue(@Param("enterCd") String enterCd, @Param("noticeId") long noticeId,
            @Param("issueId") long issueId);

    /** 통지의 통지문 PDF 보관본(doc_issue). 통지가 없거나 보관본이 없으면 빈 값. */
    Optional<Long> findDocIssue(@Param("enterCd") String enterCd, @Param("noticeId") long noticeId);

    int insertDate(@Param("enterCd") String enterCd, @Param("noticeId") long noticeId,
            @Param("useDate") LocalDate useDate);

    List<LocalDate> findDates(@Param("enterCd") String enterCd, @Param("noticeId") long noticeId);

    /** 사원의 제출 완료 계획 및 2차 지정에 저장된 사용 시기. */
    List<LocalDate> findPlannedDates(@Param("enterCd") String enterCd, @Param("empId") long empId,
            @Param("from") LocalDate from, @Param("to") LocalDate to);

    /**
     * 2차 지정 통보(SECOND)로 회사가 사용 시기로 지정한 날(지정일)인 사원과 그 통지(#291).
     * empId 가 null 이면 법인 전체. 같은 사원·날짜가 여러 통지에 있으면 가장 최근 통지 하나.
     */
    List<DesignatedRow> findDesignated(@Param("enterCd") String enterCd, @Param("empId") Long empId,
            @Param("date") LocalDate date);

    /** 지정일 한 건: 사원과 2차 통지 ID. */
    record DesignatedRow(long empId, long noticeId) {
    }

    /**
     * 통지 한 건. 미사용 일수 = unusedDaysNum / unusedDaysDen(발송 당시).
     *
     * @param stage          FIRST(1차 촉구) / SECOND(2차 지정 통보)
     * @param deadlineFrom   1차 통지 가능 기간 시작(2차는 null)
     * @param deadlineTo     1차 통지 가능 기간 끝 또는 2차 통보 기한
     * @param deliveryMethod PAPER / ELECTRONIC
     */
    record NoticeRow(Long noticeId, long empId, String track, LocalDate useEndDate, String stage,
            long unusedDaysNum, long unusedDaysDen, LocalDate deadlineFrom, LocalDate deadlineTo, String noticeText,
            String deliveryMethod, LocalDateTime sentAt, String sentBy, LocalDateTime receivedAt,
            String receiptRecordedBy, LocalDate replyDeadline, LocalDateTime planSubmittedAt) {
    }
}
