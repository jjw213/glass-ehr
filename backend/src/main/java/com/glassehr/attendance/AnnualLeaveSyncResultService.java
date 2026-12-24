package com.glassehr.attendance;

import com.glassehr.attendance.AnnualLeaveFiscalYear.LeaveDays;
import com.glassehr.attendance.AnnualLeaveLedgerMapper.LedgerRow;
import com.glassehr.attendance.AnnualLeaveLedgerMapper.SyncResultRow;
import com.glassehr.auth.AuthUser;
import com.glassehr.employee.EmployeeRepository;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 연차 원장 반영 결과(V112)와 연차 원장 조회(#346). 법인은 호출자(세션·배치)가 정한 enterCd 만 쓴다.
 * <ul>
 *   <li>{@link #syncAndRecord}: {@link AnnualLeaveLedgerService#sync}(사원마다 트랜잭션 하나)를 부르고 결과를 사원별 마지막
 *       결과로 덮어쓴다. 예외는 FAILED 로 남긴다(원장 쓰기는 sync 트랜잭션과 함께 되돌려진다). 매일 배치와 한 사원 다시 반영이 쓴다.</li>
 *   <li>원장은 추가만 한다. 연차 일수를 손으로 고치는 기능은 두지 않는다(법정 외 추가 휴가는 회사 휴가로 준다).</li>
 * </ul>
 * 결과 테이블에는 개인정보를 넣지 않는다(emp_id 로만 가리킴). 이름·사번은 조회 때 사원 테이블에서 붙인다.
 */
@Service
public class AnnualLeaveSyncResultService {

    private static final Logger log = LoggerFactory.getLogger(AnnualLeaveSyncResultService.class);
    static final String FAILED = "FAILED";
    static final String DEFAULT_FILTER = "ISSUES";
    private static final Set<String> FILTERS = Set.of("ISSUES", "CONFLICT", "ALL", "DONE", "UNRESOLVED", FAILED,
            "SKIPPED");
    private static final int FAILURE_REASON_MAX = 1000;
    private static final int DEFAULT_PAGE_SIZE = 50;
    private static final int MAX_PAGE_SIZE = 200;

    /** 반영 결과 한 건. 보류 사유·불일치 내용은 목록으로 돌려준다. */
    public record SyncResultView(long empId, String empNo, String empName, LocalDate runDate, String status,
            List<String> unresolved, int conflictCount, List<String> conflicts, String failureReason, String updatedBy,
            LocalDateTime updatedAt) {
    }

    public record SyncResultPage(List<SyncResultView> rows, int total, int page, int size, String status) {
    }

    /** 원장 한 행. days 는 "11" 또는 "15/2" 처럼 분수 문자열. */
    public record LedgerEntryView(long entryId, String entryType, String leaveBasis, String accrualKind,
            LocalDate grantDate, LocalDate entryDate, String days, LocalDate periodFrom, LocalDate periodTo,
            LocalDate lastUsableDate, String legalBasis, String inputNote, String createdBy, LocalDateTime createdAt) {
    }

    /** 발생분별 잔여 = 발생 − 사용 − 소멸. */
    public record AccrualBalance(long entryId, String accrualKind, LocalDate grantDate, LocalDate lastUsableDate,
            String accrued, String used, String expired, String remaining, boolean expiredOut) {
    }

    public record AnnualLedgerView(long empId, List<AccrualBalance> accruals, List<LedgerEntryView> entries,
            SyncResultView lastSync) {
    }

    private final AnnualLeaveLedgerService ledger;
    private final AnnualLeaveLedgerMapper mapper;
    private final EmployeeRepository employees;
    private final Clock clock;

    @Autowired
    public AnnualLeaveSyncResultService(AnnualLeaveLedgerService ledger, AnnualLeaveLedgerMapper mapper,
            EmployeeRepository employees) {
        this(ledger, mapper, employees, Clock.system(ZoneId.of("Asia/Seoul")));
    }

    AnnualLeaveSyncResultService(AnnualLeaveLedgerService ledger, AnnualLeaveLedgerMapper mapper,
            EmployeeRepository employees, Clock clock) {
        this.ledger = ledger;
        this.mapper = mapper;
        this.employees = employees;
        this.clock = clock;
    }

    /**
     * 한 사원을 반영하고 결과를 남긴다. 트랜잭션을 걸지 않는다: sync 가 실패해 되돌려져도 FAILED 결과는 남아야 한다.
     * 배치용: 결과 저장이 실패하면 로그만 남기고 계산 결과는 그대로 돌려준다(다음 사원을 막지 않는다).
     */
    public SyncResultRow syncAndRecord(String enterCd, long empId, LocalDate today, String actor) {
        SyncResultRow row = run(enterCd, empId, today, actor);
        try {
            mapper.upsertSyncResult(enterCd, row);
        } catch (RuntimeException ex) {
            log.warn("연차 반영 결과 저장 실패 empId={}: {}", empId, ex.getClass().getSimpleName());
        }
        return row;
    }

    /**
     * 한 사원 다시 반영(LEAVE_GRANT_MANAGE). 세션 법인 사원이 아니면 404.
     * 이번 결과 저장이 실패하면 오류로 돌려준다: 이전 실행 결과를 이번 결과처럼 보여 주지 않는다.
     */
    public SyncResultView resync(AuthUser user, long empId) {
        String enterCd = user.enterCd();
        requireEmployee(enterCd, empId);
        SyncResultRow row = run(enterCd, empId, LocalDate.now(clock), user.loginId());
        try {
            mapper.upsertSyncResult(enterCd, row);
        } catch (RuntimeException ex) {
            throw new IllegalStateException("연차 반영 결과를 저장하지 못했어요", ex);
        }
        SyncResultRow saved = mapper.findSyncResult(enterCd, empId);
        if (saved == null) {
            throw new IllegalStateException("연차 반영 결과를 저장하지 못했어요");
        }
        return view(saved);
    }

    @Transactional(readOnly = true)
    public SyncResultPage results(AuthUser user, String status, int page, int size) {
        String filter = status == null || status.isBlank() ? DEFAULT_FILTER : status.strip().toUpperCase();
        if (!FILTERS.contains(filter)) {
            throw AttendanceException.badRequest("상태는 ISSUES, CONFLICT, DONE, UNRESOLVED, FAILED, SKIPPED, ALL 중 하나로 넣어 주세요");
        }
        int s = size <= 0 ? DEFAULT_PAGE_SIZE : Math.min(size, MAX_PAGE_SIZE);
        int p = Math.max(page, 0);
        String enterCd = user.enterCd();
        int total = mapper.countSyncResults(enterCd, filter);
        long offset = (long) p * s;
        List<SyncResultView> rows = offset >= total ? List.of()
                : mapper.findSyncResults(enterCd, filter, (int) offset, s).stream()
                        .map(AnnualLeaveSyncResultService::view).toList();
        return new SyncResultPage(rows, total, p, s, filter);
    }

    /** 한 사원의 법정 연차 원장(발생·사용·소멸·정산 행)과 발생분별 잔여. 세션 법인 사원이 아니면 404. */
    @Transactional(readOnly = true)
    public AnnualLedgerView ledger(AuthUser user, long empId) {
        String enterCd = user.enterCd();
        requireEmployee(enterCd, empId);
        List<LedgerRow> rows = mapper.findEntries(enterCd, empId);
        Map<String, LedgerRow> accruals = new LinkedHashMap<>();
        Map<String, LeaveDays> used = new HashMap<>();
        Map<String, LeaveDays> expired = new HashMap<>();
        for (LedgerRow r : rows) {
            switch (r.entryType()) {
                case "ACCRUAL" -> accruals.put(key(r), r);
                case "USE" -> used.merge(key(r), days(r), LeaveDays::plus);
                case "USE_CANCEL" -> used.merge(key(r), LeaveDays.ZERO.minus(days(r)), LeaveDays::plus); // V119
                case "EXPIRE" -> expired.merge(key(r), days(r), LeaveDays::plus);
                default -> {
                    // SETTLEMENT: 발생분에 묶이지 않는 퇴직 정산 행. 목록에만 보인다.
                }
            }
        }
        List<AccrualBalance> balances = new ArrayList<>();
        for (LedgerRow a : accruals.values()) {
            LeaveDays u = used.getOrDefault(key(a), LeaveDays.ZERO);
            LeaveDays x = expired.get(key(a));
            LeaveDays remaining = days(a).minus(u).minus(x == null ? LeaveDays.ZERO : x);
            balances.add(new AccrualBalance(a.entryId() == null ? 0 : a.entryId(), a.accrualKind(), a.grantDate(),
                    a.lastUsableDate(), fmt(days(a)), fmt(u), fmt(x == null ? LeaveDays.ZERO : x), fmt(remaining),
                    x != null));
        }
        List<LedgerEntryView> entries = rows.stream().map(r -> new LedgerEntryView(
                r.entryId() == null ? 0 : r.entryId(), r.entryType(), r.leaveBasis(), r.accrualKind(), r.grantDate(),
                r.entryDate(), fmt(days(r)), r.periodFrom(), r.periodTo(), r.lastUsableDate(), r.legalBasis(),
                r.inputNote(), r.createdBy(), r.createdAt())).toList();
        SyncResultRow last = mapper.findSyncResult(enterCd, empId);
        return new AnnualLedgerView(empId, balances, entries, last == null ? null : view(last));
    }

    /** sync 를 부르고 결과 행을 만든다. 예외는 FAILED 행으로 바꾼다(원장 쓰기는 sync 트랜잭션과 함께 되돌려진다). */
    private SyncResultRow run(String enterCd, long empId, LocalDate today, String actor) {
        try {
            AnnualLeaveLedgerService.Outcome o = ledger.sync(enterCd, empId, today);
            return new SyncResultRow(empId, null, null, today, o.status(), join(o.unresolved()), o.conflicts().size(),
                    join(o.conflicts()), null, actor, LocalDateTime.now(clock));
        } catch (RuntimeException ex) {
            return new SyncResultRow(empId, null, null, today, FAILED, null, 0, null, failureReason(ex), actor,
                    LocalDateTime.now(clock));
        }
    }

    private void requireEmployee(String enterCd, long empId) {
        employees.findByEnterCdAndEmpId(enterCd, empId).orElseThrow(() -> AttendanceException.notFound("사원이 없어요"));
    }

    static SyncResultView view(SyncResultRow r) {
        return new SyncResultView(r.empId(), r.empNo(), r.empName(), r.runDate(), r.status(), split(r.unresolvedReason()),
                r.conflictCount(), split(r.conflicts()), r.failureReason(), r.updatedBy(), r.updatedAt());
    }

    /** 예외 종류와 메시지 앞부분만(열 길이 1000자). 스택은 남기지 않는다. */
    static String failureReason(RuntimeException ex) {
        String msg = ex.getMessage() == null ? "" : ": " + ex.getMessage().replaceAll("\\s+", " ");
        String s = ex.getClass().getSimpleName() + msg;
        return s.length() <= FAILURE_REASON_MAX ? s : s.substring(0, FAILURE_REASON_MAX);
    }

    private static String join(List<String> items) {
        return items.isEmpty() ? null : String.join("\n", items);
    }

    private static List<String> split(String s) {
        return s == null || s.isEmpty() ? List.of() : List.of(s.split("\n"));
    }

    private static String key(LedgerRow r) {
        return r.accrualKind() + "|" + r.grantDate();
    }

    private static LeaveDays days(LedgerRow r) {
        return new LeaveDays(r.daysNum(), r.daysDen());
    }

    private static String fmt(LeaveDays d) {
        return d.toString();
    }
}
