package com.glassehr.contract;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.glassehr.approval.ApproverResolver;
import com.glassehr.auth.AuthUser;
import com.glassehr.code.CommonCodeRepository;
import com.glassehr.contract.ContractEDeliveryRepository.Row;
import com.glassehr.contract.ContractEDeliveryService.DeliveryView;
import com.glassehr.document.DocumentDtos.IssueView;
import com.glassehr.document.DocumentService;
import com.glassehr.employee.Employee;
import com.glassehr.employee.EmployeeRepository;
import com.glassehr.message.MessageRepository;
import com.glassehr.tenant.EnterSettingKey;
import com.glassehr.tenant.EnterSettingTestSupport;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.test.util.ReflectionTestUtils;

/** 근로계약서 전자 교부 → 확인 → 교부일 기록, 해시 검사, 본인 외 403, 법인 격리, 재알림(#296). */
class ContractEDeliveryServiceTest {

    private static final String ENTER = "C001";
    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    private static final LocalDate TODAY = LocalDate.of(2026, 3, 10);
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-03-10T01:00:00Z"), SEOUL);
    private static final long EMP = 1L;
    private static final long OTHER = 2L;
    private static final long HR = 9L;

    private final Map<Long, EmploymentContract> contractStore = new HashMap<>();
    private final Map<Long, byte[]> pdfs = new HashMap<>();
    private FakeDeliveries deliveries;
    private DocumentService documents;
    private MessageRepository messages;
    private ApproverResolver.Directory directory;
    private ContractEDeliveryService service;

    /** 메모리 교부 기록(SQL 은 Oracle 통합 테스트 몫). 법인 조건을 지킨다. */
    static final class FakeDeliveries extends ContractEDeliveryRepository {
        final Map<Long, Row> rows = new HashMap<>();
        final Map<Long, String> enters = new HashMap<>();
        long next = 100;

        FakeDeliveries() {
            super(null);
        }

        private Optional<Row> get(String enterCd, long id) {
            return Optional.ofNullable(rows.get(id)).filter(r -> enterCd.equals(enters.get(id)));
        }

        @Override
        public Optional<Row> find(String enterCd, long id) {
            return get(enterCd, id);
        }

        @Override
        public Optional<Row> findForUpdate(String enterCd, long id) {
            return get(enterCd, id);
        }

        @Override
        public Optional<Row> findActiveByContract(String enterCd, long contractId) {
            return rows.values().stream().filter(r -> enterCd.equals(enters.get(r.deliveryId()))
                    && r.contractId() == contractId && !VOID.equals(r.status())).findFirst();
        }

        @Override
        public List<Row> findByEmp(String enterCd, long empId) {
            return rows.values().stream().filter(r -> enterCd.equals(enters.get(r.deliveryId())) && r.empId() == empId)
                    .sorted(Comparator.comparing(Row::deliveryId).reversed()).toList();
        }

        @Override
        public List<Row> findPending(String enterCd) {
            return rows.values().stream().filter(r -> enterCd.equals(enters.get(r.deliveryId()))
                    && PENDING.equals(r.status())).sorted(Comparator.comparing(Row::deliveryId)).toList();
        }

        @Override
        public long insert(String enterCd, long contractId, long empId, long issueId, String sha, LocalDateTime at,
                String by) {
            long id = next++;
            rows.put(id, new Row(id, contractId, empId, issueId, sha, PENDING, at, by, 0, at, null, null, null, null,
                    null, null, null));
            enters.put(id, enterCd);
            return id;
        }

        @Override
        public void markViewed(String enterCd, long id, LocalDateTime at) {
            get(enterCd, id).filter(r -> r.firstViewedAt() == null).ifPresent(r -> rows.put(id, new Row(id,
                    r.contractId(), r.empId(), r.issueId(), r.docSha256(), r.status(), r.deliveredAt(),
                    r.deliveredBy(), r.remindCount(), r.lastNotifiedAt(), at, null, null, null, null, null, null)));
        }

        @Override
        public int confirm(String enterCd, long id, String method, LocalDateTime at, String ip, String device,
                String sha) {
            Row r = get(enterCd, id).filter(x -> PENDING.equals(x.status())).orElse(null);
            if (r == null) {
                return 0;
            }
            rows.put(id, new Row(id, r.contractId(), r.empId(), r.issueId(), r.docSha256(), CONFIRMED,
                    r.deliveredAt(), r.deliveredBy(), r.remindCount(), r.lastNotifiedAt(),
                    r.firstViewedAt() == null ? at : r.firstViewedAt(), method, at, ip, device, sha, null));
            return 1;
        }

