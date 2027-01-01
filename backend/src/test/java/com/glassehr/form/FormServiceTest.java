package com.glassehr.form;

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

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.glassehr.approval.ApprovalException;
import com.glassehr.approval.ApprovalService;
import com.glassehr.auth.AuthUser;
import com.glassehr.code.CodeGroupRepository;
import com.glassehr.code.CodeUsageRepository;
import com.glassehr.code.CommonCodeRepository;
import com.glassehr.employee.EmployeeRepository;
import com.glassehr.form.FormDtos.CreateVersionRequest;
import com.glassehr.form.FormDtos.RequestDetail;
import com.glassehr.form.FormDtos.SubmitRequest;
import com.glassehr.form.FormSchema.Field;
import com.glassehr.form.FormSchema.FieldType;
import com.glassehr.setting.SettingReferences;
import com.glassehr.setting.SettingUsageService;
import com.glassehr.target.TargetEvaluator;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;

/** 양식 버전이 바뀌어도 지난 신청서는 제출 당시 버전으로 보이고, 제출은 서버가 다시 검증한다(#217, 4.2·4.5). */
class FormServiceTest {

    static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-06T01:00:00Z"), SEOUL);
    static final LocalDate TODAY = LocalDate.of(2026, 12, 6);
    static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 6, 10, 0);

    final FormStore store = mock(FormStore.class);
    final ApprovalService approvals = mock(ApprovalService.class);
    final ApplicationEventPublisher events = mock(ApplicationEventPublisher.class);
    final CodeGroupRepository groups = mock(CodeGroupRepository.class);
    final CodeUsageRepository codeUsages = mock(CodeUsageRepository.class);
    final FormPayrollLinkService payroll = mock(FormPayrollLinkService.class);
    final FormRequestApprovalHandler handler = new FormRequestApprovalHandler(store, events, payroll, CLOCK);
    final CommonCodeRepository codes = mock(CommonCodeRepository.class);
    final FormService service = new FormService(store, handler, approvals, mock(TargetEvaluator.class), groups,
            codes, mock(EmployeeRepository.class), new SettingUsageService(codeUsages),
            payroll, CLOCK);
    final AuthUser emp = new AuthUser("T001", "C001", "C001", "u5", 5L, Set.of("EMPLOYEE"), Set.of(), Set.of(), "ip");
    final AuthUser admin = new AuthUser("T001", "C001", "C001", "hr1", 1L, Set.of("HR"), Set.of(), Set.of(), "ip");

    static final FormStore.FormDef FORM = new FormStore.FormDef(1, "GIFT", "경조금 신청", null, true, NOW);
    static final List<Field> V1_FIELDS = List.of(
            new Field("reason", "사유", FieldType.TEXT, true, null, null, null, null, null, null, null));
    static final FormStore.Version V1 = new FormStore.Version(10, 1, 1, FormSchema.toJson(V1_FIELDS), "NONE",
            LocalDate.of(2026, 1, 1), "hr1", NOW);

    final AtomicReference<FormStore.Request> saved = new AtomicReference<>();

    @BeforeEach
    void setUp() {
        when(store.form("C001", 1L)).thenReturn(Optional.of(FORM));
        when(store.lockForm("C001", 1L)).thenReturn(Optional.of(FORM));
        when(store.version("C001", 10L)).thenReturn(Optional.of(V1));
        when(store.versionOn(eq("C001"), eq(1L), any())).thenReturn(Optional.of(V1));
        when(store.insertRequest(eq("C001"), eq(1L), anyLong(), eq(5L), anyString(), anyString(), any()))
                .thenAnswer(inv -> {
                    saved.set(new FormStore.Request(100, 1, inv.getArgument(2), 5, inv.getArgument(4),
                            inv.getArgument(5), "IN_PROGRESS", NOW, null));
                    return 100L;
                });
        when(store.request("C001", 100L)).thenAnswer(inv -> Optional.ofNullable(saved.get()));
        when(store.lockRequest("C001", 100L)).thenAnswer(inv -> Optional.ofNullable(saved.get()));
        when(store.decide(eq("C001"), eq(100L), anyString(), any())).thenReturn(1);
    }

    static Map<String, JsonNode> values(String json) throws Exception {
        return FormSchema.JSON.readValue(json, new TypeReference<Map<String, JsonNode>>() { });
    }

    @Test
    void 양식_버전이_바뀌어도_이전_신청서는_제출_당시_버전으로_보인다() throws Exception {
        RequestDetail submitted = service.submit(emp, new SubmitRequest(1L, values("{\"reason\":\"부친 회갑\"}")));
        assertThat(submitted.versionId()).isEqualTo(10L);
        verify(approvals).submit("C001", "CUSTOM:GIFT", 100L, "경조금 신청", 5L);

        // 관리자가 칸을 바꾼 새 버전을 오늘부터 쓰게 한다(지난 버전은 고치지 않는다).
        List<Field> v2Fields = List.of(
                new Field("amount", "금액", FieldType.MONEY, true, null, null, null, null, null, null, null));
        when(store.versions("C001", 1L)).thenReturn(List.of(V1));
        when(store.insertVersion(eq("C001"), eq(1L), eq(2), anyString(), eq("NONE"), any(), eq(TODAY), eq("hr1"),
                any()))
                .thenReturn(11L);
        when(store.version("C001", 11L)).thenAnswer(inv -> Optional.of(new FormStore.Version(11, 1, 2,
                FormSchema.toJson(v2Fields), "NONE", TODAY, "hr1", NOW)));
        service.createVersion(admin, 1L, new CreateVersionRequest(TODAY, v2Fields, null));
        FormStore.Version v2 = store.version("C001", 11L).orElseThrow();
        when(store.versionOn(eq("C001"), eq(1L), any())).thenReturn(Optional.of(v2));

        RequestDetail old = service.get(emp, 100L);
        assertThat(old.versionNo()).isEqualTo(1);
        assertThat(old.fields()).extracting(Field::key).containsExactly("reason");
        assertThat(old.values()).containsEntry("reason", "부친 회갑");
        // 결재자가 보는 상세도 같은 버전이다.
        assertThat(handler.requestDetail("C001", 100L).fields()).extracting(Field::key).containsExactly("reason");
        // 새 신청은 새 버전 칸으로 검증한다.
        assertThatThrownBy(() -> service.submit(emp, new SubmitRequest(1L, values("{\"reason\":\"x\"}"))))
                .isInstanceOf(ApprovalException.class).hasMessageContaining("양식에 없는 칸");
    }

    @Test
    void 제출_검증에_걸리면_저장도_결재도_하지_않는다() throws Exception {
        assertThatThrownBy(() -> service.submit(emp, new SubmitRequest(1L, values("{}"))))
                .isInstanceOf(ApprovalException.class)
                .satisfies(e -> assertThat(((ApprovalException) e).status()).isEqualTo(HttpStatus.BAD_REQUEST))
                .hasMessageContaining("사유");
        verify(store, never()).insertRequest(any(), anyLong(), anyLong(), anyLong(), any(), any(), any());
        verify(approvals, never()).submit(any(), any(), anyLong(), any(), anyLong());
    }

    @Test
    @org.junit.jupiter.api.extension.ExtendWith(org.springframework.boot.test.system.OutputCaptureExtension.class)
    void 계좌는_신청과_결재_상세와_이벤트와_로그에_원문을_남기지_않는다(
            org.springframework.boot.test.system.CapturedOutput logs) throws Exception {
        var version = new FormStore.Version(10, 1, 1, FormSchema.toJson(FormPayrollLink.ACCOUNT_FIELDS),
                FormPayrollLink.ACCOUNT, TODAY, "hr1", NOW);
        when(store.versionOn("C001", 1L, TODAY)).thenReturn(Optional.of(version));
        when(store.version("C001", 10L)).thenReturn(Optional.of(version));
        var bank = mock(com.glassehr.code.CommonCode.class);
        when(bank.isActive()).thenReturn(true);
        when(codes.findByEnterCdAndGroupCodeAndCode("C001", "PAY_BANK", "TEST")).thenReturn(Optional.of(bank));
        when(payroll.maskedAccount("00011112222")).thenReturn("*******2222");
        var input = new SubmitRequest(1L, values("""
                {"bankCode":"TEST","accountNo":"00011112222","holderName":"가상사원","effectiveFrom":"2026-12-07"}
                """));
        var result = service.submit(emp, input);
        verify(payroll).saveAccount("C001", 5L, 100L, "00011112222");
        assertThat(saved.get().valuesJson()).contains("*******2222").doesNotContain("00011112222");
        assertThat(result.values()).containsEntry("accountNo", "*******2222");
        assertThat(handler.requestDetail("C001", 100L).values()).isEqualTo(result.values());
        handler.onApproved("C001", 100L);
        var order = org.mockito.Mockito.inOrder(payroll, store);
        order.verify(payroll).lockAccountChange("C001", 5L);
        order.verify(store).lockRequest("C001", 100L);
        var ev = ArgumentCaptor.forClass(FormRequestApprovedEvent.class);
        verify(events).publishEvent(ev.capture());
        assertThat(input + " " + result + " " + ev.getValue()).doesNotContain("00011112222");
        assertThat(handler.requestDetail("C002", 100L)).isNull();
        input.values().remove("effectiveFrom");
        assertThatThrownBy(() -> service.submit(emp, input)).isInstanceOf(ApprovalException.class)
                .hasMessageNotContaining("00011112222");
        assertThat(logs.getAll()).doesNotContain("00011112222");
    }

    @Test
    void 승인되면_신청서_버전의_연계_설정으로_이벤트를_낸다() throws Exception {
        service.submit(emp, new SubmitRequest(1L, values("{\"reason\":\"결혼\"}")));
        handler.onApproved("C001", 100L);
        verify(payroll, never()).lockAccountChange(anyString(), anyLong());
        verify(store).decide(eq("C001"), eq(100L), eq("APPROVED"), any());
        ArgumentCaptor<FormRequestApprovedEvent> ev = ArgumentCaptor.forClass(FormRequestApprovedEvent.class);
        verify(events).publishEvent(ev.capture());
        assertThat(ev.getValue().versionId()).isEqualTo(10L);
        assertThat(ev.getValue().linkType()).isEqualTo("NONE");
        assertThat(ev.getValue().formKey()).isEqualTo("GIFT");
        assertThat(ev.getValue().values()).containsEntry("reason", "결혼");
    }

    @Test
    void 반려_회수는_진행_중_신청서만_바꾸고_이벤트는_없다() throws Exception {
        service.submit(emp, new SubmitRequest(1L, values("{\"reason\":\"결혼\"}")));
        handler.onRejected("C001", 100L);
        verify(store).decide(eq("C001"), eq(100L), eq("REJECTED"), any());
        when(store.decide(eq("C001"), eq(100L), eq("WITHDRAWN"), any())).thenReturn(0);
        assertThatThrownBy(() -> handler.onWithdrawn("C001", 100L)).isInstanceOf(IllegalStateException.class);
        verify(events, never()).publishEvent(any());
    }

    @Test
    void 버전은_오늘_이후_날짜로만_만들고_같은_날짜_버전은_거부한다() {
        assertThatThrownBy(() -> service.createVersion(admin, 1L,
                new CreateVersionRequest(TODAY.minusDays(1), V1_FIELDS, null)))
                .isInstanceOf(ApprovalException.class).hasMessageContaining("오늘");
        assertThatThrownBy(() -> service.createVersion(admin, 1L,
                new CreateVersionRequest(TODAY, V1_FIELDS, "PAYROLL_INPUT")))
                .isInstanceOf(ApprovalException.class).hasMessageContaining("연계");
        FormStore.Version future = new FormStore.Version(12, 1, 2, V1.fieldsJson(), "NONE", TODAY.plusDays(3), "hr1",
                NOW);
        when(store.versions("C001", 1L)).thenReturn(new ArrayList<>(List.of(future, V1)));
        assertThatThrownBy(() -> service.createVersion(admin, 1L,
                new CreateVersionRequest(TODAY.plusDays(3), V1_FIELDS, null)))
                .isInstanceOf(ApprovalException.class)
                .satisfies(e -> assertThat(((ApprovalException) e).status()).isEqualTo(HttpStatus.CONFLICT));
        verify(store, never()).insertVersion(any(), anyLong(), anyInt(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void 남의_신청서와_없는_양식은_404다() throws Exception {
        service.submit(emp, new SubmitRequest(1L, values("{\"reason\":\"결혼\"}")));
        AuthUser other = new AuthUser("T001", "C001", "C001", "u6", 6L, Set.of("EMPLOYEE"), Set.of(), Set.of(), "ip");
        assertThatThrownBy(() -> service.get(other, 100L)).isInstanceOf(ApprovalException.class)
                .satisfies(e -> assertThat(((ApprovalException) e).status()).isEqualTo(HttpStatus.NOT_FOUND));
        when(store.form("C001", 2L)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.submit(emp, new SubmitRequest(2L, values("{}"))))
                .isInstanceOf(ApprovalException.class)
                .satisfies(e -> assertThat(((ApprovalException) e).status()).isEqualTo(HttpStatus.NOT_FOUND));
    }

    @Test
    void 사원과_연결되지_않은_계정도_다른_법인_양식은_404다() throws Exception {
        AuthUser unlinked = new AuthUser("T001", "C001", "C001", "admin", null, Set.of("ADMIN"), Set.of(),
                Set.of(), "ip");
        when(store.form("C001", 2L)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.submit(unlinked, new SubmitRequest(2L, values("{}"))))
                .isInstanceOf(ApprovalException.class)
                .satisfies(e -> assertThat(((ApprovalException) e).status()).isEqualTo(HttpStatus.NOT_FOUND));
    }

    // ---- 설정 대상 공통 규칙(#223, docs/common-parts-design.md 7.1·7.3)

    @Test
    void 신청서가_없는_양식은_물리_삭제한다() {
        service.delete(admin, 1L);
        verify(store).deleteForm("C001", 1L);
    }

    @Test
    void 신청서가_참조하는_양식_삭제는_409이고_건수를_알려준다() {
        var ref = SettingReferences.find(SettingReferences.FORM, "form_request").orElseThrow();
        when(codeUsages.count("C001", ref, "1")).thenReturn(2L);

        assertThatThrownBy(() -> service.delete(admin, 1L)).isInstanceOf(ApprovalException.class)
                .satisfies(e -> {
                    assertThat(((ApprovalException) e).status()).isEqualTo(HttpStatus.CONFLICT);
                    assertThat(e.getMessage()).isEqualTo(
                            "사용 중이라 삭제할 수 없어요. 사용 안 함으로 바꿔 주세요 (신청서 2건)");
                });
        verify(store, never()).deleteForm(any(), anyLong());
        assertThat(service.usages(admin, 1L).total()).isEqualTo(2);
        assertThatThrownBy(() -> service.usageRows(admin, 1L, "form_request", 0))
                .isInstanceOf(ApprovalException.class)
                .satisfies(e -> assertThat(((ApprovalException) e).status()).isEqualTo(HttpStatus.FORBIDDEN));
    }

    @Test
    void 다른_법인_양식_삭제는_404() {
        when(store.lockForm("C001", 2L)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.delete(admin, 2L)).isInstanceOf(ApprovalException.class)
                .satisfies(e -> assertThat(((ApprovalException) e).status()).isEqualTo(HttpStatus.NOT_FOUND));
    }

    @Test
    void 사용_안_함으로_숨긴_양식은_새로_신청할_수_없다() throws Exception {
        FormStore.FormDef hidden = new FormStore.FormDef(1, "GIFT", "경조금 신청", null, false, NOW);
        when(store.form("C001", 1L)).thenReturn(Optional.of(hidden));
        when(store.forms("C001")).thenReturn(List.of(hidden));

        assertThat(service.available(emp)).isEmpty();
        assertThatThrownBy(() -> service.submit(emp, new SubmitRequest(1L, values("{\"reason\":\"결혼\"}"))))
                .isInstanceOf(ApprovalException.class)
                .satisfies(e -> assertThat(((ApprovalException) e).status()).isEqualTo(HttpStatus.BAD_REQUEST));
        assertThat(saved.get()).isNull();
    }
}
