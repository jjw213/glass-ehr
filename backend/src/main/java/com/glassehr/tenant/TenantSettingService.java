package com.glassehr.tenant;

import com.glassehr.tenant.EnterSettingService.SettingException;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 고객사 설정(#172, docs/saas-design.md 3장). 로그인 실패 잠금처럼 고객사 단위로 정하는 운영 설정이다.
 * <ul>
 *   <li>고객사 값: tenant 의 설정 열(V056). NULL 이면 서버 설정값(application.yml) — 서버 값은 새 고객사의 기본값으로만 쓴다.</li>
 *   <li>tenantId 는 늘 세션의 현재 고객사(또는 로그인하려는 법인의 고객사)다. 요청 본문·쿼리로 받지 않는다.</li>
 * </ul>
 * 적용시작일 이력은 두지 않는다: 로그인 잠금은 지난 날짜로 다시 계산하는 값이 아니고, 저장하는 즉시 다음 로그인부터 쓴다.
 */
@Service
public class TenantSettingService {

    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");

    /** 화면용 한 키. custom = 고객사 값이 있음(false 면 value = 기본값). */
    public record SettingView(String key, String label, String unit, int min, int max, int defaultValue, int value,
            boolean custom) {
    }

    /** 고객사 설정 전체와 마지막 변경자. */
    public record SettingsView(List<SettingView> settings, String updatedBy) {
    }

    /** value 는 정수만(1.5 같은 소수는 버리지 않고 거부한다). */
    public record UpdateRequest(BigDecimal value) {
    }

    private final TenantSettingRepository repo;
    private final Map<TenantSettingKey, Integer> defaults;
    private final Clock clock;

    @Autowired
    public TenantSettingService(TenantSettingRepository repo,
            @Value("${glassehr.auth.max-failed-attempts:5}") int maxFailedAttempts,
            @Value("${glassehr.auth.lock-duration:30m}") Duration lockDuration) {
        this(repo, Map.of(TenantSettingKey.AUTH_MAX_FAILED_ATTEMPTS, maxFailedAttempts,
                TenantSettingKey.AUTH_LOCK_MINUTES, wholeMinutes(lockDuration)), Clock.system(SEOUL));
    }

    /** 기본값이 키 범위 밖이면 서버가 시작하지 않는다. 테스트는 기본값을 직접 준다. */
    public TenantSettingService(TenantSettingRepository repo, Map<TenantSettingKey, Integer> defaults, Clock clock) {
        Map<TenantSettingKey, Integer> m = new EnumMap<>(TenantSettingKey.class);
        for (TenantSettingKey k : TenantSettingKey.values()) {
            Integer d = defaults.get(k);
            if (d == null || !k.inRange(d)) {
                throw new IllegalArgumentException(
                        "고객사 설정 " + k.name() + " 기본값은 " + k.min + "~" + k.max + k.unit + " 이어야 해요: " + d);
            }
            m.put(k, d);
        }
        this.repo = repo;
        this.defaults = m;
        this.clock = clock.withZone(SEOUL);
    }

    private static int wholeMinutes(Duration d) {
        if (d.isNegative() || d.toSecondsPart() != 0 || d.toNanosPart() != 0 || d.toMinutes() > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("glassehr.auth.lock-duration 은 분 단위여야 해요: " + d);
        }
        return (int) d.toMinutes();
    }

    /** 그 고객사의 값. 고객사 값이 없거나 고객사를 모르면(null) 기본값. */
    @Transactional(readOnly = true)
    public int value(String tenantId, TenantSettingKey key) {
        if (tenantId == null) {
            return defaults.get(key);
        }
        return repo.find(tenantId, key).orElseGet(() -> defaults.get(key));
    }

    /** 로그인 잠금 시간. */
    public Duration lockDuration(String tenantId) {
        return Duration.ofMinutes(value(tenantId, TenantSettingKey.AUTH_LOCK_MINUTES));
    }

    @Transactional(readOnly = true)
    public SettingsView list(String tenantId) {
        TenantSettingRepository.Row row = repo.findRow(tenantId)
                .orElseThrow(() -> new SettingException(HttpStatus.NOT_FOUND, "고객사를 찾을 수 없어요"));
        return view(row);
    }

    private SettingsView view(TenantSettingRepository.Row row) {
        List<SettingView> out = new ArrayList<>();
        for (TenantSettingKey k : TenantSettingKey.values()) {
            Integer v = row.values().get(k);
            int def = defaults.get(k);
            out.add(new SettingView(k.name(), k.label, k.unit, k.min, k.max, def, v == null ? def : v, v != null));
        }
        return new SettingsView(out, row.updatedBy());
    }

    /** 값을 저장한다. 범위 밖·소수는 400, 없는 키는 404. 같은 값이면 아무것도 하지 않는다. */
    @Transactional
    public SettingsView update(String tenantId, String keyName, UpdateRequest req, String actor) {
        TenantSettingKey key = TenantSettingKey.parse(keyName)
                .orElseThrow(() -> new SettingException(HttpStatus.NOT_FOUND, "없는 설정이에요: " + keyName));
        if (req == null || req.value() == null || req.value().stripTrailingZeros().scale() > 0
                || req.value().compareTo(BigDecimal.valueOf(key.min)) < 0
                || req.value().compareTo(BigDecimal.valueOf(key.max)) > 0) {
            throw new SettingException(HttpStatus.BAD_REQUEST,
                    key.label + "은(는) " + key.min + "~" + key.max + key.unit + " 사이 정수로 넣어 주세요");
        }
        int value = req.value().intValueExact();
        TenantSettingRepository.Row row = repo.lockRow(tenantId)
                .orElseThrow(() -> new SettingException(HttpStatus.NOT_FOUND, "고객사를 찾을 수 없어요"));
        if (!Optional.ofNullable(row.values().get(key)).map(v -> v == value).orElse(false)) {
            repo.update(tenantId, key, value, actor, LocalDateTime.now(clock));
        }
        return list(tenantId);
    }
}
