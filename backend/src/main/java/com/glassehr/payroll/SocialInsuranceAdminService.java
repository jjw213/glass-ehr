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

    public record RateView(String group, String itemCode, String itemName, BigDecimal value, String unit,
            LocalDate effectiveFrom, LocalDate effectiveUntil, String legalBasis, String sourceUrl) {
    }

    /** stabilityTier: 회사 설정 고용안정 구간(1~4, 없으면 null). */
    public record RatesView(LocalDate date, Integer stabilityTier, List<RateView> rates) {
    }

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

    public SocialInsuranceAdminService(JdbcTemplate jdbc, AccidentRateStore store, EnterSettingService settings,
            InsuranceNoticeStore notices) {
        this.jdbc = jdbc;
        this.store = store;
        this.settings = settings;
        this.notices = notices;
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
                    return new RateView(group(code), code, rs.getString(2), rs.getBigDecimal(3), rs.getString(4),
                            // legal_rate 는 [시작, 종료) 반개구간 — 화면에는 마지막 적용일(종료일 전날)을 보인다
                            from == null ? null : from.toLocalDate(), to == null ? null : to.toLocalDate().minusDays(1),
                            rs.getString(7), rs.getString(8));
                }, Date.valueOf(date), Date.valueOf(date)));
        out.sort((a, b) -> GROUPS.indexOf(a.group()) != GROUPS.indexOf(b.group())
                ? GROUPS.indexOf(a.group()) - GROUPS.indexOf(b.group()) : a.itemCode().compareTo(b.itemCode()));
        Integer tier;
        try {
            tier = settings.value(user.enterCd(), EnterSettingKey.PAY_EI_STABILITY_TIER, date);
        } catch (EnterSettingMissingException e) {
            tier = null;
        }
        return new RatesView(date, tier, out);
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
