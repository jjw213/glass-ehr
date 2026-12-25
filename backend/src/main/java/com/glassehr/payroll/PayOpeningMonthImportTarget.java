package com.glassehr.payroll;

import com.glassehr.dataimport.DataImportException;
import com.glassehr.dataimport.ImportColumn;
import com.glassehr.dataimport.ImportRow;
import com.glassehr.dataimport.ImportTarget;
import com.glassehr.employee.RequestActor;
import com.glassehr.payroll.PayOpeningStore.Month;
import java.time.Clock;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/**
 * 중간 구독 기초 데이터 ① 올해 누계 가져오기(#422, docs/payroll-design.md 7.1). 한 행 = 한 사원의 한 귀속월.
 * 월별 과세·비과세 지급액, 소득세, 지방소득세, 보험별 근로자분을 출처 '기초 데이터'로 저장하고 연간 누계({@link PayYearTotalService})에 합친다.
 * <ul>
 *   <li>우리 급여 차수(단계 무관)가 있는 귀속월은 거부한다 — 같은 달을 두 번 세지 않게. 반대로 기초 데이터가 있는 달은 차수를 만들 수 없다
 *       ({@link PayRunService#create}). 끊겼다가 재구독한 고객사는 차수가 없는 빈 달만 채운다.</li>
 *   <li>이미 기초 데이터가 있는 사원·귀속월, 파일 안 같은 사원·귀속월, 아직 오지 않은 달은 거부한다.</li>
 *   <li>그 사원이 대상인 같은 귀속 연도의 더 늦은 확정·지급 차수가 이미 있으면 거부한다(설계 7.1 확정 후 기초 데이터 잠금) —
 *       넣으면 되돌리기도 막혀 잘못 올린 값을 고칠 수 없게 된다.</li>
 *   <li>금액 열은 미리보기에 보이지 않고(shown=false) 오류 문구에도 쓰지 않는다.</li>
 *   <li>되돌리기는 묶음 단위. 그 사원이 대상인 같은 귀속 연도의 더 늦은 확정·지급 차수가 있으면 거부한다 — 그 차수가 누계를 썼을 수 있다.</li>
 * </ul>
 */
@Component
public class PayOpeningMonthImportTarget implements ImportTarget<PayOpeningMonthImportTarget.Item> {

    public static final String KEY = "PAY_OPENING_MONTH";
    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    private static final Pattern YM = Pattern.compile("^(\\d{4})-?(\\d{2})$");

    static final ImportColumn EMP_NO = col("사번", true, "이미 등록된 사원의 사번", "S0120260001", true);
    static final ImportColumn MONTH = col("귀속월", true, "YYYY-MM. 우리 급여 차수가 없는 달", "2026-03", true);
    static final ImportColumn TAXABLE = amount("과세지급액");
    static final ImportColumn NONTAX = amount("비과세지급액");
    static final ImportColumn INCOME_TAX = amount("소득세");
    static final ImportColumn LOCAL_TAX = amount("지방소득세");
    static final ImportColumn NP = amount("국민연금근로자분");
    static final ImportColumn HI = amount("건강보험근로자분");
    static final ImportColumn LTC = amount("장기요양보험근로자분");
    static final ImportColumn EI = amount("고용보험근로자분");

    static final List<ImportColumn> AMOUNTS = List.of(TAXABLE, NONTAX, INCOME_TAX, LOCAL_TAX, NP, HI, LTC, EI);
    static final List<ImportColumn> COLUMNS = List.of(EMP_NO, MONTH, TAXABLE, NONTAX, INCOME_TAX, LOCAL_TAX, NP, HI,
            LTC, EI);

    private static ImportColumn col(String label, boolean required, String description, String example,
            boolean shown) {
        return new ImportColumn(label, required, required ? "필수. " + description : description, example, shown);
    }

    private static ImportColumn amount(String label) {
        return new ImportColumn(label, false, "원 단위 0 이상 정수. 비우면 0", "0", false);
    }

    public record Item(String empNo, Month month) {
    }

    private final PayOpeningStore store;
    private final PayEmpInfoStore empStore;
    private final PayRunStore runs;
    private final Clock clock;

    @Autowired
    public PayOpeningMonthImportTarget(PayOpeningStore store, PayEmpInfoStore empStore, PayRunStore runs) {
        this(store, empStore, runs, Clock.system(SEOUL));
    }

    PayOpeningMonthImportTarget(PayOpeningStore store, PayEmpInfoStore empStore, PayRunStore runs, Clock clock) {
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
        return "pay-opening-month-import-template.csv";
    }

    @Override
    public List<ImportColumn> columns() {
        return COLUMNS;
    }

