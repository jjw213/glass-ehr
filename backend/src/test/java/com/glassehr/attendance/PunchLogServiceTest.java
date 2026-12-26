package com.glassehr.attendance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.glassehr.attendance.PunchLogMapper.PunchLogRow;
import com.glassehr.auth.AuthUser;
import com.glassehr.auth.Permission;
import com.glassehr.employee.Employee;
import com.glassehr.employee.EmployeeRepository;
import com.glassehr.org.OrgDeptService;
import com.glassehr.org.OrgDtos.DeptNode;
import com.glassehr.org.OrgDtos.OrgTree;
import com.glassehr.tenant.EnterSettingKey;
import com.glassehr.tenant.EnterSettingService;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

/** 타각 기록 조회(#394) 범위·필터·CSV. 사원·부서·시각은 모두 가짜 값(2099년). */
class PunchLogServiceTest {

    private static final String ENTER = "T1";
    private static final LocalDate MON = LocalDate.of(2099, 3, 2);
    private static final LocalDate SUN = LocalDate.of(2099, 3, 8);
    private static final long DEPT = 10L;
    private static final long SUB = 11L;
    private static final long OTHER = 20L;

    private final PunchLogMapper mapper = mock(PunchLogMapper.class);
    private final EmployeeRepository employees = mock(EmployeeRepository.class);
    private final OrgDeptService org = mock(OrgDeptService.class);
    private final EnterSettingService settings = mock(EnterSettingService.class);
    private final MobileGpsStore gpsStore = mock(MobileGpsStore.class);
    private PunchLogService service;

    @BeforeEach
    void setUp() {
        service = new PunchLogService(mapper, employees, org, settings, gpsStore);
        DeptNode sub = new DeptNode(SUB, "D11", "가짜1팀", DEPT, null, 1, MON, null, List.of());
        DeptNode dept = new DeptNode(DEPT, "D10", "가짜본부", null, 1L, 1, MON, null, List.of(sub));
        DeptNode other = new DeptNode(OTHER, "D20", "가짜다른부", null, null, 2, MON, null, List.of());
        when(org.tree(eq(ENTER), any())).thenReturn(new OrgTree(MON, List.of(dept, other)));
    }

    /** 하루 여러 번·웹/휴대폰 섞임·반경 밖·정확도 미달·위치 조작 의심·중복 출근·정정 반영이 섞인 가짜 기록. */
    private static List<PunchLogRow> mixed() {
        return List.of(
                row(1, 2L, "E002", SUB, MON.atTime(18, 5), "OUT", "MOBILE_WEB", "OUTSIDE", 850, 20, "N", null, "Y"),
                row(2, 2L, "E002", SUB, MON.atTime(9, 1), "IN", "MOBILE_WEB", "UNCERTAIN", 120, 300, "Y", null, "Y"),
                row(3, 2L, "E002", SUB, MON.atTime(8, 55), "IN", "WEB", null, null, null, "N", "DUPLICATE_IN", "Y"),
                row(4, 1L, "E001", DEPT, MON.atTime(8, 50), "IN", "MOBILE_WEB", "INSIDE", 15, 10, "N", null, "N"));
    }

    private static PunchLogRow row(long id, long emp, String no, long dept, LocalDateTime at, String type,
            String source, String geo, Integer dist, Integer acc, String mocked, String check, String corrected) {
        return new PunchLogRow(id, emp, no, "가짜" + no, dept, at.toLocalDate(), at, type, source, geo, dist, acc,
                mocked, check, corrected);
    }

