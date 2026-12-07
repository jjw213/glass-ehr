package com.glassehr.openapi;

import com.glassehr.auth.AuthUser;
import com.glassehr.tenant.EnterCompanyGate;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 고객사 API 키 발급·폐기·확인(#203). 테이블: V065 tenant_api_key·tenant_api_call_log.
 * <ul>
 *   <li>고객사·법인은 세션(AuthUser)에서만 꺼낸다. 키는 발급한 세션의 고객사·현재 법인에 묶인다.</li>
 *   <li>키 원문은 발급 응답에서 한 번만 돌려주고 SHA-256 해시만 저장한다. 원문은 로그에 남기지 않는다.</li>
 *   <li>다른 고객사 키 ID 는 없는 것과 같다(404).</li>
 *   <li>폐기·만료·고객사 사용 불가 키는 Open API 에서 401.</li>
 * </ul>
 */
@Service
public class ApiKeyService {

    static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    static final String KEY_START = "gk_";
    static final int MAX_NAME = 50;
    /** 만료일은 발급일 다음 날부터 이 일수 안에서 고른다(운영 정책, 법정 수치 아님). */
    static final int MAX_VALID_DAYS = 365;
    static final int DEFAULT_RATE_LIMIT = 60;
    static final int MAX_RATE_LIMIT = 600;
    /** gk_ + 접두부 12자 + _ + 비밀부 43자(32바이트 base64url). */
    private static final Pattern KEY_FORMAT = Pattern.compile("gk_[A-Za-z0-9_-]{12}_[A-Za-z0-9_-]{43}");
    private static final int PREFIX_LEN = KEY_START.length() + 12;

    private final JdbcTemplate jdbc;
    private final EnterCompanyGate companies;
    private final Clock clock;
    private final SecureRandom random = new SecureRandom();

    @Autowired
    public ApiKeyService(JdbcTemplate jdbc, EnterCompanyGate companies) {
        this(jdbc, companies, Clock.system(SEOUL));
    }

    ApiKeyService(JdbcTemplate jdbc, EnterCompanyGate companies, Clock clock) {
        this.jdbc = jdbc;
        this.companies = companies;
        this.clock = clock;
    }

    /** 발급 요청. expiresOn: 이 날(서울)까지 쓸 수 있다. rateLimitPerMin 이 null 이면 기본값. */
    public record IssueRequest(String name, List<String> scopes, LocalDate expiresOn, Integer rateLimitPerMin) {
    }

    public record KeyView(long keyId, String enterCd, String name, String keyPrefix, List<String> scopes,
            int rateLimitPerMin, LocalDateTime expiresAt, String createdBy, LocalDateTime createdAt,
            LocalDateTime revokedAt, LocalDateTime lastUsedAt, String status) {
    }

    /** 발급 응답. apiKey 원문은 이 응답에서만 나온다. */
    public record IssuedKey(KeyView key, String apiKey) {
    }

    public record ScopeView(String scope, String label, String module) {
    }

    public record KeysResponse(List<KeyView> keys, List<ScopeView> scopes, int maxValidDays, int maxRateLimit) {
    }

    public record CallLog(LocalDateTime calledAt, String method, String uri, int status, String result, Integer rowCount,
            String clientIp) {
    }

    public static class ApiKeyException extends RuntimeException {
        private final HttpStatus status;

        ApiKeyException(HttpStatus status, String message) {
            super(message);
            this.status = status;
        }

        public HttpStatus status() {
            return status;
        }
    }

    /** Open API 키 확인 결과. principal 이 없으면 401. keyId 가 있으면(키는 찾았지만 못 씀) 감사 기록에 남긴다. */
    public record Authentication(ApiKeyPrincipal principal, Long keyId, String tenantId, String enterCd, String result) {
        static Authentication unknown() {
            return new Authentication(null, null, null, null, null);
        }
    }

    private static final String VIEW_COLUMNS = "key_id, enter_cd, key_name, key_prefix, scopes, rate_limit_per_min,"
            + " expires_at, created_by, created_at, revoked_at, last_used_at";

    @Transactional(readOnly = true)
    public KeysResponse list(AuthUser user) {
        LocalDateTime now = now();
        // 키는 발급한 법인에 묶이므로 목록·폐기·기록도 세션의 고객사·현재 법인 것만(다른 법인 키는 법인 전환 후 관리).
        List<KeyView> keys = jdbc.query("SELECT " + VIEW_COLUMNS + " FROM tenant_api_key WHERE tenant_id = ? AND enter_cd = ?"
                + " ORDER BY created_at DESC, key_id DESC", (rs, i) -> view(rs, now), user.tenantId(), user.enterCd());
        List<ScopeView> scopes = java.util.Arrays.stream(ApiKeyScope.values())
                .map(s -> new ScopeView(s.name(), s.label(), s.module())).toList();
        return new KeysResponse(keys, scopes, MAX_VALID_DAYS, MAX_RATE_LIMIT);
    }

    @Transactional
    public IssuedKey issue(AuthUser user, IssueRequest req) {
        if (req == null) {
            throw new ApiKeyException(HttpStatus.BAD_REQUEST, "요청 본문이 없어요");
        }
        String name = req.name() == null ? "" : req.name().strip();
        if (name.isEmpty() || name.length() > MAX_NAME) {
            throw new ApiKeyException(HttpStatus.BAD_REQUEST, "키 이름은 1~" + MAX_NAME + "자로 적어 주세요");
        }
        Set<ApiKeyScope> scopes = parseScopes(req.scopes());
        LocalDate today = LocalDate.now(clock.withZone(SEOUL));
        if (req.expiresOn() == null || !req.expiresOn().isAfter(today)
                || req.expiresOn().isAfter(today.plusDays(MAX_VALID_DAYS))) {
            throw new ApiKeyException(HttpStatus.BAD_REQUEST,
                    "만료일은 내일부터 " + MAX_VALID_DAYS + "일 안에서 골라 주세요");
        }
        int limit = req.rateLimitPerMin() == null ? DEFAULT_RATE_LIMIT : req.rateLimitPerMin();
        if (limit < 1 || limit > MAX_RATE_LIMIT) {
            throw new ApiKeyException(HttpStatus.BAD_REQUEST, "분당 호출 한도는 1~" + MAX_RATE_LIMIT + "회로 정해 주세요");
        }
        String prefix = KEY_START + token(9);
        String raw = prefix + "_" + token(32);
        LocalDateTime now = now();
        // 만료일 당일까지 쓸 수 있게 다음 날 0시(서울)를 만료 시각으로 둔다.
        LocalDateTime expiresAt = req.expiresOn().plusDays(1).atStartOfDay();
        GeneratedKeyHolder holder = new GeneratedKeyHolder();
        jdbc.update(con -> {
            var ps = con.prepareStatement("INSERT INTO tenant_api_key (tenant_id, enter_cd, key_name, key_prefix, key_hash,"
                    + " scopes, rate_limit_per_min, expires_at, created_by, created_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    new String[] {"key_id"});
            ps.setString(1, user.tenantId());
            ps.setString(2, user.enterCd());
            ps.setString(3, name);
            ps.setString(4, prefix);
            ps.setString(5, sha256(raw));
            ps.setString(6, ApiKeyScope.join(scopes));
            ps.setInt(7, limit);
            ps.setTimestamp(8, Timestamp.valueOf(expiresAt));
            ps.setString(9, user.loginId());
            ps.setTimestamp(10, Timestamp.valueOf(now));
            return ps;
        }, holder);
        long keyId = holder.getKey().longValue();
        return new IssuedKey(find(user, keyId).orElseThrow(), raw);
    }

    @Transactional
    public KeyView revoke(AuthUser user, long keyId) {
        KeyView key = find(user, keyId)
                .orElseThrow(() -> new ApiKeyException(HttpStatus.NOT_FOUND, "API 키를 찾을 수 없어요"));
        if (key.revokedAt() != null) {
            throw new ApiKeyException(HttpStatus.CONFLICT, "이미 폐기한 키예요");
        }
        jdbc.update("UPDATE tenant_api_key SET revoked_at = ?, revoked_by = ? WHERE key_id = ? AND tenant_id = ?"
                + " AND enter_cd = ? AND revoked_at IS NULL", Timestamp.valueOf(now()), user.loginId(), keyId,
                user.tenantId(), user.enterCd());
        return find(user, keyId).orElseThrow();
    }

    /** 키별 최근 호출 기록(최신 100건). 다른 고객사·법인 키는 404. */
    @Transactional(readOnly = true)
    public List<CallLog> calls(AuthUser user, long keyId) {
        if (find(user, keyId).isEmpty()) {
            throw new ApiKeyException(HttpStatus.NOT_FOUND, "API 키를 찾을 수 없어요");
        }
        return jdbc.query("SELECT called_at, http_method, request_uri, status_code, result_code, row_count, client_ip"
                + " FROM tenant_api_call_log WHERE key_id = ? AND tenant_id = ? AND enter_cd = ? ORDER BY log_id DESC"
                + " FETCH FIRST 100 ROWS ONLY", (rs, i) -> new CallLog(rs.getTimestamp(1).toLocalDateTime(),
                        rs.getString(2), rs.getString(3), rs.getInt(4), rs.getString(5),
                        (Integer) rs.getObject(6, Integer.class), rs.getString(7)), keyId, user.tenantId(),
                user.enterCd());
    }

    /**
     * Open API 요청의 키를 확인한다. 형식이 틀리거나 없는 키·해시가 다른 키는 {@link Authentication#unknown()}.
     * 폐기·만료 키, 법인 사용 중지·다른 고객사로 옮겨진 법인, 고객사 정지·해지·체험 종료는 principal 없이 사유와 함께 돌려준다.
     */
    @Transactional
    public Authentication authenticate(String rawKey) {
        if (rawKey == null || !KEY_FORMAT.matcher(rawKey).matches()) {
            return Authentication.unknown();
        }
        String prefix = rawKey.substring(0, PREFIX_LEN);
        record Row(long keyId, String tenantId, String enterCd, String hash, String scopes, int limit,
                LocalDateTime expiresAt, boolean revoked) {
        }
        List<Row> rows = jdbc.query("SELECT key_id, tenant_id, enter_cd, key_hash, scopes, rate_limit_per_min, expires_at,"
                + " revoked_at FROM tenant_api_key WHERE key_prefix = ?", (rs, i) -> new Row(rs.getLong(1),
                        rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5), rs.getInt(6),
                        rs.getTimestamp(7).toLocalDateTime(), rs.getTimestamp(8) != null), prefix);
        if (rows.isEmpty()) {
            return Authentication.unknown();
        }
        Row r = rows.get(0);
        // 상수 시간 비교(해시 값이 맞는지 시간 차로 알아내지 못하게).
        if (!MessageDigest.isEqual(r.hash().getBytes(StandardCharsets.US_ASCII),
                sha256(rawKey).getBytes(StandardCharsets.US_ASCII))) {
            return Authentication.unknown();
        }
        if (r.revoked()) {
            return new Authentication(null, r.keyId(), r.tenantId(), r.enterCd(), "REVOKED");
        }
        if (!now().isBefore(r.expiresAt())) {
            return new Authentication(null, r.keyId(), r.tenantId(), r.enterCd(), "EXPIRED");
        }
        // 세션과 같은 규칙: 법인 사용 중지, 법인의 고객사가 바뀜, 고객사 정지·해지·체험 종료(docs/saas-design.md 2.2)면 못 쓴다.
        if (!companies.allows(r.enterCd()) || !r.tenantId().equals(companies.tenantOf(r.enterCd()))
                || !companies.tenantUsable(r.tenantId())) {
            return new Authentication(null, r.keyId(), r.tenantId(), r.enterCd(), "TENANT_UNAVAILABLE");
        }
        jdbc.update("UPDATE tenant_api_key SET last_used_at = ? WHERE enter_cd = ? AND key_id = ?", Timestamp.valueOf(now()),
                r.enterCd(), r.keyId());
        ApiKeyPrincipal p = new ApiKeyPrincipal(r.keyId(), r.tenantId(), r.enterCd(), ApiKeyScope.parse(r.scopes()),
                r.limit());
        return new Authentication(p, r.keyId(), r.tenantId(), r.enterCd(), "OK");
    }

    /** 호출 감사 기록 한 건. 기록 실패가 응답을 바꾸지 않게 호출 쪽에서 예외를 삼킨다. */
    public void logCall(long keyId, String tenantId, String enterCd, String method, String uri, int status,
            String result, Integer rowCount, String clientIp) {
        String u = uri == null ? "" : uri;
        jdbc.update("INSERT INTO tenant_api_call_log (key_id, tenant_id, enter_cd, http_method, request_uri, status_code,"
                + " result_code, row_count, client_ip, called_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)", keyId, tenantId,
                enterCd, method, u.length() > 300 ? u.substring(0, 300) : u, status, result, rowCount, clientIp,
                Timestamp.valueOf(now()));
    }

    private Optional<KeyView> find(AuthUser user, long keyId) {
        LocalDateTime now = now();
        return jdbc.query("SELECT " + VIEW_COLUMNS + " FROM tenant_api_key WHERE tenant_id = ? AND enter_cd = ? AND key_id = ?",
                (rs, i) -> view(rs, now), user.tenantId(), user.enterCd(), keyId).stream().findFirst();
    }

    private static KeyView view(java.sql.ResultSet rs, LocalDateTime now) throws java.sql.SQLException {
        LocalDateTime expiresAt = rs.getTimestamp(7).toLocalDateTime();
        Timestamp revoked = rs.getTimestamp(10);
        Timestamp used = rs.getTimestamp(11);
        String status = revoked != null ? "REVOKED" : now.isBefore(expiresAt) ? "ACTIVE" : "EXPIRED";
        return new KeyView(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getString(4),
                ApiKeyScope.parse(rs.getString(5)).stream().map(Enum::name).toList(), rs.getInt(6), expiresAt,
                rs.getString(8), rs.getTimestamp(9).toLocalDateTime(), revoked == null ? null : revoked.toLocalDateTime(),
                used == null ? null : used.toLocalDateTime(), status);
    }

    static Set<ApiKeyScope> parseScopes(List<String> codes) {
        if (codes == null || codes.isEmpty()) {
            throw new ApiKeyException(HttpStatus.BAD_REQUEST, "권한 범위를 하나 이상 골라 주세요");
        }
        Set<ApiKeyScope> out = new java.util.LinkedHashSet<>();
        for (String c : codes) {
            ApiKeyScope s = java.util.Arrays.stream(ApiKeyScope.values()).filter(v -> v.name().equals(c)).findFirst()
                    .orElseThrow(() -> new ApiKeyException(HttpStatus.BAD_REQUEST, "모르는 권한 범위예요"));
            out.add(s);
        }
        return out;
    }

    private LocalDateTime now() {
        return LocalDateTime.now(clock.withZone(SEOUL));
    }

    private String token(int bytes) {
        byte[] b = new byte[bytes];
        random.nextBytes(b);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(b);
    }

    static String sha256(String raw) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(raw.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
