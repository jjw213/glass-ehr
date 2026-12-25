package com.glassehr.payroll;

import com.glassehr.dataimport.DataImportException;
import com.glassehr.dataimport.ImportColumn;
import com.glassehr.dataimport.ImportTarget;
import com.glassehr.employee.RequestActor;
import com.glassehr.payroll.PayOpeningStore.Wage;
import java.time.Clock;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/**
 * 중간 구독 기초 데이터 ② 최근 임금 내역 가져오기(#422, docs/payroll-design.md 7.1). 한 행 = 한 사원의 한 기간(기간·일수·임금 총액).
 * 퇴직금 평균임금 계산(후속 이슈)이 우리 차수가 없는 기간의 임금으로 쓴다. 여기서는 받아 두기만 하고 평균임금을 계산하지 않는다.
 * <ul>
 *   <li>기간에 우리 급여 차수가 있는 귀속월이 하나라도 걸리면 거부한다(같은 임금을 두 번 세지 않게).</li>
 *   <li>같은 사원의 기간끼리(이미 넣은 것·파일 안) 하루라도 겹치면 거부한다. 일수는 1 이상, 기간 날수 이하.</li>
 *   <li>임금 열은 미리보기에 보이지 않고 오류 문구에도 쓰지 않는다.</li>
 *   <li>되돌리기는 묶음 단위. 이 값을 쓰는 퇴직금 계산이 아직 없어 확정 차수 검사는 하지 않는다 — 퇴직금 이슈가 확정 퇴직금이 쓴 기간이면
 *       거부하는 검사를 이 {@link #undo}에 더한다.</li>
 * </ul>
 */
@Component
public class PayOpeningWageImportTarget implements ImportTarget<PayOpeningWageImportTarget.Item> {

    public static final String KEY = "PAY_OPENING_WAGE";
    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");

    static final ImportColumn EMP_NO = new ImportColumn("사번", true, "필수. 이미 등록된 사원의 사번", "S0120260001", true);
    static final ImportColumn FROM = new ImportColumn("시작일", true, "필수. YYYY-MM-DD", "2026-01-01", true);
    static final ImportColumn TO = new ImportColumn("종료일", true, "필수. YYYY-MM-DD. 시작일 이후, 오늘 이전", "2026-01-31", true);
    static final ImportColumn DAYS = new ImportColumn("일수", true, "필수. 1 이상, 기간 날수 이하 정수", "31", true);
    static final ImportColumn AMOUNT = new ImportColumn("임금총액", true, "필수. 그 기간에 지급된 임금 총액(원 단위 0 이상 정수)", "0",
            false);

    static final List<ImportColumn> COLUMNS = List.of(EMP_NO, FROM, TO, DAYS, AMOUNT);

    public record Item(String empNo, Wage wage) {
    }

    private final PayOpeningStore store;
    private final PayEmpInfoStore empStore;
    private final PayRunStore runs;
    private final Clock clock;

    @Autowired
    public PayOpeningWageImportTarget(PayOpeningStore store, PayEmpInfoStore empStore, PayRunStore runs) {
        this(store, empStore, runs, Clock.system(SEOUL));
    }

    PayOpeningWageImportTarget(PayOpeningStore store, PayEmpInfoStore empStore, PayRunStore runs, Clock clock) {
        this.store = store;
        this.empStore = empStore;
        this.runs = runs;
        this.clock = clock;
    }

    @Override
    public String key() {
        return KEY;
    }

    @Override
    public String templateFileName() {
        return "pay-opening-wage-import-template.csv";
    }

    @Override
    public List<ImportColumn> columns() {
        return COLUMNS;
    }

    @Override
    public Checker<Item> checker(String enterCd) {
        Map<String, Optional<Long>> byNo = new HashMap<>();
        Map<Long, List<Wage>> inFile = new HashMap<>();
        LocalDate today = LocalDate.now(clock.withZone(SEOUL));
        return row -> {
            String empNo = row.text(EMP_NO);
            LocalDate from = row.date(FROM);
            LocalDate to = row.date(TO);
            Integer days = row.integer(DAYS);
            Long amount = row.longValue(AMOUNT);
            if (empNo == null) {
                row.error("사번을 써 주세요");
            }
            if (row.errors().isEmpty() && (from == null || to == null)) {
                row.error("시작일과 종료일을 써 주세요");
            }
            if (row.errors().isEmpty() && (days == null || amount == null)) {
                row.error("일수와 임금총액을 써 주세요");
            }
            if (!row.errors().isEmpty()) {
                return null;
            }
            if (to.isBefore(from)) {
                row.error("종료일이 시작일보다 빨라요");
            } else if (!to.isBefore(today)) {
                row.error("종료일은 오늘 전 날짜여야 해요");
            } else if (days < 1 || days > ChronoUnit.DAYS.between(from, to) + 1) {
                row.error("일수는 1 이상, 기간 날수(" + (ChronoUnit.DAYS.between(from, to) + 1) + "일) 이하여야 해요");
            }
            if (amount < 0) {
                row.error("임금총액은 0 이상이어야 해요");
            }
            Long empId = byNo.computeIfAbsent(empNo, no -> empStore.empIdByNo(enterCd, no)).orElse(null);
            if (empId == null) {
                row.error("없는 사번이에요: " + empNo);
            }
            if (!row.errors().isEmpty()) {
                return null;
            }
            Optional<YearMonth> run = store.firstRunMonth(enterCd, YearMonth.from(from), YearMonth.from(to));
            if (run.isPresent()) {
                row.error(run.get() + "은(는) 우리 급여 차수가 있는 달이라 최근 임금으로 넣을 수 없어요");
                return null;
            }
            List<Wage> mine = inFile.computeIfAbsent(empId, k -> new ArrayList<>());
            if (mine.stream().anyMatch(w -> !w.from().isAfter(to) && !w.to().isBefore(from))) {
                row.error("파일 안에 " + empNo + "의 겹치는 기간이 있어요");
                return null;
            }
            if (store.wageOverlaps(enterCd, empId, from, to)) {
                row.error(empNo + "의 이미 넣은 최근 임금 기간과 겹쳐요. 그 묶음을 되돌린 뒤 다시 올려 주세요");
                return null;
            }
            Wage w = new Wage(empId, from, to, days, amount);
            mine.add(w);
            return new Item(empNo, w);
        };
    }

    @Override
    public Applied apply(String enterCd, Item item, RequestActor actor) {
        runs.lockEnter(enterCd);
        Wage w = item.wage();
        if (store.firstRunMonth(enterCd, YearMonth.from(w.from()), YearMonth.from(w.to())).isPresent()) {
            throw new DataImportException(HttpStatus.CONFLICT, item.empNo() + ": 기간에 우리 급여 차수가 생겼어요. 다시 확인해 주세요");
        }
        if (store.wageOverlaps(enterCd, w.empId(), w.from(), w.to())) {
            throw new DataImportException(HttpStatus.CONFLICT, item.empNo() + ": 이미 넣은 최근 임금 기간과 겹쳐요");
        }
        long id = store.insertWage(enterCd, w, actor.actorId());
        return new Applied(id, item.empNo() + " " + w.from() + "~" + w.to(), w.empId());
    }

    @Override
    public void undo(String enterCd, long refId, String refLabel, RequestActor actor) {
        store.deleteWage(enterCd, refId);
    }
}
