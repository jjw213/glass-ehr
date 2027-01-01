package com.glassehr.payroll;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.glassehr.auth.AuthUser;
import com.glassehr.employee.Employee;
import com.glassehr.employee.EmployeeRepository;
import com.glassehr.legalrate.LegalRateService;
import com.glassehr.payroll.PayCalcStore.InsuranceRow;
import com.glassehr.payroll.PayCalcStore.ItemRow;
import com.glassehr.payroll.PayCalcStore.ResultRow;
import com.glassehr.payroll.PayExtResultService.Cell;
import com.glassehr.payroll.PayExtResultService.Preview;
import com.glassehr.payroll.PayExtResultService.Recon;
import com.glassehr.payroll.PayExtStore.Batch;
import com.glassehr.payroll.PayExtStore.ExtRow;
import com.glassehr.payroll.PayExtStore.ItemMap;
import com.glassehr.payroll.PayRunStore.Run;
import com.glassehr.payroll.PayExternalModeService.Change;
import com.glassehr.payroll.PayExternalModeService.Decision;
import com.glassehr.tenant.EnterSettingKey;
import com.glassehr.tenant.EnterSettingService;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/**
 * 외부 급여 결과 가져오기·대조표(#423): 여러 외부 항목 합치기, 무시, 매핑 안 된 항목·사원 거부, 한쪽에만 있는 사원·항목,
 * 허용 오차 경계, 우리 급여대장·계산 결과가 바뀌지 않음. 금액은 모두 시험용 가짜 값이다(법정 수치 아님).
 */
class PayExtResultServiceTest {

    private static final String ENTER = "T001";
    private static final LocalDate PAY_DATE = LocalDate.of(2099, 3, 25);

    private final PayRunStore runs = mock(PayRunStore.class);
    private final PayCalcStore calc = mock(PayCalcStore.class);
    private final PayLedgerStore ledgerStore = mock(PayLedgerStore.class);
    private final EmployeeRepository employees = mock(EmployeeRepository.class);
    private final PayEmpInfoStore empInfo = mock(PayEmpInfoStore.class);
    private final PayItemStore items = mock(PayItemStore.class);
    private final EnterSettingService settings = mock(EnterSettingService.class);
    private final PayExtStore store = mock(PayExtStore.class);
    private final AuthUser user = mock(AuthUser.class);
    private PayExtResultService service;

    // 외부 파일: 식대 = 식대 + 자가운전(합치기), 비고금액은 무시. X01 은 외부 사번 매핑으로 사원 1.
    private static final String CSV = String.join("\r\n",
            "사번,이름,기본급,식대,자가운전,국민연금,소득세,지방소득세,비고금액",
            "X01,가짜김,\"3,000,000\",60000,40000,150000,50010,5000,999",
            "E002,가짜이,2000000,,,100000,20000,,",
            "E003,가짜박,1000,,,,,,") + "\r\n";

