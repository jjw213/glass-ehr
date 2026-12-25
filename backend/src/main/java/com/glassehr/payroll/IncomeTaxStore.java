package com.glassehr.payroll;

import java.math.BigDecimal;
import java.sql.Date;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * 간이세액표(pay_income_tax_table, V138, #419) 조회. 법령 데이터라 법인 조건이 없다(legal_rate 와 같음).
 * 표 버전은 [effective_from, effective_to), 구간은 [income_from, income_to) 이다(시드 주석).
 */
@Repository
public class IncomeTaxStore {

    private final JdbcTemplate jdbc;

    public IncomeTaxStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** 기준일(지급일)에 유효한 표. 행이 하나도 없으면 비어 있다. */
    public Optional<IncomeTaxCalculator.Table> table(LocalDate asOf) {
        Date d = Date.valueOf(asOf);
        Integer max = jdbc.queryForObject("SELECT MAX(family_count) FROM pay_income_tax_table"
                + " WHERE effective_from <= ? AND (effective_to IS NULL OR effective_to > ?)", Integer.class, d, d);
        if (max == null) {
            return Optional.empty();
        }
        int maxFamily = max;
        return Optional.of(new IncomeTaxCalculator.Table() {
            @Override
            public Optional<Long> tax(BigDecimal income, int familyCount) {
                List<Long> rows = jdbc.queryForList("SELECT tax_amount FROM pay_income_tax_table"
                        + " WHERE effective_from <= ? AND (effective_to IS NULL OR effective_to > ?)"
                        + " AND family_count = ? AND income_from <= ? AND income_to > ?", Long.class, d, d,
                        familyCount, income, income);
                if (rows.size() > 1) {
                    throw new IllegalStateException("간이세액표 구간이 겹쳐요(기준일 " + asOf + ")");
                }
                return rows.stream().findFirst();
            }

            @Override
            public int maxFamily() {
                return maxFamily;
            }
        });
    }

    /** 원천징수 비율 선택지 legal_rate 키(INCOME_TAX_WITHHOLDING_RATIO_*). 값은 LegalRateService 로 기준일에 읽는다. */
    public List<String> ratioKeys() {
        return jdbc.queryForList("SELECT item_code FROM legal_rate_item WHERE item_code LIKE ? ESCAPE '\\'"
                + " ORDER BY item_code", String.class, IncomeTaxCalculator.RATIO_KEY_PREFIX.replace("_", "\\_") + "%");
    }
}
