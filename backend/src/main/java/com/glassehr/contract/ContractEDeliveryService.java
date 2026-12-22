package com.glassehr.contract;

import com.glassehr.approval.ApproverResolver;
import com.glassehr.auth.AuthUser;
import com.glassehr.code.CodeGroups;
import com.glassehr.code.CommonCode;
import com.glassehr.code.CommonCodeRepository;
import com.glassehr.contract.ContractEDeliveryRepository.Row;
import com.glassehr.document.DocumentDtos.IssueView;
import com.glassehr.document.DocumentService;
import com.glassehr.employee.Employee;
import com.glassehr.employee.EmployeeRepository;
import com.glassehr.message.MessageRepository;
import com.glassehr.tenant.EnterSettingKey;
import com.glassehr.tenant.EnterSettingService;
import java.text.NumberFormat;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 근로계약서 전자 교부와 직원 확인 기록(#296).
 * <ul>
 *   <li>근로기준법 제17조 제2항: 서면 명시 사항이 담긴 계약서를 근로자에게 교부한다. 전자 교부는 문서 양식 엔진으로 만든 PDF
 *       ({@link com.glassehr.document.DocKind#LABOR_CONTRACT})를 사내 메시지·홈 알림으로 알리고, 직원이 '내용을 확인했습니다'를
 *       누른 날을 교부일({@code written_delivered_date})로 기록한다. 보낸 것만으로 교부일을 기록하지 않는다.</li>
 *   <li>확인 때 확인 시각·접속 IP·기기(User-Agent)·확인 시점 PDF 해시를 남긴다. 보관 PDF 해시가 교부 당시와 다르면 확인을 받지 않는다.</li>
 *   <li>확인 전에 계약을 고치면 그 교부는 무효(VOID)가 되고 다시 교부한다. 확인(교부일 기록) 뒤 수정 금지는 기존 규칙 그대로.</li>
 *   <li>관리자 수동 교부일 입력(종이 교부, {@link ContractService#recordDelivery})은 그대로 둔다.</li>
 * </ul>
 * 법인은 세션 값만. 다른 법인 계약·교부는 404, 같은 법인의 다른 사원 교부를 본인 API 로 열면 403.
 */
@Service
@Transactional(readOnly = true)
public class ContractEDeliveryService {

    /** msg_message.msg_kind(V107). ref_id = delivery_id. */
    public static final String MSG_KIND = "CONTRACT_DELIVERY";
    public static final String REMIND_KIND = "CONTRACT_DELIVERY_REMIND";
    /** 재알림 간격(일). 이슈 #296 완료 기준의 운영 값(법정 수치 아님). 최대 횟수는 법인 설정. */
    static final int REMIND_INTERVAL_DAYS = 3;
    static final int DEVICE_MAX = 500;
    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");

    private final ContractEDeliveryRepository deliveries;
    private final EmploymentContractRepository contracts;
    private final EmployeeRepository employees;
    private final CommonCodeRepository codes;
    private final DocumentService documents;
    private final MessageRepository messages;
    private final ApproverResolver.Directory directory;
    private final EnterSettingService settings;
    private final Clock clock;

    @Autowired
    public ContractEDeliveryService(ContractEDeliveryRepository deliveries, EmploymentContractRepository contracts,
            EmployeeRepository employees, CommonCodeRepository codes, DocumentService documents,
            MessageRepository messages, ApproverResolver.Directory directory, EnterSettingService settings) {
        this(deliveries, contracts, employees, codes, documents, messages, directory, settings, Clock.system(SEOUL));
    }

    ContractEDeliveryService(ContractEDeliveryRepository deliveries, EmploymentContractRepository contracts,
            EmployeeRepository employees, CommonCodeRepository codes, DocumentService documents,
            MessageRepository messages, ApproverResolver.Directory directory, EnterSettingService settings,
            Clock clock) {
        this.deliveries = deliveries;
        this.contracts = contracts;
        this.employees = employees;
        this.codes = codes;
        this.documents = documents;
        this.messages = messages;
        this.directory = directory;
        this.settings = settings;
        this.clock = clock.withZone(SEOUL);
    }

    /** 교부 한 건 화면 값. */
    public record DeliveryView(long deliveryId, long contractId, long empId, String empNo, String empName,
            LocalDate contractDate, LocalDate startDate, LocalDate endDate, long issueId, String docSha256,
            String status, LocalDateTime deliveredAt, String deliveredBy, int remindCount,
            LocalDateTime lastNotifiedAt, LocalDateTime firstViewedAt, String confirmMethod,
            LocalDateTime confirmedAt, String confirmIp, String confirmDevice, LocalDate writtenDeliveredDate) {
    }

    /** 해시 검사 결과: 지금 보관 PDF 해시가 교부 당시·확인 시점 해시와 같은지. */
    public record IntegrityView(long deliveryId, String docSha256, String currentSha256, String confirmSha256,
            boolean matches) {
    }

    public record Pdf(String fileName, byte[] bytes) {
    }

    // ---------------------------------------------------------------- 관리자

    /**
     * 전자 교부: 계약서 PDF 발급 → 교부 기록(PENDING) → 사원에게 사내 메시지. 교부일은 직원 확인 때 기록한다.
     * 이미 교부일이 있는 계약(종이 교부 포함)이나 확인 대기·확인된 교부가 있으면 409.
     */
    @Transactional
    public DeliveryView deliver(AuthUser user, long contractId) {
        String enterCd = user.enterCd();
        long empId = contracts.findEmpIdByContractId(enterCd, contractId)
                .orElseThrow(() -> ContractException.notFound("근로계약이 없어요: " + contractId));
        Employee e = employees.findForUpdate(enterCd, empId)
                .orElseThrow(() -> ContractException.notFound("사원이 없어요: " + empId));
        EmploymentContract c = contracts.findForUpdate(enterCd, contractId)
                .orElseThrow(() -> ContractException.notFound("근로계약이 없어요: " + contractId));
        if (c.isDelivered()) {
            throw ContractException.conflict("이미 서면 교부일이 기록된 계약이에요(" + c.getWrittenDeliveredDate() + ")");
        }
        if (deliveries.findActiveByContract(enterCd, contractId).isPresent()) {
            throw ContractException.conflict("이미 전자 교부한 계약이에요. 직원 확인을 기다리거나 미확인 목록에서 확인해 주세요");
        }
        LocalDateTime now = now();
        if (c.getContractDate().isAfter(now.toLocalDate())) {
            throw ContractException.badRequest("계약 체결일(" + c.getContractDate() + ")부터 교부할 수 있어요");
        }
        IssueView issue = documents.issueLaborContract(enterCd, empId, fields(enterCd, c), user.loginId());
        long id = deliveries.insert(enterCd, contractId, empId, issue.issueId(), issue.sha256(), now, user.loginId());
        Long sender = user.empId() != null && user.empId() != empId ? user.empId()
                : sender(enterCd, empId, now.toLocalDate()).orElse(null);
        if (sender != null) {
            long thread = messages.findOrCreateDirectThread(enterCd, empId, sender);
            messages.insertSystemMessage(enterCd, thread, sender, deliveredText(c), now, MSG_KIND, id);
        }
        return view(enterCd, deliveries.find(enterCd, id).orElseThrow(), e, c);
    }

    /** 사원의 교부 기록(무효 포함, 최근 순). 다른 법인 사원은 404. */
    public List<DeliveryView> ofEmployee(String enterCd, long empId) {
        Employee e = employees.findByEnterCdAndEmpId(enterCd, empId)
                .orElseThrow(() -> ContractException.notFound("사원이 없어요: " + empId));
        return deliveries.findByEmp(enterCd, empId).stream()
                .map(r -> view(enterCd, r, e, contracts.findByEnterCdAndContractId(enterCd, r.contractId()).orElse(null)))
                .toList();
    }

    /** 미확인자 목록(확인 대기, 오래된 순). */
    public List<DeliveryView> pending(String enterCd) {
        List<Row> rows = deliveries.findPending(enterCd);
        Map<Long, Employee> emps = employees.findByEnterCdAndEmpIdIn(enterCd,
                rows.stream().map(Row::empId).distinct().toList()).stream()
                .collect(Collectors.toMap(Employee::getEmpId, Function.identity()));
        return rows.stream().map(r -> view(enterCd, r, emps.get(r.empId()),
                contracts.findByEnterCdAndContractId(enterCd, r.contractId()).orElse(null))).toList();
    }

    /** 해시 일치 검사(관리자). 다른 법인 교부는 404. */
    public IntegrityView integrity(String enterCd, long deliveryId) {
        Row r = deliveries.find(enterCd, deliveryId)
                .orElseThrow(() -> ContractException.notFound("교부 기록이 없어요: " + deliveryId));
        return integrityOf(enterCd, r);
    }

    // ---------------------------------------------------------------- 본인

    /** 내 근로계약서(무효 제외, 최근 순). */
    public List<DeliveryView> mine(AuthUser user) {
        long empId = requireEmp(user);
        Employee e = employees.findByEnterCdAndEmpId(user.enterCd(), empId).orElse(null);
        return deliveries.findByEmp(user.enterCd(), empId).stream()
                .filter(r -> !ContractEDeliveryRepository.VOID.equals(r.status()))
                .map(r -> view(user.enterCd(), r, e,
                        contracts.findByEnterCdAndContractId(user.enterCd(), r.contractId()).orElse(null)))
                .toList();
    }

    /** 내 계약서 PDF(열람·내려받기). 처음 연 시각을 남긴다. 다른 사원 교부는 403, 다른 법인·무효는 404. */
    @Transactional
    public Pdf myPdf(AuthUser user, long deliveryId) {
        Row r = own(user, deliveryId);
        byte[] bytes = documents.pdfOf(user.enterCd(), r.issueId())
                .orElseThrow(() -> ContractException.notFound("계약서 문서가 없어요: " + deliveryId));
        deliveries.markViewed(user.enterCd(), deliveryId, now());
        return new Pdf("근로계약서-" + r.contractId() + ".pdf", bytes);
    }

    /**
     * '내용을 확인했습니다'. 확인 시각·IP·기기·확인 시점 해시를 남기고, 교부일이 비어 있으면 확인일(오늘)을 교부일로 기록한다.
     * 이미 확인했으면 처음 기록 그대로 돌려준다. 보관 PDF 해시가 교부 당시와 다르면 409(확인을 받지 않는다).
     */
    @Transactional
    public DeliveryView confirm(AuthUser user, long deliveryId, String userAgent) {
        String enterCd = user.enterCd();
        long empId = requireEmp(user);
        own(user, deliveryId);
        // 계약 쓰기와 같은 순서(사원 → 계약)로 잠근다.
        Employee e = employees.findForUpdate(enterCd, empId)
                .orElseThrow(() -> ContractException.notFound("사원이 없어요: " + empId));
        Row r = deliveries.findForUpdate(enterCd, deliveryId)
                .orElseThrow(() -> ContractException.notFound("교부 기록이 없어요: " + deliveryId));
        EmploymentContract c = contracts.findForUpdate(enterCd, r.contractId())
                .orElseThrow(() -> ContractException.notFound("근로계약이 없어요: " + r.contractId()));
        if (ContractEDeliveryRepository.CONFIRMED.equals(r.status())) {
            return view(enterCd, r, e, c);
        }
        if (!ContractEDeliveryRepository.PENDING.equals(r.status())) {
            throw ContractException.notFound("교부 기록이 없어요: " + deliveryId);
        }
        IntegrityView check = integrityOf(enterCd, r);
        if (!check.matches()) {
            throw ContractException.conflict("교부한 계약서 문서가 바뀌었어요. 인사 담당자에게 다시 교부를 요청해 주세요");
        }
        LocalDateTime now = now();
        deliveries.confirm(enterCd, deliveryId, ContractEDeliveryRepository.METHOD_CONFIRM, now, user.clientIp(),
                device(userAgent), check.currentSha256());
        if (!c.isDelivered()) {
            // 근로기준법 제17조 제2항: 직원이 받아 본 날(확인일)을 서면 교부일로 기록
            c.recordDelivery(now.toLocalDate(), now);
            contracts.saveAndFlush(c);
        }
        return view(enterCd, deliveries.find(enterCd, deliveryId).orElseThrow(), e, c);
    }

    // ---------------------------------------------------------------- 재알림

    /**
     * 한 법인 미확인 재알림: 마지막 알림부터 3일 이상 지났고 재알림 횟수가 법인 설정 최대 횟수 미만인 교부에 사내 메시지.
     *
     * @return 보낸 건수
     */
    @Transactional
    public int remind(String enterCd, LocalDateTime now) {
        int max = settings.value(enterCd, EnterSettingKey.CONTRACT_EDELIVERY_REMIND_MAX, now.toLocalDate());
        int sent = 0;
        for (Row r : deliveries.findPending(enterCd)) {
            if (r.remindCount() >= max || r.lastNotifiedAt().plusDays(REMIND_INTERVAL_DAYS).isAfter(now)) {
                continue;
            }
            Optional<Long> sender = sender(enterCd, r.empId(), now.toLocalDate());
            if (sender.isEmpty() || deliveries.markReminded(enterCd, r.deliveryId(), now) == 0) {
                continue;
            }
            long thread = messages.findOrCreateDirectThread(enterCd, r.empId(), sender.get());
            messages.insertSystemMessage(enterCd, thread, sender.get(), remindText(r.remindCount() + 1), now,
                    REMIND_KIND, r.deliveryId());
            sent++;
        }
        return sent;
    }

    // ---------------------------------------------------------------- 내부

    private Row own(AuthUser user, long deliveryId) {
        long empId = requireEmp(user);
        Row r = deliveries.find(user.enterCd(), deliveryId)
                .filter(x -> !ContractEDeliveryRepository.VOID.equals(x.status()))
                .orElseThrow(() -> ContractException.notFound("교부 기록이 없어요: " + deliveryId));
        if (r.empId() != empId) {
            throw new ContractException(HttpStatus.FORBIDDEN, "본인 근로계약서만 볼 수 있어요");
        }
        return r;
    }

    private IntegrityView integrityOf(String enterCd, Row r) {
        byte[] bytes = documents.pdfOf(enterCd, r.issueId())
                .orElseThrow(() -> ContractException.notFound("계약서 문서가 없어요: " + r.deliveryId()));
        String current = DocumentService.sha256(bytes);
        boolean matches = current.equals(r.docSha256())
                && (r.confirmSha256() == null || current.equals(r.confirmSha256()));
        return new IntegrityView(r.deliveryId(), r.docSha256(), current, r.confirmSha256(), matches);
    }

    private static long requireEmp(AuthUser user) {
        if (user.empId() == null) {
            throw new ContractException(HttpStatus.FORBIDDEN, "사원과 연결된 계정만 근로계약서를 볼 수 있어요");
        }
        return user.empId();
    }

    static String device(String userAgent) {
        if (userAgent == null || userAgent.isBlank()) {
            return null;
        }
        String s = userAgent.strip();
        return s.length() > DEVICE_MAX ? s.substring(0, DEVICE_MAX) : s;
    }

    /** 보내는 사람: 인사 역할(HR) 중 한 명, 없으면 부서장(메시지는 대화방 참여자만 보낸다, V040). */
    private Optional<Long> sender(String enterCd, long empId, LocalDate date) {
        Optional<Long> hr = directory.activeWithRole(enterCd, AuthUser.ROLE_HR).stream()
                .filter(id -> id != empId).sorted().findFirst();
        if (hr.isPresent()) {
            return hr;
        }
        return directory.deptOf(enterCd, empId, date)
                .flatMap(dept -> directory.dept(enterCd, dept, date))
                .map(ApproverResolver.DeptInfo::headEmpId)
                .filter(id -> id != null && id != empId);
    }

    static String deliveredText(EmploymentContract c) {
        return "[근로계약서 교부] 근로계약서(계약 시작일 " + c.getStartDate() + ")를 전자 문서로 보냈어요. "
                + "증명서 발급 > 내 근로계약서에서 내용을 열어 보고 '내용을 확인했습니다'를 눌러 주세요.";
    }

    static String remindText(int nth) {
        return "[근로계약서 확인 요청 " + nth + "차] 아직 확인하지 않은 근로계약서가 있어요. "
                + "증명서 발급 > 내 근로계약서에서 내용을 확인해 주세요.";
    }

    /** {@link com.glassehr.document.DocKind#LABOR_CONTRACT} 치환 값. 빈 값은 '-'. */
    Map<String, Object> fields(String enterCd, EmploymentContract c) {
        EmploymentContract.Terms t = c.terms();
        Map<String, Object> d = new HashMap<>();
        d.put("contract.type", codes.findByEnterCdAndGroupCodeAndCode(enterCd, CodeGroups.EMPLOYMENT_TYPE,
                t.contractTypeCode()).map(CommonCode::getCodeName).orElse(t.contractTypeCode()));
        d.put("contract.date", t.contractDate());
        d.put("contract.period", t.startDate() + " ~ " + (t.endDate() == null ? "(기간의 정함 없음)" : t.endDate()));
        d.put("contract.workPlace", text(t.workPlace()));
        d.put("contract.jobDuty", text(t.jobDuty()));
        d.put("contract.workHours", text(t.workHoursText()));
        d.put("contract.weeklyHours", hours(t.weeklyContractMinutes()));
        d.put("contract.workDays", text(t.workDaysText()));
        d.put("contract.holiday", text(t.holidayText()));
        d.put("contract.wage", wage(t.wageAmount(), t.wageUnitCode()));
        d.put("contract.wageComponents", text(t.wageComponents()));
        d.put("contract.wageCalcMethod", text(t.wageCalcMethod()));
        d.put("contract.wagePaymentMethod", text(t.wagePaymentMethod()));
        d.put("contract.leave", text(t.leaveText()));
        d.put("contract.otherTerms", t.otherTerms() == null || t.otherTerms().isBlank() ? null : t.otherTerms());
        return d;
    }

    private static String text(String s) {
        return s == null || s.isBlank() ? "-" : s;
    }

    static String hours(Integer minutes) {
        if (minutes == null) {
            return "-";
        }
        int h = minutes / 60;
        int m = minutes % 60;
        return m == 0 ? h + "시간" : h + "시간 " + m + "분";
    }

    static String wage(Long amount, String unit) {
        if (amount == null) {
            return "-";
        }
        String label = unit == null ? null : switch (unit) {
            case "HOURLY" -> "시급";
            case "DAILY" -> "일급";
            case "WEEKLY" -> "주급";
            case "MONTHLY" -> "월급";
            case "ANNUAL" -> "연봉";
            default -> unit;
        };
        String won = NumberFormat.getIntegerInstance(Locale.KOREA).format(amount) + "원";
        return label == null ? won : label + " " + won;
    }

    private DeliveryView view(String enterCd, Row r, Employee e, EmploymentContract c) {
        return new DeliveryView(r.deliveryId(), r.contractId(), r.empId(), e == null ? null : e.getEmpNo(),
                e == null ? null : e.getName(), c == null ? null : c.getContractDate(),
                c == null ? null : c.getStartDate(), c == null ? null : c.getEndDate(), r.issueId(), r.docSha256(),
                r.status(), r.deliveredAt(), r.deliveredBy(), r.remindCount(), r.lastNotifiedAt(), r.firstViewedAt(),
                r.confirmMethod(), r.confirmedAt(), r.confirmIp(), r.confirmDevice(),
                c == null ? null : c.getWrittenDeliveredDate());
    }

    private LocalDateTime now() {
        return LocalDateTime.now(clock).truncatedTo(ChronoUnit.MICROS);
    }
}