    @BeforeEach
    void setUp() {
        PayLedgerService ledger = new PayLedgerService(runs, calc, ledgerStore, employees, empInfo, items,
                mock(LegalRateService.class), settings, store);
        service = new PayExtResultService(runs, store, ledger, items, empInfo, settings);
        when(user.enterCd()).thenReturn(ENTER);
        when(user.loginId()).thenReturn("pay1");
        when(runs.find(ENTER, 7L)).thenReturn(Optional.of(new Run(7L, YearMonth.of(2099, 3), 1, "REGULAR", "3월 정기",
                PAY_DATE, "INTERNAL", "CALCULATED", null, null)));
        when(items.list(ENTER)).thenReturn(List.of(item("BASE", "기본급"), item("MEAL", "식대")));
        Employee kim = emp(1L, "E001", "가짜김");
        Employee lee = emp(2L, "E002", "가짜이");
        when(employees.findByEnterCdOrderByEmpNoAsc(ENTER)).thenReturn(List.of(kim, lee));
        when(store.extEmpMaps(ENTER)).thenReturn(Map.of("X01", 1L));
        when(empInfo.empIdByNo(ENTER, "E002")).thenReturn(Optional.of(2L));
        when(empInfo.empIdByNo(ENTER, "E003")).thenReturn(Optional.of(3L));
        when(empInfo.empIdByNo(ENTER, "E009")).thenReturn(Optional.empty());
        when(empInfo.employee(ENTER, 3L)).thenReturn(Optional.of(
                new PayEmpInfoStore.Emp(3L, "E003", "가짜박", LocalDate.of(2090, 1, 2), null)));
        when(store.itemMaps(ENTER)).thenReturn(List.of(map("기본급", "BASE"), map("식대", "MEAL"),
                map("자가운전", "MEAL"), map("국민연금", "SYS.NATIONAL_PENSION"), map("소득세", "SYS.INCOME_TAX"),
                map("지방소득세", "SYS.LOCAL_TAX"), new ItemMap("비고금액", null, true, "pay1", LocalDateTime.now())));
        // 우리 계산: 사원1 기본급 3,000,000·식대 100,000·연금 150,000·소득세 50,000·지방세 5,000,
        //           사원2 기본급 2,000,000·연금 100,000·소득세 20,000·지방세 2,000
        when(calc.results(ENTER, 7L)).thenReturn(List.of(result(1L, 3_100_000, 50_000L, 5_000L),
                result(2L, 2_000_000, 20_000L, 2_000L)));
        when(calc.items(ENTER, 7L)).thenReturn(List.of(payItem(1L, "BASE", "기본급", 3_000_000),
                payItem(1L, "MEAL", "식대", 100_000), payItem(2L, "BASE", "기본급", 2_000_000)));
        when(calc.insurances(ENTER, 7L)).thenReturn(List.of(ins(1L, 150_000, 160_000), ins(2L, 100_000, 110_000)));
        when(store.insertBatch(eq(ENTER), eq(7L), any(), any(), anyInt(), any())).thenReturn(55L);
        when(store.batch(ENTER, 7L, 55L)).thenReturn(Optional.of(batch()));
        when(store.batches(ENTER, 7L)).thenReturn(List.of(batch()));
    }

    @Test
    void 무시한_문자열과_머리글_밖_공백은_허용한다() {
        assertThat(upload("사번,기본급,비고금액\r\nE002,100,확인 완료, ,\r\n"))
                .containsExactly(new ExtRow(2L, "BASE", 100));
    }

    @Test
    void 머리글_밖에_금액이_나뉜_행은_저장하지_않는다() {
        String csv = "사번,기본급\r\nE002,2,000,000\r\n";
        assertInvalidColumn(csv);
    }

    @Test
    void 빈_머리글_열에_값이_있으면_저장하지_않는다() {
        assertInvalidColumn("사번,기본급,\r\nE002,2,000\r\n");
        assertInvalidColumn("사번,  ,기본급\r\nE002,0,100\r\n");
    }

    @Test
    void 빈_머리글_열이_공백이면_허용한다() {
        assertThat(upload("사번,,기본급\r\nE002, ,100\r\n"))
                .containsExactly(new ExtRow(2L, "BASE", 100));
    }

    private void assertInvalidColumn(String csv) {
        Preview p = service.preview(user, 7L, bytes(csv));
        assertThat(p.confirmable()).isFalse();
        assertThat(p.errors()).extracting(PayExtResultService.RowError::rowNo).containsExactly(2);
        assertThatThrownBy(() -> service.upload(user, 7L, "ext.csv", bytes(csv)))
                .isInstanceOf(PayrollInputException.class);
        verify(store, never()).insertBatch(anyString(), anyLong(), any(), any(), anyInt(), any());
    }

    @Test
    void 금액이_없는_사원도_묶음에_남고_빈칸은_0원이_되지_않는다() {
        assertThat(upload("사번,기본급\r\nE002,\r\nE003,\r\n")).isEmpty();
        List<Long> ids = List.of(2L, 3L);
        verify(store).insertEmployees(ENTER, 55L, ids);
        when(store.employeeIds(ENTER, 55L)).thenReturn(ids);
        tolerance(0);
        Recon r = service.recon(user, 7L, null);
        assertThat(r.emps()).extracting(PayExtResultService.EmpView::side)
                .containsExactly("OURS_ONLY", "BOTH", "EXT_ONLY");
        assertThat(cell(r, 2L, "BASE").ext()).isNull();
    }