        @Override
        public int voidPending(String enterCd, long contractId, LocalDateTime at) {
            int n = 0;
            for (Row r : new ArrayList<>(rows.values())) {
                if (enterCd.equals(enters.get(r.deliveryId())) && r.contractId() == contractId
                        && PENDING.equals(r.status())) {
                    rows.put(r.deliveryId(), new Row(r.deliveryId(), r.contractId(), r.empId(), r.issueId(),
                            r.docSha256(), VOID, r.deliveredAt(), r.deliveredBy(), r.remindCount(),
                            r.lastNotifiedAt(), r.firstViewedAt(), null, null, null, null, null, at));
                    n++;
                }
            }
            return n;
        }

        @Override
        public int markReminded(String enterCd, long id, LocalDateTime at) {
            Row r = get(enterCd, id).filter(x -> PENDING.equals(x.status())).orElse(null);
            if (r == null) {
                return 0;
            }
            rows.put(id, new Row(id, r.contractId(), r.empId(), r.issueId(), r.docSha256(), r.status(),
                    r.deliveredAt(), r.deliveredBy(), r.remindCount() + 1, at, r.firstViewedAt(), null, null, null,
                    null, null, null));
            return 1;
        }
    }

    private static Employee emp(long id) {
        Employee e = mock(Employee.class);
        when(e.getEnterCd()).thenReturn(ENTER);
        when(e.getEmpId()).thenReturn(id);
        when(e.getEmpNo()).thenReturn("S01-2026-00" + id);
        when(e.getName()).thenReturn("예시사원" + id);
        return e;
    }

    private static AuthUser user(String enterCd, Long empId) {
        return new AuthUser("T1", enterCd, enterCd, "u" + empId, empId, Set.of(), Set.of(), Set.of(), "203.0.113.7");
    }

    private EmploymentContract contract(long id, long empId, LocalDate contractDate) {
        EmploymentContract c = new EmploymentContract(ENTER, empId, new EmploymentContract.Terms("REGULAR",
                contractDate, contractDate, null, 2_500_000L, "MONTHLY", "기본급", "월급제", "매월 25일 계좌 이체", 2400,
                "09:00~18:00, 휴게 12:00~13:00", "월~금", "주휴일 일요일", "연차 유급휴가", "가상시 본사", "사무", null),
                LocalDateTime.of(2026, 3, 1, 9, 0));
        ReflectionTestUtils.setField(c, "contractId", id);
        contractStore.put(id, c);
        return c;
    }

    @BeforeEach
    void setUp() {
        deliveries = new FakeDeliveries();
        EmploymentContractRepository contracts = mock(EmploymentContractRepository.class);
        when(contracts.findEmpIdByContractId(eq(ENTER), anyLong())).thenAnswer(inv ->
                Optional.ofNullable(contractStore.get(inv.<Long>getArgument(1))).map(EmploymentContract::getEmpId));
        when(contracts.findForUpdate(eq(ENTER), anyLong()))
                .thenAnswer(inv -> Optional.ofNullable(contractStore.get(inv.<Long>getArgument(1))));
        when(contracts.findByEnterCdAndContractId(eq(ENTER), anyLong()))
                .thenAnswer(inv -> Optional.ofNullable(contractStore.get(inv.<Long>getArgument(1))));
        when(contracts.saveAndFlush(any())).thenAnswer(inv -> inv.getArgument(0));

        EmployeeRepository employees = mock(EmployeeRepository.class);
        Map<Long, Employee> emps = Map.of(EMP, emp(EMP), OTHER, emp(OTHER), HR, emp(HR));
        when(employees.findForUpdate(eq(ENTER), anyLong()))
                .thenAnswer(inv -> Optional.ofNullable(emps.get(inv.<Long>getArgument(1))));
        when(employees.findByEnterCdAndEmpId(eq(ENTER), anyLong()))
                .thenAnswer(inv -> Optional.ofNullable(emps.get(inv.<Long>getArgument(1))));
        when(employees.findByEnterCdAndEmpIdIn(eq(ENTER), any())).thenAnswer(inv ->
                inv.<java.util.Collection<Long>>getArgument(1).stream().map(emps::get).toList());

        documents = mock(DocumentService.class);
        when(documents.issueLaborContract(eq(ENTER), anyLong(), any(), anyString())).thenAnswer(inv -> {
            long issueId = 500 + pdfs.size();
            byte[] bytes = ("%PDF 근로계약서 " + issueId).getBytes(StandardCharsets.UTF_8);
            pdfs.put(issueId, bytes);
            return new IssueView(issueId, "DOC-" + issueId, 1, 1, "LABOR_CONTRACT", "근로계약서",
                    inv.<Long>getArgument(1), null, null, null, DocumentService.sha256(bytes), "uhr",
                    LocalDateTime.now(CLOCK));
        });
        when(documents.pdfOf(eq(ENTER), anyLong()))
                .thenAnswer(inv -> Optional.ofNullable(pdfs.get(inv.<Long>getArgument(1))));

        messages = mock(MessageRepository.class);
        when(messages.findOrCreateDirectThread(anyString(), anyLong(), anyLong())).thenReturn(77L);
        directory = mock(ApproverResolver.Directory.class);
        when(directory.activeWithRole(ENTER, AuthUser.ROLE_HR)).thenReturn(Set.of(HR));

        service = new ContractEDeliveryService(deliveries, contracts, employees, mock(CommonCodeRepository.class),
                documents, messages, directory,
                EnterSettingTestSupport.defaults(Map.of(EnterSettingKey.CONTRACT_EDELIVERY_REMIND_MAX, 2)), CLOCK);
    }

