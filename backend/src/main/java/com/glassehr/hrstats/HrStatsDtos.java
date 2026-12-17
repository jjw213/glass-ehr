package com.glassehr.hrstats;

import java.time.LocalDate;
import java.util.List;

/**
 * 기본 인원현황(#293) 요청·응답. 기준일 인원은 확정 발령 이력(AppointmentService.assignmentsOn, DECISIONS #59)으로
 * 계산하므로 전보·퇴직이 반영된 과거 기준일도 맞다. 인원·입퇴사·이직률은 사내 운영 지표이고 법정 수치가 아니다.
 *
 * <p>이슈 본문의 '근로자 유형'은 사원 테이블에 별도 열이 없어 고용형태(공통코드 EMPLOYMENT_TYPE: 정규직·기간제·단시간)로
 * 집계한다(PR 본문에 적음).
 */
public final class HrStatsDtos {

    private HrStatsDtos() {
    }

    /** 부서 선택지(보는 범위 안의 부서만). */
    public record DeptOption(long deptId, String name) {
    }

    /** 사업장 선택지(사용 중 사업장). */
    public record SiteOption(String code, String name) {
    }

    /** 한 차원 값의 집계 행. code 는 공통코드 값(부서별 행은 DeptCount 씀). 이름은 공통코드 이름, 없으면 코드값. */
    public record CountRow(String code, String name, long count) {
    }

    /** 부서별 집계 행. */
    public record DeptCount(long deptId, String name, long count) {
    }

    /**
     * 기준일 인원현황. total 은 재직(ACTIVE)과 휴직(ON_LEAVE)을 합친 수이고, onLeaveCount 는 휴직자를 따로 표시한 수.
     * 퇴직자(그날 기준 RETIRED)는 세지 않는다.
     */
    public record HeadcountView(
            LocalDate asOf,
            long total,
            long onLeaveCount,
            List<DeptCount> byDept,
            List<CountRow> byEmploymentType,
            List<CountRow> bySite,
            List<CountRow> byGender,
            List<CountRow> byGrade,
            List<CountRow> byTitle,
            List<DeptOption> deptOptions,
            List<SiteOption> siteOptions) {
    }

    /** 인원 추이 한 달. headcount 는 그 달 말일 기준 인원(재직+휴직), netChange = 입사 - 퇴사. */
    public record MonthRow(String month, long headcount, long hires, long retirements, long netChange) {
    }

    /**
     * 기간 인원 추이. turnoverRatePercent = 기간 퇴사자 ÷ 평균 인원 × 100
     * (평균 인원 = 기간 중 각 달 말일 인원의 평균, 이슈 #293 정의). 소수 첫째 자리에서 반올림.
     */
    public record TrendsView(
            String from,
            String to,
            List<MonthRow> months,
            List<CountRow> retireReasons,
            long periodRetirements,
            double averageHeadcount,
            double turnoverRatePercent) {
    }

    /** 기준일 인원현황 조회 조건. deptId 없으면 보는 범위 전체(부서장 = 맡은 부서·하위, 인사담당 = 법인 전체). */
    public record HeadcountFilter(
            Long deptId,
            boolean includeSub,
            String employmentTypeCode,
            String siteCode,
            String gender,
            String gradeCode,
            String titleCode) {
    }

    /** CSV(엑셀에서 한글이 깨지지 않게 UTF-8 BOM) 내려받기 결과. 개인 데이터가 없는 집계라 다운로드 로그는 남기지 않는다. */
    public record Export(String fileName, String csv) {
    }
}