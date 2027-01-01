package com.glassehr.payroll;

import com.glassehr.auth.AuthUser;
import com.glassehr.dataimport.ImportCsv;
import com.glassehr.employee.EmployeeCsv;
import com.glassehr.payroll.PayExtStore.Batch;
import com.glassehr.payroll.PayExtStore.ExtRow;
import com.glassehr.payroll.PayExtStore.ItemMap;
import com.glassehr.payroll.PayLedgerStore.Emp;
import com.glassehr.payroll.PayLedgerStore.Line;
import com.glassehr.payroll.PayRunStore.Run;
import com.glassehr.tenant.EnterSettingKey;
import com.glassehr.tenant.EnterSettingService;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 외부 급여 결과 가져오기와 대조표(#423, 설계 6장 중 6.1~6.3). 기존 급여시스템이 계산한 결과 파일을 올려 우리 계산과 대조만 한다.
 * <ul>
 *   <li>파일: 가로형 CSV(엑셀에서 CSV 로 저장) — 첫 줄 머리글에 '사번' 열과 외부 항목 열들, 사원 한 줄. '이름'·'성명' 열은 읽지 않는다.
 *       빈 칸은 값 없음(0원이 아님). 금액은 원 단위 정수(쉼표 허용, 음수 허용).</li>
 *   <li>외부 사번은 외부 근태 가져오기의 사번 매핑(att_import_emp_map)을 먼저 쓰고, 없으면 Glass HR 사번으로 찾는다.</li>
 *   <li>항목 매핑(pay_ext_item_map): 여러 외부 항목을 한 급여항목으로 합치고(합산), 무시 표시한 항목은 뺀다. 매핑 안 된 항목 열이나
 *       찾을 수 없는 사원이 하나라도 있으면 저장(확정)하지 않는다(부분 반영 없음, 설계 6.1).</li>
 *   <li>저장: 다시 올리면 새 묶음(pay_ext_batch). 원본 파일·올린 사람·시각을 남긴다.</li>
 *   <li>우리 값: 급여대장과 같은 값(계산 결과, {@link PayLedgerService#live}) 중 지급·근로자 공제 줄. 읽기만 하며 급여대장·계산 결과는
 *       바꾸지 않는다. 회사 부담 4대보험은 임금명세서 항목이 아니라 대조에서 뺀다.</li>
 *   <li>허용 오차: 법인 설정 PAY_EXT_RECON_TOLERANCE(원, 기본 0). 차이의 절댓값이 오차 이하이면 '허용'(숨기지 않음).</li>
 * </ul>
 * 금액은 원 정수 합·차만 한다. 금액·사번·이름을 로그·오류 문구에 넣지 않는다(행 번호·항목 열 이름만).
 */
@Service
public class PayExtResultService {

    static final String SAME = "SAME";
    static final String ALLOWED = "ALLOWED";
    static final String DIFF = "DIFF";
    static final String BOTH = "BOTH";
    static final String EXT_ONLY = "EXT_ONLY";
    static final String OURS_ONLY = "OURS_ONLY";
    static final int MAX_ROWS = 10_000;
    private static final int MAX_ERRORS = 100;
    private static final Set<String> EMP_NO_HEADERS = Set.of("사번");
    private static final Set<String> NAME_HEADERS = Set.of("이름", "성명");
    private static final List<String> STATEMENT = List.of("지급합계", "공제합계", "실지급액", "계산방법",
            "근로일수", "근로분", "연장분", "야간분", "휴일분");
    private static final Pattern AMOUNT = Pattern.compile("-?[0-9]{1,15}");
    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    // 급여대장 시스템 공제 코드(PayLedgerService.live 의 SYS. 줄) — 외부 파일의 소득세·4대보험 열을 여기에 매핑한다.
    private static final Map<String, String> SYSTEM_TARGETS = systemTargets();

    private final PayRunStore runs;
    private final PayExtStore store;
    private final PayLedgerService ledger;
    private final PayItemStore items;
    private final PayEmpInfoStore empInfo;
    private final EnterSettingService settings;

    public PayExtResultService(PayRunStore runs, PayExtStore store, PayLedgerService ledger, PayItemStore items,
            PayEmpInfoStore empInfo, EnterSettingService settings) {
        this.runs = runs;
        this.store = store;
        this.ledger = ledger;
        this.items = items;
        this.empInfo = empInfo;
        this.settings = settings;
    }

    private static Map<String, String> systemTargets() {
        Map<String, String> m = new LinkedHashMap<>();
        for (SocialInsuranceCalculator.Kind k : SocialInsuranceCalculator.Kind.values()) {
            m.put("SYS." + k.name(), k.label());
        }
        m.put("SYS.INCOME_TAX", "소득세");
        m.put("SYS.LOCAL_TAX", "지방소득세");
        return m;
    }

    // ---- 매핑 ----

    /** 매핑할 수 있는 우리 항목. kind = PAY·DEDUCT. */
    public record Target(String itemCode, String itemName, String kind) {
    }

    public record MapRequest(String extCode, String itemCode, Boolean ignore) {
    }

    @Transactional(readOnly = true)
    public List<Target> targets(AuthUser user) {
        return targets(user.enterCd());
    }

    List<Target> targets(String enterCd) {
        Map<String, Target> out = new LinkedHashMap<>();
        // 같은 코드의 여러 버전 중 마지막 버전 이름(목록이 적용 시작일 순).
        for (PayItemStore.Row r : items.list(enterCd)) {
            out.put(r.itemCode(), new Target(r.itemCode(), r.itemName(), r.itemKind()));
        }
        SYSTEM_TARGETS.forEach((code, name) -> out.put(code, new Target(code, name, PayLedgerService.DEDUCT)));
        return new ArrayList<>(out.values());
    }

    @Transactional(readOnly = true)
    public List<ItemMap> itemMaps(AuthUser user) {
        return store.itemMaps(user.enterCd());
    }

    @Transactional
    public List<ItemMap> saveItemMap(AuthUser user, MapRequest req) {
        String enterCd = user.enterCd();
        String ext = req == null || req.extCode() == null ? "" : req.extCode().strip();
        if (ext.isEmpty() || ext.length() > 100) {
            throw PayrollInputException.badRequest("외부 항목 이름을 1~100자로 적어 주세요");
        }
        if (EMP_NO_HEADERS.contains(ext) || NAME_HEADERS.contains(ext) || STATEMENT.contains(ext)) {
            throw PayrollInputException.badRequest("사번·이름·명세서 열은 매핑하지 않아요");
        }
        boolean ignore = Boolean.TRUE.equals(req.ignore());
        String code = ignore || req.itemCode() == null ? null : req.itemCode().strip();
        if (!ignore) {
            if (code == null || code.isEmpty()) {
                throw PayrollInputException.badRequest("우리 급여항목을 고르거나 무시로 표시해 주세요");
            }
            String c = code;
            if (targets(enterCd).stream().noneMatch(t -> t.itemCode().equals(c))) {
                throw PayrollInputException.badRequest("급여항목을 찾을 수 없어요");
            }
        }
        store.saveItemMap(enterCd, ext, code, ignore, user.loginId());
        return store.itemMaps(enterCd);
    }

    @Transactional
    public List<ItemMap> deleteItemMap(AuthUser user, String extCode) {
        if (extCode == null || store.deleteItemMap(user.enterCd(), extCode.strip()) == 0) {
            throw PayrollInputException.notFound("매핑을 찾을 수 없어요");
        }
        return store.itemMaps(user.enterCd());
    }

    // ---- 가져오기 ----

    /** 파일의 항목 열 하나와 매핑 결과. mapped = 매핑이 있음(무시 포함). */
    public record ColumnView(String extCode, String itemCode, String itemName, boolean ignore, boolean mapped) {
    }

    public record RowError(int rowNo, String message) {
    }

    /** 미리보기. confirmable = 매핑 안 된 항목·오류가 없고 사원이 한 명 이상. */
    public record Preview(int empCount, List<ColumnView> columns, List<String> unmapped, List<RowError> errors,
            int errorCount, boolean confirmable) {
    }

    /** 파일을 읽은 결과(사원·항목별 합친 금액). */
    record Parsed(Preview preview, List<Long> empIds, List<ExtRow> rows, List<PayExtStore.Statement> statements) {
    }

    @Transactional(readOnly = true)
    public Preview preview(AuthUser user, long runId, byte[] file) {
        run(user.enterCd(), runId);
        return parse(user.enterCd(), file).preview();
    }

    @Transactional
    public Batch upload(AuthUser user, long runId, String fileName, byte[] file) {
        String enterCd = user.enterCd();
        Run run = run(enterCd, runId);
        Parsed p = parse(enterCd, file);
        Preview v = p.preview();
        if (!v.unmapped().isEmpty()) {
            throw PayrollInputException.conflict("매핑 안 된 외부 항목이 있어 저장할 수 없어요: "
                    + String.join(", ", v.unmapped()));
        }
        if (v.errorCount() > 0) {
            throw PayrollInputException.conflict("오류가 있는 행 " + v.errorCount() + "건을 고친 뒤 다시 올려 주세요");
        }
        if (v.empCount() == 0) {
            throw PayrollInputException.badRequest("사원 행이 없어요");
        }
        String name = fileName == null ? null : fileName.length() > 200 ? fileName.substring(0, 200) : fileName;
        long batchId = store.insertBatch(enterCd, run.runId(), name, file, v.empCount(), user.loginId());
        store.insertEmployees(enterCd, batchId, p.empIds());
        store.insertRows(enterCd, batchId, p.rows());
        if (!p.statements().isEmpty()) {
            store.saveStatements(enterCd, batchId, p.statements());
        }
        return store.batch(enterCd, run.runId(), batchId).orElseThrow();
    }

    @Transactional(readOnly = true)
    public List<Batch> batches(AuthUser user, long runId) {
        run(user.enterCd(), runId);
        return store.batches(user.enterCd(), runId);
    }

    Parsed parse(String enterCd, byte[] file) {
        List<List<String>> all;
        try {
            all = ImportCsv.parse(ImportCsv.decode(file));
        } catch (ImportCsv.MalformedCsvException e) {
            throw PayrollInputException.badRequest("CSV 형식이 올바르지 않아요");
        }
        List<Integer> lineNos = new ArrayList<>();
        List<List<String>> lines = new ArrayList<>();
        for (int i = 0; i < all.size(); i++) {
            List<String> r = all.get(i);
            boolean blank = r.stream().allMatch(c -> c == null || c.isBlank());
            if (blank || (!r.isEmpty() && r.get(0) != null && r.get(0).strip().startsWith(ImportCsv.COMMENT))) {
                continue;
            }
            lines.add(r);
            lineNos.add(i + 1);
        }
        if (lines.isEmpty()) {
            throw PayrollInputException.badRequest("파일이 비어 있어요");
        }
        if (lines.size() - 1 > MAX_ROWS) {
            throw PayrollInputException.badRequest("한 번에 " + MAX_ROWS + "명까지 올릴 수 있어요");
        }
        List<String> header = lines.get(0).stream().map(h -> h == null ? "" : h.strip()).toList();
        Map<String, Integer> fields = new LinkedHashMap<>();
        List<PayExtStore.Statement> statements = new ArrayList<>();
        int empCol = -1;
        // 항목 열 위치 → 외부 항목 이름
        Map<Integer, String> itemCols = new LinkedHashMap<>();
        List<Integer> blankCols = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (int c = 0; c < header.size(); c++) {
            String h = header.get(c);
            if (EMP_NO_HEADERS.contains(h)) {
                if (empCol >= 0) {
                    throw PayrollInputException.badRequest("'사번' 열이 두 번 있어요");
                }
                empCol = c;
            } else if (h.isEmpty()) {
                blankCols.add(c);
            } else if (!NAME_HEADERS.contains(h)) {
                if (!seen.add(h)) {
                    throw PayrollInputException.badRequest("항목 열 이름이 겹쳐요: " + h);
                }
                if (STATEMENT.contains(h)) {
                    fields.put(h, c);
                } else {
                    itemCols.put(c, h);
                }
            }
        }
        if (empCol < 0) {
            throw PayrollInputException.badRequest("첫 줄 머리글에 '사번' 열이 있어야 해요");
        }
        Map<String, ItemMap> maps = store.itemMaps(enterCd).stream()
                .collect(Collectors.toMap(ItemMap::extCode, m -> m, (a, b) -> a));
        Map<String, String> names = targets(enterCd).stream()
                .collect(Collectors.toMap(Target::itemCode, Target::itemName, (a, b) -> a));
        List<ColumnView> columns = new ArrayList<>();
        List<String> unmapped = new ArrayList<>();
        for (String ext : itemCols.values()) {
            ItemMap m = maps.get(ext);
            if (m == null) {
                unmapped.add(ext);
                columns.add(new ColumnView(ext, null, null, false, false));
            } else {
                columns.add(new ColumnView(ext, m.itemCode(), m.itemCode() == null ? null : names.get(m.itemCode()),
                        m.ignore(), true));
            }
        }

        Map<String, Long> extEmp = store.extEmpMaps(enterCd);
        List<RowError> errors = new ArrayList<>();
        int[] errorCount = {0};
        Set<Long> emps = new HashSet<>();
        // 사원 → 항목 → 합친 금액(여러 외부 항목이 한 항목으로 매핑되면 더한다)
        Map<Long, Map<String, Long>> sums = new LinkedHashMap<>();
        for (int i = 1; i < lines.size(); i++) {
            int rowNo = lineNos.get(i);
            List<String> r = lines.get(i);
            if (r.stream().skip(header.size()).anyMatch(value -> value != null && !value.isBlank())) {
                error(errors, errorCount, rowNo, "머리글 범위를 벗어난 칸에 값이 있어요");
                continue;
            }
            if (blankCols.stream().anyMatch(c -> !cell(r, c).isEmpty())) {
                error(errors, errorCount, rowNo, "머리글이 빈 열에 값이 있어요");
                continue;
            }
            String empNo = cell(r, empCol);
            if (empNo.isEmpty()) {
                error(errors, errorCount, rowNo, "사번이 비어 있어요");
                continue;
            }
            Optional<Long> empId = Optional.ofNullable(extEmp.get(empNo)).or(() -> empInfo.empIdByNo(enterCd, empNo));
            if (empId.isEmpty()) {
                error(errors, errorCount, rowNo, "사번을 찾을 수 없어요 — 외부 사번 매핑을 등록하세요");
                continue;
            }
            if (!emps.add(empId.get())) {
                error(errors, errorCount, rowNo, "같은 사원이 두 번 있어요");
                continue;
            }
            if (!fields.isEmpty()) {
                String basis = cell(r, fields.getOrDefault("계산방법", r.size()));
                if (basis.length() > 1000) {
                    error(errors, errorCount, rowNo, "계산방법은 1000자까지 적어 주세요");
                }
                Map<String, Long> values = new LinkedHashMap<>();
                fields.forEach((key, index) -> {
                    if ("계산방법".equals(key)) return;
                    String raw = cell(r, index).replace(",", "").replace(" ", "");
                    if (raw.isEmpty()) return;
                    boolean valid = key.equals("근로일수") ? raw.matches("[0-9]{1,5}")
                            : key.endsWith("분") ? raw.matches("[0-9]{1,10}") : AMOUNT.matcher(raw).matches();
                    if (valid) values.put(key, Long.parseLong(raw));
                    else error(errors, errorCount, rowNo, key + " 열의 정수 형식을 확인해 주세요");
                });
                statements.add(new PayExtStore.Statement(empId.get(), values.get("지급합계"), values.get("공제합계"),
                        values.get("실지급액"), basis.isBlank() ? null : basis,
                        values.containsKey("근로일수") ? values.get("근로일수").intValue() : null,
                        values.get("근로분"), values.get("연장분"), values.get("야간분"), values.get("휴일분")));
            }
            Map<String, Long> mine = sums.computeIfAbsent(empId.get(), k -> new LinkedHashMap<>());
            for (Map.Entry<Integer, String> col : itemCols.entrySet()) {
                ItemMap m = maps.get(col.getValue());
                if (m == null || m.ignore()) {
                    continue;
                }
                String raw = cell(r, col.getKey()).replace(",", "").replace(" ", "");
                if (raw.isEmpty()) {
                    continue;
                }
                if (!AMOUNT.matcher(raw).matches()) {
                    error(errors, errorCount, rowNo, "'" + col.getValue() + "' 열이 원 단위 정수가 아니에요");
                    continue;
                }
                long amount = Long.parseLong(raw);
                long combined = mine.getOrDefault(m.itemCode(), 0L) + amount;
                if (Math.abs(combined) >= 1_000_000_000_000_000L) {
                    error(errors, errorCount, rowNo, "합친 항목 금액이 저장 범위를 넘어요");
                    continue;
                }
                mine.put(m.itemCode(), combined);
            }
        }
        List<ExtRow> rows = new ArrayList<>();
        sums.forEach((emp, m) -> m.forEach((code, amount) -> rows.add(new ExtRow(emp, code, amount))));
        boolean confirmable = unmapped.isEmpty() && errorCount[0] == 0 && !emps.isEmpty();
        return new Parsed(new Preview(emps.size(), columns, unmapped, errors, errorCount[0], confirmable),
                List.copyOf(sums.keySet()), rows, statements);
    }

    private static String cell(List<String> r, int c) {
        return c < r.size() && r.get(c) != null ? r.get(c).strip() : "";
    }

    private static void error(List<RowError> errors, int[] count, int rowNo, String message) {
        count[0]++;
        if (errors.size() < MAX_ERRORS) {
            errors.add(new RowError(rowNo, message));
        }
    }

    // ---- 대조표 ----

    /**
     * 사원·항목 한 칸. ext·ours 는 그쪽에 값이 없으면 null(차이 계산에서는 0). side = 그 칸이 어느 쪽에 있는가,
     * status = 차이 판정(SAME 0원, ALLOWED 허용 오차 이하, DIFF).
     */
    public record Cell(long empId, String empNo, String empName, String itemCode, String itemName, String kind,
            Long ext, Long ours, long diff, String side, String status) {
    }

    /** 사원. side = 외부·우리 중 어느 쪽에 있는가. */
    public record EmpView(long empId, String empNo, String empName, String side, int diffCount) {
    }

    /** 항목별 합계(외부·우리·차이)와 차이 칸 수. */
    public record ItemTotal(String itemCode, String itemName, String kind, long ext, long ours, long diff,
            int diffCount) {
    }

    public record Summary(int empCount, int diffCount, int allowedCount, int extOnlyEmps, int oursOnlyEmps) {
    }

    /** batch 가 null 이면 이 차수에 가져온 외부 결과가 없다. calculated = 우리 계산 결과가 있는가. */
    public record Recon(long runId, Batch batch, long tolerance, boolean calculated, Summary summary,
            List<ItemTotal> items, List<EmpView> emps, List<Cell> cells, List<PayExtStore.Installment> installments) {
    }

    /** 대조표. batchId 가 없으면 이 차수의 가장 최근 묶음. 저장하지 않고 볼 때 계산한다. */
    @Transactional(readOnly = true)
    public Recon recon(AuthUser user, long runId, Long batchId) {
        return recon(user.enterCd(), runId, batchId);
    }

    Recon recon(String enterCd, long runId, Long batchId) {
        Run run = run(enterCd, runId);
        Optional<Batch> batch = batchId != null
                ? Optional.of(store.batch(enterCd, runId, batchId)
                        .orElseThrow(() -> PayrollInputException.notFound("가져온 외부 결과를 찾을 수 없어요")))
                : store.batches(enterCd, runId).stream().findFirst();
        LocalDate day = run.payDate() != null ? run.payDate() : LocalDate.now(SEOUL);
        long tolerance = settings.value(enterCd, EnterSettingKey.PAY_EXT_RECON_TOLERANCE, day);
        if (batch.isEmpty()) {
            return new Recon(runId, null, tolerance, false, new Summary(0, 0, 0, 0, 0), List.of(), List.of(),
                    List.of(), List.of());
        }

        // 우리 값: 급여대장과 같은 계산 결과(읽기만).
        PayLedgerService.Snapshot s = ledger.live(enterCd, run);
        Map<Long, Map<String, Long>> ours = new HashMap<>();
        Map<String, String> names = new HashMap<>();
        Map<String, String> kinds = new HashMap<>();
        for (Line l : s.lines()) {
            if (!PayLedgerService.PAY.equals(l.kind()) && !PayLedgerService.DEDUCT.equals(l.kind())) {
                continue;
            }
            ours.computeIfAbsent(l.empId(), k -> new HashMap<>()).merge(l.itemCode(), l.amount(), Math::addExact);
            names.putIfAbsent(l.itemCode(), l.itemName());
            kinds.putIfAbsent(l.itemCode(), l.kind());
        }
        Map<Long, Emp> ourEmps = s.emps().stream().collect(Collectors.toMap(Emp::empId, e -> e, (a, b) -> a));
        Map<Long, Map<String, Long>> ext = new HashMap<>();
        for (long id : store.employeeIds(enterCd, batch.get().batchId())) {
            ext.put(id, new HashMap<>());
        }
        for (ExtRow r : store.rows(enterCd, batch.get().batchId())) {
            ext.computeIfAbsent(r.empId(), k -> new HashMap<>()).put(r.itemCode(), r.amount());
        }
        for (Target t : targets(enterCd)) {
            names.putIfAbsent(t.itemCode(), t.itemName());
            kinds.putIfAbsent(t.itemCode(), t.kind());
        }

        // 사원: 우리 결과의 사원 + 외부 묶음의 사원(사번 순).
        Map<Long, String[]> who = new HashMap<>();
        ourEmps.values().forEach(e -> who.put(e.empId(), new String[] {e.empNo(), e.empName()}));
        for (Long id : ext.keySet()) {
            who.computeIfAbsent(id, k -> empInfo.employee(enterCd, k)
                    .map(e -> new String[] {e.empNo(), e.empName()})
                    .orElse(new String[] {String.valueOf(k), "(사원 없음)"}));
        }
        List<Long> empIds = new ArrayList<>(who.keySet());
        empIds.sort(Comparator.comparing((Long id) -> who.get(id)[0]).thenComparing(id -> id));

        List<Cell> cells = new ArrayList<>();
        List<EmpView> emps = new ArrayList<>();
        Map<String, long[]> totals = new TreeMap<>();
        int allowed = 0;
        int diffCount = 0;
        for (long id : empIds) {
            Map<String, Long> e = ext.getOrDefault(id, Map.of());
            Map<String, Long> o = ours.getOrDefault(id, Map.of());
            String empSide = !ext.containsKey(id) ? OURS_ONLY : !ourEmps.containsKey(id) ? EXT_ONLY : BOTH;
            Set<String> codes = new TreeSet<>(Comparator.comparing((String c) -> order(kinds.get(c)))
                    .thenComparing(c -> names.getOrDefault(c, c)).thenComparing(c -> c));
            codes.addAll(e.keySet());
            codes.addAll(o.keySet());
            int empDiff = 0;
            for (String code : codes) {
                Long x = e.get(code);
                Long y = o.get(code);
                long d = Math.subtractExact(x == null ? 0 : x, y == null ? 0 : y);
                String side = x == null ? OURS_ONLY : y == null ? EXT_ONLY : BOTH;
                String status = d == 0 ? SAME : Math.abs(d) <= tolerance ? ALLOWED : DIFF;
                String[] w = who.get(id);
                cells.add(new Cell(id, w[0], w[1], code, names.getOrDefault(code, code), kinds.get(code), x, y, d,
                        side, status));
                long[] t = totals.computeIfAbsent(code, k -> new long[3]);
                t[0] += x == null ? 0 : x;
                t[1] += y == null ? 0 : y;
                if (isDifferent(status, side)) {
                    t[2]++;
                    empDiff++;
                }
                if (ALLOWED.equals(status)) {
                    allowed++;
                }
                if (DIFF.equals(status)) {
                    diffCount++;
                }
            }
            String[] w = who.get(id);
            emps.add(new EmpView(id, w[0], w[1], empSide, empDiff));
        }
        List<ItemTotal> itemTotals = totals.entrySet().stream()
                .map(t -> new ItemTotal(t.getKey(), names.getOrDefault(t.getKey(), t.getKey()), kinds.get(t.getKey()),
                        t.getValue()[0], t.getValue()[1], t.getValue()[0] - t.getValue()[1], (int) t.getValue()[2]))
                .sorted(Comparator.comparing((ItemTotal t) -> order(t.kind())).thenComparing(ItemTotal::itemName))
                .toList();
        int extOnly = (int) emps.stream().filter(v -> EXT_ONLY.equals(v.side())).count();
        int oursOnly = (int) emps.stream().filter(v -> OURS_ONLY.equals(v.side())).count();
        return new Recon(runId, batch.get(), tolerance, !s.emps().isEmpty(),
                new Summary(emps.size(), diffCount, allowed, extOnly, oursOnly), itemTotals, emps, cells,
                store.installments(enterCd, runId).stream().filter(i -> ext.containsKey(i.empId())).toList());
    }

    /** '차이 있는 것만 보기'에 들어가는 칸: 금액이 다르거나(허용 포함) 한쪽에만 있다. */
    static boolean isDifferent(String status, String side) {
        return !SAME.equals(status) || !BOTH.equals(side);
    }

    private static int order(String kind) {
        return PayLedgerService.PAY.equals(kind) ? 0 : PayLedgerService.DEDUCT.equals(kind) ? 1 : 2;
    }

    /** 대조표 CSV(UTF-8 BOM). 사원·항목 칸 + 항목별 합계. */
    public record Export(String fileName, String csv, List<Long> empIds) {
    }

    @Transactional(readOnly = true)
    public Export export(AuthUser user, long runId, Long batchId, boolean diffOnly) {
        Recon r = recon(user.enterCd(), runId, batchId);
        return new Export("pay-ext-recon-" + runId + ".csv", csv(r, diffOnly),
                r.emps().stream().map(EmpView::empId).toList());
    }

    static String csv(Recon r, boolean diffOnly) {
        StringBuilder sb = new StringBuilder("﻿");
        line(sb, "사번", "이름", "항목", "구분", "외부", "우리 계산", "차이(외부-우리)", "판정", "비고");
        for (Cell c : r.cells()) {
            if (diffOnly && !isDifferent(c.status(), c.side())) {
                continue;
            }
            line(sb, c.empNo(), c.empName(), c.itemName(), kindLabel(c.kind()), num(c.ext()), num(c.ours()),
                    Long.toString(c.diff()), statusLabel(c.status()), sideLabel(c.side()));
        }
        sb.append("\r\n");
        line(sb, "항목별 합계", "", "항목", "구분", "외부", "우리 계산", "차이(외부-우리)", "차이 칸 수", "");
        for (ItemTotal t : r.items()) {
            line(sb, "", "", t.itemName(), kindLabel(t.kind()), Long.toString(t.ext()), Long.toString(t.ours()),
                    Long.toString(t.diff()), Integer.toString(t.diffCount()), "");
        }
        return sb.toString();
    }

    private static void line(StringBuilder sb, String... cells) {
        for (int i = 0; i < cells.length; i++) {
            if (i > 0) {
                sb.append(',');
            }
            // 금액(정수)은 그대로 쓴다 — 수식 방지 접두(')가 음수 차이에 붙지 않게.
            sb.append(cells[i] != null && AMOUNT.matcher(cells[i]).matches() ? cells[i] : EmployeeCsv.cell(cells[i]));
        }
        sb.append("\r\n");
    }

    private static String num(Long v) {
        return v == null ? "" : Long.toString(v);
    }

    private static String kindLabel(String kind) {
        return PayLedgerService.PAY.equals(kind) ? "지급" : PayLedgerService.DEDUCT.equals(kind) ? "공제" : "";
    }

    static String statusLabel(String status) {
        return switch (status) {
            case SAME -> "같음";
            case ALLOWED -> "허용";
            default -> "차이";
        };
    }

    static String sideLabel(String side) {
        return switch (side) {
            case EXT_ONLY -> "외부에만 있음";
            case OURS_ONLY -> "우리 계산에만 있음";
            default -> "";
        };
    }

    private Run run(String enterCd, long runId) {
        return runs.find(enterCd, runId).orElseThrow(() -> PayrollInputException.notFound("급여 차수를 찾을 수 없어요"));
    }
}
