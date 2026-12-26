package com.glassehr.attendance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.glassehr.attendance.AttendancePunch.GeoStatus;
import com.glassehr.attendance.AttendancePunch.Source;
import com.glassehr.attendance.AttendanceRecordPolicyService.Applied;
import com.glassehr.attendance.AttendanceRecordPolicyService.MissingPunch;
import com.glassehr.attendance.AttendanceRecordPolicyService.RecordMode;
import com.glassehr.attendance.AttendanceRecordPolicyService.VersionView;
import com.glassehr.attendance.MobileGpsService.Decision;
import com.glassehr.attendance.MobileGpsService.GeofenceRequest;
import com.glassehr.attendance.MobileGpsStore.ConsentRow;
import com.glassehr.attendance.MobileGpsStore.GeofenceRow;
import com.glassehr.attendance.MobileGpsStore.Retention;
import com.glassehr.attendance.MobileGpsStore.Site;
import com.glassehr.attendance.PunchDtos.Location;
import com.glassehr.attendance.PunchDtos.PunchRequest;
import com.glassehr.auth.AuthUser;
import com.glassehr.employee.Employee;
import com.glassehr.tenant.EnterSettingKey;
import com.glassehr.tenant.EnterSettingService;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

/** 휴대폰 GPS 출퇴근 판정·동의·사업장 기준점(#73). 좌표는 가짜 값(서울 근처 임의 지점). */
class MobileGpsServiceTest {

    private static final String ENTER = "C001";
    private static final LocalDate TODAY = LocalDate.of(2099, 3, 2);
    private static final double LAT = 37.5;
    private static final double LNG = 127.0;
    /** 위도 0.001도 남쪽 지점(약 111m). */
    private static final double NEAR_LAT = 37.499;

    private final MobileGpsStore store = mock(MobileGpsStore.class);
    private final AttendanceRecordPolicyService policies = mock(AttendanceRecordPolicyService.class);
    private final Employee emp = mock(Employee.class);
    private final EnterSettingService settings = mock(EnterSettingService.class);
    private MobileGpsService service;

    @BeforeEach
    void setUp() {
        service = new MobileGpsService(store, policies, settings, Clock.fixed(Instant.parse("2099-03-02T00:30:00Z"), ZoneOffset.UTC));
        when(emp.getEmpId()).thenReturn(5L);
        when(emp.getSiteCode()).thenReturn("S01");
        when(store.retention(ENTER)).thenReturn(new Retention(30, 3, false));
    }

    private static VersionView version(RecordMode mode, boolean mobileGps, boolean active, boolean outsideAllowed,
            int limit) {
        return new VersionView(LocalDate.of(2099, 1, 1), "정책", 1, null, mode,
                mode == RecordMode.PUNCH ? MissingPunch.ABSENT : null, false, 0, false, 0, mobileGps, active, null,
                "hr", LocalDateTime.of(2099, 1, 1, 0, 0), outsideAllowed, limit);
    }

    private void policy(VersionView v) {
        when(policies.resolve(ENTER, 5L, TODAY)).thenReturn(new Applied(5L, TODAY, v == null ? null : 1L, false, v));
    }

    private void gpsPolicy(boolean outsideAllowed) {
        policy(version(RecordMode.PUNCH, true, true, outsideAllowed, 100));
    }

    private void consent(String action, String version) {
        when(store.latestConsent(ENTER, 5L)).thenReturn(Optional.of(
                new ConsentRow(1, version, action, LocalDateTime.of(2099, 3, 1, 9, 0))));
    }

    private void geofence(int radius) {
        when(store.geofenceOn(ENTER, "S01", TODAY)).thenReturn(Optional.of(new GeofenceRow(1, "S01", LAT, LNG, radius,
                LocalDate.of(2099, 1, 1), null, "admin", LocalDateTime.of(2099, 1, 1, 0, 0))));
    }

    private static PunchRequest mobile(Double lat, Double lng, Double acc, Boolean retried) {
        Location loc = lat == null ? null : new Location(lat, lng, acc, null);
        return new PunchRequest(AttendancePunch.Type.IN, null, Source.MOBILE_WEB, loc, null,
                loc == null ? "PERMISSION_DENIED" : null, retried);
    }

    // ------------------------------------------------------------------ 정책·경로