    @Test
    void 전체_조회_권한은_법인_전체를_보고_다른_사람만_조회_기록_대상() {
        AuthUser hr = user(1L, Set.of(Permission.EMP_READ_ALL), Set.of());
        when(mapper.count(eq(ENTER), isNull(), isNull(), isNull(), isNull(), eq(MON), eq(SUN), any(), any(), isNull()))
                .thenReturn(4);
        when(mapper.search(eq(ENTER), isNull(), isNull(), isNull(), isNull(), eq(MON), eq(SUN), any(), any(),
                isNull(), eq(0), eq(50))).thenReturn(mixed());

        PunchLogService.Page p = service.search(hr, query(null, null, null, null), 0);

        assertThat(p.scope()).isEqualTo("ALL");
        assertThat(p.total()).isEqualTo(4);
        assertThat(p.rows()).extracting(PunchLogService.PunchView::punchId).containsExactly(1L, 2L, 3L, 4L);
        PunchLogService.PunchView uncertain = p.rows().get(1);
        assertThat(uncertain.mocked()).isTrue();
        assertThat(uncertain.corrected()).isTrue();
        assertThat(uncertain.deptName()).isEqualTo("가짜1팀");
        assertThat(p.rows().get(2).check()).isEqualTo("DUPLICATE_IN");
        assertThat(p.depts()).hasSize(3);
        // 본인(1)은 조회 기록 대상이 아니다
        assertThat(p.viewedEmpIds()).containsExactly(2L);
    }

    @Test
    void 필터는_휴대폰_출처를_묶고_GPS_판정_점검을_그대로_넘긴다() {
        AuthUser hr = user(1L, Set.of(Permission.EMP_READ_ALL), Set.of());
        when(mapper.count(any(), any(), any(), any(), any(), any(), any(), any(), any(), any())).thenReturn(1);
        service.search(hr, query("MOBILE", List.of("OUTSIDE", "UNCERTAIN"), "ANY", null), 2);
        verify(mapper).search(eq(ENTER), isNull(), isNull(), isNull(), isNull(), eq(MON), eq(SUN),
                eq(List.of("MOBILE_WEB", "IOS", "ANDROID")), eq(List.of("OUTSIDE", "UNCERTAIN")), eq("ANY"),
                eq(100), eq(50));
        assertThatThrownBy(() -> service.search(hr, query("FAX", null, null, null), 0))
                .isInstanceOfSatisfying(AttendanceException.class,
                        e -> assertThat(e.status()).isEqualTo(HttpStatus.BAD_REQUEST));
        assertThatThrownBy(() -> service.search(hr, query(null, List.of("NEAR"), null, null), 0))
                .isInstanceOf(AttendanceException.class);
    }

    @Test
    void 기간은_최대_1개월() {
        AuthUser hr = user(1L, Set.of(Permission.EMP_READ_ALL), Set.of());
        LocalDate from = LocalDate.of(2099, 3, 1);
        service.search(hr, new PunchLogService.Query(from, LocalDate.of(2099, 3, 31), null, null, null, null, null), 0);
        assertThatThrownBy(() -> service.search(hr,
                new PunchLogService.Query(from, LocalDate.of(2099, 4, 1), null, null, null, null, null), 0))
                .isInstanceOf(AttendanceException.class).hasMessageContaining("1개월");
        assertThatThrownBy(() -> service.search(hr,
                new PunchLogService.Query(SUN, MON, null, null, null, null, null), 0))
                .isInstanceOf(AttendanceException.class);
    }

