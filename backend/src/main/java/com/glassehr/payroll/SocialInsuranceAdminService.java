package com.glassehr.payroll;

import com.glassehr.auth.AuthUser;
import com.glassehr.payroll.AccidentRateStore.Row;
import com.glassehr.payroll.AccidentRateStore.Site;
import com.glassehr.tenant.EnterSettingKey;
import com.glassehr.tenant.EnterSettingService;
import com.glassehr.tenant.EnterSettingMissingException;
import java.math.BigDecimal;
import java.sql.Date;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 급여관리 &gt; 4대보험 관리(2026-12-27). 1단계: 보험별 요율 조회(읽기 전용, legal_rate)와 사업장별 산재보험료율.
 *
 * <p>요율은 법령 데이터(seed/legal_rate_social_insurance.sql)라 회사가 고치지 않는다 — 기준일에 계산에 쓰이는 값을 보여 줄 뿐이다.
 * 산재보험료율은 사업종류·개별실적 등으로 사업장마다 달라 회사가 근로복지공단이 알려 준 최종 요율(‰)을 넣는다.
 */
@Service
public class SocialInsuranceAdminService {

    /** 요율 조회에 보이는 보험(legal_rate 항목 코드의 앞부분). 고용안정은 EMPLOYMENT_ 에 들어 있다. */
    static final List<String> GROUPS = List.of("NATIONAL_PENSION", "HEALTH", "LONG_TERM_CARE", "EMPLOYMENT",
            "INDUSTRIAL_ACCIDENT");
    static final int NAME_MAX = 100;
    static final int CODE_MAX = 20;
    static final int MEMO_MAX = 200;
    static final BigDecimal RATE_LIMIT = BigDecimal.valueOf(1000);

    /** source = LEGAL(법령 데이터) 또는 COMPANY(법령 값이 없어 회사 임시 기준값을 씀, 2026-12-28). 값이 없으면 null. */
    public record RateView(String group, String itemCode, String itemName, BigDecimal value, String unit,
            LocalDate effectiveFrom, LocalDate effectiveUntil, String legalBasis, String sourceUrl, String source) {
    }

    /** stabilityTier: 회사 설정 고용안정 구간(1~4, 없으면 null). overrides = 회사 임시 기준값 전체. */
    public record RatesView(LocalDate date, Integer stabilityTier, List<RateView> rates,
            List<RateOverrideStore.Row> overrides) {
    }

    /** 회사 임시 기준값 저장 요청. effectiveTo 는 마지막 적용일(포함), 없으면 계속. */
    public record OverrideRequest(String itemCode, BigDecimal value, LocalDate effectiveFrom, LocalDate effectiveTo,
            String memo) {
    }

    static final java.util.regex.Pattern OVERRIDE_CODE = java.util.regex.Pattern
            .compile("^(NATIONAL_PENSION|HEALTH|LONG_TERM_CARE|EMPLOYMENT|INDUSTRIAL_ACCIDENT)_[A-Z0-9_]+$");

    public record AccidentView(List<Site> sites, List<Row> rates) {
    }

    /** 귀속월 공단 고지 금액(사원별·보험별 합계)과 회사 공제 방식(0 계산, 1 고지 금액). */
    public record NoticeView(YearMonth month, int mode, List<InsuranceNoticeStore.Total> totals,
            List<InsuranceNoticeStore.Notice> rows) {
    }

    public record AccidentRequest(String siteCode, String industryCode, String industryName, BigDecimal industryRate,
            BigDecimal commuteRate, LocalDate effectiveFrom, LocalDate effectiveTo, String memo) {
    }

    private final JdbcTemplate jdbc;
    private final AccidentRateStore store;
    private final EnterSettingService settings;
    private final InsuranceNoticeStore notices;
    private RateOverrideStore overrides;

