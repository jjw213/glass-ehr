package com.glassehr.payroll;

import com.glassehr.auth.AuthUser;
import com.glassehr.target.TargetEvaluator;
import com.glassehr.target.TargetRule;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import static com.glassehr.payroll.PayrollInputException.*;

@Service
public class PayItemRules {
    public enum Kind { INCLUDE, EXCLUDE, OMIT, AMOUNT }
    public record Rule(Kind kind, TargetRule target, Long empId, BigDecimal amount,
                       LocalDate start, LocalDate end, String reason) {}
    public record Entry(long id, long itemId, Rule rule, String employee, String createdBy,
                        LocalDateTime createdAt, String revokedBy, LocalDateTime revokedAt) {}
    record Decision(Long amount, String basis) {
        boolean excluded() { return amount == null; }
    }

    private final JdbcTemplate jdbc;
    private final PayItemStore items;
    private final PayEmpInfoStore employees;
    private final TargetEvaluator targets;

    public PayItemRules(JdbcTemplate jdbc, PayItemStore items, PayEmpInfoStore employees, TargetEvaluator targets) {
        this.jdbc = jdbc;
        this.items = items;
        this.employees = employees;
        this.targets = targets;
    }

    private PayItemStore.Row item(String enter, long id) {
        return items.find(enter, id).orElseThrow(() -> notFound("급여항목을 찾을 수 없어요"));
    }

    private static boolean statutory(PayItemStore.Row item) {
        // 법정 가산수당. 세금·보험은 별도 SYS. 항목으로 마스터에 없다.
        return item.premiumKind() != null || item.itemCode().startsWith("SYS.");
    }

    @Transactional
    public void add(AuthUser user, long id, Rule rule) {
        String enter = user.enterCd();
        var current = item(enter, id);
        var row = items.lockCode(enter, current.itemCode()).stream().filter(i -> i.payItemId() == id)
                .findFirst().orElseThrow(() -> notFound("급여항목을 찾을 수 없어요"));
        if (rule == null || rule.kind() == null || rule.start() == null || rule.end() == null
                || rule.end().isBefore(rule.start()) || !row.covers(rule.start()) || !row.covers(rule.end())
                || rule.reason() == null || rule.reason().isBlank() || rule.reason().length() > 200) {
            throw badRequest("항목 기간 안에서 시작일·종료일과 사유(200자 이내)를 입력해 주세요");
        }
        boolean personal = rule.kind() == Kind.OMIT || rule.kind() == Kind.AMOUNT;
        if (personal != (rule.empId() != null) || personal == (rule.target() != null)
                || (rule.kind() == Kind.AMOUNT) != (rule.amount() != null)) {
            throw badRequest("조건 또는 사원 예외에 맞는 대상과 금액을 입력해 주세요");
        }
        if (statutory(row) || (personal && row.ordinaryWage())) {
            throw badRequest("법정 항목과 최저임금 점검 항목에는 사원 예외를 적용할 수 없어요");
        }
        // 개별 사원은 조건 안의 명단으로 예외 보호·우선순위를 우회할 수 없다.
        if (!personal && (!rule.target().include().isEmpty() || !rule.target().exclude().isEmpty())) {
            throw badRequest("개별 사원은 사원 예외에서 지정해 주세요");
        }
        if (personal && employees.employee(enter, rule.empId()).isEmpty()) throw notFound("사원을 찾을 수 없어요");
        if (rule.amount() != null) {
            if (rule.amount().signum() <= 0 || rule.amount().stripTrailingZeros().scale() > 0
                    || rule.amount().compareTo(BigDecimal.TEN.pow(15)) >= 0) {
                throw badRequest("금액은 15자리 이내 양의 원 단위 정수로 입력해 주세요");
            }
            if (jdbc.queryForObject("SELECT COUNT(*) FROM pay_item_rule WHERE enter_cd=? AND pay_item_id=?"
                    + " AND emp_id=? AND rule_kind='AMOUNT' AND revoked_at IS NULL AND effective_from<=? AND effective_to>=?",
                    Integer.class, enter, id, rule.empId(), rule.end(), rule.start()) > 0) {
                throw conflict("같은 사원의 금액 지정 기간이 겹쳐요. 기존 예외를 취소한 뒤 등록해 주세요");
            }
        }
        String json;
        try {
            json = personal ? null : targets.toJson(enter, rule.target());
        } catch (com.glassehr.target.TargetRuleException e) {
            throw badRequest(e.getMessage());
        }
        jdbc.update("INSERT INTO pay_item_rule (enter_cd,pay_item_id,rule_kind,target_rule,emp_id,amount,"
                + "effective_from,effective_to,reason,created_by) VALUES (?,?,?,?,?,?,?,?,?,?)",
                enter, id, rule.kind().name(), json, rule.empId(), rule.amount(), rule.start(), rule.end(),
                rule.reason().strip(), user.loginId());
    }