    @Test
    void 휴대폰_GPS_정책이_아니면_웹_기록이고_휴대폰_경로는_거부() {
        policy(version(RecordMode.PUNCH, false, true, true, 100));
        assertThat(service.decide(ENTER, emp, TODAY, new PunchRequest(AttendancePunch.Type.IN, null)).geo()).isNull();
        assertThatThrownBy(() -> service.decide(ENTER, emp, TODAY, mobile(LAT, LNG, 10.0, null)))
                .isInstanceOf(AttendanceException.class);
        // 간주 정책에 켜 둔 휴대폰 GPS 는 쓰지 않는다
        policy(version(RecordMode.SCHEDULE, true, true, true, 100));
        assertThat(service.status(ENTER, 5L, TODAY).enabled()).isFalse();
        // 사용 중지한 정책도
        policy(version(RecordMode.PUNCH, true, false, true, 100));
        assertThat(service.status(ENTER, 5L, TODAY).enabled()).isFalse();
        // 적용 정책이 없는 법인
        policy(null);
        assertThat(service.status(ENTER, 5L, TODAY).enabled()).isFalse();
    }

    @Test
    void 휴대폰_GPS_정책이면_웹_기록과_앱_경로는_거부() {
        gpsPolicy(true);
        assertThatThrownBy(() -> service.decide(ENTER, emp, TODAY, new PunchRequest(AttendancePunch.Type.IN, null)))
                .isInstanceOf(AttendanceException.class).hasMessageContaining("휴대폰 브라우저");
        PunchRequest ios = new PunchRequest(AttendancePunch.Type.IN, null, Source.IOS, null, true, null, null);
        assertThatThrownBy(() -> service.decide(ENTER, emp, TODAY, ios)).isInstanceOf(AttendanceException.class)
                .hasMessageContaining("앱");
        assertThat(service.status(ENTER, 5L, TODAY).enabled()).isTrue();
        assertThat(service.status(ENTER, 5L, TODAY).accuracyLimitM()).isEqualTo(100);
    }

    // ------------------------------------------------------------------ 동의

    @Test
    void 동의_전이나_철회_후에는_위치를_버리고_NO_CONSENT() {
        gpsPolicy(true);
        geofence(200);
        when(store.latestConsent(ENTER, 5L)).thenReturn(Optional.empty());
        Decision d = service.decide(ENTER, emp, TODAY, mobile(LAT, LNG, 10.0, null));
        assertThat(d.geo().status()).isEqualTo(GeoStatus.NO_CONSENT);
        assertThat(d.latitude()).isNull();
        assertThat(d.geo().distanceM()).isNull();

        consent("WITHDRAW", MobileGpsService.CONSENT_VERSION);
        assertThat(service.decide(ENTER, emp, TODAY, mobile(LAT, LNG, 10.0, null)).geo().status())
                .isEqualTo(GeoStatus.NO_CONSENT);
        // 예전 문안에 한 동의는 현재 문안 동의가 아니다
        consent("AGREE", "v0");
        assertThat(service.decide(ENTER, emp, TODAY, mobile(LAT, LNG, 10.0, null)).geo().status())
                .isEqualTo(GeoStatus.NO_CONSENT);
        service.keepLocation(ENTER, 9L, d, TODAY);
        verify(store, never()).insertLocation(any(), anyLong(), anyDouble(), anyDouble(), any());
    }

    @Test
    void 동의와_철회는_상태가_바뀔_때만_이력을_더한다() {
        when(store.latestConsent(ENTER, 5L)).thenReturn(Optional.empty());
        when(store.consentHistory(ENTER, 5L)).thenReturn(List.of());
        service.setConsent(ENTER, 5L, false, null, "127.0.0.1");
        verify(store, never()).insertConsent(any(), anyLong(), any(), any(), any(), any());
        service.setConsent(ENTER, 5L, true, "v1", "127.0.0.1");
        verify(store).insertConsent(ENTER, 5L, "v1", "AGREE", LocalDateTime.of(2099, 3, 2, 9, 30), "127.0.0.1");
        consent("AGREE", "v1");
        service.setConsent(ENTER, 5L, false, null, "127.0.0.1");
        verify(store).insertConsent(ENTER, 5L, "v1", "WITHDRAW", LocalDateTime.of(2099, 3, 2, 9, 30), "127.0.0.1");
        assertThatThrownBy(() -> service.setConsent(ENTER, null, true, "v1", null)).isInstanceOf(AttendanceException.class);
        assertThat(service.consent(ENTER, 5L).text()).contains("위도·경도·정확도·측정 시각").contains("거부");
    }

