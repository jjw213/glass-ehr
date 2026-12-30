package com.glassehr.payroll;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.glassehr.auth.AuthUser;
import com.glassehr.code.CommonCodeRepository;
import com.glassehr.appointment.AppointmentService.AppointmentEvent;
import com.glassehr.payroll.InsuranceLeaveService.LeaveRequest;
import com.glassehr.payroll.InsuranceLeaveService.ReportRequest;
import com.glassehr.payroll.InsuranceLeaveStore.Row;
import com.glassehr.tenant.EnterSettingKey;
import com.glassehr.tenant.EnterSettingService;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Predicate;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** 4대보험 휴직 처리(#493): 휴직 발령 연동 3가지 설정, 복직·취소 연동, 담당자 수정 우선, 법인 격리. */
class InsuranceLeaveServiceTest {

    private static final String ENTER = "E01";
    private static final String OTHER = "E02";
    private static final long EMP = 7L;
    private static final LocalDate START = LocalDate.of(2026, 10, 1);
    private static final LocalDate END = LocalDate.of(2027, 9, 30);

    /** 법인별로 나눠 담는 메모리 저장소(SQL 은 Oracle IT 가 본다). */
    static class FakeStore extends InsuranceLeaveStore {
        final Map<String, Map<Long, Row>> data = new LinkedHashMap<>();
        long seq = 0;

        FakeStore() {
            super(null);
        }

        private Map<Long, Row> of(String enterCd) {
            return data.computeIfAbsent(enterCd, k -> new LinkedHashMap<>());
        }

        private List<Row> where(String enterCd, Predicate<Row> p) {
            return new ArrayList<>(of(enterCd).values().stream().filter(p).toList());
        }

        @Override
        public List<Row> list(String enterCd, Long empId, boolean pending) {
            return where(enterCd, r -> (empId == null || r.empId() == empId)
                    && (!pending || (r.reportDate() == null && !"CANCELLED".equals(r.status()))));
        }

        @Override
        public Optional<Row> find(String enterCd, long id) {
            return Optional.ofNullable(of(enterCd).get(id));
        }

        @Override
        public List<Row> bySourceAppt(String enterCd, long apptId) {
            return where(enterCd, r -> r.sourceApptId() != null && r.sourceApptId() == apptId);
        }

        @Override
        public List<Row> byEndedAppt(String enterCd, long apptId) {
            return where(enterCd, r -> r.endedByApptId() != null && r.endedByApptId() == apptId);
        }

        @Override
        public long insert(String enterCd, Row r, String actor) {
            long id = ++seq;
            of(enterCd).put(id, copy(r, id));
            return id;
        }

        @Override
        public int update(String enterCd, Row r, String actor) {
            if (!of(enterCd).containsKey(r.leaveId())) {
                return 0;
            }
            of(enterCd).put(r.leaveId(), copy(r, r.leaveId()));
            return 1;
        }

        @Override
        public int delete(String enterCd, long id) {
            return of(enterCd).remove(id) == null ? 0 : 1;
        }

        private static Row copy(Row r, long id) {
            return new Row(id, r.empId(), "N" + r.empId(), "사원", r.insurance(), r.leaveKind(), r.startDate(),
                    r.endDate(), r.plannedEndDate(), r.reportDate(), r.reduction(), r.status(), r.memo(),
                    r.sourceApptId(), r.endedByApptId(), r.edited(), r.preReturnStatus());
        }
    }

    private FakeStore store;
    private PayEmpInfoStore empInfo;
    private EnterSettingService settings;
    private InsuranceLeaveService service;
    private final AuthUser user = mock(AuthUser.class);
    private final AuthUser otherUser = mock(AuthUser.class);

    @BeforeEach
    void setUp() {
        store = new FakeStore();
        empInfo = mock(PayEmpInfoStore.class);
        settings = mock(EnterSettingService.class);
        CommonCodeRepository codes = mock(CommonCodeRepository.class);
        when(codes.findByEnterCdAndGroupCodeOrderBySortOrderAscCodeAsc(anyString(), anyString())).thenReturn(List.of());
        when(empInfo.employee(eq(ENTER), eq(EMP)))
                .thenReturn(Optional.of(new PayEmpInfoStore.Emp(EMP, "N7", "사원", START.minusYears(1), null)));
        when(empInfo.employee(eq(OTHER), anyLong())).thenReturn(Optional.empty());
        when(empInfo.insurances(anyString(), any())).thenReturn(List.of());
        mode(1);
        when(user.enterCd()).thenReturn(ENTER);
        when(user.loginId()).thenReturn("hr");
        when(otherUser.enterCd()).thenReturn(OTHER);
        when(otherUser.loginId()).thenReturn("other");
        deadlines = mock(InsuranceLeaveReportDeadline.class);
        when(deadlines.today()).thenReturn(LocalDate.of(2026, 11, 1));
        when(deadlines.deadline(anyString(), anyString(), any())).thenReturn(Optional.empty());
        service = new InsuranceLeaveService(store, empInfo, settings, codes, deadlines);
    }

    private InsuranceLeaveReportDeadline deadlines;

    private void mode(int m) {
        when(settings.value(eq(ENTER), eq(EnterSettingKey.PAY_INSURANCE_LEAVE_MODE), any())).thenReturn(m);
    }

    private void leave(long apptId) {
        service.onAppointmentConfirmed(new AppointmentEvent(ENTER, EMP, "LEAVE", apptId, null, START,
                "PARENTAL_LEAVE", START, END), "APPT");
    }

    private void returnOn(long apptId, LocalDate day) {
        service.onAppointmentConfirmed(new AppointmentEvent(ENTER, EMP, "RETURN", apptId, null, day, null, null, null),
                "APPT");
    }

    private Row row(String insurance) {
        return store.list(ENTER, EMP, false).stream().filter(r -> r.insurance().equals(insurance)).findFirst()
                .orElseThrow();
    }

    @Test
    void 발령은_급여가_켜진_법인만_보험에_반영한다() {
        var companies = mock(com.glassehr.tenant.EnterCompanyGate.class);
        when(companies.tenantOf(ENTER)).thenReturn("T001");
        var leaves = mock(InsuranceLeaveService.class);
        var appointment = new AppointmentEvent(ENTER, EMP, "RETURN", 201L, null, START, null, null, null);
        var event = new com.glassehr.appointment.AppointmentService.LeaveConfirmed(appointment, "APPT");
        new InsuranceLeaveListener(companies, tenant -> java.util.Set.of(), leaves).confirmed(event);
        org.mockito.Mockito.verifyNoInteractions(leaves);
        new InsuranceLeaveListener(companies, tenant -> java.util.Set.of("payroll"), leaves).confirmed(event);
        org.mockito.Mockito.verify(leaves).onAppointmentConfirmed(appointment, "APPT");
    }

    @Test
    void 자동_등록이면_보험별로_적용_행을_만들고_육아휴직은_건강보험만_경감_표시() {
        leave(100L);
        List<Row> rows = store.list(ENTER, EMP, false);
        assertThat(rows).extracting(Row::insurance)
                .containsExactly("NATIONAL_PENSION", "HEALTH", "EMPLOYMENT", "INDUSTRIAL_ACCIDENT");
        assertThat(rows).allSatisfy(r -> {
            assertThat(r.status()).isEqualTo("ACTIVE");
            assertThat(r.sourceApptId()).isEqualTo(100L);
            assertThat(r.startDate()).isEqualTo(START);
            assertThat(r.endDate()).isEqualTo(END);
            assertThat(r.edited()).isFalse();
        });
        assertThat(rows).filteredOn(Row::reduction).extracting(Row::insurance).containsExactly("HEALTH");
    }

    @Test
    void 설정이_없으면_자동_등록() {
        when(settings.value(eq(ENTER), eq(EnterSettingKey.PAY_INSURANCE_LEAVE_MODE), any()))
                .thenThrow(mock(com.glassehr.tenant.EnterSettingMissingException.class));
        leave(100L);
        assertThat(store.list(ENTER, EMP, false)).hasSize(4).allMatch(r -> "ACTIVE".equals(r.status()));
    }

    @Test
    void 제안만이면_PROPOSED_로_만들고_적용하면_ACTIVE() {
        mode(2);
        leave(100L);
        assertThat(store.list(ENTER, EMP, false)).hasSize(4).allMatch(r -> "PROPOSED".equals(r.status()));
        Row accepted = service.accept(user, row("HEALTH").leaveId());
        assertThat(accepted.status()).isEqualTo("ACTIVE");
        assertThat(accepted.edited()).isFalse();
        assertThatThrownBy(() -> service.accept(user, accepted.leaveId())).isInstanceOf(PayrollInputException.class);
    }

    @Test
    void 사용_안_함이면_만들지_않는다() {
        mode(0);
        leave(100L);
        assertThat(store.list(ENTER, EMP, false)).isEmpty();
    }

    @Test
    void 상실한_보험은_만들지_않는다() {
        when(empInfo.insurances(ENTER, EMP)).thenReturn(List.of(new PayEmpInfoStore.Insurance(1L, EMP,
                "NATIONAL_PENSION", "LOST", null, START.minusMonths(1), START.minusMonths(1), null, null)));
        leave(100L);
        assertThat(store.list(ENTER, EMP, false)).extracting(Row::insurance)
                .containsExactly("HEALTH", "EMPLOYMENT", "INDUSTRIAL_ACCIDENT");
    }

    private void returnDuringLock(LocalDate back) {
        org.mockito.Mockito.doAnswer(call -> {
            returnOn(200L, back);
            return null;
        }).when(empInfo).lockEmployee(ENTER, EMP);
    }

    @Test
    void 잠금_대기_중_취소된_제안은_적용할_수_없다() {
        mode(2);
        leave(100L);
        long id = row("HEALTH").leaveId();
        returnDuringLock(START);
        assertThatThrownBy(() -> service.accept(user, id)).isInstanceOf(PayrollInputException.class);
        assertThat(row("HEALTH").status()).isEqualTo("CANCELLED");
    }

    @Test
    void 제안_적용은_잠금_대기_중_확정된_복직을_보존한다() {
        mode(2);
        leave(100L);
        LocalDate back = START.plusMonths(2);
        returnDuringLock(back);
        Row result = service.accept(user, row("HEALTH").leaveId());
        assertThat(result.status()).isEqualTo("ACTIVE");
        assertThat(result.endDate()).isEqualTo(back.minusDays(1));
        assertThat(result.endedByApptId()).isEqualTo(200L);
    }

    @Test
    void 잠금_대기_중_복직하면_이전_종료일로_수정할_수_없다() {
        mode(2);
        leave(100L);
        Row old = row("HEALTH");
        LocalDate back = START.plusMonths(2);
        returnDuringLock(back);
        LeaveRequest req = new LeaveRequest("HEALTH", old.leaveKind(), START, old.endDate(), null, true, "확인");
        assertThatThrownBy(() -> service.update(user, old.leaveId(), req)).isInstanceOf(PayrollInputException.class);
        assertThat(row("HEALTH").endDate()).isEqualTo(back.minusDays(1));
        assertThat(row("HEALTH").status()).isEqualTo("PROPOSED");
    }

    @Test
    void 신고일_입력은_잠금_대기_중_확정된_복직을_보존한다() {
        leave(100L);
        long id = row("HEALTH").leaveId();
        LocalDate back = START.plusMonths(2);
        returnDuringLock(back);
        Row result = service.report(user, new ReportRequest(List.of(id), START)).get(0);
        assertThat(result.reportDate()).isEqualTo(START);
        assertThat(result.endDate()).isEqualTo(back.minusDays(1));
        assertThat(result.endedByApptId()).isEqualTo(200L);
    }

    @Test
    void 복직_취소로_직접_등록한_기간과_겹치면_복원을_거부한다() {
        leave(100L);
        LocalDate back = START.plusMonths(2);
        returnOn(200L, back);
        service.create(user, EMP, new LeaveRequest("HEALTH", null, back, END, null, false, null));
        var cancel = new AppointmentEvent(ENTER, EMP, "RETURN", 201L, 200L, back, null, null, null);
        assertThatThrownBy(() -> service.onAppointmentConfirmed(cancel, "APPT"))
                .isInstanceOf(PayrollInputException.class);
        assertThat(store.byEndedAppt(ENTER, 200L)).extracting(Row::insurance).contains("HEALTH");
    }

    @Test
    void 일찍_복직하면_종료일을_복직일_전날로_맞추고_복직_취소면_예정_종료일로_되돌린다() {
        leave(100L);
        LocalDate back = LocalDate.of(2027, 3, 2);
        returnOn(200L, back);
        assertThat(store.list(ENTER, EMP, false)).allSatisfy(r -> {
            assertThat(r.endDate()).isEqualTo(back.minusDays(1));
            assertThat(r.endedByApptId()).isEqualTo(200L);
        });
        service.onAppointmentConfirmed(new AppointmentEvent(ENTER, EMP, "RETURN", 201L, 200L, back, null, null, null),
                "APPT");
        assertThat(store.list(ENTER, EMP, false)).allSatisfy(r -> {
            assertThat(r.endDate()).isEqualTo(END);
            assertThat(r.endedByApptId()).isNull();
            assertThat(r.status()).isEqualTo("ACTIVE");
        });
    }

    @Test
    void 휴직_시작_전_복직이면_취소하고_복직_취소면_되살린다() {
        leave(100L);
        returnOn(200L, START);
        assertThat(store.list(ENTER, EMP, false)).allMatch(r -> "CANCELLED".equals(r.status()));
        service.onAppointmentConfirmed(new AppointmentEvent(ENTER, EMP, "RETURN", 201L, 200L, START, null, null, null),
                "APPT");
        assertThat(store.list(ENTER, EMP, false)).allMatch(r -> "ACTIVE".equals(r.status()) && END.equals(r.endDate()));
    }

    @Test
    void 복직_취소하면_보험별로_제안_적용_여부를_복원한다() {
        mode(2);
        leave(100L);
        service.accept(user, row("HEALTH").leaveId());
        for (LocalDate day : List.of(START, START.minusDays(1))) {
            returnOn(200L, day);
            assertThat(store.list(ENTER, EMP, false)).allMatch(r -> "CANCELLED".equals(r.status()));
            service.onAppointmentConfirmed(
                    new AppointmentEvent(ENTER, EMP, "RETURN", 201L, 200L, day, null, null, null), "APPT");
            assertThat(store.list(ENTER, EMP, false)).hasSize(4).allSatisfy(r -> {
                assertThat(r.status()).isEqualTo("HEALTH".equals(r.insurance()) ? "ACTIVE" : "PROPOSED");
                assertThat(r.preReturnStatus()).isNull();
                assertThat(r.endedByApptId()).isNull();
            });
        }
    }

    @Test
    void 휴직_취소_발령이면_CANCELLED() {
        leave(100L);
        service.onAppointmentConfirmed(new AppointmentEvent(ENTER, EMP, "LEAVE", 101L, 100L, START, null, null, null),
                "APPT");
        assertThat(store.list(ENTER, EMP, false)).allMatch(r -> "CANCELLED".equals(r.status()));
        assertThat(store.list(ENTER, EMP, true)).isEmpty();
    }

    @Test
    void 담당자가_고친_행은_복직_취소_발령이_바꾸지_않는다() {
        leave(100L);
        Row health = row("HEALTH");
        LocalDate fixedEnd = LocalDate.of(2027, 6, 30);
        Row edited = service.update(user, health.leaveId(),
                new LeaveRequest("HEALTH", "PARENTAL_LEAVE", START, fixedEnd, null, true, "공단 확인"));
        assertThat(edited.edited()).isTrue();
        assertThat(edited.sourceApptId()).isEqualTo(100L);

        returnOn(200L, LocalDate.of(2027, 3, 2));
        assertThat(row("HEALTH").endDate()).isEqualTo(fixedEnd);
        assertThat(row("EMPLOYMENT").endDate()).isEqualTo(LocalDate.of(2027, 3, 1));

        service.onAppointmentConfirmed(new AppointmentEvent(ENTER, EMP, "LEAVE", 101L, 100L, START, null, null, null),
                "APPT");
        assertThat(row("HEALTH").status()).isEqualTo("ACTIVE");
        assertThat(row("EMPLOYMENT").status()).isEqualTo("CANCELLED");
    }

    @Test
    void 담당자가_먼저_넣은_같은_보험_기간은_발령이_덮지_않는다() {
        service.create(user, EMP, new LeaveRequest("HEALTH", null, START, null, LocalDate.of(2026, 10, 5), false, null));
        leave(100L);
        assertThat(store.list(ENTER, EMP, false)).filteredOn(r -> r.insurance().equals("HEALTH")).hasSize(1)
                .allMatch(r -> r.sourceApptId() == null);
    }

    @Test
    void 직접_등록_검증과_겹침() {
        assertThatThrownBy(() -> service.create(user, EMP, new LeaveRequest("LONG_TERM_CARE", null, START, null, null,
                false, null))).isInstanceOf(PayrollInputException.class);
        assertThatThrownBy(() -> service.create(user, EMP, new LeaveRequest("EMPLOYMENT", null, START, null, null,
                true, null))).isInstanceOf(PayrollInputException.class);
        assertThatThrownBy(() -> service.create(user, EMP, new LeaveRequest("EMPLOYMENT", null, END, START, null,
                false, null))).isInstanceOf(PayrollInputException.class);
        service.create(user, EMP, new LeaveRequest("EMPLOYMENT", null, START, END, null, false, null));
        assertThatThrownBy(() -> service.create(user, EMP, new LeaveRequest("EMPLOYMENT", null, END, null, null,
                false, null))).isInstanceOf(PayrollInputException.class);
    }

    @Test
    void 신고일_일괄_입력과_신고_대기_목록() {
        leave(100L);
        List<Long> ids = store.list(ENTER, EMP, false).stream().limit(2).map(Row::leaveId).toList();
        LocalDate reported = LocalDate.of(2026, 10, 10);
        assertThat(service.report(user, new ReportRequest(ids, reported))).allMatch(r -> reported.equals(r.reportDate()));
        assertThat(service.list(user, null, true)).hasSize(2);
        assertThatThrownBy(() -> service.report(user, new ReportRequest(ids, null)))
                .isInstanceOf(PayrollInputException.class);
    }

    @Test
    void 신고_탭은_기한과_기한_지남을_붙인다() {
        leave(100L);
        // 기한 계산 자체는 InsuranceLeaveReportDeadlineFixtureTest 가 fixture 로 본다. 여기서는 연결만 본다.
        when(deadlines.deadline(ENTER, "HEALTH", START)).thenReturn(Optional.of(START.plusDays(14)));
        when(deadlines.deadline(ENTER, "NATIONAL_PENSION", START)).thenReturn(Optional.of(LocalDate.of(2026, 11, 15)));
        long pension = row("NATIONAL_PENSION").leaveId();
        List<InsuranceLeaveService.ReportItem> items = service.reportList(user, true);
        assertThat(items).hasSize(4);
        assertThat(items).filteredOn(i -> i.leave().insurance().equals("HEALTH")).singleElement()
                .satisfies(i -> {
                    assertThat(i.reportDeadline()).isEqualTo(START.plusDays(14));
                    assertThat(i.overdue()).isTrue();
                });
        assertThat(items).filteredOn(i -> i.leave().insurance().equals("NATIONAL_PENSION")).singleElement()
                .satisfies(i -> assertThat(i.overdue()).isFalse());
        // 법령 데이터가 없으면 기한도 지남 표시도 없다
        assertThat(items).filteredOn(i -> i.leave().insurance().equals("EMPLOYMENT")).singleElement()
                .satisfies(i -> {
                    assertThat(i.reportDeadline()).isNull();
                    assertThat(i.overdue()).isFalse();
                });
        // 신고일을 넣으면 기한이 지났어도 지남 표시를 하지 않는다
        long health = row("HEALTH").leaveId();
        service.report(user, new ReportRequest(List.of(health, pension), LocalDate.of(2026, 10, 30)));
        assertThat(service.reportList(user, false)).filteredOn(i -> i.leave().leaveId() == health).singleElement()
                .satisfies(i -> assertThat(i.overdue()).isFalse());
        assertThat(service.reportList(otherUser, false)).isEmpty();
    }

    @Test
    void 다른_법인의_휴직_처리는_보이지도_바뀌지도_않는다() {
        leave(100L);
        long id = row("HEALTH").leaveId();
        assertThat(service.list(otherUser, null, false)).isEmpty();
        assertThatThrownBy(() -> service.list(otherUser, EMP, false)).isInstanceOf(PayrollInputException.class);
        assertThatThrownBy(() -> service.update(otherUser, id,
                new LeaveRequest("HEALTH", null, START, null, null, false, null))).isInstanceOf(PayrollInputException.class);
        assertThatThrownBy(() -> service.delete(otherUser, id)).isInstanceOf(PayrollInputException.class);
        assertThatThrownBy(() -> service.accept(otherUser, id)).isInstanceOf(PayrollInputException.class);
        assertThatThrownBy(() -> service.report(otherUser, new ReportRequest(List.of(id), START)))
                .isInstanceOf(PayrollInputException.class);
        assertThatThrownBy(() -> service.create(otherUser, EMP,
                new LeaveRequest("HEALTH", null, START, null, null, false, null))).isInstanceOf(PayrollInputException.class);
        // 다른 법인 발령의 취소는 이 법인 행을 건드리지 않는다
        service.onAppointmentConfirmed(new AppointmentEvent(OTHER, EMP, "LEAVE", 101L, 100L, START, null, null, null),
                "APPT");
        assertThat(row("HEALTH").status()).isEqualTo("ACTIVE");
        assertThat(row("HEALTH").reportDate()).isNull();
    }
}
