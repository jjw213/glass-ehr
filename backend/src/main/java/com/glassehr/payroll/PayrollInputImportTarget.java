package com.glassehr.payroll;

import com.glassehr.dataimport.DataImportException;
import com.glassehr.dataimport.ImportColumn;
import com.glassehr.dataimport.ImportTarget;
import com.glassehr.employee.RequestActor;
import java.math.BigDecimal;
import java.time.YearMonth;
import java.time.format.DateTimeParseException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/**
 * 급여 입력 원장 일괄 업로드(2026-12-27 사용자 요청: 성과급처럼 사람마다 다른 금액과 근태를 쓰지 않는 회사의 시간을 파일로).
 * 한 행 = 귀속월·사원·항목의 그 달 값. 출처는 파일(FILE, 출처 ID = 귀속월 YYYYMM)이라 같은 귀속월·사원·항목을 다시 올리면 새 값으로
 * 바꾸고, 0이면 앞서 올린 값을 지운다. 수기 입력·근태 마감 값은 건드리지 않는다(출처가 달라 따로 더해진다).
 * 항목은 급여항목 관리의 사용 중인 원장 금액 항목(원) 또는 시스템 수량 항목(분·일). 음수(소급 조정·환급)는 화면 수기 입력으로만.
 * 되돌리기는 올린 행을 취소한다(마감된 귀속월이면 409).
 */
@Component
public class PayrollInputImportTarget implements ImportTarget<PayrollInputImportTarget.Item> {

    public static final String KEY = "PAY_INPUT";
    static final String DEFAULT_REASON = "일괄 업로드";
    static final String UNDO_REASON = "일괄 업로드 되돌리기";

    static final ImportColumn MONTH = new ImportColumn("귀속월", true, "필수. YYYY-MM", "2026-12", true);
    static final ImportColumn EMP_NO = new ImportColumn("사번", true, "필수. 이미 등록된 사원의 사번", "2026001", true);
    static final ImportColumn ITEM = new ImportColumn("항목", true,
            "필수. 급여항목 코드(원장 금액 항목, 예: BONUS) 또는 시간 항목 코드(OVERTIME_MIN·NIGHT_MIN·HOLIDAY_MIN 등, 분)", "BONUS",
            true);
    static final ImportColumn VALUE = new ImportColumn("값", true,
            "필수. 금액 항목은 원, 시간 항목은 분, 연차 미사용은 일(0.5 단위). 0이면 앞서 올린 값을 지워요", "1", false);
    static final ImportColumn REASON = new ImportColumn("사유", false, "선택. 없으면 '일괄 업로드'", "12월 성과급", true);

    static final List<ImportColumn> COLUMNS = List.of(MONTH, EMP_NO, ITEM, VALUE, REASON);

    /** system = 시스템 수량 항목(없으면 급여항목 금액). den = 일 단위 분모. */
    public record Item(YearMonth month, long empId, String empNo, String itemCode, PayrollInputItem system, long value,
            long den, String reason) {
    }

    private final PayEmpInfoStore empInfo;
    private final PayItemStore items;
    private final PayrollInputWriter writer;
    private final PayrollInputStore store;

    public PayrollInputImportTarget(PayEmpInfoStore empInfo, PayItemStore items, PayrollInputWriter writer,
            PayrollInputStore store) {
        this.empInfo = empInfo;
        this.items = items;
        this.writer = writer;
        this.store = store;
    }

    @Override
    public String key() {
        return KEY;
    }

    @Override
    public String templateFileName() {
        return "payroll-input-import-template.csv";
    }

    @Override
    public List<ImportColumn> columns() {
        return COLUMNS;
    }