    @Test
    void 타각_위치_지도를_켠_법인에서만_동의_문안에_지도_제공자_전달_문장과_바뀐_날짜가_붙는다() {
        when(store.consentHistory(ENTER, 5L)).thenReturn(List.of());
        when(settings.valueToday(ENTER, EnterSettingKey.ATTENDANCE_PUNCH_MAP)).thenReturn(0);
        MobileGpsService.ConsentView off = service.consent(ENTER, 5L);
        assertThat(off.text()).isEqualTo(MobileGpsService.CONSENT_TEXT).doesNotContain("OpenStreetMap");
        assertThat(off.textChangedOn()).isNull();

        when(settings.valueToday(ENTER, EnterSettingKey.ATTENDANCE_PUNCH_MAP)).thenReturn(1);
        MobileGpsService.ConsentView on = service.consent(ENTER, 5L);
        assertThat(on.text()).startsWith(MobileGpsService.CONSENT_TEXT)
                .endsWith("관리자가 타각 위치를 지도로 볼 때 지도 제공자(OpenStreetMap)에 좌표가 전달돼요.");
        assertThat(on.textChangedOn()).isEqualTo(LocalDate.of(2026, 12, 26));
        // 사람 답변 2026-12-25: 지도를 켜면 문안 버전을 올려(v2) 다시 동의를 받는다
        assertThat(off.version()).isEqualTo("v1");
        assertThat(on.version()).isEqualTo("v2");
    }

    @Test
    void 지도를_켠_법인은_v1_동의자에게_다시_동의를_받고_v2로_기록한다() {
        when(settings.valueToday(ENTER, EnterSettingKey.ATTENDANCE_PUNCH_MAP)).thenReturn(1);
        ConsentRow v1 = new ConsentRow(1, "v1", "AGREE", LocalDateTime.of(2099, 3, 1, 9, 0));
        when(store.consentHistory(ENTER, 5L)).thenReturn(List.of(v1));
        consent("AGREE", "v1");
        gpsPolicy(true);
        assertThat(service.consent(ENTER, 5L).agreed()).isFalse();
        assertThat(service.status(ENTER, 5L, TODAY).consented()).isFalse();
        assertThat(service.status(ENTER, 5L, TODAY).consentVersion()).isEqualTo("v2");
        // v1 동의만 있으면 위치를 받지 않는다(다음 타각 전에 다시 동의)
        assertThat(service.decide(ENTER, emp, TODAY, mobile(37.5, 127.0, 10.0, null)).geo().status())
                .isEqualTo(GeoStatus.NO_CONSENT);

        // 화면에 v1 문안이 떠 있는 사이 지도가 켜졌으면 동의를 기록하지 않고 409 로 새 문안을 받게 한다
        assertThatThrownBy(() -> service.setConsent(ENTER, 5L, true, "v1", "127.0.0.1"))
                .isInstanceOf(AttendanceException.class)
                .satisfies(e -> assertThat(((AttendanceException) e).status()).isEqualTo(HttpStatus.CONFLICT));
        assertThatThrownBy(() -> service.setConsent(ENTER, 5L, true, null, "127.0.0.1"))
                .isInstanceOf(AttendanceException.class);
        verify(store, never()).insertConsent(any(), anyLong(), any(), eq("AGREE"), any(), any());

        service.setConsent(ENTER, 5L, true, "v2", "127.0.0.1");
        verify(store).insertConsent(ENTER, 5L, "v2", "AGREE", LocalDateTime.of(2099, 3, 2, 9, 30), "127.0.0.1");

        // 지도를 다시 끄면 v2 동의(v1 문안을 포함)도 인정한다
        consent("AGREE", "v2");
        when(settings.valueToday(ENTER, EnterSettingKey.ATTENDANCE_PUNCH_MAP)).thenReturn(0);
        assertThat(service.consented(ENTER, 5L)).isTrue();
    }

    @Test
    void 지도를_켜서_v1_동의가_무효인_동안에도_철회는_기록한다() {
        when(settings.valueToday(ENTER, EnterSettingKey.ATTENDANCE_PUNCH_MAP)).thenReturn(1);
        when(store.consentHistory(ENTER, 5L)).thenReturn(List.of());
        consent("AGREE", "v1");
        service.setConsent(ENTER, 5L, false, "v1", "127.0.0.1");
        verify(store).insertConsent(ENTER, 5L, "v2", "WITHDRAW", LocalDateTime.of(2099, 3, 2, 9, 30), "127.0.0.1");

        // 지도를 다시 꺼도 마지막 이력이 철회라 위치를 받지 않는다
        consent("WITHDRAW", "v2");
        when(settings.valueToday(ENTER, EnterSettingKey.ATTENDANCE_PUNCH_MAP)).thenReturn(0);
        assertThat(service.consented(ENTER, 5L)).isFalse();
    }

