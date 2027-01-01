package com.glassehr.form;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.glassehr.approval.ApprovalDoc;
import com.glassehr.approval.ApprovalException;
import com.glassehr.approval.ApprovalService;
import com.glassehr.auth.AuthUser;
import com.glassehr.code.CodeGroupRepository;
import com.glassehr.code.CodeUsageRepository;
import com.glassehr.code.CommonCodeRepository;
import com.glassehr.employee.EmployeeRepository;
import com.glassehr.form.FormDtos.AvailableForm;
import com.glassehr.form.FormDtos.ChecksRequest;
import com.glassehr.form.FormDtos.RequestDetail;
import com.glassehr.form.FormDtos.SubmitRequest;
import com.glassehr.form.FormDtos.UpdateFormRequest;
import com.glassehr.form.FormLimit.Period;
import com.glassehr.form.FormLimit.Rule;
import com.glassehr.form.FormSchema.Field;
import com.glassehr.form.FormSchema.FieldType;
import com.glassehr.setting.SettingUsageService;
import com.glassehr.target.TargetEvaluator;
import com.glassehr.target.TargetRule;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

/**
 * 신청서 양식 한도·대상자 조건·승인자 확인 칸(#294). 저장소는 목이고, 반려·회수 제외는 저장소 SQL(countedValues)과
 * {@code FormRequestOracleTest}에서 실DB로 본다.
 */
class FormLimitServiceTest {

