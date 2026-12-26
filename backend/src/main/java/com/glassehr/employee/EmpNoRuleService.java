package com.glassehr.employee;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 법인별 사번 규칙(V143 emp_no_rule) 조회·저장. 법인은 호출자(세션)가 준 enterCd 만 쓴다.
 * 규칙을 바꾸면 그 뒤에 등록하는 사원부터 새 형식을 쓰고, 이미 있는 사번은 바꾸지 않는다(사번은 등록 후 불변, #9).
 */
@Service
public class EmpNoRuleService implements EmpNoRules {

    /** 화면 표시: custom = 법인이 정한 규칙인지, sample = 이 규칙으로 만든 예(사업장 S01, 올해, 순번 1). */
    public record RuleView(String pattern, int seqDigits, boolean custom, String sample, String defaultPattern,
            int defaultSeqDigits) {
    }

    public record RuleRequest(String pattern, Integer seqDigits) {
    }

    private final JdbcTemplate jdbc;
    private final Clock clock;

    @Autowired
    public EmpNoRuleService(JdbcTemplate jdbc) {
        this(jdbc, Clock.system(ZoneId.of("Asia/Seoul")));
    }

    EmpNoRuleService(JdbcTemplate jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    @Override
    public EmpNoRule find(String enterCd) {
        List<EmpNoRule> l = jdbc.query("SELECT pattern, seq_digits FROM emp_no_rule WHERE enter_cd = ?",
                (rs, i) -> new EmpNoRule(rs.getString(1), rs.getInt(2)), enterCd);
        return l.isEmpty() ? EmpNoRule.DEFAULT : l.get(0);
    }

    @Override
    public void lockEnter(String enterCd) {
        jdbc.queryForList("SELECT enter_cd FROM enter_company WHERE enter_cd = ? FOR UPDATE", String.class, enterCd);
    }

    @Transactional(readOnly = true)
    public RuleView view(String enterCd) {
        List<EmpNoRule> l = jdbc.query("SELECT pattern, seq_digits FROM emp_no_rule WHERE enter_cd = ?",
                (rs, i) -> new EmpNoRule(rs.getString(1), rs.getInt(2)), enterCd);
        EmpNoRule r = l.isEmpty() ? EmpNoRule.DEFAULT : l.get(0);
        return view(r, !l.isEmpty());
    }

    /** 저장. 형식이 비어 있으면 법인 규칙을 지워 기본 형식으로 돌아간다. */
    @Transactional
    public RuleView save(String enterCd, RuleRequest req, String actor) {
        String pattern = req == null || req.pattern() == null ? "" : req.pattern().strip();
        if (pattern.isEmpty()) {
            jdbc.update("DELETE FROM emp_no_rule WHERE enter_cd = ?", enterCd);
            return view(EmpNoRule.DEFAULT, false);
        }
        int digits = req.seqDigits() == null ? EmpNoRule.DEFAULT.seqDigits() : req.seqDigits();
        List<String> problems = EmpNoRule.problems(pattern, digits);
        if (!problems.isEmpty()) {
            throw EmployeeException.badRequest(String.join(" · ", problems));
        }
        LocalDateTime now = LocalDateTime.now(clock);
        int n = jdbc.update("UPDATE emp_no_rule SET pattern = ?, seq_digits = ?, updated_by = ?, updated_at = ?"
                + " WHERE enter_cd = ?", pattern, digits, actor, now, enterCd);
        if (n == 0) {
            jdbc.update("INSERT INTO emp_no_rule (enter_cd, pattern, seq_digits, updated_by, updated_at)"
                    + " VALUES (?, ?, ?, ?, ?)", enterCd, pattern, digits, actor, now);
        }
        return view(new EmpNoRule(pattern, digits), true);
    }

    private RuleView view(EmpNoRule r, boolean custom) {
        String sample = r.format("S01", LocalDate.now(clock).getYear(), 1);
        return new RuleView(r.pattern(), r.seqDigits(), custom, sample, EmpNoRule.DEFAULT.pattern(),
                EmpNoRule.DEFAULT.seqDigits());
    }
}