    @Test
    void 여러_외부_항목을_합치고_무시_항목을_빼서_새_묶음으로_저장한다() {
        Preview p = service.preview(user, 7L, bytes(CSV));
        assertThat(p.confirmable()).isTrue();
        assertThat(p.empCount()).isEqualTo(3);
        assertThat(p.unmapped()).isEmpty();

        List<ExtRow> rows = upload(CSV);
        assertThat(rows).contains(new ExtRow(1L, "MEAL", 100_000), new ExtRow(1L, "BASE", 3_000_000),
                new ExtRow(3L, "BASE", 1_000));
        assertThat(rows).noneMatch(r -> r.amount() == 999);
        assertThat(rows).filteredOn(r -> r.empId() == 2L).extracting(ExtRow::itemCode)
                .containsExactlyInAnyOrder("BASE", "SYS.NATIONAL_PENSION", "SYS.INCOME_TAX");
        verify(store).insertBatch(eq(ENTER), eq(7L), eq("ext.csv"), any(), eq(3), eq("pay1"));
    }

    @Test
    void 매핑_안_된_항목이나_찾을_수_없는_사원이_있으면_저장하지_않는다() {
        String unmapped = "사번,기본급,상여\r\nE002,2000000,500\r\n";
        Preview p = service.preview(user, 7L, bytes(unmapped));
        assertThat(p.confirmable()).isFalse();
        assertThat(p.unmapped()).containsExactly("상여");
        assertThatThrownBy(() -> service.upload(user, 7L, "ext.csv", bytes(unmapped)))
                .isInstanceOf(PayrollInputException.class).hasMessageContaining("상여");

        String unknown = "사번,기본급\r\nE009,2000000\r\nE002,1x\r\n";
        Preview q = service.preview(user, 7L, bytes(unknown));
        assertThat(q.confirmable()).isFalse();
        assertThat(q.errors()).extracting(PayExtResultService.RowError::rowNo).containsExactly(2, 3);
        // 오류 문구에 금액·사번을 넣지 않는다.
        assertThat(q.errors()).allSatisfy(e -> assertThat(e.message()).doesNotContain("E009", "2000000", "1x"));
        assertThatThrownBy(() -> service.upload(user, 7L, "ext.csv", bytes(unknown)))
                .isInstanceOf(PayrollInputException.class);
        verify(store, never()).insertBatch(anyString(), anyLong(), any(), any(), anyInt(), any());
    }

    @Test
    void 한쪽에만_있는_사원과_항목을_표시하고_항목별_차이를_합한다() {
        List<ExtRow> saved = upload(CSV);
        when(store.rows(ENTER, 55L)).thenReturn(saved);
        tolerance(0);

        Recon r = service.recon(user, 7L, null);
        assertThat(r.batch().batchId()).isEqualTo(55L);
        assertThat(r.emps()).extracting(PayExtResultService.EmpView::empNo, PayExtResultService.EmpView::side)
                .containsExactly(org.assertj.core.groups.Tuple.tuple("E001", "BOTH"),
                        org.assertj.core.groups.Tuple.tuple("E002", "BOTH"),
                        org.assertj.core.groups.Tuple.tuple("E003", "EXT_ONLY"));
        assertThat(r.summary().extOnlyEmps()).isEqualTo(1);
        Cell local2 = cell(r, 2L, "SYS.LOCAL_TAX");
        assertThat(local2.side()).isEqualTo("OURS_ONLY");
        assertThat(local2.ext()).isNull();
        assertThat(local2.diff()).isEqualTo(-2_000);
        assertThat(cell(r, 1L, "MEAL").status()).isEqualTo("SAME");
        assertThat(cell(r, 3L, "BASE").side()).isEqualTo("EXT_ONLY");

        PayExtResultService.ItemTotal base = r.items().stream().filter(t -> t.itemCode().equals("BASE")).findFirst()
                .orElseThrow();
        assertThat(base.ext()).isEqualTo(5_001_000);
        assertThat(base.ours()).isEqualTo(5_000_000);
        assertThat(base.diff()).isEqualTo(1_000);
        assertThat(base.diffCount()).isEqualTo(1);

        // CSV: 차이만 보기(기본)는 같은 칸을 빼고, 전체는 넣는다. 항목별 합계를 함께 쓴다.
        String diffOnly = PayExtResultService.csv(r, true);
        assertThat(diffOnly).contains("우리 계산에만 있음", "외부에만 있음", "항목별 합계").contains("E002,가짜이,지방소득세,공제,,2000,-2000,차이,우리 계산에만 있음")
                .doesNotContain("E001,가짜김,식대");
        assertThat(PayExtResultService.csv(r, false)).contains("E001,가짜김,식대,지급,100000,100000,0,같음,");
    }