    public SocialInsuranceAdminService(JdbcTemplate jdbc, AccidentRateStore store, EnterSettingService settings,
            InsuranceNoticeStore notices) {
        this.jdbc = jdbc;
        this.store = store;
        this.settings = settings;
        this.notices = notices;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setOverrides(RateOverrideStore overrides) {
        this.overrides = overrides;
    }

    /** 회사 공제 방식(값이 없으면 0 = 계산). */
    int noticeMode(String enterCd, LocalDate day) {
        try {
            return settings.value(enterCd, EnterSettingKey.PAY_INSURANCE_NOTICE_MODE, day);
        } catch (EnterSettingMissingException e) {
            return 0;
        }
    }

    @Transactional(readOnly = true)
    public NoticeView notices(AuthUser user, YearMonth month) {
        return new NoticeView(month, noticeMode(user.enterCd(), month.atEndOfMonth()), notices.totals(user.enterCd(), month),
                notices.list(user.enterCd(), month));
    }

    @Transactional
    public int deleteNoticeMonth(AuthUser user, YearMonth month) {
        return notices.deleteMonth(user.enterCd(), month);
    }

    /** 기준일 4대보험 요율·기준값. 그날 값이 없는 항목도 value=null 로 보인다(계산하면 그 보험은 경고로 남는다). */
    @Transactional(readOnly = true)
    public RatesView rates(AuthUser user, LocalDate date) {
        StringBuilder where = new StringBuilder();
        for (String g : GROUPS) {
            where.append(where.isEmpty() ? "" : " OR ").append("i.item_code LIKE '").append(g).append("\\_%' ESCAPE '\\'");
        }
        List<RateView> out = new ArrayList<>(jdbc.query("SELECT i.item_code, i.item_name, r.rate_value, r.unit,"
                + " r.effective_from, r.effective_to, r.legal_basis, r.source_url FROM legal_rate_item i"
                + " LEFT JOIN legal_rate r ON r.item_code = i.item_code AND r.effective_from <= ?"
                + " AND (r.effective_to IS NULL OR r.effective_to > ?) WHERE " + where + " ORDER BY i.item_code",
                (rs, n) -> {
                    String code = rs.getString(1);
                    Date from = rs.getDate(5);
                    Date to = rs.getDate(6);
                    BigDecimal value = rs.getBigDecimal(3);
                    return new RateView(group(code), code, rs.getString(2), value, rs.getString(4),
                            // legal_rate 는 [시작, 종료) 반개구간 — 화면에는 마지막 적용일(종료일 전날)을 보인다
                            from == null ? null : from.toLocalDate(), to == null ? null : to.toLocalDate().minusDays(1),
                            rs.getString(7), rs.getString(8), value == null ? null : "LEGAL");
                }, Date.valueOf(date), Date.valueOf(date)));
        List<RateOverrideStore.Row> all = overrides == null ? List.of() : overrides.list(user.enterCd());
        // 법령 값이 없는 날에만 회사 임시 기준값을 보인다(계산과 같은 순서). 법령 항목 자체가 없으면 줄을 더한다.
        for (RateOverrideStore.Row o : all) {
            if (!o.covers(date)) {
                continue;
            }
            int i = indexOf(out, o.itemCode());
            if (i < 0) {
                out.add(new RateView(group(o.itemCode()), o.itemCode(), SocialInsuranceCalculator.label(o.itemCode()),
                        o.value(), null, o.effectiveFrom(), o.effectiveTo(), "회사 임시 기준값: " + o.memo(), null, "COMPANY"));
            } else if (out.get(i).value() == null) {
                RateView v = out.get(i);
                out.set(i, new RateView(v.group(), v.itemCode(), v.itemName(), o.value(), v.unit(), o.effectiveFrom(),
                        o.effectiveTo(), "회사 임시 기준값: " + o.memo(), null, "COMPANY"));
            }
        }
        // 법령 항목과 회사 임시 값이 모두 없어도 계산에 필요한 항목을 처음 등록할 수 있게 한다.
        for (String code : SocialInsuranceCalculator.supplementaryRateCodes()) {
            if (indexOf(out, code) < 0) {
                out.add(new RateView(group(code), code, SocialInsuranceCalculator.label(code),
                        null, null, null, null, null, null, null));
            }
        }
        out.sort((a, b) -> GROUPS.indexOf(a.group()) != GROUPS.indexOf(b.group())
                ? GROUPS.indexOf(a.group()) - GROUPS.indexOf(b.group()) : a.itemCode().compareTo(b.itemCode()));
        Integer tier;
        try {
            tier = settings.value(user.enterCd(), EnterSettingKey.PAY_EI_STABILITY_TIER, date);
        } catch (EnterSettingMissingException e) {
            tier = null;
        }
        return new RatesView(date, tier, out, all);
    }

    private static int indexOf(List<RateView> rows, String code) {
        for (int i = 0; i < rows.size(); i++) {
            if (rows.get(i).itemCode().equals(code)) {
                return i;
            }
        }
        return -1;
    }

    /** 회사 임시 기준값 추가. 같은 항목의 기간이 겹치면 409. */
    @Transactional
    public RateOverrideStore.Row addOverride(AuthUser user, OverrideRequest req) {
        if (req == null) {
            throw PayrollInputException.badRequest("임시 기준값을 보내 주세요");
        }
        String code = req.itemCode() == null ? "" : req.itemCode().strip().toUpperCase(java.util.Locale.ROOT);
        if (!OVERRIDE_CODE.matcher(code).matches() || code.length() > 64) {
            throw PayrollInputException.badRequest("4대보험 기준값 항목 코드를 골라 주세요");
        }
        if (req.value() == null || req.value().signum() < 0 || req.value().stripTrailingZeros().scale() > 6) {
            throw PayrollInputException.badRequest("값은 0 이상, 소수 여섯째 자리까지 써 주세요");
        }
        if ((code.equals("NATIONAL_PENSION_BASE_MIN") || code.equals("NATIONAL_PENSION_BASE_MAX"))
                && req.value().stripTrailingZeros().scale() > 0) {
            throw PayrollInputException.badRequest("국민연금 기준소득월액 상하한은 원 단위 정수로 넣어 주세요");
        }
        if ((code.endsWith("_LOSS_LOOKBACK_DAYS") || code.endsWith("_ACQUIRE_MONTH_DAY")
                || code.endsWith("_AGE") || code.endsWith("_CONTINUOUS_MONTHS"))
                && req.value().stripTrailingZeros().scale() > 0) {
            throw PayrollInputException.badRequest("일수·취득일·나이·개월 수는 정수로 넣어 주세요");
        }
        if (code.endsWith("_TRUNC_UNIT") && req.value().signum() == 0) {
            throw PayrollInputException.badRequest("끝수 처리 단위는 0보다 커야 해요");
        }
        if (req.effectiveFrom() == null) {
            throw PayrollInputException.badRequest("적용 시작일을 넣어 주세요");
        }
        if (req.effectiveTo() != null && req.effectiveTo().isBefore(req.effectiveFrom())) {
            throw PayrollInputException.badRequest("적용 종료일은 시작일보다 앞일 수 없어요");
        }
        String memo = req.memo() == null ? "" : req.memo().strip();
        if (memo.isEmpty() || memo.length() > MEMO_MAX) {
            throw PayrollInputException.badRequest("출처 메모를 1~" + MEMO_MAX + "자로 써 주세요(예: 2027년 장기요양위원회 의결)");
        }
        overrides.lockEnter(user.enterCd());
        LocalDate to = req.effectiveTo() == null ? LocalDate.MAX : req.effectiveTo();
        for (RateOverrideStore.Row o : overrides.forItem(user.enterCd(), code)) {
            LocalDate oTo = o.effectiveTo() == null ? LocalDate.MAX : o.effectiveTo();
            if (!o.effectiveFrom().isAfter(to) && !req.effectiveFrom().isAfter(oTo)) {
                throw PayrollInputException.conflict("같은 항목의 임시 기준값 기간(" + o.effectiveFrom() + "~"
                        + (o.effectiveTo() == null ? "" : o.effectiveTo()) + ")과 겹쳐요");
            }
        }
        long id = overrides.insert(user.enterCd(), new RateOverrideStore.Row(0L, code, req.value(), req.effectiveFrom(),
                req.effectiveTo(), memo, user.loginId()), user.loginId());
        return overrides.find(user.enterCd(), id).orElseThrow();
    }

    @Transactional
    public void deleteOverride(AuthUser user, long id) {
        if (overrides.delete(user.enterCd(), id) == 0) {
            throw PayrollInputException.notFound("임시 기준값을 찾을 수 없어요");
        }
    }

    /** 항목 코드의 보험. LONG_TERM_CARE 가 HEALTH 보다 먼저 맞아야 하는 일은 없다(접두어가 겹치지 않음). */
    static String group(String code) {
        for (String g : GROUPS) {
            if (code.startsWith(g + "_")) {
                return g;
            }
        }
        return "OTHER";
    }

    @Transactional(readOnly = true)
    public AccidentView accidentRates(AuthUser user) {
        return new AccidentView(store.sites(user.enterCd()), store.list(user.enterCd()));
    }

    @Transactional
    public Row createAccident(AuthUser user, AccidentRequest req) {
        Row r = validate(user.enterCd(), 0L, req);
        long id = store.insert(user.enterCd(), r, user.loginId());
        return store.find(user.enterCd(), id).orElseThrow();
    }

    @Transactional
    public Row updateAccident(AuthUser user, long rateId, AccidentRequest req) {
        store.find(user.enterCd(), rateId).orElseThrow(() -> PayrollInputException.notFound("산재보험료율을 찾을 수 없어요"));
        Row r = validate(user.enterCd(), rateId, req);
        store.update(user.enterCd(), r, user.loginId());
        return store.find(user.enterCd(), rateId).orElseThrow();
    }

    @Transactional
    public void deleteAccident(AuthUser user, long rateId) {
        if (store.delete(user.enterCd(), rateId) == 0) {
            throw PayrollInputException.notFound("산재보험료율을 찾을 수 없어요");
        }
    }

    private Row validate(String enterCd, long rateId, AccidentRequest req) {
        if (req == null) {
            throw PayrollInputException.badRequest("내용이 없어요");
        }
        String site = req.siteCode() == null ? "" : req.siteCode().strip();
        if (!store.lockActiveSite(enterCd, site)) {
            throw PayrollInputException.badRequest("사용 중인 사업장을 골라 주세요");
        }
        String name = req.industryName() == null ? "" : req.industryName().strip();
        if (name.isEmpty() || name.length() > NAME_MAX) {
            throw PayrollInputException.badRequest("사업종류 이름은 1~" + NAME_MAX + "자로 써 주세요");
        }
        String code = req.industryCode() == null || req.industryCode().isBlank() ? null : req.industryCode().strip();
        if (code != null && code.length() > CODE_MAX) {
            throw PayrollInputException.badRequest("사업종류 코드는 " + CODE_MAX + "자까지예요");
        }
        BigDecimal rate = req.industryRate();
        BigDecimal commute = req.commuteRate() == null ? BigDecimal.ZERO : req.commuteRate();
        if (rate == null || rate.signum() < 0 || rate.compareTo(RATE_LIMIT) >= 0 || rate.scale() > 4
                || commute.signum() < 0 || commute.compareTo(RATE_LIMIT) >= 0 || commute.scale() > 4) {
            throw PayrollInputException.badRequest("요율은 0 이상 1000 미만 천분율(‰)로, 소수 넷째 자리까지 써 주세요");
        }
        if (req.effectiveFrom() == null) {
            throw PayrollInputException.badRequest("적용 시작일을 넣어 주세요");
        }
        if (req.effectiveTo() != null && req.effectiveTo().isBefore(req.effectiveFrom())) {
            throw PayrollInputException.badRequest("적용 종료일은 시작일과 같거나 뒤여야 해요");
        }
        String memo = req.memo() == null || req.memo().isBlank() ? null : req.memo().strip();
        if (memo != null && memo.length() > MEMO_MAX) {
            throw PayrollInputException.badRequest("메모는 " + MEMO_MAX + "자까지예요");
        }
        LocalDate to = req.effectiveTo() == null ? LocalDate.MAX : req.effectiveTo();
        for (Row o : store.forSite(enterCd, site)) {
            LocalDate oTo = o.effectiveTo() == null ? LocalDate.MAX : o.effectiveTo();
            if (o.rateId() != rateId && !o.effectiveFrom().isAfter(to) && !req.effectiveFrom().isAfter(oTo)) {
                throw PayrollInputException.conflict("같은 사업장에 기간이 겹치는 요율이 있어요(" + o.effectiveFrom() + "~"
                        + (o.effectiveTo() == null ? "" : o.effectiveTo()) + "). 앞 기간의 종료일을 먼저 넣어 주세요");
            }
        }
        return new Row(rateId, site, null, code, name, rate, commute, req.effectiveFrom(), req.effectiveTo(), memo);
    }
}
