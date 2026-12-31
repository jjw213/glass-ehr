package com.glassehr.form;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.glassehr.approval.ApprovalException;
import com.glassehr.auth.AuthUser;
import com.glassehr.employee.Employee;
import com.glassehr.employee.EmployeeRepository;
import com.glassehr.form.FormPayrollLink.AmountSource;
import com.glassehr.form.FormPayrollLink.Direction;
import com.glassehr.form.FormPayrollLink.MonthRule;
import com.glassehr.form.FormPayrollLink.Rule;
import com.glassehr.form.FormPayrollLinkService.CancelRequest;
import com.glassehr.form.FormSchema.Field;
import com.glassehr.form.FormSchema.FieldType;
import com.glassehr.form.FormSchema.InvalidException;
import com.glassehr.payroll.PayRunStore;
import com.glassehr.payroll.PayItemService;
import com.glassehr.payroll.PayrollFormLink;
import com.glassehr.payroll.PayItemStore;
import com.glassehr.payroll.PayrollInputSource;
import com.glassehr.payroll.PayrollInputStore;
import com.glassehr.payroll.PayrollInputWriter;
import com.glassehr.tenant.EnterCompanyGate;
import com.glassehr.tenant.TenantModuleResolver;
import com.glassehr.tenant.TenantModules;
import com.glassehr.workperiod.WorkPeriodGuard;
import com.glassehr.workperiod.WorkPeriodKind;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

/** 승인 → 원장 생성, 칸 값별 항목, 마감 전/후 승인 후 취소, 법인 격리(#298). */
class FormPayrollLinkServiceTest {