    @Test
    void 허용_오차_이하는_허용으로_표시하고_숨기지_않는다() {
        List<ExtRow> saved = upload(CSV);
        when(store.rows(ENTER, 55L)).thenReturn(saved);
        tolerance(10);
        Cell tax = cell(service.recon(user, 7L, null), 1L, "SYS.INCOME_TAX");
        assertThat(tax.diff()).isEqualTo(10);
        assertThat(tax.status()).isEqualTo("ALLOWED");
        assertThat(PayExtResultService.isDifferent(tax.status(), tax.side())).isTrue();

        tolerance(9);
        assertThat(cell(service.recon(user, 7L, null), 1L, "SYS.INCOME_TAX").status()).isEqualTo("DIFF");

        tolerance(0);
        Recon zero = service.recon(user, 7L, null);
        assertThat(cell(zero, 1L, "SYS.INCOME_TAX").status()).isEqualTo("DIFF");
        assertThat(zero.tolerance()).isZero();
    }

    @Test
    void 가져오기와_대조는_우리_급여대장과_계산_결과를_바꾸지_않는다() {
        List<ExtRow> saved = upload(CSV);
        when(store.rows(ENTER, 55L)).thenReturn(saved);
        tolerance(0);
        service.recon(user, 7L, null);
        service.export(user, 7L, 55L, true);

        verify(ledgerStore, never()).insert(any(), any(), any(), any());
        verify(calc, never()).insert(any(), anyLong(), any(), any(), any(), anyLong(), any());
        verify(calc, never()).insertInsurances(any(), anyLong(), any());
        verify(calc, never()).insertDeductions(any(), anyLong(), any());
        verify(runs, never()).setStage(any(), anyLong(), any(), any());
    }

    @Test
    void 다른_차수의_묶음은_찾을_수_없다() {
        when(store.batch(ENTER, 7L, 99L)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.recon(user, 7L, 99L)).isInstanceOf(PayrollInputException.class);
        when(runs.find(ENTER, 8L)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.preview(user, 8L, bytes(CSV))).isInstanceOf(PayrollInputException.class);
    }

    @Test
    void 매핑은_우리_항목이나_무시만_받는다() {
        assertThatThrownBy(() -> service.saveItemMap(user, new PayExtResultService.MapRequest("상여", "NOPE", false)))
                .isInstanceOf(PayrollInputException.class);
        assertThatThrownBy(() -> service.saveItemMap(user, new PayExtResultService.MapRequest("사번", "BASE", false)))
                .isInstanceOf(PayrollInputException.class);
        service.saveItemMap(user, new PayExtResultService.MapRequest(" 상여 ", "SYS.INCOME_TAX", false));
        verify(store).saveItemMap(ENTER, "상여", "SYS.INCOME_TAX", false, "pay1");
        service.saveItemMap(user, new PayExtResultService.MapRequest("메모", "BASE", true));
        verify(store).saveItemMap(ENTER, "메모", null, true, "pay1");
    }

    // ---- 도우미 ----

    @SuppressWarnings("unchecked")
    private List<ExtRow> upload(String csv) {
        org.mockito.Mockito.clearInvocations(store);
        service.upload(user, 7L, "ext.csv", bytes(csv));
        ArgumentCaptor<List<ExtRow>> rows = ArgumentCaptor.forClass(List.class);
        verify(store).insertRows(eq(ENTER), eq(55L), rows.capture());
        return rows.getValue();
    }

    private void tolerance(int won) {
        when(settings.value(ENTER, EnterSettingKey.PAY_EXT_RECON_TOLERANCE, PAY_DATE)).thenReturn(won);
    }