    @Test
    void 부서장은_맡은_부서와_하위부서_그리고_본인만_보고_밖은_거부() {
        // 부서장(사원 1)은 본부(10)·1팀(11)을 맡는다(하위부서 포함은 로그인 때 계산된 managedDeptIds)
        AuthUser head = user(1L, Set.of(Permission.EMP_READ_DEPT), Set.of(DEPT, SUB));
        when(mapper.count(any(), any(), any(), any(), any(), any(), any(), any(), any(), any())).thenReturn(0);

        PunchLogService.Page p = service.search(head, query(null, null, null, null), 0);
        assertThat(p.scope()).isEqualTo("DEPT");
        assertThat(p.depts()).extracting(AttendanceStatusService.DeptOption::deptId).containsExactly(DEPT, SUB);
        verify(mapper).count(eq(ENTER), eq(Set.of(DEPT, SUB)), eq(1L), isNull(), isNull(), eq(MON), eq(SUN), any(),
                any(), isNull());

        // 본부를 고르면 본부와 하위 1팀
        service.search(head, query(null, null, null, DEPT), 0);
        verify(mapper).count(eq(ENTER), eq(Set.of(DEPT, SUB)), isNull(), isNull(), isNull(), eq(MON), eq(SUN), any(),
                any(), isNull());

        // 맡은 부서 밖 부서·사원은 403
        assertThatThrownBy(() -> service.search(head, query(null, null, null, OTHER), 0))
                .isInstanceOfSatisfying(AttendanceException.class,
                        e -> assertThat(e.status()).isEqualTo(HttpStatus.FORBIDDEN));
        Employee outsider = employee(OTHER);
        when(employees.findByEnterCdAndEmpId(ENTER, 9L)).thenReturn(Optional.of(outsider));
        assertThatThrownBy(() -> service.search(head,
                new PunchLogService.Query(MON, SUN, null, 9L, null, null, null), 0))
                .isInstanceOf(AttendanceException.class);
        assertThatThrownBy(() -> service.export(head,
                new PunchLogService.Query(MON, SUN, null, 9L, null, null, null)))
                .isInstanceOf(AttendanceException.class);
        // 다른 법인 사원은 이 법인에서 찾지 못하므로 403(존재 여부를 드러내지 않음)
        when(employees.findByEnterCdAndEmpId(ENTER, 99L)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.search(head,
                new PunchLogService.Query(MON, SUN, null, 99L, null, null, null), 0))
                .isInstanceOf(AttendanceException.class);

        // 맡은 부서 사원은 고를 수 있다
        Employee member = employee(SUB);
        when(employees.findByEnterCdAndEmpId(ENTER, 2L)).thenReturn(Optional.of(member));
        service.search(head, new PunchLogService.Query(MON, SUN, null, 2L, null, null, null), 0);
        verify(mapper).count(eq(ENTER), eq(Set.of(DEPT, SUB)), eq(1L), isNull(), eq(2L), eq(MON), eq(SUN), any(),
                any(), isNull());
    }

    @Test
    void 일반_사원은_본인_것만_보고_조회_기록이_없다() {
        AuthUser emp = user(2L, Set.of(), Set.of());
        when(mapper.count(any(), any(), any(), any(), any(), any(), any(), any(), any(), any())).thenReturn(2);
        when(mapper.search(eq(ENTER), isNull(), isNull(), eq(2L), isNull(), eq(MON), eq(MON), any(), any(), isNull(),
                anyInt(), anyInt())).thenReturn(mixed().subList(1, 3));

        PunchLogService.Page p = service.search(emp, new PunchLogService.Query(MON, MON, null, null, null, null, null),
                0);
        assertThat(p.scope()).isEqualTo("SELF");
        assertThat(p.depts()).isEmpty();
        assertThat(p.rows()).hasSize(2);
        assertThat(p.viewedEmpIds()).isEmpty();
        // 본인 사원 번호를 직접 넣어도 된다
        service.search(emp, new PunchLogService.Query(MON, MON, null, 2L, null, null, null), 0);

        assertThatThrownBy(() -> service.search(emp,
                new PunchLogService.Query(MON, SUN, null, 1L, null, null, null), 0))
                .isInstanceOfSatisfying(AttendanceException.class,
                        e -> assertThat(e.status()).isEqualTo(HttpStatus.FORBIDDEN));
        assertThatThrownBy(() -> service.search(emp, query(null, null, null, DEPT), 0))
                .isInstanceOf(AttendanceException.class);
        // 사원과 연결되지 않은 계정은 볼 것이 없다
        assertThatThrownBy(() -> service.search(user(null, Set.of(), Set.of()), query(null, null, null, null), 0))
                .isInstanceOf(AttendanceException.class);
        verify(employees, never()).findByEnterCdAndEmpId(anyString(), any());
    }

    @Test
    void CSV는_조건에_맞는_전체를_한글_문구로_담고_좌표_원문이_없다() {
        AuthUser hr = user(1L, Set.of(Permission.EMP_READ_ALL), Set.of());
        when(mapper.search(eq(ENTER), isNull(), isNull(), isNull(), isNull(), eq(MON), eq(SUN), any(),
                eq(List.of("OUTSIDE", "UNCERTAIN")), isNull(), isNull(), isNull())).thenReturn(mixed().subList(0, 2));

        PunchLogService.Export x = service.export(hr, query(null, List.of("OUTSIDE", "UNCERTAIN"), null, null));

        assertThat(x.fileName()).isEqualTo("punches-2099-03-02-2099-03-08.csv");
        assertThat(x.empIds()).containsExactly(2L);
        String[] lines = x.csv().split("\r\n");
        assertThat(lines).hasSize(3);
        assertThat(lines[0]).startsWith("﻿근무일,시각,사번").contains("GPS 판정", "거리(m)", "정확도(m)");
        assertThat(lines[1]).isEqualTo("2099-03-02,2099-03-02 18:05:00,E002,가짜E002,가짜1팀,퇴근,휴대폰,반경 밖,850,20,,,Y");
        assertThat(lines[2]).isEqualTo("2099-03-02,2099-03-02 09:01:00,E002,가짜E002,가짜1팀,출근,휴대폰,정확도 미달,120,300,Y,,Y");
        assertThat(x.csv()).doesNotContain("위도", "경도", "latitude", "longitude");
    }

