package com.glassehr.legalrate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

/**
 * Oracle 실DB에서 legal_scope 조회 SQL의 시행일 경계와 DDL 제약을 검증한다(V055).
 * 실행 조건: {@code ORACLE_IT=true}. 트랜잭션 롤백으로 데이터를 남기지 않는다. 하한·날짜는 가짜 값이다.
 */
@SpringBootTest
@Transactional
@EnabledIfEnvironmentVariable(named = "ORACLE_IT", matches = "true")
class LegalScopeMapperOracleTest {

    private static final String KEY = LegalScopeKey.RECRUITMENT_PROCEDURE.name();

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private LegalScopeMapper mapper;

    @BeforeEach
    void setUp() {
        jdbc.update("DELETE FROM legal_scope WHERE scope_key = ?", KEY);
        insert("DATE '2026-01-01'", "DATE '2026-07-01'", 30);
        insert("DATE '2026-07-01'", "NULL", 5);
    }

    private void insert(String fromSql, String toSql, int min) {
        jdbc.update("INSERT INTO legal_scope (scope_key, effective_from, effective_to, min_headcount, law_name,"
                + " law_article, legal_basis, source_url, created_by) VALUES (?, " + fromSql + ", " + toSql
                + ", ?, '테스트법', '제1조', '테스트용 근거', 'https://example.invalid/test', 'it')", KEY, min);
    }

    private List<LegalScopeRow> at(String date) {
        return mapper.findEffective(KEY, LocalDate.parse(date));
    }

    @Test
    void 시행일_전날과_당일() {
        assertThat(at("2025-12-31")).isEmpty();
        assertThat(at("2026-01-01")).singleElement().satisfies(r -> assertThat(r.minHeadcount()).isEqualTo(30));
        assertThat(at("2026-06-30")).singleElement().satisfies(r -> assertThat(r.minHeadcount()).isEqualTo(30));
        assertThat(at("2026-07-01")).singleElement().satisfies(r -> {
            assertThat(r.minHeadcount()).isEqualTo(5);
            assertThat(r.effectiveTo()).isNull();
            assertThat(r.lawArticle()).isEqualTo("제1조");
        });
    }

    @Test
    void 키의_첫_시행일() {
        assertThat(mapper.findFirstEffectiveFrom(KEY)).isEqualTo(LocalDate.parse("2026-01-01"));
        jdbc.update("DELETE FROM legal_scope WHERE scope_key = ?", KEY);
        assertThat(mapper.findFirstEffectiveFrom(KEY)).isNull();
    }

    @Test
    void 하한_0명은_거부() {
        assertThatThrownBy(() -> insert("DATE '2027-01-01'", "NULL", 0))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void 등록되지_않은_키는_거부() {
        assertThatThrownBy(() -> jdbc.update("INSERT INTO legal_scope (scope_key, effective_from, min_headcount,"
                + " law_name, law_article, legal_basis, source_url, created_by) VALUES ('ZZ_UNKNOWN', DATE '2026-01-01',"
                + " 5, '테스트법', '제1조', '근거', 'https://example.invalid/test', 'it')"))
                .isInstanceOf(DataIntegrityViolationException.class);
    }
}
