package com.glassehr.attendance;

import com.glassehr.attendance.AttendancePunch.GeoStatus;
import com.glassehr.attendance.AttendancePunch.Source;
import com.glassehr.attendance.AttendanceRecordPolicyService.VersionView;
import com.glassehr.attendance.MobileGpsStore.ConsentRow;
import com.glassehr.attendance.MobileGpsStore.GeofenceRow;
import com.glassehr.attendance.MobileGpsStore.Retention;
import com.glassehr.attendance.MobileGpsStore.Site;
import com.glassehr.attendance.PunchDtos.Location;
import com.glassehr.attendance.PunchDtos.MobileGpsView;
import com.glassehr.attendance.PunchDtos.PunchRequest;
import com.glassehr.attendance.PunchDtos.RetryView;
import com.glassehr.auth.AuthUser;
import com.glassehr.employee.Employee;
import com.glassehr.tenant.EnterSettingKey;
import com.glassehr.tenant.EnterSettingService;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 휴대폰 브라우저 GPS 출퇴근(#73, docs/attendance-punch-design.md §2~§7, §10).
 *
 * <ul>
 *   <li>근태 실적 기준 정책이 "타각 + 휴대폰 GPS 사용"인 사원만 휴대폰 화면에서 기록한다(MOBILE_WEB). 웹(PC) GPS 는 쓰지
 *       않는다 — 이 정책 사원의 WEB 기록은 받지 않고, 다른 정책 사원의 MOBILE_WEB 기록도 받지 않는다.</li>
 *   <li>화면은 위도·경도·정확도·측정 시각만 보내고 반경 판정은 서버가 사업장 기준점·반경(유효기간)으로 한다.</li>
 *   <li>사람 답변(2026-12-12, 이슈 #73): 동의가 없거나 위치를 못 받아도 기록은 막지 않고 NO_CONSENT·UNAVAILABLE 로
 *       남겨 관리자 확인 대상으로 둔다. 반경 밖 허용 여부와 정확도 기준(m)은 정책마다(기본: 허용, 100m). 정확도가 기준보다
 *       나쁘면 한 번 재측정을 안내하고, 다시 재도 나쁘면 UNCERTAIN 으로 기록한다. 기본 반경 200m, 사업장당 기준점 1개.</li>
 *   <li>위치정보 수집 동의(개인정보 보호법 제15조 제1항 제1호·제2항의 고지 항목: 목적·항목·보유기간·거부권과 불이익)는
 *       문안 버전과 함께 이력으로 남긴다. 위치정보법 적용 여부·근로자참여법 제20조 협의 여부는 사람 확인 필요(문서 §7).</li>
 *   <li>좌표 원문은 출퇴근 기록과 분리해 짧게(회사 설정, 기본 30일) 보관하고 매일 배치가 지운다. 좌표는 로그에 남기지 않는다.</li>
 * </ul>
 * 보관 기간·반경·정확도 기준은 법정 기준값이 아니라 회사 운영 설정이다(사람 답변 2026-12-12).
 */
@Service
public class MobileGpsService {

    /** 동의서 문안 버전. 문안을 바꾸면 버전을 올리고, 사원은 다시 동의해야 위치를 보낸다. */
    public static final String CONSENT_VERSION = "v1";
    /** 지도 안내 문장(#448)이 붙은 문안 버전. 타각 위치 지도를 켠 법인에서만 쓴다. */
    public static final String CONSENT_VERSION_MAP = "v2";
    /** 동의서 문안 v1(사람 답변 2026-12-12: 수집 항목·목적·보유 기간·거부권·거부해도 기록 가능). */
    public static final String CONSENT_TEXT = "회사는 휴대폰 출퇴근 기록 때 아래와 같이 위치정보를 수집·이용합니다.\n"
            + "1. 수집 항목: 출퇴근 버튼을 누른 순간의 위도·경도·정확도·측정 시각(버튼을 누를 때만, 계속 추적하지 않음)\n"
            + "2. 이용 목적: 출퇴근 위치 확인(사업장 반경 안인지 판정)\n"
            + "3. 보유 기간: 좌표 원문은 회사가 정한 기간(기본 30일) 뒤 파기하고, 출퇴근 기록에는 판정 결과·거리·정확도만"
            + " 남깁니다. 동의 이력은 퇴직 후 회사가 정한 기간(기본 3년) 동안 보관합니다.\n"
            + "4. 동의를 거부하거나 언제든 철회할 수 있습니다. 거부·철회해도 출퇴근 기록은 할 수 있으며, 위치 확인이 없는"
            + " 기록은 관리자 확인 대상이 됩니다.";
    /**
     * 타각 위치 지도(#448)를 켠 법인에서만 문안 끝에 붙이는 문장. 이 문장이 붙은 문안은 {@link #CONSENT_VERSION_MAP} 이고,
     * 바뀐 뒤 첫 타각 때 다시 동의를 받는다(사람 답변 2026-12-25: 설정을 켜면 문안 버전을 올려 다시 동의).
     */
    public static final String CONSENT_MAP_NOTICE =
            "5. 관리자가 타각 위치를 지도로 볼 때 지도 제공자(OpenStreetMap)에 좌표가 전달돼요.";
    /** 지도 안내 문장이 문안에 들어간 날(#448). 설정이 켜진 법인의 문안에 함께 보여 준다. */
    public static final LocalDate CONSENT_MAP_NOTICE_SINCE = LocalDate.of(2026, 12, 26);

    /** 회사 설정 기본값(사람 답변 2026-12-12). V095 DEFAULT 와 같다. 법정 기준값 아님. */
    static final int DEFAULT_COORD_RETENTION_DAYS = 30;
    static final int DEFAULT_CONSENT_RETENTION_YEARS = 3;
    static final int DEFAULT_RADIUS_M = 200;
    /** V095 CHECK 범위와 같다. */
    static final int MIN_RADIUS_M = 10;
    static final int MAX_RADIUS_M = 10000;
    static final int MAX_COORD_RETENTION_DAYS = 3650;
    static final int MAX_CONSENT_RETENTION_YEARS = 20;
    /** 지구 평균 반지름(m, IUGG). 거리 계산용 물리 상수. */
    static final double EARTH_RADIUS_M = 6_371_008.8;
    /** 앱(IOS·ANDROID) 경로는 API 칸만 두고 아직 받지 않는다(유료 옵션, 후속). */
    private static final String NOT_APP = "앱 출퇴근은 아직 지원하지 않아요. 휴대폰 브라우저에서 기록해 주세요";

    private final MobileGpsStore store;
    private final AttendanceRecordPolicyService policies;
    private final EnterSettingService settings;
    private final Clock clock;

    @Autowired
    public MobileGpsService(MobileGpsStore store, AttendanceRecordPolicyService policies,
            EnterSettingService settings) {
        this(store, policies, settings, Clock.system(PunchDtos.SEOUL));
    }

    MobileGpsService(MobileGpsStore store, AttendanceRecordPolicyService policies, EnterSettingService settings,
            Clock clock) {
        this.store = store;
        this.policies = policies;
        this.settings = settings;
        this.clock = clock;
    }

    /**
     * 출퇴근 한 건의 위치 판정 결과. geo == null 이면 웹 기록(WEB). retry != null 이면 저장하지 않고 재측정 안내.
     * latitude·longitude 는 좌표 원문(동의했고 측정했을 때만) — 별도 테이블에만 넣는다.
     */
    public record Decision(Source source, AttendancePunch.Geo geo, Double latitude, Double longitude, RetryView retry) {

        static Decision web() {
            return new Decision(Source.WEB, null, null, null, null);
        }
    }

    /** textChangedOn: 문안이 마지막으로 바뀐 날(지도 안내 문장이 붙은 법인만, 아니면 null). */
    public record ConsentView(String version, String text, boolean agreed, LocalDateTime actedAt,
            List<ConsentRow> history, LocalDate textChangedOn) {
    }

    public record GeofenceRequest(String siteCode, Double latitude, Double longitude, Integer radiusM,
            LocalDate validFrom) {
    }

    public record RetentionRequest(Integer coordRetentionDays, Integer consentRetentionYears) {
    }

    public record GeofenceList(LocalDate today, int defaultRadiusM, List<Site> sites, List<GeofenceRow> geofences,
            Retention retention) {
    }

    // ------------------------------------------------------------------ 출퇴근 판정

    /** 오늘 적용 정책의 휴대폰 GPS 설정. 정책이 없거나 GPS 를 쓰지 않으면 null. */
    VersionView gpsPolicy(String enterCd, long empId, LocalDate date) {
        VersionView v = policies.resolve(enterCd, empId, date).version();
        return v != null && v.mobileGpsPunch() ? v : null;
    }

    /** 오늘 화면용 상태(동의 여부는 GPS 정책일 때만 본다). */
    @Transactional(readOnly = true)
    public MobileGpsView status(String enterCd, long empId, LocalDate date) {
        VersionView v = gpsPolicy(enterCd, empId, date);
        if (v == null) {
            return new MobileGpsView(false, false, consentVersion(enterCd), null, true);
        }
        return new MobileGpsView(true, consented(enterCd, empId), consentVersion(enterCd), v.gpsAccuracyLimitM(),
                v.gpsOutsideAllowed());
    }

    /**
     * 출퇴근 요청의 기록 경로와 위치 판정. 사원 잠금 안에서 부른다. 거부 사유가 있으면 예외(저장하지 않음).
     */
    public Decision decide(String enterCd, Employee e, LocalDate today, PunchRequest req) {
        Source src = req.source() == null ? Source.WEB : req.source();
        if (src == Source.IOS || src == Source.ANDROID) {
            throw AttendanceException.badRequest(NOT_APP);
        }
        if (src == Source.IMPORT) {
            // #356: 가져온 기록은 외부 근태 가져오기 확정으로만 만든다.
            throw AttendanceException.badRequest("가져온 기록은 출퇴근 버튼으로 남길 수 없어요");
        }
        long empId = e.getEmpId();
        VersionView v = gpsPolicy(enterCd, empId, today);
        if (v == null) {
            if (src == Source.MOBILE_WEB) {
                throw AttendanceException.conflict("휴대폰 GPS 출퇴근을 쓰지 않는 근태 정책이에요. 출퇴근 버튼으로 기록해 주세요");
            }
            return Decision.web();
        }
        if (src == Source.WEB) {
            throw AttendanceException.conflict("휴대폰 GPS 출퇴근 정책이에요. 휴대폰 브라우저에서 기록해 주세요");
        }
        String site = e.getSiteCode();
        boolean mocked = Boolean.TRUE.equals(req.mocked());
        // 동의 전·철회 후: 위치를 받지 않는다(보내 왔어도 버리고 저장하지 않는다)
        if (!consented(enterCd, empId)) {
            return geo(site, GeoStatus.NO_CONSENT, null, null, null, mocked, null, null);
        }
        Location loc = req.location();
        if (loc == null || loc.latitude() == null || loc.longitude() == null || loc.accuracy() == null) {
            // 권한 거부·측정 실패(locationError). 사유는 저장·로그하지 않는다
            return geo(site, GeoStatus.UNAVAILABLE, null, null, null, mocked, null, null);
        }
        validate(loc);
        int accuracy = (int) Math.ceil(loc.accuracy());
        LocalDateTime measured = loc.measuredAt() == null ? null
                : loc.measuredAt().atZoneSameInstant(PunchDtos.SEOUL).toLocalDateTime().truncatedTo(ChronoUnit.MICROS);
        int limit = v.gpsAccuracyLimitM();
        if (accuracy > limit) {
            if (!Boolean.TRUE.equals(req.retried())) {
                return new Decision(Source.MOBILE_WEB, null, null, null, new RetryView(true, accuracy, limit,
                        "위치 정확도가 낮아요(±" + accuracy + "m, 기준 " + limit + "m). 하늘이 트인 곳에서 다시 측정해 주세요"));
            }
            return geo(site, GeoStatus.UNCERTAIN, null, accuracy, measured, mocked, loc.latitude(), loc.longitude());
        }
        GeofenceRow g = store.geofenceOn(enterCd, site, today).orElse(null);
        if (g == null) {
            return geo(site, GeoStatus.NO_SITE, null, accuracy, measured, mocked, loc.latitude(), loc.longitude());
        }
        int distance = distanceM(g.latitude(), g.longitude(), loc.latitude(), loc.longitude());
        GeoStatus status = distance <= g.radiusM() ? GeoStatus.INSIDE : GeoStatus.OUTSIDE;
        if (status == GeoStatus.OUTSIDE && !v.gpsOutsideAllowed()) {
            throw AttendanceException.conflict("사업장 반경(" + g.radiusM() + "m) 밖이라 기록할 수 없어요. 현재 거리 약 "
                    + distance + "m");
        }
        return geo(site, status, distance, accuracy, measured, mocked, loc.latitude(), loc.longitude());
    }

    private static Decision geo(String site, GeoStatus status, Integer distance, Integer accuracy,
            LocalDateTime measured, boolean mocked, Double lat, Double lng) {
        return new Decision(Source.MOBILE_WEB, new AttendancePunch.Geo(site, status, distance, accuracy, measured, mocked),
                lat, lng, null);
    }

    private static void validate(Location loc) {
        if (!Double.isFinite(loc.latitude()) || loc.latitude() < -90 || loc.latitude() > 90
                || !Double.isFinite(loc.longitude()) || loc.longitude() < -180 || loc.longitude() > 180
                || !Double.isFinite(loc.accuracy()) || loc.accuracy() < 0 || loc.accuracy() > 100_000) {
            throw AttendanceException.badRequest("위치 값이 올바르지 않아요. 다시 측정해 주세요");
        }
    }

    /** 좌표 원문을 출퇴근 기록과 분리해 보관(동의하고 측정한 기록만). 보관 기한 = 오늘 + 회사 설정 일수. */
    public void keepLocation(String enterCd, long punchId, Decision d, LocalDate today) {
        if (d.latitude() == null || d.longitude() == null) {
            return;
        }
        int days = store.retention(enterCd).coordRetentionDays();
        store.insertLocation(enterCd, punchId, d.latitude(), d.longitude(), today.plusDays(days));
    }

    /** 두 좌표 사이 거리(m, 버림). 하버사인 공식(구면 근사). */
    static int distanceM(double lat1, double lng1, double lat2, double lng2) {
        double p1 = Math.toRadians(lat1);
        double p2 = Math.toRadians(lat2);
        double dp = Math.toRadians(lat2 - lat1);
        double dl = Math.toRadians(lng2 - lng1);
        double a = Math.sin(dp / 2) * Math.sin(dp / 2) + Math.cos(p1) * Math.cos(p2) * Math.sin(dl / 2) * Math.sin(dl / 2);
        return (int) Math.floor(2 * EARTH_RADIUS_M * Math.asin(Math.min(1, Math.sqrt(a))));
    }

    /** 관리자 확인 대상 안내(INSIDE·웹 기록은 null). */
    static String message(GeoStatus s) {
        if (s == null || s == GeoStatus.INSIDE) {
            return null;
        }
        return switch (s) {
            case OUTSIDE -> "사업장 반경 밖에서 기록했어요. 관리자 확인 대상이에요";
            case UNCERTAIN -> "위치 정확도가 낮아 반경을 판정하지 못했어요. 관리자 확인 대상이에요";
            case NO_CONSENT -> "위치정보 수집에 동의하지 않아 위치 없이 기록했어요. 관리자 확인 대상이에요";
            case UNAVAILABLE -> "위치를 받지 못해 위치 없이 기록했어요. 관리자 확인 대상이에요";
            case NO_SITE -> "사업장 좌표가 등록되지 않아 반경을 판정하지 못했어요. 관리자 확인 대상이에요";
            default -> null;
        };
    }

    // ------------------------------------------------------------------ 동의

    /** 이 법인에 지금 보여 줄 문안 버전. 타각 위치 지도를 켜면 v2(지도 안내 문장 포함), 끄면 v1. */
    String consentVersion(String enterCd) {
        return mapOn(enterCd) ? CONSENT_VERSION_MAP : CONSENT_VERSION;
    }

    private boolean mapOn(String enterCd) {
        return settings.valueToday(enterCd, EnterSettingKey.ATTENDANCE_PUNCH_MAP) == 1;
    }

    /**
     * 마지막 이력이 지금 문안 버전의 AGREE 인지. 지도를 켠 법인은 v2 동의가 있어야 한다(v1 동의자는 다음 타각 전에 다시 동의).
     * 지도를 다시 끄면 v1 문안은 v2 문안의 일부이므로 v2 동의도 인정한다.
     */
    private static boolean agreedTo(ConsentRow c, String required) {
        if (c == null || !"AGREE".equals(c.action())) {
            return false;
        }
        return required.equals(c.version())
                || (CONSENT_VERSION.equals(required) && CONSENT_VERSION_MAP.equals(c.version()));
    }

    boolean consented(String enterCd, long empId) {
        String required = consentVersion(enterCd);
        return store.latestConsent(enterCd, empId).map(c -> agreedTo(c, required)).orElse(false);
    }

    @Transactional(readOnly = true)
    public ConsentView consent(String enterCd, Long empId) {
        long id = requireEmployee(empId);
        List<ConsentRow> history = store.consentHistory(enterCd, id);
        ConsentRow last = history.isEmpty() ? null : history.get(0);
        boolean map = mapOn(enterCd);
        String version = map ? CONSENT_VERSION_MAP : CONSENT_VERSION;
        boolean agreed = agreedTo(last, version);
        return new ConsentView(version, map ? CONSENT_TEXT + "\n" + CONSENT_MAP_NOTICE : CONSENT_TEXT, agreed,
                last == null ? null : last.actedAt(), history, map ? CONSENT_MAP_NOTICE_SINCE : null);
    }

    /**
     * 동의(agree=true) 또는 철회(false). 지금 상태와 같으면 이력을 더하지 않는다.
     * 철회는 지금 문안 버전과 무관하게 마지막 이력이 AGREE 이면 남긴다 — 버전이 달라 동의가 무효인 동안 받은 철회를
     * 버리면, 지도를 다시 껐을 때 옛 AGREE 가 되살아나 철회한 사원의 위치를 다시 받게 된다.
     */
    @Transactional
    public ConsentView setConsent(String enterCd, Long empId, boolean agree, String shownVersion, String ip) {
        long id = requireEmployee(empId);
        String required = consentVersion(enterCd);
        // #448: 동의는 사원이 실제로 본 문안 버전이 지금 요구 버전과 같을 때만 기록한다 — 화면에 v1 이 떠 있는 사이 지도가
        // 켜져 v2 동의로 저장되는 것을 막는다. 철회는 어떤 문안에서든 받는다.
        if (agree && !required.equals(shownVersion)) {
            throw new AttendanceException(HttpStatus.CONFLICT,
                    "동의 문안이 바뀌었어요. 새 문안을 읽고 다시 동의해 주세요", List.of());
        }
        ConsentRow last = store.latestConsent(enterCd, id).orElse(null);
        boolean record = agree ? !agreedTo(last, required) : last != null && "AGREE".equals(last.action());
        if (record) {
            store.insertConsent(enterCd, id, required, agree ? "AGREE" : "WITHDRAW", now(), ip);
        }
        return consent(enterCd, id);
    }

    private static long requireEmployee(Long empId) {
        if (empId == null) {
            throw new AttendanceException(HttpStatus.FORBIDDEN, "사원과 연결된 계정만 위치정보 동의를 할 수 있어요", List.of());
        }
        return empId;
    }

    // ------------------------------------------------------------------ 사업장 기준점·보관 설정(관리자)

    @Transactional(readOnly = true)
    public GeofenceList geofences(String enterCd) {
        return new GeofenceList(now().toLocalDate(), DEFAULT_RADIUS_M, store.activeSites(enterCd),
                store.geofences(enterCd), store.retention(enterCd));
    }

    /**
     * 사업장 기준점 추가(유효기간 시작일부터). 이전 기준점은 시작일에 닫는다. 이미 지난 날짜로는 넣지 않는다(지난 기록의
     * 판정은 기록 때 저장했으므로 바뀌지 않지만, 이력이 실제와 어긋나지 않게). 같은 시작일 기준점은 고친다.
     */
    @Transactional
    public GeofenceList saveGeofence(AuthUser user, GeofenceRequest req) {
        String enterCd = user.enterCd();
        if (req == null || req.siteCode() == null || req.latitude() == null || req.longitude() == null) {
            throw AttendanceException.badRequest("사업장과 위도·경도를 넣어 주세요");
        }
        double lat = req.latitude();
        double lng = req.longitude();
        if (!Double.isFinite(lat) || lat < -90 || lat > 90 || !Double.isFinite(lng) || lng < -180 || lng > 180) {
            throw AttendanceException.badRequest("위도는 -90~90, 경도는 -180~180 사이로 넣어 주세요");
        }
        int radius = req.radiusM() == null ? DEFAULT_RADIUS_M : req.radiusM();
        if (radius < MIN_RADIUS_M || radius > MAX_RADIUS_M) {
            throw AttendanceException.badRequest("반경은 " + MIN_RADIUS_M + "~" + MAX_RADIUS_M + "m 로 넣어 주세요");
        }
        LocalDateTime now = now();
        LocalDate from = req.validFrom() == null ? now.toLocalDate() : req.validFrom();
        if (from.isBefore(now.toLocalDate())) {
            throw AttendanceException.badRequest("적용 시작일은 오늘 이후로 넣어 주세요");
        }
        if (store.activeSites(enterCd).stream().noneMatch(s -> s.siteCode().equals(req.siteCode()))) {
            throw AttendanceException.notFound("사업장을 찾을 수 없어요: " + req.siteCode());
        }
        store.lockSite(enterCd, req.siteCode());
        LocalDate last = store.lastGeofenceFrom(enterCd, req.siteCode()).orElse(null);
        if (last != null && last.equals(from)) {
            store.updateGeofence(enterCd, req.siteCode(), from, lat, lng, radius, user.loginId(), now);
        } else if (last != null && last.isAfter(from)) {
            throw AttendanceException.conflict("이 사업장에는 " + last + " 부터 적용할 기준점이 이미 있어요."
                    + " 그 날짜 이후로 넣어 주세요");
        } else {
            store.insertGeofence(enterCd, req.siteCode(), lat, lng, radius, from, user.loginId(), now);
        }
        return geofences(enterCd);
    }

    @Transactional
    public GeofenceList saveRetention(AuthUser user, RetentionRequest req) {
        if (req == null || req.coordRetentionDays() == null || req.consentRetentionYears() == null) {
            throw AttendanceException.badRequest("좌표 보관 일수와 동의 이력 보관 연수를 넣어 주세요");
        }
        int days = req.coordRetentionDays();
        int years = req.consentRetentionYears();
        if (days < 1 || days > MAX_COORD_RETENTION_DAYS || years < 1 || years > MAX_CONSENT_RETENTION_YEARS) {
            throw AttendanceException.badRequest("좌표 보관은 1~" + MAX_COORD_RETENTION_DAYS + "일, 동의 이력 보관은 1~"
                    + MAX_CONSENT_RETENTION_YEARS + "년으로 넣어 주세요");
        }
        store.saveRetention(user.enterCd(), days, years, user.loginId(), now());
        return geofences(user.enterCd());
    }

    private LocalDateTime now() {
        return LocalDateTime.now(clock.withZone(PunchDtos.SEOUL)).truncatedTo(ChronoUnit.MICROS);
    }
}
