package com.glassehr.payroll;

import com.glassehr.appointment.AppointmentService;
import com.glassehr.payroll.InsuranceLedgerStore.Member;
import com.glassehr.payroll.InsuranceLedgerStore.Premium;
import com.glassehr.payroll.PayEmpInfoStore.Insurance;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(readOnly = true)
public class InsuranceOverviewService {
    private final InsuranceLedgerStore ledger;
    private final PayEmpInfoStore info;
    private final InsuranceLeaveStore leaves;
    private final AppointmentService appointments;
    private final PayLedgerStore payroll;

    public InsuranceOverviewService(InsuranceLedgerStore ledger, PayEmpInfoStore info, InsuranceLeaveStore leaves,
            AppointmentService appointments, PayLedgerStore payroll) {
        this.ledger = ledger;
        this.info = info;
        this.leaves = leaves;
        this.appointments = appointments;
        this.payroll = payroll;
    }

    public record Row(Member member, Long deptId, String deptName, String insurance, String status,
            LocalDate eventDate, String leaveStatus) {}
    public record Detail(List<Insurance> qualifications, List<InsuranceLeaveStore.Row> leaves, List<Premium> premiums) {}
    private record Key(long empId, String insurance) {}

    public List<Row> overview(String company, LocalDate date) {
        var assignments = appointments.assignmentsOn(company, date);
        var departments = payroll.deptNames(company, date);
        Map<Key, Insurance> current = new HashMap<>();
        for (var q : info.insurances(company, null)) {
            if (q.covers(date) && !q.eventDate().isAfter(date)) {
                current.put(new Key(q.empId(), q.insurance()), q);
            }
        }
        Map<Key, String> handling = new HashMap<>();
        for (var l : leaves.list(company, null, false)) {
            if (!"CANCELLED".equals(l.status()) && l.overlaps(date, date)) {
                handling.merge(new Key(l.empId(), l.insurance()), l.status(),
                        (a, b) -> "ACTIVE".equals(a) ? a : b);
            }
        }
        List<Row> rows = new ArrayList<>();
        for (var m : ledger.members(company, date)) {
            var assignment = assignments.get(m.empId());
            Long dept = assignment == null ? null : assignment.deptId();
            for (String kind : InsuranceLedgerService.KINDS) {
                var key = new Key(m.empId(), kind);
                var q = current.get(key);
                rows.add(new Row(m, dept, dept == null ? null : departments.get(dept), kind,
                        q == null ? "MISSING" : q.status(), q == null ? null : q.eventDate(), handling.get(key)));
            }
        }
        return rows;
    }

    public Detail detail(String company, long empId) {
        if (info.employee(company, empId).isEmpty()) {
            throw PayrollInputException.notFound("사원을 찾을 수 없어요");
        }
        return new Detail(info.insurances(company, empId), leaves.list(company, empId, false),
                ledger.premiums(company, empId));
    }
}