    @Test
    void 판정_문구는_이슈의_여섯_가지와_같다() {
        assertThat(List.of("INSIDE", "OUTSIDE", "UNCERTAIN", "NO_CONSENT", "UNAVAILABLE", "NO_SITE").stream()
                .map(PunchLogService::geoLabel).toList())
                .containsExactly("반경 안", "반경 밖", "정확도 미달", "동의 없음", "위치 못 받음", "사업장 좌표 없음");
        assertThat(PunchLogService.checkLabel("OUT_WITHOUT_IN")).isEqualTo("출근 없는 퇴근");
    }

    private static PunchLogService.Query query(String source, List<String> geo, String check, Long deptId) {
        return new PunchLogService.Query(MON, SUN, deptId, null, source, geo, check);
    }

    private static Employee employee(long deptId) {
        Employee e = mock(Employee.class);
        when(e.getCurrentDeptId()).thenReturn(deptId);
        return e;
    }

    // ---------------------------------------------------------------- 좌표 열람(#395)

    private static PunchLogMapper.PunchLocationRow loc(long punchId, long emp, long dept, boolean kept) {
        return new PunchLogMapper.PunchLocationRow(punchId, emp, dept, "MOBILE_WEB", 850, 20,
                MON.atTime(9, 0, 30), kept ? new java.math.BigDecimal("1.234567") : null,
                kept ? new java.math.BigDecimal("2.345678") : null, "S01", MON);
    }

    private static HttpStatus statusOf(Throwable e) {
        return ((AttendanceException) e).status();
    }

    @Test
    void 좌표_열람_권한이_없으면_다른_사람_좌표는_403() {
        when(mapper.findLocation(ENTER, 7L)).thenReturn(loc(7, 2L, SUB, true));
        AuthUser hr = user(1L, Set.of(Permission.EMP_READ_ALL), Set.of());
        assertThatThrownBy(() -> service.location(hr, 7L, "이의 신청 확인"))
                .satisfies(e -> assertThat(statusOf(e)).isEqualTo(HttpStatus.FORBIDDEN));
        // 없는 타각도 권한이 없으면 403(있는지 알려 주지 않는다)
        assertThatThrownBy(() -> service.location(hr, 99L, "이의 신청 확인"))
                .satisfies(e -> assertThat(statusOf(e)).isEqualTo(HttpStatus.FORBIDDEN));
    }

    @Test
    void 사유가_없거나_2자_미만_200자_초과면_열리지_않는다() {
        when(mapper.findLocation(ENTER, 7L)).thenReturn(loc(7, 2L, SUB, true));
        AuthUser hr = user(1L, Set.of(Permission.EMP_READ_ALL, Permission.PUNCH_LOCATION_VIEW), Set.of());
        for (String bad : new String[] {null, "", "  가 ", "가".repeat(201)}) {
            assertThatThrownBy(() -> service.location(hr, 7L, bad))
                    .satisfies(e -> assertThat(statusOf(e)).isEqualTo(HttpStatus.BAD_REQUEST));
        }
        PunchLogService.LocationView v = service.location(hr, 7L, "  반경 밖 이의 확인 ");
        assertThat(v.status()).isEqualTo("AVAILABLE");
        assertThat(v.latitude()).isEqualByComparingTo("1.234567");
        assertThat(v.longitude()).isEqualByComparingTo("2.345678");
        assertThat(v.accuracyM()).isEqualTo(20);
        assertThat(v.distanceM()).isEqualTo(850);
        assertThat(v.measuredAt()).isEqualTo(MON.atTime(9, 0, 30));
        assertThat(v.logEmpId()).isEqualTo(2L);
        assertThat(v.reason()).isEqualTo("반경 밖 이의 확인");
        assertThat(service.location(hr, 7L, "가".repeat(200)).reason()).hasSize(200);
    }