    private static Cell cell(Recon r, long empId, String code) {
        return r.cells().stream().filter(c -> c.empId() == empId && c.itemCode().equals(code)).findFirst()
                .orElseThrow();
    }

    private static byte[] bytes(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }

    private static Batch batch() {
        return new Batch(55L, 7L, "ext.csv", 3, "pay1", LocalDateTime.of(2099, 3, 26, 9, 0));
    }

    private static ItemMap map(String ext, String code) {
        return new ItemMap(ext, code, false, "pay1", LocalDateTime.of(2099, 3, 1, 9, 0));
    }

    private static Employee emp(long id, String no, String name) {
        Employee e = mock(Employee.class);
        when(e.getEmpId()).thenReturn(id);
        when(e.getEmpNo()).thenReturn(no);
        when(e.getName()).thenReturn(name);
        return e;
    }

    @Test
    void 외부_명세서_합계와_시간은_매핑하지_않고_항목과_구분한다() {
        var parsed = service.parse(ENTER, bytes("사번,기본급,지급합계,공제합계,실지급액,계산방법,근로일수,근로분,연장분,야간분,휴일분\n"
                + "E002,100,100,0,100,월 고정,20,9600,60,0,0"));
        assertThat(parsed.preview().confirmable()).isTrue();
        assertThat(parsed.rows()).containsExactly(new ExtRow(2, "BASE", 100));
        assertThat(parsed.statements()).containsExactly(new PayExtStore.Statement(2, 100L, 0L, 100L, "월 고정",
                20, 9600L, 60L, 0L, 0L));
        assertInvalidColumn("사번,기본급,실지급액,근로분\nE002,100,100,1.5");
    }

    private final PayRunService runService = mock(PayRunService.class);
    private final PayRetroStore retro = mock(PayRetroStore.class);

    @Test
    void 소급_반영을_취소하기_전에는_외부_계산으로_바꿀_수_없다() {
        var modes = modes("CALCULATED");
        when(retro.forRun(ENTER, 7)).thenReturn(Map.of(1L, new PayRetroStore.RunRetro(100, 0, 0, 0)));
        assertThatThrownBy(() -> modes.change(user, 7, new Change("EXTERNAL", 55L)))
                .isInstanceOf(PayrollInputException.class).hasMessageContaining("소급 반영을 먼저 취소");
        verify(calc, never()).deleteRun(ENTER, 7);
    }

    private PayExternalModeService modes(String stage) {
        when(runService.lockRun(ENTER, 7)).thenReturn(new Run(7, YearMonth.of(2099, 3), 1, "OTHER", "예시",
                PAY_DATE, "INTERNAL", stage, null, LocalDateTime.now()));
        when(runs.targets(ENTER, 7)).thenReturn(List.of(new PayRunStore.Target(2, PAY_DATE, null, false, false, false)));
        when(store.rows(ENTER, 55)).thenReturn(List.of(new ExtRow(2, "BASE", 100),
                new ExtRow(2, "SYS.NATIONAL_PENSION", 5), new ExtRow(2, "SYS.INCOME_TAX", 3),
                new ExtRow(2, "SYS.LOCAL_TAX", 1)));
        return new PayExternalModeService(runService, runs, store, items, calc, service, retro);
    }

    private static PayExtStore.Statement statement(long id, long net) {
        return new PayExtStore.Statement(id, 100L, 9L, net, null, null, null, null, null, null);
    }