    // ------------------------------------------------------------------ 판정

    @Test
    void 위치를_받지_못하면_UNAVAILABLE로_기록() {
        gpsPolicy(true);
        consent("AGREE", "v1");
        Decision d = service.decide(ENTER, emp, TODAY, mobile(null, null, null, null));
        assertThat(d.geo().status()).isEqualTo(GeoStatus.UNAVAILABLE);
        assertThat(d.retry()).isNull();
    }

    @Test
    void 반경_경계는_같으면_안_한_칸_넘으면_밖() {
        gpsPolicy(true);
        consent("AGREE", "v1");
        int distance = MobileGpsService.distanceM(LAT, LNG, NEAR_LAT, LNG);
        assertThat(distance).isBetween(110, 112);
        geofence(distance);
        Decision in = service.decide(ENTER, emp, TODAY, mobile(NEAR_LAT, LNG, 20.0, null));
        assertThat(in.geo().status()).isEqualTo(GeoStatus.INSIDE);
        assertThat(in.geo().distanceM()).isEqualTo(distance);
        assertThat(in.geo().siteCode()).isEqualTo("S01");
        geofence(distance - 1);
        Decision out = service.decide(ENTER, emp, TODAY, mobile(NEAR_LAT, LNG, 20.0, null));
        assertThat(out.geo().status()).isEqualTo(GeoStatus.OUTSIDE);
        assertThat(MobileGpsService.message(GeoStatus.OUTSIDE)).contains("관리자 확인");
    }

    @Test
    void 반경_밖_거부_정책이면_기록하지_않는다() {
        gpsPolicy(false);
        consent("AGREE", "v1");
        geofence(50);
        assertThatThrownBy(() -> service.decide(ENTER, emp, TODAY, mobile(NEAR_LAT, LNG, 20.0, null)))
                .isInstanceOf(AttendanceException.class).hasMessageContaining("반경");
        // 반경 안은 그대로 기록
        assertThat(service.decide(ENTER, emp, TODAY, mobile(LAT, LNG, 20.0, null)).geo().status())
                .isEqualTo(GeoStatus.INSIDE);
    }

    @Test
    void 정확도_미달은_한_번_재측정_안내_후_UNCERTAIN() {
        gpsPolicy(true);
        consent("AGREE", "v1");
        geofence(200);
        // 기준과 같으면 판정
        assertThat(service.decide(ENTER, emp, TODAY, mobile(LAT, LNG, 100.0, null)).geo().status())
                .isEqualTo(GeoStatus.INSIDE);
        // 기준보다 나쁘면(소수는 올림) 저장하지 않고 재측정 안내
        Decision retry = service.decide(ENTER, emp, TODAY, mobile(LAT, LNG, 100.2, null));
        assertThat(retry.geo()).isNull();
        assertThat(retry.retry().accuracyM()).isEqualTo(101);
        assertThat(retry.retry().limitM()).isEqualTo(100);
        // 다시 재도 나쁘면 UNCERTAIN 으로 기록(거리 판정 없음, 좌표는 보관)
        Decision uncertain = service.decide(ENTER, emp, TODAY, mobile(LAT, LNG, 900.0, true));
        assertThat(uncertain.geo().status()).isEqualTo(GeoStatus.UNCERTAIN);
        assertThat(uncertain.geo().distanceM()).isNull();
        assertThat(uncertain.geo().accuracyM()).isEqualTo(900);
        assertThat(uncertain.latitude()).isEqualTo(LAT);
    }

    @Test
    void 사업장_좌표가_없으면_NO_SITE() {
        gpsPolicy(true);
        consent("AGREE", "v1");
        when(store.geofenceOn(ENTER, "S01", TODAY)).thenReturn(Optional.empty());
        assertThat(service.decide(ENTER, emp, TODAY, mobile(LAT, LNG, 10.0, null)).geo().status())
                .isEqualTo(GeoStatus.NO_SITE);
    }