    @Override
    public Checker<Item> checker(String enterCd) {
        Map<String, Optional<Long>> byNo = new HashMap<>();
        Map<YearMonth, Boolean> runMonths = new HashMap<>();
        Set<String> seen = new HashSet<>();
        YearMonth now = YearMonth.now(clock.withZone(SEOUL));
        return row -> {
            String empNo = row.text(EMP_NO);
            if (empNo == null) {
                row.error("사번을 써 주세요");
            }
            YearMonth month = month(row, MONTH);
            long[] v = new long[AMOUNTS.size()];
            for (int i = 0; i < v.length; i++) {
                Long a = row.longValue(AMOUNTS.get(i));
                if (a != null && a < 0) {
                    row.error(AMOUNTS.get(i).label() + "은(는) 0 이상이어야 해요");
                }
                v[i] = a == null ? 0L : a;
            }
            if (month != null && month.isAfter(now)) {
                row.error("아직 오지 않은 귀속월이에요: " + month);
            }
            Long empId = empNo == null ? null
                    : byNo.computeIfAbsent(empNo, no -> empStore.empIdByNo(enterCd, no)).orElse(null);
            if (empNo != null && empId == null) {
                row.error("없는 사번이에요: " + empNo);
            }
            if (empId == null || month == null || !row.errors().isEmpty()) {
                return null;
            }
            if (!seen.add(empNo + "/" + month)) {
                row.error("파일 안에 같은 사번·귀속월이 두 번 있어요: " + empNo + " " + month);
                return null;
            }
            if (runMonths.computeIfAbsent(month, m -> store.runExists(enterCd, m))) {
                row.error(month + "은(는) 우리 급여 차수가 있는 달이라 기초 데이터를 넣을 수 없어요");
                return null;
            }
            if (store.monthExists(enterCd, empId, month)) {
                row.error(empNo + " " + month + " 기초 데이터가 이미 있어요. 그 묶음을 되돌린 뒤 다시 올려 주세요");
                return null;
            }
            if (store.confirmedRunAfter(enterCd, empId, month, month.getYear())) {
                row.error(empNo + " " + month + " 뒤에 같은 해 확정·지급한 급여 차수가 있어 기초 데이터를 넣을 수 없어요");
                return null;
            }
            return new Item(empNo, new Month(empId, month, v[0], v[1], v[2], v[3], v[4], v[5], v[6], v[7]));
        };
    }

    @Override
    public Applied apply(String enterCd, Item item, RequestActor actor) {
        // 차수 만들기와 줄 세운다(잠금 순서: 법인). 검사 뒤 같은 달 차수가 생겼으면 거부한다.
        runs.lockEnter(enterCd);
        YearMonth m = item.month().payMonth();
        if (store.runExists(enterCd, m)) {
            throw new DataImportException(HttpStatus.CONFLICT, m + "에 우리 급여 차수가 생겼어요. 다시 확인해 주세요");
        }
        if (store.monthExists(enterCd, item.month().empId(), m)) {
            throw new DataImportException(HttpStatus.CONFLICT, item.empNo() + " " + m + " 기초 데이터가 이미 있어요");
        }
        if (store.confirmedRunAfter(enterCd, item.month().empId(), m, m.getYear())) {
            throw new DataImportException(HttpStatus.CONFLICT,
                    item.empNo() + " " + m + " 뒤에 같은 해 확정 차수가 생겼어요. 다시 확인해 주세요");
        }
        long id = store.insertMonth(enterCd, item.month(), actor.actorId());
        return new Applied(id, item.empNo() + " " + m, item.month().empId());
    }

    @Override
    public void undo(String enterCd, long refId, String refLabel, RequestActor actor) {
        Optional<Month> row = store.findMonth(enterCd, refId);
        if (row.isEmpty()) {
            return;
        }
        YearMonth m = row.get().payMonth();
        if (store.confirmedRunAfter(enterCd, row.get().empId(), m, m.getYear())) {
            throw new DataImportException(HttpStatus.CONFLICT,
                    "이 누계를 썼을 수 있는 확정 차수(" + m.getYear() + "년 " + m + " 뒤)가 있어 되돌릴 수 없어요");
        }
        store.deleteMonth(enterCd, refId);
    }

    /** YYYY-MM 또는 YYYYMM. 비었거나 형식이 틀리면 오류를 넣고 null. */
    static YearMonth month(ImportRow row, ImportColumn c) {
        String s = row.text(c);
        if (s == null) {
            row.error(c.label() + "을(를) 써 주세요");
            return null;
        }
        Matcher mt = YM.matcher(s);
        int mm = mt.matches() ? Integer.parseInt(mt.group(2)) : 0;
        if (mm < 1 || mm > 12) {
            row.error(c.label() + "은(는) YYYY-MM 형식으로 써 주세요");
            return null;
        }
        return YearMonth.of(Integer.parseInt(mt.group(1)), mm);
    }
}