    @Transactional
    public void revoke(AuthUser user, long id, long ruleId) {
        if (jdbc.update("UPDATE pay_item_rule SET revoked_by=?, revoked_at=SYSTIMESTAMP"
                + " WHERE enter_cd=? AND pay_item_id=? AND rule_id=? AND revoked_at IS NULL",
                user.loginId(), user.enterCd(), id, ruleId) == 0) throw notFound("적용 중인 조건·예외를 찾을 수 없어요");
    }

    public List<Entry> history(AuthUser user, long id) {
        item(user.enterCd(), id);
        return read(user.enterCd(), " AND r.pay_item_id=?", id);
    }

    private List<Entry> read(String enter, String filter, Object... args) {
        return jdbc.query("SELECT r.*, e.emp_no, e.emp_name FROM pay_item_rule r LEFT JOIN employee e"
                + " ON e.enter_cd=r.enter_cd AND e.emp_id=r.emp_id WHERE r.enter_cd=?" + filter + " ORDER BY r.rule_id",
                ps -> {
                    ps.setString(1, enter);
                    for (int i = 0; i < args.length; i++) ps.setObject(i + 2, args[i]);
                }, (rs, n) -> {
                    String json = rs.getString("target_rule");
                    var revoked = rs.getTimestamp("revoked_at");
                    Rule r = new Rule(Kind.valueOf(rs.getString("rule_kind")), json == null ? null : targets.fromJson(json),
                            json == null ? rs.getLong("emp_id") : null, rs.getBigDecimal("amount"),
                            rs.getDate("effective_from").toLocalDate(), rs.getDate("effective_to").toLocalDate(),
                            rs.getString("reason"));
                    return new Entry(rs.getLong("rule_id"), rs.getLong("pay_item_id"), r,
                            r.empId() == null ? null : rs.getString("emp_no") + " " + rs.getString("emp_name"),
                            rs.getString("created_by"), rs.getTimestamp("created_at").toLocalDateTime(),
                            rs.getString("revoked_by"), revoked == null ? null : revoked.toLocalDateTime());
                });
    }

    record Match(Entry entry, Set<Long> members) {}

    // 항목 버전과 유효기간은 귀속월 말일 기준. 같은 조건을 사원마다 다시 조회하지 않는다.
    Map<String, List<Match>> prepare(String enter, LocalDate day, List<PayItemStore.Row> versions) {
        var active = new HashMap<Long, PayItemStore.Row>();
        for (var row : versions) {
            if (row.covers(day) && row.use() && !statutory(row)) active.put(row.payItemId(), row);
        }
        Map<String, List<Match>> result = new LinkedHashMap<>();
        for (Entry entry : read(enter, " AND r.revoked_at IS NULL AND r.effective_from<=? AND r.effective_to>=?", day, day)) {
            var item = active.get(entry.itemId());
            Rule rule = entry.rule();
            if (item == null || (item.ordinaryWage() && rule.empId() != null)) continue;
            String code = item.itemCode();
            Set<Long> members = rule.empId() == null ? Set.copyOf(targets.targets(enter, rule.target(), day))
                    : Set.of(rule.empId());
            result.computeIfAbsent(code, k -> new ArrayList<>()).add(new Match(entry, members));
        }
        return result;
    }

    static Map<String, Decision> decide(Map<String, List<Match>> rules, long empId, boolean includeFirst,
                                        boolean conditionFirst) {
        Map<String, Decision> result = new HashMap<>();
        rules.forEach((code, matches) -> {
            Entry include = null, exclude = null, omit = null, amount = null;
            boolean included = false;
            for (Match m : matches) {
                boolean hit = m.members().contains(empId);
                switch (m.entry().rule().kind()) {
                    case INCLUDE -> { include = m.entry(); included |= hit; }
                    case EXCLUDE -> { if (hit) exclude = m.entry(); }
                    case OMIT -> { if (hit) omit = m.entry(); }
                    case AMOUNT -> { if (hit) amount = m.entry(); }
                }
            }
            Decision condition = null;
            if (exclude != null && !(includeFirst && included)) {
                condition = new Decision(null, "제외 조건 #" + exclude.id() + "으로 제외");
            } else if (include != null && !included) {
                condition = new Decision(null, "포함 조건 미충족으로 제외");
            }
            Decision personal = null;
            if (omit != null && !(includeFirst && amount != null)) {
                personal = new Decision(null, "사원 예외 #" + omit.id() + "로 제외");
            } else if (amount != null) {
                personal = new Decision(amount.rule().amount().longValueExact(), "사원 예외 #" + amount.id() + " 금액 지정");
            }
            Decision chosen = conditionFirst && condition != null ? condition : personal != null ? personal : condition;
            if (chosen != null) result.put(code, chosen);
        });
        return result;
    }
}