    @Test
    void 교부하면_확인_전에는_교부일이_없고_확인하면_확인일이_교부일로_기록된다() {
        EmploymentContract c = contract(10, EMP, TODAY.minusDays(3));

        DeliveryView d = service.deliver(user(ENTER, HR), 10);

        assertThat(d.status()).isEqualTo("PENDING");
        assertThat(c.getWrittenDeliveredDate()).isNull();
        verify(messages).insertSystemMessage(eq(ENTER), eq(77L), eq(HR), anyString(), any(),
                eq(ContractEDeliveryService.MSG_KIND), eq(d.deliveryId()));
        assertThat(service.pending(ENTER)).extracting(DeliveryView::empId).containsExactly(EMP);

        // 열람 → 처음 연 시각
        assertThat(service.myPdf(user(ENTER, EMP), d.deliveryId()).bytes()).isEqualTo(pdfs.get(d.issueId()));
        assertThat(deliveries.rows.get(d.deliveryId()).firstViewedAt()).isNotNull();

        DeliveryView ok = service.confirm(user(ENTER, EMP), d.deliveryId(), "Mozilla/5.0 (iPhone)");

        assertThat(ok.status()).isEqualTo("CONFIRMED");
        assertThat(ok.confirmMethod()).isEqualTo("CONFIRM");
        assertThat(ok.confirmIp()).isEqualTo("203.0.113.7");
        assertThat(ok.confirmDevice()).isEqualTo("Mozilla/5.0 (iPhone)");
        assertThat(ok.confirmedAt()).isNotNull();
        assertThat(ok.writtenDeliveredDate()).isEqualTo(TODAY);
        assertThat(c.getWrittenDeliveredDate()).isEqualTo(TODAY);
        assertThat(deliveries.rows.get(d.deliveryId()).confirmSha256()).isEqualTo(d.docSha256());
        assertThat(service.pending(ENTER)).isEmpty();
        assertThat(service.integrity(ENTER, d.deliveryId()).matches()).isTrue();

        // 두 번 눌러도 처음 기록 그대로
        assertThat(service.confirm(user(ENTER, EMP), d.deliveryId(), "other").confirmDevice())
                .isEqualTo("Mozilla/5.0 (iPhone)");
        // 확인 뒤 다시 교부할 수 없다(교부일 기록됨)
        assertThatThrownBy(() -> service.deliver(user(ENTER, HR), 10))
                .isInstanceOfSatisfying(ContractException.class, e -> assertThat(e.status()).isEqualTo(HttpStatus.CONFLICT));
    }

    @Test
    void 보관_문서가_교부_후_바뀌면_해시_불일치로_확인을_받지_않는다() {
        EmploymentContract c = contract(10, EMP, TODAY);
        DeliveryView d = service.deliver(user(ENTER, HR), 10);
        pdfs.put(d.issueId(), "%PDF 바뀐 내용".getBytes(StandardCharsets.UTF_8));

        assertThat(service.integrity(ENTER, d.deliveryId()).matches()).isFalse();
        assertThatThrownBy(() -> service.confirm(user(ENTER, EMP), d.deliveryId(), "ua"))
                .isInstanceOfSatisfying(ContractException.class, e -> assertThat(e.status()).isEqualTo(HttpStatus.CONFLICT));
        assertThat(c.getWrittenDeliveredDate()).isNull();
        assertThat(deliveries.rows.get(d.deliveryId()).status()).isEqualTo("PENDING");
    }