    static final String A = "C001";
    static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-24T01:00:00Z"), ZoneId.of("Asia/Seoul"));
    static final YearMonth DEC = YearMonth.of(2026, 12);
    static final YearMonth JAN = YearMonth.of(2027, 1);
    static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 24, 10, 0);
    static final WorkPeriodKind PAY = WorkPeriodKind.PAYROLL_MONTH;

    static final List<Field> FIELDS = List.of(
            new Field("target", "대상", FieldType.SELECT, true, null, null, null, null, null, null, null),
            new Field("amount", "금액", FieldType.MONEY, true, null, null, null, null, null, null, null));
    static final Rule RULE = new Rule(Direction.PAY, null, "target",
            Map.of("SELF", "SCHOOL_AID_SELF", "CHILD", "SCHOOL_AID_CHILD"), AmountSource.FIELD, "amount", null, null,
            MonthRule.APPROVAL_MONTH, null);
    static final FormStore.FormDef FORM = new FormStore.FormDef(1, "SCHOOL", "학자금 신청", null, true, NOW);
    static final FormStore.Version VERSION = new FormStore.Version(10, 1, 1, FormSchema.toJson(FIELDS), "PAYROLL",
            LocalDate.of(2026, 1, 1), "hr1", NOW, FormPayrollLink.toJson(RULE));

    final FormStore store = mock(FormStore.class);
    final PayItemStore payItemStore = mock(PayItemStore.class);
    final PayItemService payItems = mock(PayItemService.class);
    final PayrollInputWriter writer = mock(PayrollInputWriter.class);
    final PayrollInputStore inputs = mock(PayrollInputStore.class);
    final PayRunStore runs = mock(PayRunStore.class);
    final WorkPeriodGuard periods = mock(WorkPeriodGuard.class);
    final EnterCompanyGate companies = mock(EnterCompanyGate.class);
    final TenantModuleResolver modules = mock(TenantModuleResolver.class);
    final EmployeeRepository employees = mock(EmployeeRepository.class);
    final Employee applicant = mock(Employee.class);
    final PayrollFormLink service = new PayrollFormLink(store, payItemStore, payItems, writer, inputs,
            periods, runs, companies, modules, employees, CLOCK, mock(com.glassehr.payroll.FormAccountChange.class),
            mock(com.glassehr.payroll.FormWithholdingChange.class));
    final AuthUser admin = new AuthUser("T001", A, A, "hr1", 1L, Set.of("HR"), Set.of(), Set.of(), "ip");

    static PayItemStore.Row item(String code, String kind, String tax) {
        return new PayItemStore.Row(1, code, code, kind, tax, "NONTAX".equals(tax) ? "SCHOOL" : null, false, false,
                false, true, LocalDate.of(2026, 1, 1), null);
    }

    static FormRequestApprovedEvent approved(String target, int amount) {
        return new FormRequestApprovedEvent(A, 100, 1, "SCHOOL", 10, "PAYROLL", 5,
                Map.of("target", target, "amount", amount));
    }

    static PayrollInputStore.Row ledger(String month) {
        return new PayrollInputStore.Row(50, 5, month, "SCHOOL_AID_CHILD", 300000L, null, "WON", "REQUEST",
                "FORM:100", null, "ACTIVE", "form-link", NOW, null, null, null);
    }

    @BeforeEach
    void setUp() {
        when(employees.findByEnterCdAndEmpId(eq(A), anyLong())).thenReturn(Optional.of(applicant));
        when(applicant.getHireDate()).thenReturn(LocalDate.of(2026, 1, 1));
        when(companies.tenantOf(A)).thenReturn("T001");
        when(modules.enabledModules("T001")).thenReturn(Set.of(TenantModules.PAYROLL));
        when(store.version(A, 10L)).thenReturn(Optional.of(VERSION));
        when(store.form(A, 1L)).thenReturn(Optional.of(FORM));
        when(payItems.lockForLedger(eq(A), any(), any()))
                .thenAnswer(inv -> item(inv.getArgument(1), "PAY", "TAXABLE"));
        FormStore.Request req = new FormStore.Request(100, 1, 10, 5, "학자금", "{}", "APPROVED", NOW, NOW, null);
        when(store.lockRequest(A, 100L)).thenReturn(Optional.of(req));
        when(store.request(A, 100L)).thenReturn(Optional.of(req));
        when(store.cancel(eq(A), eq(100L), eq("hr1"), any(), any())).thenReturn(1);
    }

    @Test
    void 원장_금액을_쓰지_않는_항목은_목록과_게시와_승인에서_제외한다() {
        for (String method : List.of("WAGE", "FIXED", "PREMIUM", "FORMULA")) {
            var row = new PayItemStore.Row(2, "SCHOOL_AID_CHILD", "학자금", "PAY", "TAXABLE", null,
                    false, false, false, true, LocalDate.of(2026, 1, 1), null, method, null, null, false);
            when(payItemStore.list(A)).thenReturn(List.of(item("SCHOOL_AID_SELF", "PAY", "TAXABLE"), row));
            assertThat(service.payItems(admin)).extracting(FormPayrollLinkService.PayItemOption::itemCode)
                    .containsExactly("SCHOOL_AID_SELF");
            assertThatThrownBy(() -> service.check(A, RULE, FIELDS, LocalDate.of(2027, 1, 1)))
                    .isInstanceOf(InvalidException.class).hasMessageContaining("INPUT");
            when(payItems.lockForLedger(eq(A), any(), any())).thenReturn(row);
            assertThatThrownBy(() -> service.onApproved(approved("CHILD", 300000)))
                    .isInstanceOf(ApprovalException.class).hasMessageContaining("INPUT");
        }
        verifyNoInteractions(writer);
    }

    @Test
    void 최종_승인되면_칸_값에_맞는_급여항목으로_원장에_한_줄_넣는다() {
        service.onApproved(approved("CHILD", 300000));
        verify(writer).putPayItem(A, 5, DEC, "SCHOOL_AID_CHILD", 300000, PayrollInputSource.REQUEST, "FORM:100", null,
                "form-link");
        service.onApproved(new FormRequestApprovedEvent(A, 101, 1, "SCHOOL", 10, "PAYROLL", 6,
                Map.of("target", "SELF", "amount", 200000)));
        verify(writer).putPayItem(A, 6, DEC, "SCHOOL_AID_SELF", 200000, PayrollInputSource.REQUEST, "FORM:101", null,
                "form-link");
    }

    private void useDateRule() {
        Rule rule = new Rule(Direction.PAY, "SCHOOL_AID_CHILD", null, null, AmountSource.FIELD, "amount",
                null, null, MonthRule.FIELD, "date");
        when(store.version(A, 10L)).thenReturn(Optional.of(new FormStore.Version(10, 1, 1, VERSION.fieldsJson(),
                "PAYROLL", LocalDate.of(2026, 1, 1), "hr1", NOW, FormPayrollLink.toJson(rule))));
    }

    @Test
    void 입사월_전은_거부하고_월말에_입사해도_입사월은_허용한다() {
        useDateRule();
        when(runs.startMonth(A)).thenReturn(Optional.of(DEC.minusMonths(2)));
        when(applicant.getHireDate()).thenReturn(DEC.atEndOfMonth());
        assertThatThrownBy(() -> service.onApproved(new FormRequestApprovedEvent(A, 100, 1, "SCHOOL", 10,
                "PAYROLL", 5, Map.of("date", "2026-11-30", "amount", 300000))))
                .isInstanceOf(ApprovalException.class).hasMessageContaining("입사월");
        verifyNoInteractions(writer);

        service.onApproved(new FormRequestApprovedEvent(A, 101, 1, "SCHOOL", 10, "PAYROLL", 5,
                Map.of("date", "2026-12-01", "amount", 300000)));
        verify(writer).putPayItem(A, 5, DEC, "SCHOOL_AID_CHILD", 300000, PayrollInputSource.REQUEST, "FORM:101",
                null, "form-link");
    }

    @Test
    void 입력한_날짜가_급여_시작월_전이면_시작월부터_열린_달을_찾는다() {
        YearMonth start = YearMonth.of(2026, 11);
        when(runs.startMonth(A)).thenReturn(Optional.of(start));
        useDateRule();
        service.onApproved(new FormRequestApprovedEvent(A, 100, 1, "SCHOOL", 10, "PAYROLL", 5,
                Map.of("date", "2026-10-31", "amount", 300000)));
        verify(writer).putPayItem(A, 5, start, "SCHOOL_AID_CHILD", 300000, PayrollInputSource.REQUEST, "FORM:100",
                null, "form-link");
    }

    @Test
    void 반영_월이_마감됐으면_다음_열린_급여_월에_넣는다() {
        when(periods.isLocked(A, PAY, DEC)).thenReturn(true);
        service.onApproved(approved("CHILD", 300000));
        verify(writer).putPayItem(A, 5, JAN, "SCHOOL_AID_CHILD", 300000, PayrollInputSource.REQUEST, "FORM:100", null,
                "form-link");
    }

    @Test
    void 연계_없는_양식이나_매핑에_없는_값은_원장에_넣지_않는다() {
        service.onApproved(new FormRequestApprovedEvent(A, 100, 1, "GIFT", 10, "NONE", 5, Map.of()));
        verifyNoInteractions(writer);
        assertThatThrownBy(() -> service.onApproved(approved("SPOUSE", 1000)))
                .isInstanceOfSatisfying(ApprovalException.class,
                        e -> assertThat(e.status()).isEqualTo(HttpStatus.BAD_REQUEST));
        verifyNoInteractions(writer);
    }

    @Test
    void 지급_양식이_공제_항목을_가리키면_승인을_막는다() {
        when(payItems.lockForLedger(eq(A), any(), any())).thenReturn(item("SCHOOL_AID_CHILD", "DEDUCT", "TAXABLE"));
        assertThatThrownBy(() -> service.onApproved(approved("CHILD", 300000)))
                .isInstanceOf(ApprovalException.class).hasMessageContaining("지급/공제");
        verifyNoInteractions(writer);
    }

    @Test
    void 게시_뒤_비과세로_바뀐_항목은_확인_칸_없는_양식이면_승인을_막는다() {
        when(payItems.lockForLedger(eq(A), any(), any())).thenReturn(item("SCHOOL_AID_CHILD", "PAY", "NONTAX"));
        assertThatThrownBy(() -> service.onApproved(approved("CHILD", 300000)))
                .isInstanceOfSatisfying(ApprovalException.class,
                        e -> assertThat(e.status()).isEqualTo(HttpStatus.BAD_REQUEST))
                .hasMessageContaining("비과세");
        verifyNoInteractions(writer);
    }

    @Test
    void 마감_전_취소는_원장_줄을_취소한다() {
        when(inputs.activeBySource(A, PayrollInputSource.REQUEST, "FORM:100")).thenReturn(List.of(ledger("202612")));
        service.cancel(admin, 1L, 100L, new CancelRequest("중복 신청"));
        verify(store).cancel(eq(A), eq(100L), eq("hr1"), eq("중복 신청"), any());
        verify(writer).cancel(A, 50L, "신청서 승인 후 취소: 중복 신청", "hr1");
        verify(writer, never()).settlePayItem(any(), anyLong(), any(), any(), anyLong(), any(), any(), any(), any());
    }

    @Test
    void 마감_후_취소는_다음_열린_급여_월에_반대_금액_정산_줄을_넣는다() {
        when(inputs.activeBySource(A, PayrollInputSource.REQUEST, "FORM:100")).thenReturn(List.of(ledger("202612")));
        when(periods.isLocked(A, PAY, DEC)).thenReturn(true);
        service.cancel(admin, 1L, 100L, new CancelRequest("퇴사로 환수"));
        verify(writer, never()).cancel(any(), anyLong(), any(), any());
        verify(writer).settlePayItem(A, 5, JAN, "SCHOOL_AID_CHILD", -300000, PayrollInputSource.REQUEST,
                "FORM:100:CANCEL", "신청서 승인 후 취소 정산(원래 귀속월 202612): 퇴사로 환수", "hr1");
    }

    @Test
    void 승인_상태가_아니거나_사유가_없으면_취소하지_않는다() {
        assertThatThrownBy(() -> service.cancel(admin, 1L, 100L, new CancelRequest(" ")))
                .isInstanceOfSatisfying(ApprovalException.class,
                        e -> assertThat(e.status()).isEqualTo(HttpStatus.BAD_REQUEST));
        when(store.cancel(eq(A), eq(100L), eq("hr1"), any(), any())).thenReturn(0);
        assertThatThrownBy(() -> service.cancel(admin, 1L, 100L, new CancelRequest("x")))
                .isInstanceOfSatisfying(ApprovalException.class,
                        e -> assertThat(e.status()).isEqualTo(HttpStatus.CONFLICT));
        verifyNoInteractions(writer);
    }

    @Test
    void 다른_법인_양식이나_다른_양식의_신청서는_404다() {
        AuthUser other = new AuthUser("T001", "C002", "C002", "hr9", 9L, Set.of("HR"), Set.of(), Set.of(), "ip");
        when(store.form("C002", 1L)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.cancel(other, 1L, 100L, new CancelRequest("x")))
                .isInstanceOfSatisfying(ApprovalException.class,
                        e -> assertThat(e.status()).isEqualTo(HttpStatus.NOT_FOUND));
        assertThatThrownBy(() -> service.requests(other, 1L))
                .isInstanceOfSatisfying(ApprovalException.class,
                        e -> assertThat(e.status()).isEqualTo(HttpStatus.NOT_FOUND));
        when(store.form(A, 2L)).thenReturn(Optional.of(FORM));
        assertThatThrownBy(() -> service.cancel(admin, 2L, 100L, new CancelRequest("x")))
                .isInstanceOfSatisfying(ApprovalException.class,
                        e -> assertThat(e.status()).isEqualTo(HttpStatus.NOT_FOUND));
        verify(store, never()).cancel(any(), anyLong(), any(), any(), any());
    }

    @Test
    void 비과세_항목으로_가는_양식은_필수_결재자_확인_칸이_없으면_저장하지_않는다() {
        when(payItemStore.list(A)).thenReturn(List.of(item("SCHOOL_AID_SELF", "PAY", "NONTAX"),
                item("SCHOOL_AID_CHILD", "PAY", "TAXABLE")));
        assertThatThrownBy(() -> service.check(A, RULE, FIELDS, LocalDate.of(2027, 1, 1)))
                .isInstanceOf(InvalidException.class).hasMessageContaining("확인 칸");
        List<Field> withCheck = new java.util.ArrayList<>(FIELDS);
        withCheck.add(new Field("taxFree", "비과세 요건 확인", FieldType.APPROVER_CHECK, true, null, null, null, null,
                null, null, null));
        service.check(A, RULE, withCheck, LocalDate.of(2027, 1, 1));
        // 급여항목 관리에 없는 코드, 지급/공제가 다른 코드
        when(payItemStore.list(A)).thenReturn(List.of(item("SCHOOL_AID_SELF", "PAY", "TAXABLE")));
        assertThatThrownBy(() -> service.check(A, RULE, withCheck, LocalDate.of(2027, 1, 1)))
                .isInstanceOf(InvalidException.class).hasMessageContaining("SCHOOL_AID_CHILD");
        when(payItemStore.list(A)).thenReturn(List.of(item("SCHOOL_AID_SELF", "PAY", "TAXABLE"),
                item("SCHOOL_AID_CHILD", "DEDUCT", "TAXABLE")));
        assertThatThrownBy(() -> service.check(A, RULE, withCheck, LocalDate.of(2027, 1, 1)))
                .isInstanceOf(InvalidException.class).hasMessageContaining("지급/공제");
    }

    @Test
    void 공제_연계는_목록_게시_기존양식_승인에서_막는다() {
        Rule rule = new Rule(Direction.DEDUCT, "CLUB_FEE", null, null, AmountSource.FIELD, "amount",
                null, null, MonthRule.APPROVAL_MONTH, null);
        when(payItemStore.list(A)).thenReturn(List.of(item("CLUB_FEE", "DEDUCT", "TAXABLE")));
        assertThat(service.payItems(admin)).isEmpty();
        assertThatThrownBy(() -> service.check(A, rule, FIELDS, LocalDate.of(2026, 1, 1)))
                .isInstanceOf(InvalidException.class).hasMessageContaining("공제 연계");
        when(store.version(A, 10L)).thenReturn(Optional.of(new FormStore.Version(10, 1, 1,
                FormSchema.toJson(FIELDS), "PAYROLL", LocalDate.of(2026, 1, 1), "hr1", NOW,
                FormPayrollLink.toJson(rule))));
        assertThatThrownBy(() -> service.onApproved(approved("SELF", 100)))
                .isInstanceOf(ApprovalException.class).hasMessageContaining("공제 연계");
        org.mockito.Mockito.verifyNoInteractions(writer);
    }

    @Test
    void 급여가_꺼져도_기존_연계는_승인하고_원장에_쓴다() {
        when(modules.enabledModules("T001")).thenReturn(Set.of());
        service.onApproved(approved("CHILD", 300000));
        verify(writer).putPayItem(A, 5, DEC, "SCHOOL_AID_CHILD", 300000, PayrollInputSource.REQUEST, "FORM:100", null,
                "form-link");
    }

    @Test
    void 급여가_꺼지면_설정과_원장_취소를_막는다() {
        when(modules.enabledModules("T001")).thenReturn(Set.of());
        when(inputs.activeBySource(A, PayrollInputSource.REQUEST, "FORM:100")).thenReturn(List.of(ledger("202612")));
        assertThatThrownBy(() -> service.payItems(admin)).isInstanceOf(ApprovalException.class);
        assertThatThrownBy(() -> service.check(A, RULE, List.of(), DEC.atDay(1))).isInstanceOf(ApprovalException.class);
        assertThatThrownBy(() -> service.cancel(admin, 1, 100, new CancelRequest("환수")))
                .isInstanceOfSatisfying(ApprovalException.class, e -> assertThat(e.status()).isEqualTo(HttpStatus.FORBIDDEN));
        verify(store, never()).cancel(any(), anyLong(), any(), any(), any());
        verifyNoInteractions(writer);
    }

    @Test
    void 급여가_읽기_전용이면_마감_후_정산을_막는다() {
        when(modules.enabledModules("T001")).thenReturn(Set.of());
        when(modules.readOnlyModules("T001")).thenReturn(Map.of(TenantModules.PAYROLL, DEC.atEndOfMonth()));
        assertThatThrownBy(() -> service.onApproved(approved("CHILD", 300000)))
                .isInstanceOfSatisfying(ApprovalException.class, e -> assertThat(e.status()).isEqualTo(HttpStatus.FORBIDDEN));
        when(inputs.activeBySource(A, PayrollInputSource.REQUEST, "FORM:100")).thenReturn(List.of(ledger("202612")));
        when(periods.isLocked(A, PAY, DEC)).thenReturn(true);
        assertThatThrownBy(() -> service.cancel(admin, 1, 100, new CancelRequest("환수")))
                .isInstanceOfSatisfying(ApprovalException.class, e -> assertThat(e.status()).isEqualTo(HttpStatus.FORBIDDEN));
        verifyNoInteractions(writer);
    }
}
