package com.glassehr.payroll;

import com.glassehr.auth.AuthUser;
import com.glassehr.code.CodeGroups;
import com.glassehr.code.CommonCode;
import com.glassehr.code.CommonCodeRepository;
import com.glassehr.payroll.InsuranceLeaveStore.Row;
import com.glassehr.tenant.EnterSettingKey;
import com.glassehr.tenant.EnterSettingMissingException;
import com.glassehr.tenant.EnterSettingService;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 4대보험 휴직 처리 기간(#493). 가입은 유지하고 휴직 기간만 부과·공제가 달라지는 상태를 보험별로 둔다
 * (국민연금 납부예외, 건강보험 납입고지 유예, 고용·산재보험 근로자 휴직 등 신고). 적용 제외(EXEMPT)와 뜻이 다르다.
 *
 * <p>휴직 발령과 연결: 회사 설정 {@link EnterSettingKey#PAY_INSURANCE_LEAVE_MODE}(1 자동 등록·기본, 2 제안만, 0 사용 안 함).
 * 휴직 발령 확정 → 보험별 행 생성(제안이면 PROPOSED), 복직 확정 → 종료일을 복직일 전날로, 휴직 취소 확정 → CANCELLED,
 * 복직 취소 확정 → 종료일을 발령의 휴직 종료 예정일로 되돌린다. 담당자가 고친 행(edited)은 발령이 바꾸지 않는다(고친 값 우선).
 *
 * <p>신고 기한은 {@link InsuranceLeaveReportDeadline}(legal_rate)로 계산한다. 육아휴직 건강보험 경감은 고정 비율이 아니라
 * 보수월액보험료 하한과의 차액이라(docs/legal-rate-seed-sources.md) 여기서는 경감 대상 표시만 한다.
 */
@Service
public class InsuranceLeaveService {

    /** 장기요양보험은 건강보험에 딸려 따로 두지 않는다. */
    static final List<String> INSURANCES = List.of("NATIONAL_PENSION", "HEALTH", "EMPLOYMENT", "INDUSTRIAL_ACCIDENT");
    static final Set<String> STATUSES = Set.of("ACTIVE", "PROPOSED", "CANCELLED");
    static final int MODE_OFF = 0;
    static final int MODE_AUTO = 1;
    static final int MODE_PROPOSE = 2;
    static final int MEMO_MAX = 200;
    static final int KIND_MAX = 30;
    /** 휴직 유형 공통코드의 처리방식(process_type) 중 육아휴직(AverageWageService·AppointmentLeavePeriodSource 와 같은 분류). */
    static final String PARENTAL = "PARENTAL_LEAVE";

    /** 등록·수정 요청. endDate 포함, 없으면 계속. reduction 은 건강보험만. */
    public record LeaveRequest(String insurance, String leaveKind, LocalDate startDate, LocalDate endDate,
            LocalDate reportDate, Boolean reduction, String memo, LocalDate installmentRequestDate) {
        public LeaveRequest(String insurance, String leaveKind, LocalDate startDate, LocalDate endDate,
                LocalDate reportDate, Boolean reduction, String memo) {
            this(insurance, leaveKind, startDate, endDate, reportDate, reduction, memo, null);
        }
    }

    /** 신고일 일괄 입력. */
    public record ReportRequest(List<Long> leaveIds, LocalDate reportDate) {
    }

    /** 발령 확정 한 건(AppointmentService 가 넘긴다). originalApptId 가 있으면 취소 발령. */
    public record AppointmentEvent(String enterCd, long empId, String type, long apptId, Long originalApptId,
            LocalDate effectiveDate, String leaveKind, LocalDate leaveStart, LocalDate leaveEnd) {
    }

    /**
     * 휴직 신고 탭 한 줄. reportDeadline 은 휴직 처리 시작일(사유 발생일) 기준 신고 기한(포함), 법령 데이터가 없으면 null.
     * overdue: 신고일이 비고 취소되지 않았는데 오늘이 기한을 지났다.
     */
    public record ReportItem(Row leave, LocalDate reportDeadline, boolean overdue) {
    }

    private final InsuranceLeaveStore store;
    private final PayEmpInfoStore empInfo;
    private final EnterSettingService settings;
    private final CommonCodeRepository codes;
    private final InsuranceLeaveReportDeadline deadlines;

    public InsuranceLeaveService(InsuranceLeaveStore store, PayEmpInfoStore empInfo, EnterSettingService settings,
            CommonCodeRepository codes, InsuranceLeaveReportDeadline deadlines) {
        this.store = store;
        this.empInfo = empInfo;
        this.settings = settings;
        this.codes = codes;
        this.deadlines = deadlines;
    }

    @Transactional(readOnly = true)
    public List<Row> list(AuthUser user, Long empId, boolean pendingReport) {
        if (empId != null) {
            requireEmp(user.enterCd(), empId);
        }
        return store.list(user.enterCd(), empId, pendingReport);
    }

    /** 휴직 신고 탭: 목록에 신고 기한과 기한 지남을 붙인다. */
    @Transactional(readOnly = true)
    public List<ReportItem> reportList(AuthUser user, boolean pendingReport) {
        String enterCd = user.enterCd();
        LocalDate today = deadlines.today();
        return store.list(enterCd, null, pendingReport).stream().map(r -> {
            LocalDate due = deadlines.deadline(enterCd, r.insurance(), r.startDate()).orElse(null);
            boolean overdue = due != null && r.reportDate() == null && !"CANCELLED".equals(r.status())
                    && today.isAfter(due);
            return new ReportItem(r, due, overdue);
        }).toList();
    }

    @Transactional
    public Row create(AuthUser user, long empId, LeaveRequest req) {
        String enterCd = user.enterCd();
        return store.find(enterCd, insertManual(enterCd, empId, req, user.loginId())).orElseThrow();
    }

    /** 직접 등록(화면·엑셀 가져오기 공통). 검증·겹침 오류는 {@link PayrollInputException}. */
    long insertManual(String enterCd, long empId, LeaveRequest req, String actor) {
        lockEmp(enterCd, empId);
        Row r = valid(new Row(0L, empId, null, null, null, null, null, null, null, null, false, "ACTIVE", null, null,
                null, false, null), req);
        noOverlap(enterCd, r);
        long id = store.insert(enterCd, r, actor);
        if (req.installmentRequestDate() != null) store.requestDate(enterCd, id, req.installmentRequestDate());
        return id;
    }

    /** 가져오기 미리보기 검사(저장하지 않음). 오류 문구를 돌려주고 없으면 null. */
    String checkManual(long empId, LeaveRequest req) {
        try {
            valid(new Row(0L, empId, null, null, null, null, null, null, null, null, false, "ACTIVE", null, null, null,
                    false, null), req);
            return null;
        } catch (PayrollInputException e) {
            return e.getMessage();
        }
    }

    /** 담당자 수정. 발령에서 만든 행이면 고친 표시를 남겨 이후 발령이 덮어쓰지 않게 하고, 제안 행은 적용으로 바꾼다. */
    @Transactional
    public Row update(AuthUser user, long id, LeaveRequest req) {
        String enterCd = user.enterCd();
        Row before = store.find(enterCd, id).orElseThrow(InsuranceLeaveService::notFound);
        Row cur = lockAndReload(enterCd, before);
        // 수정 요청에는 이전 종료일도 들어 있으므로 대기 중 변경된 행을 덮어쓰지 않는다.
        if (!before.equals(cur)) {
            throw PayrollInputException.conflict("휴직 처리가 변경됐어요. 새로 고침 후 다시 수정해 주세요");
        }
        Row base = new Row(cur.leaveId(), cur.empId(), cur.empNo(), cur.empName(), cur.insurance(), cur.leaveKind(),
                cur.startDate(), cur.endDate(), cur.plannedEndDate(), cur.reportDate(), cur.reduction(),
                "PROPOSED".equals(cur.status()) ? "ACTIVE" : cur.status(), cur.memo(), cur.sourceApptId(),
                cur.endedByApptId(), cur.sourceApptId() != null, cur.preReturnStatus());
        Row r = valid(base, req);
        noOverlap(enterCd, r);
        store.update(enterCd, r, user.loginId());
        if (!java.util.Objects.equals(cur.installmentRequestDate(), req.installmentRequestDate())) {
            store.requestDate(enterCd, id, req.installmentRequestDate());
        }
        return store.find(enterCd, id).orElseThrow();
    }

    /** 발령에서 만든 제안(PROPOSED)을 그대로 적용한다. 고친 표시는 남기지 않는다(이후 복직·취소 연동 계속). */
    @Transactional
    public Row accept(AuthUser user, long id) {
        String enterCd = user.enterCd();
        Row proposal = store.find(enterCd, id).orElseThrow(InsuranceLeaveService::notFound);
        Row cur = lockAndReload(enterCd, proposal);
        if (!"PROPOSED".equals(cur.status())) {
            throw PayrollInputException.conflict("제안 상태인 휴직 처리만 적용할 수 있어요");
        }
        Row r = withStatus(cur, "ACTIVE");
        noOverlap(enterCd, r);
        store.update(enterCd, r, user.loginId());
        return store.find(enterCd, id).orElseThrow();
    }

    @Transactional
    public void delete(AuthUser user, long id) {
        String enterCd = user.enterCd();
        Row cur = store.find(enterCd, id).orElseThrow(InsuranceLeaveService::notFound);
        lockEmp(enterCd, cur.empId());
        store.delete(enterCd, id);
    }

    /** 신고일 일괄 입력. 다른 법인·없는 id 가 하나라도 있으면 404(아무것도 바꾸지 않음). */
    @Transactional
    public List<Row> report(AuthUser user, ReportRequest req) {
        if (req == null || req.leaveIds() == null || req.leaveIds().isEmpty() || req.reportDate() == null) {
            throw PayrollInputException.badRequest("신고일과 휴직 처리 행을 골라 주세요");
        }
        String enterCd = user.enterCd();
        List<Row> rows = req.leaveIds().stream().distinct()
                .map(id -> store.find(enterCd, id).orElseThrow(InsuranceLeaveService::notFound)).toList();
        // 일괄 요청끼리 같은 순서로 잠그고, 대기 중 확정된 발령을 반영한 행을 다시 읽는다.
        rows.stream().map(Row::empId).distinct().sorted().forEach(empId -> lockEmp(enterCd, empId));
        for (Row row : rows) {
            Row current = store.find(enterCd, row.leaveId()).orElseThrow(InsuranceLeaveService::notFound);
            store.update(enterCd, withReport(current, req.reportDate()), user.loginId());
        }
        return rows.stream().map(r -> store.find(enterCd, r.leaveId()).orElseThrow()).toList();
    }

    // ---- 휴직 발령 연동 ----

    /** 회사 설정(값이 없으면 1 = 자동 등록). */
    int mode(String enterCd, LocalDate day) {
        try {
            return settings.value(enterCd, EnterSettingKey.PAY_INSURANCE_LEAVE_MODE, day);
        } catch (EnterSettingMissingException e) {
            return MODE_AUTO;
        }
    }

    /**
     * 발령 확정 후 호출(같은 트랜잭션). 휴직(LEAVE)·복직(RETURN)과 그 취소만 본다. 사용 안 함(0)이면 새 행을 만들지 않지만,
     * 이미 발령에서 만든 행의 복직·취소 연동은 계속 한다(설정을 끈 뒤 남은 행이 어긋나지 않게).
     */
    @Transactional
    public void onAppointmentConfirmed(AppointmentEvent ev, String actor) {
        if ("LEAVE".equals(ev.type())) {
            if (ev.originalApptId() == null) {
                register(ev, actor);
            } else {
                for (Row r : store.bySourceAppt(ev.enterCd(), ev.originalApptId())) {
                    if (!r.edited() && !"CANCELLED".equals(r.status())) {
                        store.update(ev.enterCd(), withStatus(r, "CANCELLED"), actor);
                    }
                }
            }
        } else if ("RETURN".equals(ev.type())) {
            if (ev.originalApptId() == null) {
                endByReturn(ev, actor);
            } else {
                for (Row r : store.byEndedAppt(ev.enterCd(), ev.originalApptId())) {
                    if (!r.edited()) {
                        // 복직으로 줄였거나(종료일) 없앤(CANCELLED) 것을 발령의 휴직 종료 예정일로 되돌린다
                        Row restored = withEnd(r, r.plannedEndDate(), null,
                                r.preReturnStatus() != null ? r.preReturnStatus() : r.status());
                        noOverlap(ev.enterCd(), restored);
                        store.update(ev.enterCd(), restored, actor);
                    }
                }
            }
        }
    }

    private void register(AppointmentEvent ev, String actor) {
        if (ev.leaveStart() == null) {
            return;
        }
        int mode = mode(ev.enterCd(), ev.leaveStart());
        if (mode == MODE_OFF) {
            return;
        }
        String status = mode == MODE_PROPOSE ? "PROPOSED" : "ACTIVE";
        boolean parental = PARENTAL.equals(processType(ev.enterCd(), ev.leaveKind()));
        List<PayEmpInfoStore.Insurance> quals = empInfo.insurances(ev.enterCd(), ev.empId());
        List<Row> existing = store.list(ev.enterCd(), ev.empId(), false);
        for (String ins : INSURANCES) {
            if (notCovered(quals, ins, ev.leaveStart())) {
                continue;
            }
            boolean clash = existing.stream().anyMatch(x -> x.insurance().equals(ins) && !"CANCELLED".equals(x.status())
                    && x.overlaps(ev.leaveStart(), ev.leaveEnd()));
            if (clash) {
                // 담당자가 먼저 넣은 같은 보험 기간이 있으면 그 값을 둔다
                continue;
            }
            store.insert(ev.enterCd(), new Row(0L, ev.empId(), null, null, ins, ev.leaveKind(), ev.leaveStart(),
                    ev.leaveEnd(), ev.leaveEnd(), null, parental && "HEALTH".equals(ins), status, null, ev.apptId(), null,
                    false, null), actor);
        }
    }

    /** 휴직 시작일에 그 보험 자격 이력이 있고 취득(ACQUIRED)이 아니면(상실·적용 제외) 휴직 처리할 가입이 없다. */
    private static boolean notCovered(List<PayEmpInfoStore.Insurance> quals, String ins, LocalDate day) {
        return quals.stream().filter(q -> q.insurance().equals(ins) && q.covers(day)).findFirst()
                .map(q -> !"ACQUIRED".equals(q.status())).orElse(false);
    }

    private void endByReturn(AppointmentEvent ev, String actor) {
        LocalDate lastDay = ev.effectiveDate().minusDays(1);
        for (Row r : store.list(ev.enterCd(), ev.empId(), false)) {
            if (r.sourceApptId() == null || r.edited() || "CANCELLED".equals(r.status())) {
                continue;
            }
            if (r.startDate().isAfter(lastDay)) {
                // 휴직 시작 전에 복직하면 휴직 처리 기간이 없다
                store.update(ev.enterCd(), withEnd(r, r.endDate(), ev.apptId(), "CANCELLED"), actor);
            } else if (r.endDate() == null || r.endDate().isAfter(lastDay)) {
                // 예정보다 일찍 복직: 복직일 전날까지(이미 끝난 앞 휴직 행은 그대로)
                store.update(ev.enterCd(), withEnd(r, lastDay, ev.apptId(), r.status()), actor);
            }
        }
    }

    private String processType(String enterCd, String code) {
        if (code == null) {
            return null;
        }
        return codes.findByEnterCdAndGroupCodeOrderBySortOrderAscCodeAsc(enterCd, CodeGroups.LEAVE_OF_ABSENCE_TYPE)
                .stream().filter(c -> code.equals(c.getCode())).map(CommonCode::getProcessType).findFirst()
                .orElse(code);
    }

    // ---- 검증 ----

    private Row valid(Row base, LeaveRequest r) {
        if (r == null || r.insurance() == null || !INSURANCES.contains(r.insurance())) {
            throw PayrollInputException.badRequest("보험을 골라 주세요(국민연금·건강보험·고용보험·산재보험)");
        }
        if (r.startDate() == null) {
            throw PayrollInputException.badRequest("휴직 처리 시작일을 넣어 주세요");
        }
        if (r.endDate() != null && r.endDate().isBefore(r.startDate())) {
            throw PayrollInputException.badRequest("종료일은 시작일과 같거나 뒤여야 해요");
        }
        boolean reduction = Boolean.TRUE.equals(r.reduction());
        if (reduction && !"HEALTH".equals(r.insurance())) {
            throw PayrollInputException.badRequest("경감 대상 표시는 건강보험만 할 수 있어요");
        }
        String memo = blankToNull(r.memo());
        if (memo != null && memo.length() > MEMO_MAX) {
            throw PayrollInputException.badRequest("메모는 " + MEMO_MAX + "자까지 넣을 수 있어요");
        }
        String kind = blankToNull(r.leaveKind());
        if (kind != null && kind.length() > KIND_MAX) {
            throw PayrollInputException.badRequest("휴직 유형은 " + KIND_MAX + "자까지 넣을 수 있어요");
        }
        if (r.installmentRequestDate() != null && (!"HEALTH".equals(r.insurance()) || r.endDate() == null
                || !r.installmentRequestDate().isAfter(r.endDate()))) {
            throw PayrollInputException.badRequest("분납 신청일은 건강보험 휴직 종료 후 날짜로 입력해 주세요");
        }
        return new Row(base.leaveId(), base.empId(), base.empNo(), base.empName(), r.insurance(), kind, r.startDate(),
                r.endDate(), base.plannedEndDate(), r.reportDate(), reduction, base.status(), memo, base.sourceApptId(),
                base.endedByApptId(), base.edited(), base.preReturnStatus());
    }

    private void noOverlap(String enterCd, Row r) {
        if ("CANCELLED".equals(r.status())) {
            return;
        }
        boolean clash = store.list(enterCd, r.empId(), false).stream()
                .anyMatch(x -> x.leaveId() != r.leaveId() && x.insurance().equals(r.insurance())
                        && !"CANCELLED".equals(x.status()) && x.overlaps(r.startDate(), r.endDate()));
        if (clash) {
            throw PayrollInputException.conflict("같은 보험의 휴직 처리 기간이 겹쳐요");
        }
    }

    private Row lockAndReload(String enterCd, Row row) {
        lockEmp(enterCd, row.empId());
        return store.find(enterCd, row.leaveId()).orElseThrow(InsuranceLeaveService::notFound);
    }

    private void requireEmp(String enterCd, long empId) {
        empInfo.employee(enterCd, empId).orElseThrow(InsuranceLeaveService::notFound);
    }

    private void lockEmp(String enterCd, long empId) {
        requireEmp(enterCd, empId);
        empInfo.lockEmployee(enterCd, empId);
    }

    private static Row withStatus(Row r, String status) {
        return new Row(r.leaveId(), r.empId(), r.empNo(), r.empName(), r.insurance(), r.leaveKind(), r.startDate(),
                r.endDate(), r.plannedEndDate(), r.reportDate(), r.reduction(), status, r.memo(), r.sourceApptId(),
                r.endedByApptId(), r.edited(), r.preReturnStatus());
    }

    private static Row withEnd(Row r, LocalDate end, Long endedBy, String status) {
        return new Row(r.leaveId(), r.empId(), r.empNo(), r.empName(), r.insurance(), r.leaveKind(), r.startDate(), end,
                r.plannedEndDate(), r.reportDate(), r.reduction(), status, r.memo(), r.sourceApptId(), endedBy,
                r.edited(), endedBy != null && "CANCELLED".equals(status) ? r.status() : null);
    }

    private static Row withReport(Row r, LocalDate reportDate) {
        return new Row(r.leaveId(), r.empId(), r.empNo(), r.empName(), r.insurance(), r.leaveKind(), r.startDate(),
                r.endDate(), r.plannedEndDate(), reportDate, r.reduction(), r.status(), r.memo(), r.sourceApptId(),
                r.endedByApptId(), r.edited(), r.preReturnStatus());
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }

    private static PayrollInputException notFound() {
        return PayrollInputException.notFound("휴직 처리 기간을 찾을 수 없어요");
    }
}
