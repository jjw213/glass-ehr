package com.glassehr.attendance;

import com.glassehr.code.AttendanceTypeDetail;
import com.glassehr.code.AttendanceTypeDetailRepository;
import com.glassehr.code.CodeGroups;
import com.glassehr.code.CommonCode;
import com.glassehr.code.CommonCodeRepository;
import com.glassehr.code.WorkRecognition;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * 승인된 근태 구분 신청(#374)을 날짜별로 펼친다. 근무 집계({@link WorkHoursService})와 근태 현황
 * ({@link AttendanceStatusService})이 같이 쓴다. 근무 인정 방식·출퇴근 기록 면제·표시 이름은 코드 속성(V116)의 현재 값이다.
 */
@Component
public class ApprovedWorkTypes {

    /** Oracle IN 목록 한도(1000)보다 작게 나눠 조회한다. */
    private static final int IN_CHUNK = 500;
    private static final List<AttendanceTypeRequest.Status> APPROVED = List.of(AttendanceTypeRequest.Status.APPROVED);

    /**
     * 하루 몫. recognition 이 null 이면 코드 속성이 없어(코드 삭제 등) 집계에 반영하지 않고 이름만 보인다.
     * startMin·endMin 은 시간 단위만, half 는 반일만.
     */
    public record Day(long requestId, String code, String name, WorkRecognition recognition,
            WorkRecognition.Unit unit, AttendanceTypeRequest.HalfPart half, Integer startMin, Integer endMin,
            boolean recordExempt) {
    }

    private final AttendanceTypeRequestRepository requests;
    private final AttendanceTypeDetailRepository details;
    private final CommonCodeRepository codes;

    public ApprovedWorkTypes(AttendanceTypeRequestRepository requests, AttendanceTypeDetailRepository details,
            CommonCodeRepository codes) {
        this.requests = requests;
        this.details = details;
        this.codes = codes;
    }

    /** 한 사원의 [from, to] 날짜별 승인 근태 구분. */
    @Transactional(readOnly = true)
    public Map<LocalDate, List<Day>> of(String enterCd, long empId, LocalDate from, LocalDate to) {
        List<AttendanceTypeRequest> rows = requests.findOverlapping(enterCd, empId, from, to, APPROVED);
        if (rows.isEmpty()) {
            return Map.of();
        }
        return expand(enterCd, rows, from, to).getOrDefault(empId, Map.of());
    }

    /** 여러 사원의 [from, to] 사원별·날짜별 승인 근태 구분. */
    @Transactional(readOnly = true)
    public Map<Long, Map<LocalDate, List<Day>>> ofEmps(String enterCd, Collection<Long> empIds, LocalDate from,
            LocalDate to) {
        List<Long> ids = new ArrayList<>(empIds);
        List<AttendanceTypeRequest> rows = new ArrayList<>();
        for (int i = 0; i < ids.size(); i += IN_CHUNK) {
            rows.addAll(requests.findOverlappingForEmps(enterCd, ids.subList(i, Math.min(ids.size(), i + IN_CHUNK)),
                    from, to, APPROVED));
        }
        return rows.isEmpty() ? Map.of() : expand(enterCd, rows, from, to);
    }

    private Map<Long, Map<LocalDate, List<Day>>> expand(String enterCd, List<AttendanceTypeRequest> rows,
            LocalDate from, LocalDate to) {
        Map<String, AttendanceTypeDetail> detailByCode = new HashMap<>();
        for (AttendanceTypeDetail d : details.findByEnterCd(enterCd)) {
            detailByCode.put(d.getCode(), d);
        }
        Map<String, String> nameByCode = new HashMap<>();
        for (CommonCode c : codes.findByEnterCdAndGroupCodeOrderBySortOrderAscCodeAsc(enterCd,
                CodeGroups.ATTENDANCE_TYPE)) {
            nameByCode.put(c.getCode(), c.getCodeName());
        }
        Map<Long, Map<LocalDate, List<Day>>> out = new HashMap<>();
        for (AttendanceTypeRequest r : rows) {
            AttendanceTypeDetail detail = detailByCode.get(r.getCode());
            String name = detail != null && detail.getDisplayName() != null && !detail.getDisplayName().isBlank()
                    ? detail.getDisplayName() : nameByCode.getOrDefault(r.getCode(), r.getCode());
            Day day = new Day(r.getRequestId(), r.getCode(), name,
                    detail == null ? null : detail.getWorkRecognition(), r.getUnit(), r.getHalfPart(),
                    r.getStartMin(), r.getEndMin(), detail != null && detail.isRecordExempt());
            LocalDate s = r.getFromDate().isBefore(from) ? from : r.getFromDate();
            LocalDate e = r.getToDate().isAfter(to) ? to : r.getToDate();
            Map<LocalDate, List<Day>> byDate = out.computeIfAbsent(r.getEmpId(), k -> new HashMap<>());
            for (LocalDate d = s; !d.isAfter(e); d = d.plusDays(1)) {
                byDate.computeIfAbsent(d, k -> new ArrayList<>()).add(day);
            }
        }
        return out;
    }
}