    @Test
    void 외부_정산은_회차와_금액을_검증하고_포함된_건만_합계_변경_없이_기록한다() {
        var modes = modes("CALCULATED");
        var month = YearMonth.of(2099, 4);
        when(runService.lockRun(ENTER, 7)).thenReturn(new Run(7, month, 1, "REGULAR", "정기",
                month.atDay(25), "INTERNAL", "CALCULATED", null, LocalDateTime.now()));
        when(store.statements(ENTER, 7, 55)).thenReturn(Map.of(2L, statement(2, 91)));
        var plan = InsuranceAdjustment.parse("2099-04:3|2099-05:2", 5, month);
        var worker = new InsuranceAdjustment(11, 2, "GENERAL", "NATIONAL_PENSION", "EMPLOYEE", 5, plan, 0, 0);
        var company = new InsuranceAdjustment(12, 2, "GENERAL", "NATIONAL_PENSION", "EMPLOYER", 5, plan, 0, 0);
        when(calc.adjustments(ENTER, month)).thenReturn(List.of(worker, company));
        var yes = new Decision(11, 1, 3, true);
        var no = new Decision(12, 1, 3, false);
        for (var invalid : List.of(List.of(yes), List.of(yes, yes, no), List.of(new Decision(11, 1, 4, true), no),
                List.of(new Decision(11, 2, 3, true), no), List.of(new Decision(11, 1, 3, null), no),
                List.of(yes, no, new Decision(99, 1, 3, true)))) {
            assertThatThrownBy(() -> modes.change(user, 7, new Change("EXTERNAL", 55L, invalid)))
                    .isInstanceOf(PayrollInputException.class);
        }
        verify(calc, never()).deleteRun(ENTER, 7);
        modes.change(user, 7, new Change("EXTERNAL", 55L, List.of(yes, no)));
        verify(calc).insertAdjustments(ENTER, 7, List.of(new InsuranceAdjustment.Posting(worker, plan.getFirst())));
        verify(calc).insertInsurances(ENTER, 7, List.of(
                new InsuranceRow(2, "NATIONAL_PENSION", 0, 5, 0, 5, 0, false, "외부")));

        when(runService.lockRun(ENTER, 7)).thenReturn(new Run(7, month, 1, "REGULAR", "정기",
                month.atDay(25), "EXTERNAL", "CALCULATED", null, LocalDateTime.now()));
        when(runs.externalBatch(ENTER, 7)).thenReturn(55L);
        modes.change(user, 7, new Change("EXTERNAL", 55L, List.of(new Decision(11, 1, 3, false), no)));
        verify(store).clearAdjustments(ENTER, 7);
        verify(calc).insertAdjustments(ENTER, 7, List.of());
        verify(calc).deleteRun(ENTER, 7);
    }

    @Test
    void 외부_반영은_세액과_보험을_공통_결과에_넣고_계산_단계로_진행한다() {
        var modes = modes("INPUT");
        when(store.statements(ENTER, 7, 55)).thenReturn(Map.of(2L, statement(2, 91)));
        modes.change(user, 7, new PayExternalModeService.Change("EXTERNAL", 55L));
        var result = ArgumentCaptor.forClass(PayCalcEngine.Result.class);
        verify(calc).insertResult(eq(ENTER), eq(7L), result.capture(), any(),
                eq(3L), eq(1L), eq("외부"), eq(55L), anyLong(), eq("pay1"));
        assertThat(result.getValue().lines().get(0).basis()).isNull();
        verify(calc).insertInsurances(ENTER, 7, List.of(
                new InsuranceRow(2, "NATIONAL_PENSION", 0, 5, 0, 5, 0, false, "외부")));
        verify(runs).setMode(ENTER, 7, "EXTERNAL", 55L, null, "pay1");
        verify(runService).advance(user, 7, "INPUT");
    }

    @Test
    void 합계가_맞아도_한도가_있거나_종류를_확인할_수_없는_비과세는_반영하지_않는다() {
        var modes = modes("CALCULATED");
        when(store.statements(ENTER, 7, 55)).thenReturn(Map.of(2L, statement(2, 91)));
        when(items.list(ENTER)).thenReturn(List.of(new PayItemStore.Row(1, "BASE", "시험 수당", "PAY",
                "NONTAX", "TEST", false, false, false, true, PAY_DATE, null)));
        var change = new PayExternalModeService.Change("EXTERNAL", 55L);
        when(items.nontaxKinds()).thenReturn(List.of(
                new PayItemStore.NontaxKind("TEST", "시험", "예시", "TEST_LIMIT", "MONTH")));
        assertThatThrownBy(() -> modes.change(user, 7, change)).hasMessageContaining("과세·비과세");
        when(items.nontaxKinds()).thenReturn(List.of());
        assertThatThrownBy(() -> modes.change(user, 7, change)).hasMessageContaining("과세·비과세");
        verify(calc, never()).deleteRun(ENTER, 7);

        when(items.nontaxKinds()).thenReturn(List.of(
                new PayItemStore.NontaxKind("TEST", "시험", "예시", null, null)));
        modes.change(user, 7, change);
        var result = ArgumentCaptor.forClass(PayCalcEngine.Result.class);
        verify(calc).insertResult(eq(ENTER), eq(7L), result.capture(), any(),
                eq(3L), eq(1L), eq("외부"), eq(55L), anyLong(), eq("pay1"));
        assertThat(result.getValue().nontax()).isEqualTo(100);
        assertThat(result.getValue().taxable()).isZero();
    }

