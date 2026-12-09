package com.glassehr.attendance;

import com.glassehr.attendance.StatutoryLeaveRules.MaternityRates;
import com.glassehr.attendance.StatutoryLeaveRules.SpouseRates;
import com.glassehr.legalrate.LegalRateItem;
import com.glassehr.legalrate.LegalRateRow;
import com.glassehr.legalrate.LegalRateService;
import java.time.LocalDate;
import java.util.Objects;
import java.util.Optional;
import org.springframework.stereotype.Component;

/**
 * 법정휴가(#36) 기준값을 legal_rate 에서 적용일 기준으로 읽는다(docs/legal-rate-design.md 조회 계약).
 * 꼭 있어야 하는 값이 없으면 {@link com.glassehr.legalrate.LegalRateException} — 기본값을 쓰지 않는다.
 * 시행 전이라 아직 없는 기준(미숙아 일수, 배우자 출산휴가 산전 사용, 법정 유급 일수가 없는 휴가)은 null·0으로 돌려준다.
 */
@Component
public class StatutoryLeaveLegalRates {

    private final LegalRateService legalRates;

    public StatutoryLeaveLegalRates(LegalRateService legalRates) {
        this.legalRates = legalRates;
    }

    /** 근로기준법 제74조 제1항. */
    public MaternityRates maternity(LocalDate date) {
        return new MaternityRates(whole(LegalRateItem.MATERNITY_LEAVE_DAYS, date),
                whole(LegalRateItem.MATERNITY_LEAVE_POSTNATAL_MIN_DAYS, date),
                whole(LegalRateItem.MATERNITY_LEAVE_MULTIPLE_DAYS, date),
                whole(LegalRateItem.MATERNITY_LEAVE_POSTNATAL_MIN_MULTIPLE_DAYS, date),
                optional(LegalRateItem.MATERNITY_LEAVE_PREMATURE_DAYS, date));
    }

    /** 근로기준법 제74조 제4항: 출산전후휴가 중 최초 유급 일수(다태아 별도). */
    public int maternityPaidDays(LocalDate date, boolean multipleBirth) {
        return whole(multipleBirth ? LegalRateItem.MATERNITY_LEAVE_MULTIPLE_PAID_DAYS
                : LegalRateItem.MATERNITY_LEAVE_PAID_DAYS, date);
    }

    /** 남녀고용평등법 제18조의2 제1항·제3항·제4항. */
    public SpouseRates spouse(LocalDate date) {
        return new SpouseRates(whole(LegalRateItem.SPOUSE_MATERNITY_LEAVE_DAYS, date),
                whole(LegalRateItem.SPOUSE_MATERNITY_LEAVE_CLAIM_DAYS, date),
                whole(LegalRateItem.SPOUSE_MATERNITY_LEAVE_SPLIT_COUNT, date),
                optional(LegalRateItem.SPOUSE_MATERNITY_LEAVE_PRENATAL_START_DAYS, date));
    }

    /** 조회일에 적용되는 배우자 출산휴가 청구·사용기한 기준의 시행일. 부칙 적용 대상을 판정할 때 사용한다. */
    public LocalDate spouseClaimDaysEffectiveFrom(LocalDate date) {
        return legalRates.getEffective(LegalRateItem.SPOUSE_MATERNITY_LEAVE_CLAIM_DAYS, date).effectiveFrom();
    }

    /** 남녀고용평등법 제18조의2 제1항: 배우자 출산휴가 유급 일수. */
    public int spousePaidDays(LocalDate date) {
        return whole(LegalRateItem.SPOUSE_MATERNITY_LEAVE_PAID_DAYS, date);
    }

    /** 근로기준법 제73조: 월 생리휴가 일수. */
    public int menstrualDaysPerMonth(LocalDate date) {
        return whole(LegalRateItem.MENSTRUAL_LEAVE_DAYS_PER_MONTH, date);
    }

    /** 남녀고용평등법 제22조의2 제4항 제2호: 가족돌봄휴가 연간 일수. */
    public int familyCareDaysPerYear(LocalDate date) {
        return whole(LegalRateItem.FAMILY_CARE_LEAVE_DAYS_PER_YEAR, date);
    }

    /** 같은 항 제1호: 가족돌봄휴직 연간 일수(가족돌봄휴가 포함). */
    public int familyCareLeaveOfAbsenceDaysPerYear(LocalDate date) {
        return whole(LegalRateItem.FAMILY_CARE_LEAVE_OF_ABSENCE_DAYS_PER_YEAR, date);
    }

    /** 가족돌봄휴가 유급 일수. 제22조의2는 법정 유급 일수를 정하지 않아 미등록이면 0(docs/legal-rate-seed-sources.md). */
    public int familyCarePaidDays(LocalDate date) {
        Integer v = optional(LegalRateItem.FAMILY_CARE_LEAVE_PAID_DAYS, date);
        return v == null ? 0 : v;
    }

    private int whole(LegalRateItem item, LocalDate date) {
        Objects.requireNonNull(date, "date");
        return exact(legalRates.getEffective(item, date));
    }

    private Integer optional(LegalRateItem item, LocalDate date) {
        Objects.requireNonNull(date, "date");
        Optional<LegalRateRow> row = legalRates.findEffective(item.code(), date);
        if (row.isPresent() && !item.unit().equals(row.get().unit())) {
            // 단위가 다르면 getEffective 가 UNIT_MISMATCH 예외를 낸다.
            legalRates.getEffective(item, date);
        }
        return row.map(StatutoryLeaveLegalRates::exact).orElse(null);
    }

    private static int exact(LegalRateRow row) {
        try {
            return row.rateValue().intValueExact();
        } catch (ArithmeticException e) {
            throw new IllegalStateException("기준값은 정수여야 해요: " + row.itemCode() + " " + row.effectiveFrom());
        }
    }
}