    @Test
    void 부서장은_권한이_있어도_맡은_부서_밖_사원_좌표는_403() {
        when(mapper.findLocation(ENTER, 7L)).thenReturn(loc(7, 2L, SUB, true));
        when(mapper.findLocation(ENTER, 8L)).thenReturn(loc(8, 3L, OTHER, true));
        AuthUser head = user(1L, Set.of(Permission.EMP_READ_DEPT, Permission.PUNCH_LOCATION_VIEW), Set.of(DEPT, SUB));
        assertThat(service.location(head, 7L, "부정 타각 조사").logEmpId()).isEqualTo(2L);
        assertThatThrownBy(() -> service.location(head, 8L, "부정 타각 조사"))
                .satisfies(e -> assertThat(statusOf(e)).isEqualTo(HttpStatus.FORBIDDEN));
        // 조회 범위 권한 없이 좌표 권한만 있으면 다른 사람은 못 본다
        AuthUser only = user(1L, Set.of(Permission.PUNCH_LOCATION_VIEW), Set.of());
        assertThatThrownBy(() -> service.location(only, 7L, "부정 타각 조사"))
                .satisfies(e -> assertThat(statusOf(e)).isEqualTo(HttpStatus.FORBIDDEN));
    }

    @Test
    void 다른_법인_타각은_권한이_있어도_찾지_않는다() {
        // 매퍼는 로그인 법인으로만 찾는다 — 다른 법인 타각 id 는 null
        AuthUser hr = user(1L, Set.of(Permission.EMP_READ_ALL, Permission.PUNCH_LOCATION_VIEW), Set.of());
        assertThatThrownBy(() -> service.location(hr, 7L, "이의 신청 확인"))
                .satisfies(e -> assertThat(statusOf(e)).isEqualTo(HttpStatus.NOT_FOUND));
        verify(mapper).findLocation(ENTER, 7L);
    }

    @Test
    void 본인은_권한_사유_없이_보고_조회_기록_대상이_아니다() {
        when(mapper.findLocation(ENTER, 7L)).thenReturn(loc(7, 2L, SUB, true));
        PunchLogService.LocationView v = service.location(user(2L, Set.of(), Set.of()), 7L, null);
        assertThat(v.status()).isEqualTo("AVAILABLE");
        assertThat(v.logEmpId()).isNull();
    }

    @Test
    void 보관_기간이_지나_지워진_좌표는_PURGED_처음부터_없으면_NONE() {
        when(mapper.findLocation(ENTER, 7L)).thenReturn(loc(7, 2L, SUB, false));
        when(mapper.findLocation(ENTER, 9L)).thenReturn(new PunchLogMapper.PunchLocationRow(9L, 2L, SUB, "WEB",
                null, null, null, null, null, null, MON));
        AuthUser hr = user(1L, Set.of(Permission.EMP_READ_ALL, Permission.PUNCH_LOCATION_VIEW), Set.of());
        // #448: 지도를 켠 법인이어도 좌표가 없거나 지워졌으면 지도를 그리지 않는다
        when(settings.valueToday(ENTER, EnterSettingKey.ATTENDANCE_PUNCH_MAP)).thenReturn(1);
        PunchLogService.LocationView purged = service.location(hr, 7L, "이의 신청 확인");
        assertThat(purged.status()).isEqualTo("PURGED");
        assertThat(purged.latitude()).isNull();
        assertThat(purged.mapEnabled()).isFalse();
        assertThat(purged.site()).isNull();
        PunchLogService.LocationView none = service.location(hr, 9L, "이의 신청 확인");
        assertThat(none.status()).isEqualTo("NONE");
        assertThat(none.mapEnabled()).isFalse();
        verify(gpsStore, never()).geofenceOn(any(), any(), any());
    }

    // ---------------------------------------------------------------- 타각 위치 지도(#448)