    @Test
    void 위치_값이_범위를_벗어나면_400() {
        gpsPolicy(true);
        consent("AGREE", "v1");
        assertThatThrownBy(() -> service.decide(ENTER, emp, TODAY, mobile(91.0, LNG, 10.0, null)))
                .isInstanceOf(AttendanceException.class);
        assertThatThrownBy(() -> service.decide(ENTER, emp, TODAY, mobile(LAT, LNG, -1.0, null)))
                .isInstanceOf(AttendanceException.class);
        assertThatThrownBy(() -> service.decide(ENTER, emp, TODAY, mobile(LAT, Double.NaN, 10.0, null)))
                .isInstanceOf(AttendanceException.class);
    }

    @Test
    void 좌표_원문은_보관_기한과_함께_별도_테이블에() {
        gpsPolicy(true);
        consent("AGREE", "v1");
        geofence(200);
        Decision d = service.decide(ENTER, emp, TODAY, mobile(LAT, LNG, 10.0, null));
        service.keepLocation(ENTER, 9L, d, TODAY);
        verify(store).insertLocation(ENTER, 9L, LAT, LNG, TODAY.plusDays(30));
        // 기록 엔티티에는 판정·거리·정확도만
        AttendancePunch p = new AttendancePunch(ENTER, 5L, AttendancePunch.Type.IN, LocalDateTime.of(2099, 3, 2, 9, 0),
                null, null, d.source(), "emp1", d.geo());
        assertThat(p.getSource()).isEqualTo(Source.MOBILE_WEB);
        assertThat(p.getGeoStatus()).isEqualTo(GeoStatus.INSIDE);
        assertThat(p.getDistanceM()).isZero();
        assertThat(p.getAccuracyM()).isEqualTo(10);
    }

    // ------------------------------------------------------------------ 사업장 기준점(관리자)

    private static final AuthUser ADMIN = com.glassehr.auth.TestAuthUsers.find("hr1", "127.0.0.1").orElseThrow();

    @Test
    void 사업장_기준점은_오늘_이후_시작으로_범위를_검사해_넣는다() {
        when(store.activeSites(any())).thenReturn(List.of(new Site("S01", "본사")));
        when(store.lastGeofenceFrom(any(), eq("S01"))).thenReturn(Optional.empty());
        service.saveGeofence(ADMIN, new GeofenceRequest("S01", LAT, LNG, null, null));
        verify(store).insertGeofence(eq(ADMIN.enterCd()), eq("S01"), eq(LAT), eq(LNG), eq(200), eq(TODAY), any(), any());

        assertThatThrownBy(() -> service.saveGeofence(ADMIN, new GeofenceRequest("S01", LAT, LNG, 9, null)))
                .isInstanceOf(AttendanceException.class);
        assertThatThrownBy(() -> service.saveGeofence(ADMIN, new GeofenceRequest("S01", 95.0, LNG, 200, null)))
                .isInstanceOf(AttendanceException.class);
        assertThatThrownBy(() -> service.saveGeofence(ADMIN, new GeofenceRequest("S01", LAT, LNG, 200,
                TODAY.minusDays(1)))).isInstanceOf(AttendanceException.class);
        assertThatThrownBy(() -> service.saveGeofence(ADMIN, new GeofenceRequest("S99", LAT, LNG, 200, null)))
                .isInstanceOf(AttendanceException.class);
        // 더 늦게 시작하는 기준점이 있으면 그 전 날짜로는 넣지 않는다
        when(store.lastGeofenceFrom(any(), eq("S01"))).thenReturn(Optional.of(TODAY.plusDays(5)));
        assertThatThrownBy(() -> service.saveGeofence(ADMIN, new GeofenceRequest("S01", LAT, LNG, 200, TODAY.plusDays(1))))
                .isInstanceOf(AttendanceException.class);
        // 같은 시작일이면 고친다
        service.saveGeofence(ADMIN, new GeofenceRequest("S01", LAT, LNG, 300, TODAY.plusDays(5)));
        verify(store).updateGeofence(eq(ADMIN.enterCd()), eq("S01"), eq(TODAY.plusDays(5)), eq(LAT), eq(LNG), eq(300),
                any(), any());
    }

    @Test
    void 보관_기간_설정_범위() {
        service.saveRetention(ADMIN, new MobileGpsService.RetentionRequest(30, 3));
        verify(store).saveRetention(eq(ADMIN.enterCd()), eq(30), eq(3), any(), any());
        assertThatThrownBy(() -> service.saveRetention(ADMIN, new MobileGpsService.RetentionRequest(0, 3)))
                .isInstanceOf(AttendanceException.class);
        assertThatThrownBy(() -> service.saveRetention(ADMIN, new MobileGpsService.RetentionRequest(30, 21)))
                .isInstanceOf(AttendanceException.class);
    }
}