    @Override
    public Checker<Item> checker(String enterCd) {
        Map<String, Optional<Long>> byNo = new HashMap<>();
        List<PayItemStore.Row> versions = items.list(enterCd);
        Set<String> seen = new HashSet<>();
        return row -> {
            String monthText = row.text(MONTH);
            YearMonth month = null;
            if (monthText == null) {
                row.error("귀속월을 써 주세요");
            } else {
                try {
                    month = YearMonth.parse(monthText.strip());
                } catch (DateTimeParseException e) {
                    row.error("귀속월은 YYYY-MM 으로 써 주세요");
                }
            }
            String empNo = row.text(EMP_NO);
            if (empNo == null) {
                row.error("사번을 써 주세요");
            }
            String code = row.text(ITEM) == null ? null : row.text(ITEM).strip().toUpperCase(java.util.Locale.ROOT);
            PayrollInputItem system = code == null ? null : PayrollInputItem.of(code).orElse(null);
            if (code == null) {
                row.error("항목을 써 주세요");
            } else if (system != null && system.isAmount()) {
                row.error("4대보험 정산 금액은 급여 입력 화면에서 넣어 주세요: " + code);
            } else if (system == null && month != null) {
                final YearMonth m = month;
                boolean ok = versions.stream().anyMatch(v -> v.itemCode().equals(code) && v.use()
                        && v.usesLedgerAmount() && v.covers(m.atEndOfMonth()));
                if (!ok) {
                    row.error(month + " 귀속월에 쓰는 원장 금액 급여항목이 아니에요: " + code);
                }
            }
            String raw = row.text(VALUE);
            long value = 0;
            long den = 1;
            if (raw == null) {
                row.error("값을 써 주세요");
            } else {
                try {
                    BigDecimal v = new BigDecimal(raw.strip().replace(",", ""));
                    if (v.signum() < 0) {
                        row.error("음수는 올릴 수 없어요(소급 조정·환급은 급여 입력 화면에서 넣어 주세요)");
                    } else if (system != null && "DAY".equals(system.unit())) {
                        BigDecimal half = v.multiply(BigDecimal.valueOf(2));
                        if (half.stripTrailingZeros().scale() > 0) {
                            row.error("일수는 0.5 단위로 써 주세요");
                        } else {
                            value = half.longValueExact();
                            den = 2;
                        }
                    } else if (v.stripTrailingZeros().scale() > 0) {
                        row.error("값은 정수로 써 주세요(금액은 원, 시간은 분)");
                    } else {
                        value = v.longValueExact();
                    }
                } catch (NumberFormatException | ArithmeticException e) {
                    row.error("값은 숫자로 써 주세요");
                }
            }
            String reason = row.text(REASON) == null || row.text(REASON).isBlank() ? DEFAULT_REASON : row.text(REASON).strip();
            if (reason.length() > PayrollInputWriter.REASON_MAX) {
                row.error("사유는 " + PayrollInputWriter.REASON_MAX + "자까지 쓸 수 있어요");
            }
            Long empId = empNo == null ? null : byNo.computeIfAbsent(empNo, no -> empInfo.empIdByNo(enterCd, no)).orElse(null);
            if (empNo != null && empId == null) {
                row.error("없는 사번이에요: " + empNo);
            }
            if (empId == null || !row.errors().isEmpty()) {
                return null;
            }
            if (!seen.add(month + "|" + empNo + "|" + code)) {
                row.error("파일 안에 같은 귀속월·사번·항목이 두 번 있어요: " + empNo + " " + code);
                return null;
            }
            boolean existing = store.findActive(enterCd, empId, month, PayrollInputSource.FILE, PayrollInputStore.month(month),
                    code).isPresent();
            if (value == 0) {
                row.warn(existing ? "앞서 올린 값을 지워요" : "값이 0이라 넣을 것이 없어요");
            } else if (existing) {
                row.warn("앞서 올린 값을 새 값으로 바꿔요");
            }
            return new Item(month, empId, empNo, code, system, value, den, reason);
        };
    }

    @Override
    public Applied apply(String enterCd, Item item, RequestActor actor) {
        String ref = PayrollInputStore.month(item.month());
        PayrollInputWriter.Result r;
        try {
            if (item.system() != null && "DAY".equals(item.system().unit())) {
                r = writer.putDays(enterCd, item.empId(), item.month(), item.system(), item.value(), item.den(),
                        PayrollInputSource.FILE, ref, item.reason(), actor.actorId());
            } else if (item.system() != null) {
                r = writer.put(enterCd, item.empId(), item.month(), item.system(), item.value(), PayrollInputSource.FILE,
                        ref, item.reason(), actor.actorId());
            } else {
                r = writer.putPayItem(enterCd, item.empId(), item.month(), item.itemCode(), item.value(),
                        PayrollInputSource.FILE, ref, item.reason(), actor.actorId());
            }
        } catch (PayrollInputException e) {
            throw new DataImportException(HttpStatus.CONFLICT, e.getMessage());
        }
        // 이번 업로드에서 새로 만든 활성 행만 되돌린다.
        long id = switch (r.outcome()) {
            case INSERTED, REPLACED -> r.inputId();
            case UNCHANGED, CANCELLED, NOTHING -> 0L;
        };
        return new Applied(id, item.month() + " " + item.empNo() + " " + item.itemCode(), item.empId());
    }

    @Override
    public void undo(String enterCd, long refId, String refLabel, RequestActor actor) {
        if (refId == 0L) {
            return;
        }
        var row = store.find(enterCd, refId).orElse(null);
        if (row == null || !"ACTIVE".equals(row.status())) {
            return; // 이미 다른 업로드·취소로 바뀐 행
        }
        try {
            writer.cancel(enterCd, refId, UNDO_REASON, actor.actorId());
        } catch (PayrollInputException e) {
            throw new DataImportException(HttpStatus.CONFLICT, e.getMessage());
        }
    }
}