    static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-06T01:00:00Z"), ZoneId.of("Asia/Seoul"));
    static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 6, 10, 0);

    final FormStore store = mock(FormStore.class);
    final ApprovalService approvals = mock(ApprovalService.class);
    final TargetEvaluator targets = mock(TargetEvaluator.class);
    final FormRequestApprovalHandler handler = new FormRequestApprovalHandler(store,
            mock(org.springframework.context.ApplicationEventPublisher.class), mock(FormPayrollLinkService.class), CLOCK);
    final FormService service = new FormService(store, handler, approvals, targets, mock(CodeGroupRepository.class),
            mock(CommonCodeRepository.class), mock(EmployeeRepository.class),
            new SettingUsageService(mock(CodeUsageRepository.class)), mock(FormPayrollLinkService.class), CLOCK);
    final AuthUser emp = user(5L);
    final AuthUser approver = user(7L);

    static final Rule LIMIT = new Rule(Period.YEAR, 2, 1_000_000L, "amount", "child");
    static final List<Field> FIELDS = List.of(
            new Field("child", "자녀 이름", FieldType.TEXT, true, null, null, null, null, null, null, null),
            new Field("amount", "신청 금액", FieldType.MONEY, true, null, null, null, null, null, null, null),
            new Field("taxFree", "비과세 요건 확인", FieldType.APPROVER_CHECK, true, null, null, null, null, null, null,
                    null));
    static final FormStore.Version V1 = new FormStore.Version(10, 1, 1, FormSchema.toJson(FIELDS), "NONE",
            LocalDate.of(2026, 1, 1), "hr1", NOW);

    FormStore.FormDef form = new FormStore.FormDef(1, "SCHOOL", "학자금 신청", null, true, NOW,
            FormLimit.toJson(LIMIT));
    final List<String> counted = new ArrayList<>();
    final AtomicReference<FormStore.Request> saved = new AtomicReference<>();

    static AuthUser user(long empId) {
        return new AuthUser("T001", "C001", "C001", "u" + empId, empId, Set.of("EMPLOYEE"), Set.of(), Set.of(), "ip");
    }

    static Map<String, JsonNode> values(String json) throws Exception {
        return FormSchema.JSON.readValue(json, new TypeReference<Map<String, JsonNode>>() { });
    }

    @BeforeEach
    void setUp() {
        when(store.form("C001", 1L)).thenAnswer(inv -> java.util.Optional.of(form));
        when(store.forms("C001")).thenAnswer(inv -> List.of(form));
        when(store.lockForm("C001", 1L)).thenAnswer(inv -> java.util.Optional.of(form));
        when(store.version("C001", 10L)).thenReturn(java.util.Optional.of(V1));
        when(store.versionOn(eq("C001"), eq(1L), any())).thenReturn(java.util.Optional.of(V1));
        when(store.versions("C001", 1L)).thenReturn(List.of(V1));
        when(store.countedValues(eq("C001"), eq(1L), eq(5L), any(), any())).thenAnswer(inv -> counted);
        when(store.insertRequest(eq("C001"), eq(1L), anyLong(), eq(5L), anyString(), anyString(), any()))
                .thenAnswer(inv -> {
                    saved.set(new FormStore.Request(100, 1, 10, 5, "학자금 신청", inv.getArgument(5), "IN_PROGRESS",
                            NOW, null));
                    return 100L;
                });
        when(store.request("C001", 100L)).thenAnswer(inv -> java.util.Optional.ofNullable(saved.get()));
        when(store.lockRequest("C001", 100L)).thenAnswer(inv -> java.util.Optional.ofNullable(saved.get()));
        when(store.decide(eq("C001"), eq(100L), anyString(), any())).thenReturn(1);
        when(store.updateChecks(eq("C001"), eq(100L), anyString())).thenAnswer(inv -> {
            FormStore.Request r = saved.get();
            saved.set(new FormStore.Request(r.requestId(), r.formId(), r.versionId(), r.empId(), r.title(),
                    r.valuesJson(), r.status(), r.submittedAt(), r.decidedAt(), inv.getArgument(2)));
            return 1;
        });
    }

    private RequestDetail submit(String child, long amount) throws Exception {
        return service.submit(emp, new SubmitRequest(1L,
                values("{\"child\":\"" + child + "\",\"amount\":" + amount + "}")));
    }

    private static HttpStatus status(Throwable e) {
        return ((ApprovalException) e).status();
    }

    @Test
    void 횟수_한도는_같은_자녀_기준으로_세고_꽉_차면_거부한다() throws Exception {
        counted.add("{\"child\":\"첫째\",\"amount\":100000}");
        submit("첫째", 100_000); // 1건 + 이번 = 2회, 통과
        verify(store).countedValues("C001", 1L, 5L, LocalDate.of(2026, 1, 1).atStartOfDay(),
                LocalDate.of(2027, 1, 1).atStartOfDay());
        verify(store).lockForm("C001", 1L);

        counted.add("{\"child\":\"첫째\",\"amount\":100000}");
        assertThatThrownBy(() -> submit("첫째", 100_000)).isInstanceOf(ApprovalException.class)
                .satisfies(e -> assertThat(status(e)).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY))
                .hasMessageContaining("'첫째' 기준 연 2회까지");
        // 다른 자녀는 따로 센다.
        submit("둘째", 100_000);
        verify(approvals, org.mockito.Mockito.times(2)).submit(eq("C001"), eq("CUSTOM:SCHOOL"), anyLong(), any(),
                eq(5L));
    }

    @Test
    void 금액_한도는_남은_금액까지만_받는다() throws Exception {
        counted.add("{\"child\":\"첫째\",\"amount\":600000}");
        assertThatThrownBy(() -> submit("첫째", 400_001)).isInstanceOf(ApprovalException.class)
                .hasMessageContaining("남은 금액 400000원");
        verify(store, never()).insertRequest(any(), anyLong(), anyLong(), anyLong(), any(), any(), any());
        submit("첫째", 400_000);
    }

    @Test
    void 기준_칸이_비면_신청을_거부한다() throws Exception {
        form = new FormStore.FormDef(1, "SCHOOL", "학자금 신청", null, true, NOW,
                FormLimit.toJson(new Rule(Period.YEAR, 2, null, null, "child")));
        List<Field> optional = List.of(
                new Field("child", "자녀 이름", FieldType.TEXT, false, null, null, null, null, null, null, null));
        when(store.versionOn(eq("C001"), eq(1L), any())).thenReturn(java.util.Optional.of(
                new FormStore.Version(10, 1, 1, FormSchema.toJson(optional), "NONE", LocalDate.of(2026, 1, 1),
                        "hr1", NOW)));
        assertThatThrownBy(() -> service.submit(emp, new SubmitRequest(1L, values("{}"))))
                .isInstanceOf(ApprovalException.class).hasMessageContaining("신청 한도 기준");
    }

    @Test
    void 신청_화면에_남은_횟수와_금액을_내려준다() {
        counted.add("{\"child\":\"첫째\",\"amount\":300000}");
        AvailableForm f = service.available(emp).get(0);
        assertThat(f.limit()).isEqualTo(LIMIT);
        assertThat(f.usages()).singleElement().satisfies(u -> {
            assertThat(u.perValue()).isEqualTo("첫째");
            assertThat(u.remainingCount()).isEqualTo(1);
            assertThat(u.remainingAmount()).isEqualTo(700_000L);
        });
    }

    @Test
    void 대상자_조건에_맞지_않으면_목록에서_빠지고_서버도_거부한다() {
        TargetRule rule = mock(TargetRule.class);
        form = new FormStore.FormDef(1, "SCHOOL", "학자금 신청", "{\"rule\":1}", true, NOW, FormLimit.toJson(LIMIT));
        when(targets.fromJson("{\"rule\":1}")).thenReturn(rule);
        when(targets.matches(eq("C001"), eq(5L), eq(rule), any())).thenReturn(false);
        assertThat(service.available(emp)).isEmpty();
        assertThatThrownBy(() -> submit("첫째", 1)).isInstanceOf(ApprovalException.class)
                .satisfies(e -> assertThat(status(e)).isEqualTo(HttpStatus.FORBIDDEN));
        when(targets.matches(eq("C001"), eq(5L), eq(rule), any())).thenReturn(true);
        assertThat(service.available(emp)).hasSize(1);
    }

    @Test
    void 한도가_가리키는_칸이_양식에_없으면_저장하지_않는다() {
        assertThatThrownBy(() -> service.update(user(1L), 1L, new UpdateFormRequest("학자금 신청", null, true,
                new Rule(Period.YEAR, null, 1L, "child", null)))).isInstanceOf(ApprovalException.class)
                .satisfies(e -> assertThat(status(e)).isEqualTo(HttpStatus.BAD_REQUEST))
                .hasMessageContaining("금액 칸이 아니에요");
        verify(store, never()).updateForm(any(), anyLong(), any(), any(), any(), any(Boolean.class), any(), any());
    }

    @Test
    void 신청자는_승인자_확인_칸을_보낼_수_없다() {
        assertThatThrownBy(() -> service.submit(emp, new SubmitRequest(1L,
                values("{\"child\":\"첫째\",\"amount\":1,\"taxFree\":true}"))))
                .isInstanceOf(ApprovalException.class).hasMessageContaining("결재자만 체크");
    }

    @Test
    void 승인자_확인_칸은_지금_차례_결재자만_체크하고_필수면_체크해야_승인된다() throws Exception {
        submit("첫째", 100_000);
        ApprovalDoc doc = mock(ApprovalDoc.class);
        when(approvals.findByRequest("C001", "CUSTOM:SCHOOL", 100L)).thenReturn(doc);
        when(doc.involves(5L)).thenReturn(true);
        when(doc.involves(7L)).thenReturn(true);
        when(doc.isCurrentApprover(7L)).thenReturn(true);
        ChecksRequest check = new ChecksRequest(Map.of("taxFree", true));

        // 신청자(결재 차례 아님) 403, 결재에 관계없는 사원 404
        assertThatThrownBy(() -> service.check(emp, 100L, check))
                .satisfies(e -> assertThat(status(e)).isEqualTo(HttpStatus.FORBIDDEN));
        assertThatThrownBy(() -> service.check(user(9L), 100L, check))
                .satisfies(e -> assertThat(status(e)).isEqualTo(HttpStatus.NOT_FOUND));
        // 확인 칸이 아닌 칸은 체크할 수 없다
        assertThatThrownBy(() -> service.check(approver, 100L, new ChecksRequest(Map.of("amount", true))))
                .satisfies(e -> assertThat(status(e)).isEqualTo(HttpStatus.BAD_REQUEST));

        // 체크 전 최종 승인은 막힌다
        assertThatThrownBy(() -> handler.onApproved("C001", 100L)).isInstanceOf(ApprovalException.class)
                .hasMessageContaining("비과세 요건 확인");
        verify(store, never()).decide(any(), anyLong(), eq("APPROVED"), any());

        RequestDetail d = service.check(approver, 100L, check);
        assertThat(d.checks()).containsKey("taxFree");
        assertThat(d.checks().get("taxFree").checked()).isTrue();
        assertThat(d.checks().get("taxFree").empId()).isEqualTo(7L);
        assertThat(d.checks().get("taxFree").at()).isEqualTo("2026-12-06T10:00");

        handler.onApproved("C001", 100L);
        verify(store).decide(eq("C001"), eq(100L), eq("APPROVED"), any());
    }

    @Test
    void 다른_법인_신청서는_확인_칸도_404다() {
        AuthUser other = new AuthUser("T002", "C900", "C900", "x", 7L, Set.of("EMPLOYEE"), Set.of(), Set.of(), "ip");
        assertThatThrownBy(() -> service.check(other, 100L, new ChecksRequest(Map.of("taxFree", true))))
                .satisfies(e -> assertThat(status(e)).isEqualTo(HttpStatus.NOT_FOUND));
    }
}