    @Test
    void 같은_묶음_재반영은_결과와_대조_건수를_덮어쓰지_않는다() {
        var modes = modes("CALCULATED");
        when(runService.lockRun(ENTER, 7)).thenReturn(new Run(7, YearMonth.of(2099, 3), 1, "OTHER", "예시",
                PAY_DATE, "EXTERNAL", "CALCULATED", null, LocalDateTime.now()));
        when(runs.externalBatch(ENTER, 7)).thenReturn(55L);
        when(store.statements(ENTER, 7, 55)).thenReturn(Map.of(2L, statement(2, 91)));
        modes.change(user, 7, new PayExternalModeService.Change("EXTERNAL", 55L));
        verify(runService).detail(user, 7);

        when(runService.lockRun(ENTER, 7)).thenReturn(new Run(7, YearMonth.of(2099, 3), 1, "OTHER", "예시",
                PAY_DATE, "EXTERNAL", "INPUT", null, LocalDateTime.now()));
        modes.change(user, 7, new PayExternalModeService.Change("EXTERNAL", 55L));
        verify(runService).advance(user, 7, "INPUT");
        verify(calc, never()).deleteRun(ENTER, 7);
        verify(runs, never()).setMode(anyString(), anyLong(), anyString(), any(), any(), anyString());
    }

    @Test
    void 대상자_누락_초과_합계_불일치_다른_묶음과_확정_후_변경을_거부한다() {
        var modes = modes("CALCULATED");
        var change = new PayExternalModeService.Change("EXTERNAL", 55L);
        assertThatThrownBy(() -> modes.change(user, 7, change)).hasMessageContaining("대상자");
        when(store.statements(ENTER, 7, 55)).thenReturn(Map.of(2L, statement(2, 91), 3L, statement(3, 91)));
        assertThatThrownBy(() -> modes.change(user, 7, change)).hasMessageContaining("초과");
        when(store.statements(ENTER, 7, 55)).thenReturn(Map.of(2L, statement(2, 90)));
        assertThatThrownBy(() -> modes.change(user, 7, change)).hasMessageContaining("실지급액");
        assertThatThrownBy(() -> modes.change(user, 7, new PayExternalModeService.Change("EXTERNAL", 56L)))
                .hasMessageContaining("찾을 수 없어요");
        assertThatThrownBy(() -> modes("CONFIRMED").change(user, 7, change)).hasMessageContaining("확정 전");
        assertThatThrownBy(() -> modes("PAID").change(user, 7, new PayExternalModeService.Change("INTERNAL", null)))
                .hasMessageContaining("확정 전");
        verify(runs, never()).setMode(anyString(), anyLong(), anyString(), any(), any(), anyString());
    }

    private static PayItemStore.Row item(String code, String name) {
        return new PayItemStore.Row(1L, code, name, PayItemService.PAY, "TAXABLE", null, true, true, false, true,
                LocalDate.of(2090, 1, 1), null, "INPUT", null, null, false);
    }

    private static ResultRow result(long empId, long gross, Long incomeTax, Long localTax) {
        return new ResultRow(empId, gross, gross, 0, 0, 3L, "pay1", LocalDateTime.of(2099, 3, 20, 9, 0), incomeTax,
                localTax, "간이세액표");
    }

    private static ItemRow payItem(long empId, String code, String name, long amount) {
        return new ItemRow(empId, code, name, 1, amount, null, amount, 0, null, "근거");
    }

    private static InsuranceRow ins(long empId, long employee, long employer) {
        return new InsuranceRow(empId, "NATIONAL_PENSION", 1, employee + employer, 0, employee, employer, false,
                "보험 근거");
    }
}
