package com.glassehr.attendance;

import com.glassehr.attendance.AttendanceMonthCloseMapper.ClosedEmp;
import com.glassehr.attendance.AttendanceMonthCloseMapper.ExtEmpNo;
import com.glassehr.attendance.AttendanceMonthCloseService.Confirmed;
import com.glassehr.employee.EmployeeCsv;
import com.glassehr.tenant.ModulePolicies;
import com.glassehr.tenant.TenantModuleResolver;
import com.glassehr.tenant.TenantModules;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.YearMonth;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 근태 월 마감 급여 연계 자료 내보내기(#427). 급여를 구독하지 않은 고객사가 마감 확정본(V083·V128)을 외부 급여 프로그램에
 * 넣을 수 있게 사원별 일수·시간을 CSV(UTF-8 BOM, 엑셀로 열림 — 2026-11-13 결정 '엑셀 = CSV')로 만든다. 금액은 없다.
 * <p>
 * 근태 모듈 소속이라 급여가 꺼져 있어도 동작하고 급여 모듈 코드를 부르지 않는다(한 방향 의존). 허용: 급여 구독 중이면 항상,
 * 아니면 운영자 정책 {@link ModulePolicies#EXPORT_WITHOUT_PAYROLL}(#414). 마감(CLOSED)된 달의 마지막 확정본만 — 담당자
 * 수정 값(#315)은 마감 때 확정본에 이미 반영돼 있다.
 */
@Service
public class PayrollLinkExportService {

    /** 시간 표시: 분 정수 / 시간 소수. */
    public enum Unit { MINUTE, HOUR }

    /** 시간 소수 자릿수. 외부 프로그램 입력용 표시 변환일 뿐 계산 기준이 아니다(원값은 분 정수, 법정 수치 아님). */
    static final int HOUR_SCALE = 2;

    public record Export(String fileName, String csv, List<Long> empIds) {
    }

    private final AttendanceMonthCloseService closes;
    private final AttendanceMonthCloseMapper mapper;
    private final TenantModuleResolver modules;
    private final ModulePolicies policies;

    public PayrollLinkExportService(AttendanceMonthCloseService closes, AttendanceMonthCloseMapper mapper,
            TenantModuleResolver modules, ModulePolicies policies) {
        this.closes = closes;
        this.mapper = mapper;
        this.modules = modules;
        this.policies = policies;
    }

    /** 이 고객사가 급여 연계 자료를 내려받을 수 있는지. 급여 구독이면 항상, 아니면 운영자 정책. */
    @Transactional(readOnly = true)
    public boolean allowed(String tenantId) {
        if (modules.enabledModules(tenantId).contains(TenantModules.PAYROLL)) {
            return true;
        }
        return policies.policy(tenantId, TenantModules.PAYROLL).exportWithoutPayroll();
    }

    /** 허용되지 않으면 403, 마감 전·해제 중이면 409({@link AttendanceMonthCloseService#confirmed}). */
    @Transactional(readOnly = true)
    public Export export(String tenantId, String enterCd, YearMonth month, Unit unit, boolean externalNo) {
        if (!allowed(tenantId)) {
            throw new AttendanceException(HttpStatus.FORBIDDEN, "급여 연계 자료 내보내기가 허용되지 않은 회사예요", List.of());
        }
        Confirmed c = closes.confirmed(enterCd, month, null);
        Map<Long, String> ext = new HashMap<>();
        if (externalNo) {
            for (ExtEmpNo e : mapper.extEmpNos(enterCd)) {
                ext.put(e.empId(), e.extEmpNo());
            }
        }
        String u = unit == Unit.HOUR ? "(시간)" : "(분)";
        StringBuilder sb = new StringBuilder("﻿");
        sb.append(externalNo ? "외부 사번" : "사번").append(",성명,귀속월,소정근로일수,근로일수,결근일수,반일 결근일수,"
                + "지각일수,조퇴일수,종일 휴가일수,반차·시간 휴가일수,")
                .append(String.join(",", List.of("휴가 시간", "근로시간", "소정근로시간", "소정외 근로시간", "연장근로시간",
                        "야간근로시간", "휴일근로시간(8시간 이내)", "휴일근로시간(8시간 초과)").stream().map(h -> h + u).toList()))
                .append(",마감 차수\r\n");
        for (ClosedEmp e : c.employees()) {
            // 외부 사번 매핑이 없으면 Glass HR 사번 그대로(V113 외부 근태 가져오기와 같은 규칙).
            String no = externalNo ? ext.getOrDefault(e.empId(), e.empNo()) : e.empNo();
            sb.append(EmployeeCsv.cell(no)).append(',')
                    .append(EmployeeCsv.cell(e.empName())).append(',')
                    .append(month).append(',')
                    .append(e.scheduledDays()).append(',')
                    .append(e.workedDays()).append(',')
                    .append(days(e.absentDays())).append(',')
                    .append(days(e.halfAbsentDays())).append(',')
                    .append(days(e.lateDays())).append(',')
                    .append(days(e.earlyLeaveDays())).append(',')
                    .append(days(e.leaveDays())).append(',')
                    .append(days(e.partialLeaveDays())).append(',')
                    .append(time(e.leaveMinutes(), unit)).append(',')
                    .append(time(e.recognizedMinutes(), unit)).append(',')
                    .append(time(e.regularMinutes(), unit)).append(',')
                    .append(time(e.extraMinutes(), unit)).append(',')
                    .append(time(e.overtimeMinutes(), unit)).append(',')
                    .append(time(e.nightMinutes(), unit)).append(',')
                    .append(time(e.holidayMinutes(), unit)).append(',')
                    .append(time(e.holidayExcessMinutes(), unit)).append(',')
                    .append(c.closeSeq())
                    .append("\r\n");
        }
        String file = "payroll-link-" + month + ".csv";
        return new Export(file, sb.toString(), c.employees().stream().map(ClosedEmp::empId).toList());
    }

    /** V128 전 확정본은 일수를 모른다 → 빈 칸(지어내지 않는다). */
    private static String days(Integer v) {
        return v == null ? "" : v.toString();
    }

    /** 분 정수 그대로 또는 시간 소수(분 ÷ 60, 소수 둘째 자리 반올림 — 표시 변환). */
    static String time(int minutes, Unit unit) {
        if (unit != Unit.HOUR) {
            return Integer.toString(minutes);
        }
        return BigDecimal.valueOf(minutes).divide(BigDecimal.valueOf(60), HOUR_SCALE, RoundingMode.HALF_UP)
                .toPlainString();
    }
}