    @Test
    void 지도_설정을_끄면_mapEnabled_false_이고_사업장_좌표도_보내지_않는다() {
        when(mapper.findLocation(ENTER, 7L)).thenReturn(loc(7, 2L, SUB, true));
        when(settings.valueToday(ENTER, EnterSettingKey.ATTENDANCE_PUNCH_MAP)).thenReturn(0);
        AuthUser hr = user(1L, Set.of(Permission.EMP_READ_ALL, Permission.PUNCH_LOCATION_VIEW), Set.of());
        PunchLogService.LocationView v = service.location(hr, 7L, "이의 신청 확인");
        assertThat(v.mapEnabled()).isFalse();
        assertThat(v.site()).isNull();
        verify(gpsStore, never()).geofenceOn(any(), any(), any());
    }

    @Test
    void 지도_설정을_켜면_그_근무일_사업장_기준점과_반경을_함께_보낸다() {
        when(mapper.findLocation(ENTER, 7L)).thenReturn(loc(7, 2L, SUB, true));
        when(settings.valueToday(ENTER, EnterSettingKey.ATTENDANCE_PUNCH_MAP)).thenReturn(1);
        when(gpsStore.geofenceOn(ENTER, "S01", MON)).thenReturn(Optional.of(new MobileGpsStore.GeofenceRow(1, "S01",
                1.23, 2.34, 300, MON, null, "admin", MON.atStartOfDay())));
        consentOf(2L, "AGREE", "v2");
        AuthUser hr = user(1L, Set.of(Permission.EMP_READ_ALL, Permission.PUNCH_LOCATION_VIEW), Set.of());
        PunchLogService.LocationView v = service.location(hr, 7L, "이의 신청 확인");
        assertThat(v.mapEnabled()).isTrue();
        assertThat(v.site()).isEqualTo(new PunchLogService.SiteCircle(1.23, 2.34, 300));
        // 사업장 좌표가 없으면 지도는 켜고 반경 원만 뺀다
        when(gpsStore.geofenceOn(ENTER, "S01", MON)).thenReturn(Optional.empty());
        PunchLogService.LocationView noSite = service.location(hr, 7L, "이의 신청 확인");
        assertThat(noSite.mapEnabled()).isTrue();
        assertThat(noSite.site()).isNull();
    }

    @Test
    void 지도를_켜도_대상_사원이_v2_문안에_다시_동의하지_않았으면_보관_좌표에_지도를_켜지_않는다() {
        when(mapper.findLocation(ENTER, 7L)).thenReturn(loc(7, 2L, SUB, true));
        when(settings.valueToday(ENTER, EnterSettingKey.ATTENDANCE_PUNCH_MAP)).thenReturn(1);
        AuthUser hr = user(1L, Set.of(Permission.EMP_READ_ALL, Permission.PUNCH_LOCATION_VIEW), Set.of());
        // v1 에만 동의 — 지도 제공자 전달 문장을 보지 않았다
        consentOf(2L, "AGREE", "v1");
        PunchLogService.LocationView v1 = service.location(hr, 7L, "이의 신청 확인");
        assertThat(v1.status()).isEqualTo("AVAILABLE");
        assertThat(v1.latitude()).isNotNull();
        assertThat(v1.mapEnabled()).isFalse();
        assertThat(v1.site()).isNull();
        // v2 동의 뒤 철회
        consentOf(2L, "WITHDRAW", "v2");
        assertThat(service.location(hr, 7L, "이의 신청 확인").mapEnabled()).isFalse();
        // 동의 이력 없음
        when(gpsStore.latestConsent(ENTER, 2L)).thenReturn(Optional.empty());
        assertThat(service.location(hr, 7L, "이의 신청 확인").mapEnabled()).isFalse();
        verify(gpsStore, never()).geofenceOn(any(), any(), any());
    }

    private void consentOf(long empId, String action, String version) {
        when(gpsStore.latestConsent(ENTER, empId)).thenReturn(Optional.of(
                new MobileGpsStore.ConsentRow(1, version, action, MON.atStartOfDay())));
    }

    private static AuthUser user(Long empId, Set<Permission> ps, Set<Long> managed) {
        return new AuthUser("TN1", ENTER, ENTER, "u", empId, Set.of("EMPLOYEE"), ps, managed, "127.0.0.1");
    }
}
