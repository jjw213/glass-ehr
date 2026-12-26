package com.glassehr.attendance;

import com.glassehr.attendance.AttendanceStatusService.DeptOption;
import com.glassehr.attendance.PunchLogMapper.PunchLogRow;
import com.glassehr.auth.AuthUser;
import com.glassehr.auth.Permission;
import com.glassehr.employee.Employee;
import com.glassehr.employee.EmployeeCsv;
import com.glassehr.employee.EmployeeRepository;
import com.glassehr.org.OrgDeptService;
import com.glassehr.org.OrgDtos.DeptNode;
import com.glassehr.tenant.EnterSettingKey;
import com.glassehr.tenant.EnterSettingService;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 타각 기록 조회(#394). 출퇴근 원시 기록 한 건이 한 행: 근무일·시각·출근/퇴근·출처·GPS 판정·거리·정확도·위치 조작 의심·
 * 점검(중복 출근 등)·정정 반영 여부. 좌표 원문(위도·경도)은 응답·CSV에 넣지 않는다(다음 이슈에서 별도 권한).
 *
 * <p>볼 수 있는 범위는 근태 현황({@link AttendanceStatusService})과 같은 기준: 전체 조회 권한({@code EMP_READ_ALL})은 법인 전체,
 * 부서장({@code EMP_READ_DEPT})은 맡은 부서·하위부서({@link AuthUser#managedDeptIds()})의 현재 소속 사원과 본인, 그 밖은 본인만.
 * 범위 밖 부서·사원을 고르면 403. 법인은 항상 로그인한 법인({@link AuthUser#enterCd()})으로 거른다.
 * 다른 사람 기록의 조회·내려받기 로그는 컨트롤러가 {@link Page#viewedEmpIds()}·{@link Export#empIds()}로 남긴다.
 */
@Service
public class PunchLogService {

    /** 한 쪽 행 수(이슈 #394: 50건). */
    public static final int PAGE_SIZE = 50;
    /** 출처 묶음: 휴대폰 = 휴대폰 브라우저·앱. */
    public static final List<String> MOBILE_SOURCES = List.of(AttendancePunch.Source.MOBILE_WEB.name(),
            AttendancePunch.Source.IOS.name(), AttendancePunch.Source.ANDROID.name());
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final PunchLogMapper mapper;
    private final EmployeeRepository employees;
    private final OrgDeptService org;
    private final EnterSettingService settings;
    private final MobileGpsStore gpsStore;

    public PunchLogService(PunchLogMapper mapper, EmployeeRepository employees, OrgDeptService org,
            EnterSettingService settings, MobileGpsStore gpsStore) {
        this.mapper = mapper;
        this.employees = employees;
        this.org = org;
        this.settings = settings;
        this.gpsStore = gpsStore;
    }

    /** 찾기 조건. source: WEB / MOBILE / IMPORT, check: DUPLICATE_IN / OUT_WITHOUT_IN / ANY(점검 있는 것 전부). */
    public record Query(LocalDate from, LocalDate to, Long deptId, Long empId, String source, List<String> geo,
            String check) {
    }

    /** 응답 한 행. 좌표 원문 칸은 없다. */
    public record PunchView(long punchId, long empId, String empNo, String empName, String deptName,
            LocalDate workDate, LocalDateTime punchedAt, String type, String source, String geoStatus,
            Integer distanceM, Integer accuracyM, boolean mocked, String check, boolean corrected) {
    }

    /**
     * 한 쪽. scope: ALL(법인 전체) / DEPT(맡은 부서) / SELF(본인). depts: 부서 고르기 목록(본인만이면 빈 목록).
     * viewedEmpIds: 이 쪽에 보인 다른 사람(조회 로그 대상, 본인 제외).
     */
    public record Page(List<PunchView> rows, int total, int page, int pageSize, String scope, List<DeptOption> depts,
            @com.fasterxml.jackson.annotation.JsonIgnore List<Long> viewedEmpIds) {
    }

    public record Export(String fileName, String csv, List<Long> empIds) {
    }

    @Transactional(readOnly = true)
    public Page search(AuthUser user, Query q, int page) {
        Resolved r = resolve(user, q);
        int p = Math.max(0, page);
        int total = r.empty ? 0 : mapper.count(user.enterCd(), r.deptIds, r.orEmpId, r.onlyEmpId, q.empId(), q.from(),
                q.to(), r.sources, r.geos, r.check);
        List<PunchView> rows = r.empty || total == 0 ? List.of()
                : view(r, mapper.search(user.enterCd(), r.deptIds, r.orEmpId, r.onlyEmpId, q.empId(), q.from(), q.to(),
                        r.sources, r.geos, r.check, p * PAGE_SIZE, PAGE_SIZE));
        return new Page(rows, total, p, PAGE_SIZE, r.scope, r.options, others(user, rows));
    }

    /** 조건에 맞는 전체를 CSV(UTF-8 BOM)로. 좌표 원문 열은 없다. */
    @Transactional(readOnly = true)
    public Export export(AuthUser user, Query q) {
        Resolved r = resolve(user, q);
        List<PunchView> rows = r.empty ? List.of()
                : view(r, mapper.search(user.enterCd(), r.deptIds, r.orEmpId, r.onlyEmpId, q.empId(), q.from(), q.to(),
                        r.sources, r.geos, r.check, null, null));
        StringBuilder sb = new StringBuilder("﻿");
        sb.append("근무일,시각,사번,성명,부서,구분,출처,GPS 판정,거리(m),정확도(m),위치 조작 의심,점검,정정 반영\r\n");
        for (PunchView v : rows) {
            sb.append(v.workDate()).append(',')
                    .append(v.punchedAt().format(TIME)).append(',')
                    .append(EmployeeCsv.cell(v.empNo())).append(',')
                    .append(EmployeeCsv.cell(v.empName())).append(',')
                    .append(EmployeeCsv.cell(v.deptName())).append(',')
                    .append("IN".equals(v.type()) ? "출근" : "퇴근").append(',')
                    .append(sourceLabel(v.source())).append(',')
                    .append(geoLabel(v.geoStatus())).append(',')
                    .append(v.distanceM() == null ? "" : v.distanceM()).append(',')
                    .append(v.accuracyM() == null ? "" : v.accuracyM()).append(',')
                    .append(v.mocked() ? "Y" : "").append(',')
                    .append(checkLabel(v.check())).append(',')
                    .append(v.corrected() ? "Y" : "")
                    .append("\r\n");
        }
        String file = "punches-" + q.from() + "-" + q.to() + ".csv";
        return new Export(file, sb.toString(), others(user, rows));
    }

    /**
     * 좌표 열람 결과 한 건(#395). status: AVAILABLE(좌표 있음) / PURGED(보관 기간이 지나 지워짐) / NONE(처음부터 좌표가 없는
     * 타각 — 웹·가져오기·측정 실패). distanceM 은 타각 때 판정한 사업장 기준점까지 거리.
     * logEmpId: 조회 기록을 남길 대상 사원(본인 열람이면 null — 기록하지 않는다).
     * mapEnabled: 법인 설정 {@link EnterSettingKey#ATTENDANCE_PUNCH_MAP}이 켜져 있고 좌표가 있을 때만 true(#448) — 화면은
     * 이때만 외부 지도 타일·지도 앱 링크를 쓴다. site: 그 근무일에 판정에 쓴 사업장 기준점·반경(지도가 켜졌고 있을 때만).
     */
    public record LocationView(long punchId, long empId, String status, java.math.BigDecimal latitude,
            java.math.BigDecimal longitude, Integer accuracyM, LocalDateTime measuredAt, Integer distanceM,
            boolean mapEnabled, SiteCircle site,
            @com.fasterxml.jackson.annotation.JsonIgnore Long logEmpId,
            @com.fasterxml.jackson.annotation.JsonIgnore String reason) {
    }

    /** 사업장 기준점과 허용 반경(m). */
    public record SiteCircle(double latitude, double longitude, int radiusM) {
    }

    /**
     * 타각 한 건의 좌표 원문 열람(#395). 본인 타각은 권한·사유 없이 본다(조회 기록 없음). 다른 사람 타각은
     * {@code PUNCH_LOCATION_VIEW}가 있어야 하고(없으면 403), 범위는 목록과 같다 — 전체 조회 권한은 법인 전체, 부서장은 맡은
     * 부서·하위부서의 현재 소속 사원만(밖이면 403). 사유는 앞뒤 공백을 뺀 2~200자 필수(아니면 400).
     * 다른 법인 타각은 찾지 않는다(404). 한 번에 한 건만 연다.
     */
    @Transactional(readOnly = true)
    public LocationView location(AuthUser user, long punchId, String reason) {
        PunchLogMapper.PunchLocationRow row = mapper.findLocation(user.enterCd(), punchId);
        boolean mayViewOthers = user.has(Permission.PUNCH_LOCATION_VIEW);
        if (row == null) {
            if (!mayViewOthers) {
                throw forbidden("타각 좌표를 볼 권한이 없어요");
            }
            throw new AttendanceException(HttpStatus.NOT_FOUND, "타각 기록을 찾을 수 없어요", List.of());
        }
        boolean self = user.empId() != null && user.empId().equals(row.empId());
        String why = null;
        if (!self) {
            if (!mayViewOthers) {
                throw forbidden("타각 좌표를 볼 권한이 없어요");
            }
            boolean all = user.has(Permission.EMP_READ_ALL);
            boolean inDept = user.has(Permission.EMP_READ_DEPT) && row.deptId() != null
                    && user.managedDeptIds().contains(row.deptId());
            if (!all && !inDept) {
                throw forbidden("이 사원의 타각 좌표를 볼 권한이 없어요");
            }
            why = reason == null ? "" : reason.strip();
            // 이슈 #395: 사유 필수 2~200자(회사 운영 규칙, 법정 수치 아님)
            if (why.length() < 2 || why.length() > 200) {
                throw bad("열람 사유를 2~200자로 적어 주세요");
            }
        }
        String status = row.latitude() != null ? "AVAILABLE"
                // 단말 정확도가 있으면 측정해 좌표를 받은 타각 — 좌표 행이 없으면 보관 기간 배치가 지운 것
                : row.accuracyM() != null ? "PURGED" : "NONE";
        // #448: 지도는 좌표가 있을 때만. 끈 법인은 지금과 같이 숫자·복사만(사업장 좌표도 보내지 않는다).
        // 대상 사원의 마지막 동의가 v2(지도 제공자 전달 문장 포함) AGREE 일 때만 지도를 켠다 — v1 에만 동의했거나 철회한 사원의
        // 보관 좌표는 지도를 켠 뒤에도 외부 지도 제공자에게 보내지 않는다(사람 답변 2026-12-25: 지도를 켜면 다시 동의).
        boolean map = "AVAILABLE".equals(status)
                && settings.valueToday(user.enterCd(), EnterSettingKey.ATTENDANCE_PUNCH_MAP) == 1
                && gpsStore.latestConsent(user.enterCd(), row.empId())
                        .map(c -> "AGREE".equals(c.action()) && MobileGpsService.CONSENT_VERSION_MAP.equals(c.version()))
                        .orElse(false);
        SiteCircle site = null;
        if (map && row.siteCode() != null && row.workDate() != null) {
            site = gpsStore.geofenceOn(user.enterCd(), row.siteCode(), row.workDate())
                    .map(g -> new SiteCircle(g.latitude(), g.longitude(), g.radiusM())).orElse(null);
        }
        return new LocationView(row.punchId(), row.empId(), status, row.latitude(), row.longitude(), row.accuracyM(),
                row.measuredAt(), row.distanceM(), map, site, self ? null : row.empId(), why);
    }

    // ---------------------------------------------------------------- 내부

    private record Resolved(String scope, List<DeptOption> options, Map<Long, String> deptNames, Set<Long> deptIds,
            Long orEmpId, Long onlyEmpId, List<String> sources, List<String> geos, String check, boolean empty) {
    }

    private Resolved resolve(AuthUser user, Query q) {
        if (q.from() == null || q.to() == null || q.to().isBefore(q.from())) {
            throw bad("기간을 확인해 주세요");
        }
        // 이슈 #394: 한 번에 최대 1개월
        if (q.to().isAfter(q.from().plusMonths(1).minusDays(1))) {
            throw bad("기간은 최대 1개월까지 찾을 수 있어요");
        }
        List<String> sources = sources(q.source());
        List<String> geos = geos(q.geo());
        String check = check(q.check());

        Map<Long, String> names = new LinkedHashMap<>();
        Map<Long, List<Long>> subtree = new LinkedHashMap<>();
        collect(org.tree(user.enterCd(), LocalDate.now(WorkHoursService.SEOUL)).roots(), names, subtree);
        boolean all = user.has(Permission.EMP_READ_ALL);
        boolean dept = !all && user.has(Permission.EMP_READ_DEPT) && !user.managedDeptIds().isEmpty();
        Long self = user.empId();

        if (!all && !dept) {
            if (self == null) {
                throw forbidden("사원과 연결된 계정만 볼 수 있어요");
            }
            if (q.deptId() != null || (q.empId() != null && !q.empId().equals(self))) {
                throw forbidden("본인 타각 기록만 볼 수 있어요");
            }
            return new Resolved("SELF", List.of(), names, null, null, self, sources, geos, check, false);
        }

        List<DeptOption> options = new ArrayList<>();
        for (Map.Entry<Long, String> en : names.entrySet()) {
            if (all || user.managedDeptIds().contains(en.getKey())) {
                options.add(new DeptOption(en.getKey(), en.getValue()));
            }
        }
        if (q.empId() != null && !Objects.equals(q.empId(), self)) {
            Employee target = employees.findByEnterCdAndEmpId(user.enterCd(), q.empId()).orElse(null);
            boolean visible = target != null
                    && (all || (target.getCurrentDeptId() != null
                            && user.managedDeptIds().contains(target.getCurrentDeptId())));
            if (!visible) {
                throw forbidden("이 사원의 타각 기록을 볼 권한이 없어요");
            }
        }
        Set<Long> deptIds = null;
        Long orEmpId = null;
        if (q.deptId() != null) {
            if (!names.containsKey(q.deptId()) || (!all && !user.managedDeptIds().contains(q.deptId()))) {
                throw forbidden("이 부서의 타각 기록을 볼 권한이 없어요");
            }
            deptIds = new LinkedHashSet<>(subtree.get(q.deptId()));
        } else if (!all) {
            deptIds = new LinkedHashSet<>(user.managedDeptIds());
            orEmpId = self;
        }
        return new Resolved(all ? "ALL" : "DEPT", options, names, deptIds, orEmpId, null, sources, geos, check,
                deptIds != null && deptIds.isEmpty() && orEmpId == null);
    }

    /** 부서 이름과, 부서마다 자기와 모든 하위부서 id. */
    private static List<Long> collect(List<DeptNode> nodes, Map<Long, String> names, Map<Long, List<Long>> subtree) {
        List<Long> here = new ArrayList<>();
        for (DeptNode n : nodes) {
            names.put(n.deptId(), n.name());
            List<Long> mine = new ArrayList<>();
            mine.add(n.deptId());
            mine.addAll(collect(n.children(), names, subtree));
            subtree.put(n.deptId(), mine);
            here.addAll(mine);
        }
        return here;
    }

    private static List<PunchView> view(Resolved r, List<PunchLogRow> rows) {
        return rows.stream().map(x -> new PunchView(x.punchId(), x.empId(), x.empNo(), x.empName(),
                x.deptId() == null ? null : r.deptNames.get(x.deptId()), x.workDate(), x.punchedAt(), x.type(),
                x.source(), x.geoStatus(), x.distanceM(), x.accuracyM(), "Y".equals(x.mockedYn()), x.check(),
                "Y".equals(x.correctedYn()))).toList();
    }

    private static List<Long> others(AuthUser user, List<PunchView> rows) {
        return rows.stream().map(PunchView::empId).filter(id -> !Objects.equals(id, user.empId())).distinct()
                .toList();
    }

    private static List<String> sources(String source) {
        if (source == null || source.isBlank()) {
            return List.of();
        }
        return switch (source) {
            case "WEB" -> List.of(AttendancePunch.Source.WEB.name());
            case "MOBILE" -> MOBILE_SOURCES;
            case "IMPORT" -> List.of(AttendancePunch.Source.IMPORT.name());
            default -> throw bad("출처는 WEB·MOBILE·IMPORT 중 하나예요");
        };
    }

    private static List<String> geos(List<String> geo) {
        if (geo == null) {
            return List.of();
        }
        Set<String> valid = new LinkedHashSet<>();
        Arrays.stream(AttendancePunch.GeoStatus.values()).forEach(g -> valid.add(g.name()));
        List<String> out = geo.stream().filter(g -> g != null && !g.isBlank()).distinct().toList();
        if (!valid.containsAll(out)) {
            throw bad("GPS 판정 값을 확인해 주세요");
        }
        return out;
    }

    private static String check(String check) {
        if (check == null || check.isBlank()) {
            return null;
        }
        if ("ANY".equals(check)) {
            return check;
        }
        try {
            return AttendancePunch.Check.valueOf(check).name();
        } catch (IllegalArgumentException e) {
            throw bad("점검 값을 확인해 주세요");
        }
    }

    static String sourceLabel(String s) {
        if (s == null) {
            return "";
        }
        return switch (s) {
            case "WEB" -> "웹";
            case "MOBILE_WEB" -> "휴대폰";
            case "IOS", "ANDROID" -> "휴대폰 앱";
            case "IMPORT" -> "외부 가져오기";
            default -> s;
        };
    }

    static String geoLabel(String g) {
        if (g == null) {
            return "";
        }
        return switch (g) {
            case "INSIDE" -> "반경 안";
            case "OUTSIDE" -> "반경 밖";
            case "UNCERTAIN" -> "정확도 미달";
            case "NO_CONSENT" -> "동의 없음";
            case "UNAVAILABLE" -> "위치 못 받음";
            case "NO_SITE" -> "사업장 좌표 없음";
            default -> g;
        };
    }

    static String checkLabel(String c) {
        if (c == null) {
            return "";
        }
        return switch (c) {
            case "DUPLICATE_IN" -> "중복 출근";
            case "OUT_WITHOUT_IN" -> "출근 없는 퇴근";
            default -> c;
        };
    }

    private static AttendanceException bad(String message) {
        return new AttendanceException(HttpStatus.BAD_REQUEST, message, List.of());
    }

    private static AttendanceException forbidden(String message) {
        return new AttendanceException(HttpStatus.FORBIDDEN, message, List.of());
    }
}