    @Test
    void 본인_외_열람과_확인은_403_다른_법인은_404() {
        contract(10, EMP, TODAY);
        DeliveryView d = service.deliver(user(ENTER, HR), 10);

        assertThatThrownBy(() -> service.myPdf(user(ENTER, OTHER), d.deliveryId()))
                .isInstanceOfSatisfying(ContractException.class, e -> assertThat(e.status()).isEqualTo(HttpStatus.FORBIDDEN));
        assertThatThrownBy(() -> service.confirm(user(ENTER, OTHER), d.deliveryId(), "ua"))
                .isInstanceOfSatisfying(ContractException.class, e -> assertThat(e.status()).isEqualTo(HttpStatus.FORBIDDEN));
        assertThat(service.mine(user(ENTER, OTHER))).isEmpty();

        assertThatThrownBy(() -> service.myPdf(user("C002", EMP), d.deliveryId()))
                .isInstanceOfSatisfying(ContractException.class, e -> assertThat(e.status()).isEqualTo(HttpStatus.NOT_FOUND));
        assertThatThrownBy(() -> service.integrity("C002", d.deliveryId()))
                .isInstanceOfSatisfying(ContractException.class, e -> assertThat(e.status()).isEqualTo(HttpStatus.NOT_FOUND));
        assertThatThrownBy(() -> service.deliver(user("C002", HR), 10))
                .isInstanceOfSatisfying(ContractException.class, e -> assertThat(e.status()).isEqualTo(HttpStatus.NOT_FOUND));
        assertThat(service.pending("C002")).isEmpty();
        assertThat(deliveries.rows.get(d.deliveryId()).status()).isEqualTo("PENDING");
    }

    @Test
    void 확인_대기_중_중복_교부와_체결일_전_교부는_거부한다() {
        contract(10, EMP, TODAY);
        contract(11, EMP, TODAY.plusDays(1));
        service.deliver(user(ENTER, HR), 10);

        assertThatThrownBy(() -> service.deliver(user(ENTER, HR), 10))
                .isInstanceOfSatisfying(ContractException.class, e -> assertThat(e.status()).isEqualTo(HttpStatus.CONFLICT));
        assertThatThrownBy(() -> service.deliver(user(ENTER, HR), 11))
                .isInstanceOfSatisfying(ContractException.class, e -> assertThat(e.status()).isEqualTo(HttpStatus.BAD_REQUEST));
    }

    @Test
    void 무효가_된_교부는_확인할_수_없다() {
        contract(10, EMP, TODAY);
        DeliveryView d = service.deliver(user(ENTER, HR), 10);
        deliveries.voidPending(ENTER, 10, LocalDateTime.now(CLOCK));

        assertThatThrownBy(() -> service.confirm(user(ENTER, EMP), d.deliveryId(), "ua"))
                .isInstanceOfSatisfying(ContractException.class, e -> assertThat(e.status()).isEqualTo(HttpStatus.NOT_FOUND));
        assertThat(service.mine(user(ENTER, EMP))).isEmpty();
        // 다시 교부할 수 있다
        assertThat(service.deliver(user(ENTER, HR), 10).status()).isEqualTo("PENDING");
    }

    @Test
    void 재알림은_3일_간격으로_최대_횟수까지만_보낸다() {
        contract(10, EMP, TODAY);
        DeliveryView d = service.deliver(user(ENTER, HR), 10);
        LocalDateTime t0 = d.deliveredAt();

        assertThat(service.remind(ENTER, t0.plusDays(2))).isZero();
        assertThat(service.remind(ENTER, t0.plusDays(3))).isEqualTo(1);
        assertThat(service.remind(ENTER, t0.plusDays(5))).isZero();
        assertThat(service.remind(ENTER, t0.plusDays(6))).isEqualTo(1);
        assertThat(service.remind(ENTER, t0.plusDays(30))).isZero(); // 최대 2회
        assertThat(deliveries.rows.get(d.deliveryId()).remindCount()).isEqualTo(2);
        verify(messages, times(2)).insertSystemMessage(eq(ENTER), eq(77L), eq(HR), anyString(), any(),
                eq(ContractEDeliveryService.REMIND_KIND), eq(d.deliveryId()));

        // 확인한 교부는 재알림하지 않는다
        contract(12, OTHER, TODAY);
        DeliveryView d2 = service.deliver(user(ENTER, HR), 12);
        service.confirm(user(ENTER, OTHER), d2.deliveryId(), null);
        assertThat(service.remind(ENTER, t0.plusDays(40))).isZero();
        verify(messages, never()).insertSystemMessage(anyString(), anyLong(), anyLong(), anyString(), any(),
                eq(ContractEDeliveryService.REMIND_KIND), eq(d2.deliveryId()));
    }

    @Test
    void 계약서_값_형식() {
        assertThat(ContractEDeliveryService.wage(2_500_000L, "MONTHLY")).isEqualTo("월급 2,500,000원");
        assertThat(ContractEDeliveryService.wage(null, "MONTHLY")).isEqualTo("-");
        assertThat(ContractEDeliveryService.hours(2400)).isEqualTo("40시간");
        assertThat(ContractEDeliveryService.hours(2430)).isEqualTo("40시간 30분");
        assertThat(ContractEDeliveryService.device("x".repeat(600))).hasSize(500);
        assertThat(ContractEDeliveryService.device(" ")).isNull();
    }
}
