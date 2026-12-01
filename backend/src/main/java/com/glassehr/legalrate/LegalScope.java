package com.glassehr.legalrate;

import com.glassehr.tenant.EnterSettingKey;
import com.glassehr.tenant.EnterSettingService;
import java.time.LocalDate;
import java.util.List;
import java.util.Objects;
import org.springframework.stereotype.Service;

/**
 * 규모별 법령 적용 판정 (#170, docs/saas-design.md 3장 T3).
 *
 * <p>근로기준법 제11조(상시 5명 이상 사업에 적용, 4명 이하는 시행령 제7조·별표 1의 규정만 적용)처럼
 * 조항마다 적용되는 최소 사업장 규모가 다르다. 그 하한과 시행일은 법정 기준이므로 코드에 쓰지 않고
 * legal_scope(조항 키·적용시작일 기준, V055)에서 읽고, 그 법인의 그 날짜 상시근로자 수
 * (법인 설정 {@link EnterSettingKey#WORKPLACE_REGULAR_HEADCOUNT}, #131)가 하한 이상이면 적용한다.
 * 실제 하한·시행일은 seed/legal_rate_scope.sql(법령 데이터 PR #188)에 있다.
 *
 * <p>그 키의 첫 시행일 전이면 적용하지 않는다(false). 예: 법률 제15513호 부칙 제1조제4항제1호에 따라
 * 공휴일 유급(제55조제2항)은 2020-01-01 전에는 300명 이상 사업에도 적용되지 않는다 —
 * tests/legal-fixtures/legal-scope.csv 의 '첫 시행일 전날 = N' 정답과 같다.
 * 그 밖에 조회일에 기준 행이 없으면(키에 시드가 없음 등) {@link LegalScopeException} — 기본값으로 판정하지 않는다.
 */
@Service
public class LegalScope {

    private final LegalScopeMapper mapper;
    private final EnterSettingService settings;

    public LegalScope(LegalScopeMapper mapper, EnterSettingService settings) {
        this.mapper = mapper;
        this.settings = settings;
    }

    /** 그 날짜에 그 법인에 조항이 적용되면 true. 법인은 호출자가 세션에서 꺼낸 값을 넘긴다. */
    public boolean applies(LegalScopeKey key, String enterCd, LocalDate asOfDate) {
        Objects.requireNonNull(enterCd, "enterCd");
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(asOfDate, "asOfDate");
        LocalDate first = mapper.findFirstEffectiveFrom(key.name());
        if (first != null && asOfDate.isBefore(first)) {
            return false;
        }
        LegalScopeRow row = effective(key, asOfDate);
        return settings.value(enterCd, EnterSettingKey.WORKPLACE_REGULAR_HEADCOUNT, asOfDate) >= row.minHeadcount();
    }

    /** 조회일에 유효한 기준 1건. 0건이면 NOT_FOUND, 2건 이상이면 OVERLAPPING. */
    public LegalScopeRow effective(LegalScopeKey key, LocalDate asOfDate) {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(asOfDate, "asOfDate");
        // 매퍼 결과를 그대로 믿지 않고 반개구간을 다시 확인한다.
        List<LegalScopeRow> rows = mapper.findEffective(key.name(), asOfDate).stream()
                .filter(r -> r.isEffectiveOn(asOfDate))
                .toList();
        if (rows.isEmpty()) {
            throw new LegalScopeException(LegalScopeException.Reason.NOT_FOUND, key, asOfDate, 0);
        }
        if (rows.size() > 1) {
            throw new LegalScopeException(LegalScopeException.Reason.OVERLAPPING, key, asOfDate, rows.size());
        }
        LegalScopeRow row = rows.get(0);
        if (row.minHeadcount() < 1) {
            throw new IllegalStateException("적용 규모 하한은 1 이상이어야 해요: " + key + " " + row.effectiveFrom());
        }
        return row;
    }
}
