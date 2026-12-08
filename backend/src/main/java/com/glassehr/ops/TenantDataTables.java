package com.glassehr.ops;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Pattern;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 한 고객사의 데이터가 들어 있는 테이블 목록과 지우는 순서(#181). 내보내기·파기가 같은 목록을 쓴다.
 * <p>
 * 테이블을 손으로 나열하면 새 테이블이 생길 때 빠뜨리므로 DB 사전(user_tab_columns·user_constraints)에서 읽는다.
 * 고객사 데이터 = {@code enter_cd} 열이 있는 법인별 테이블(saas-design.md 2.1, TenantSchemaScriptTest 가 모든 법인 데이터에
 * enter_cd 가 있음을 지킨다) + {@code tenant_id} 열이 있는 고객사 단위 테이블. 단 {@link #KEEP} 은 남긴다.
 */
@Component
public class TenantDataTables {

    /**
     * 파기 뒤에도 남기는 고객사 단위 테이블. tenant(고객사 행: 파기 확인서·감사 기록의 주인), tenant_key(DESTROYED 로 바꾼 키
     * 이력, 감싼 키 값은 지움), ops_audit_log(운영자 감사 기록), tenant_export·tenant_destruction_cert(파기 근거),
     * trial_application(무료체험 신청: 고객사 데이터가 아니라 우리 쪽 신청 기록, 동의한 보유기간 뒤 TrialLifecycleJob 이 지운다).
     */
    static final Set<String> KEEP = Set.of("TENANT", "TENANT_KEY", "OPS_AUDIT_LOG", "TENANT_EXPORT",
            "TENANT_DESTRUCTION_CERT", "TRIAL_APPLICATION");

    private static final Pattern NAME = Pattern.compile("^[A-Z][A-Z0-9_$#]*$");
    private static final Set<String> SCOPE_COLUMNS = Set.of("ENTER_CD", "TENANT_ID");

    /** 고객사 데이터 테이블 하나. */
    public record Table(String name, boolean hasEnterCd, boolean hasTenantId) {
    }

    /** 고객사 데이터 테이블 사이의 FK. nullableColumns = NULL 로 비울 수 있는 FK 열(enter_cd·tenant_id 제외). */
    public record ForeignKey(String name, String child, String parent, List<String> nullableColumns) {
    }

    /** 파기 순서의 한 단계. */
    public sealed interface Step permits Delete, Nullify {
        String table();
    }

    /** 그 테이블의 고객사 행을 지운다. */
    public record Delete(String table) implements Step {
    }

    /** 순환 참조를 끊으려고 그 테이블 고객사 행의 FK 열을 NULL 로 비운다(곧 지울 행이다). */
    public record Nullify(String table, String constraint, List<String> columns) implements Step {
    }

    /** 고객사 행을 고르는 WHERE 절. */
    public record Where(String sql, List<Object> args) {
    }

    private final JdbcTemplate jdbc;

    public TenantDataTables(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** 고객사 데이터 테이블(이름순). 뷰·휴지통 테이블은 뺀다. */
    public List<Table> tables() {
        Map<String, boolean[]> cols = new TreeMap<>();
        jdbc.query("SELECT c.table_name, c.column_name FROM user_tab_columns c"
                + " JOIN user_tables t ON t.table_name = c.table_name"
                + " WHERE c.column_name IN ('ENTER_CD', 'TENANT_ID') AND t.dropped = 'NO'"
                + " AND t.table_name NOT LIKE 'BIN$%'", rs -> {
                    String t = rs.getString(1);
                    boolean[] f = cols.computeIfAbsent(t, k -> new boolean[2]);
                    if ("ENTER_CD".equals(rs.getString(2))) {
                        f[0] = true;
                    } else {
                        f[1] = true;
                    }
                });
        List<Table> out = new ArrayList<>();
        cols.forEach((t, f) -> {
            if (!KEEP.contains(t) && NAME.matcher(t).matches()) {
                out.add(new Table(t, f[0], f[1]));
            }
        });
        return out;
    }

    /** 주어진 테이블끼리의 FK(사용 중인 것만). */
    public List<ForeignKey> foreignKeys(Collection<String> tables) {
        Set<String> in = new TreeSet<>(tables);
        Map<String, String[]> edges = new LinkedHashMap<>();
        jdbc.query("SELECT c.constraint_name, c.table_name, p.table_name FROM user_constraints c"
                + " JOIN user_constraints p ON p.owner = c.r_owner AND p.constraint_name = c.r_constraint_name"
                + " WHERE c.constraint_type = 'R' AND c.status = 'ENABLED' ORDER BY c.constraint_name", rs -> {
                    if (in.contains(rs.getString(2)) && in.contains(rs.getString(3))) {
                        edges.put(rs.getString(1), new String[] { rs.getString(2), rs.getString(3) });
                    }
                });
        Map<String, List<String>> nullable = new HashMap<>();
        jdbc.query("SELECT cc.constraint_name, cc.column_name FROM user_cons_columns cc"
                + " JOIN user_constraints c ON c.constraint_name = cc.constraint_name AND c.constraint_type = 'R'"
                + " JOIN user_tab_columns tc ON tc.table_name = cc.table_name AND tc.column_name = cc.column_name"
                + " WHERE tc.nullable = 'Y' ORDER BY cc.constraint_name, cc.position", rs -> {
                    if (edges.containsKey(rs.getString(1)) && !SCOPE_COLUMNS.contains(rs.getString(2))) {
                        nullable.computeIfAbsent(rs.getString(1), k -> new ArrayList<>()).add(rs.getString(2));
                    }
                });
        List<ForeignKey> out = new ArrayList<>();
        edges.forEach((name, e) -> out.add(new ForeignKey(name, e[0], e[1], List.copyOf(nullable.getOrDefault(name,
                List.of())))));
        return out;
    }

    /**
     * 지우는 순서: 참조하는 쪽(자식)을 먼저 지운다. 자기 참조 FK 는 한 DELETE 문 안에서 함께 지워지므로(Oracle 은 문장 끝에
     * 제약을 검사한다) 순서에 넣지 않는다. 테이블 사이에 순환이 있으면 NULL 로 비울 수 있는 FK 를 하나씩 비워 끊고, 끊을 수
     * 없으면 예외(파기 전체를 되돌린다).
     */
    static List<Step> deletePlan(Collection<String> tables, List<ForeignKey> fks) {
        Set<String> left = new TreeSet<>(tables);
        List<ForeignKey> edges = new ArrayList<>(fks.stream()
                .filter(f -> !f.child().equals(f.parent()) && left.contains(f.child()) && left.contains(f.parent()))
                .toList());
        List<Step> steps = new ArrayList<>();
        while (!left.isEmpty()) {
            List<String> ready = left.stream().filter(t -> edges.stream()
                    .noneMatch(e -> e.parent().equals(t) && left.contains(e.child()))).toList();
            if (!ready.isEmpty()) {
                ready.forEach(t -> steps.add(new Delete(t)));
                left.removeAll(ready);
                continue;
            }
            ForeignKey cut = edges.stream()
                    .filter(e -> left.contains(e.child()) && left.contains(e.parent()) && !e.nullableColumns().isEmpty())
                    .min(Comparator.comparing(ForeignKey::name))
                    .orElseThrow(() -> new IllegalStateException("지울 순서를 정할 수 없는 순환 참조가 있어요: " + left));
            steps.add(new Nullify(cut.child(), cut.name(), cut.nullableColumns()));
            edges.remove(cut);
        }
        return steps;
    }

    /** 그 고객사의 행만 고르는 조건. 고를 수 없으면(법인이 없고 tenant_id 도 없음) null. */
    static Where where(Table t, String tenantId, List<String> enterCds) {
        List<String> parts = new ArrayList<>();
        List<Object> args = new ArrayList<>();
        if (t.hasEnterCd() && !enterCds.isEmpty()) {
            parts.add("enter_cd IN (" + String.join(", ", java.util.Collections.nCopies(enterCds.size(), "?")) + ")");
            args.addAll(enterCds);
        }
        if (t.hasTenantId()) {
            parts.add("tenant_id = ?");
            args.add(tenantId);
        }
        if (parts.isEmpty()) {
            return null;
        }
        return new Where(parts.size() == 1 ? parts.get(0) : "(" + String.join(" OR ", parts) + ")", args);
    }

    /** 그 고객사의 법인 코드(이름순). */
    public List<String> enterCds(String tenantId) {
        return jdbc.queryForList("SELECT enter_cd FROM enter_company WHERE tenant_id = ? ORDER BY enter_cd",
                String.class, tenantId);
    }

    /**
     * 테이블별 그 고객사 행 수(이름순, 0건 포함). 법인 코드는 따로 받는다(파기 뒤에는 enter_company 행도 없어
     * 고객사로 법인을 찾을 수 없다).
     */
    public Map<String, Long> counts(String tenantId, List<String> enters) {
        Map<String, Long> out = new TreeMap<>();
        for (Table t : tables()) {
            Where w = where(t, tenantId, enters);
            if (w != null) {
                Long n = jdbc.queryForObject("SELECT COUNT(*) FROM " + t.name() + " WHERE " + w.sql(), Long.class,
                        w.args().toArray());
                out.put(t.name(), n == null ? 0L : n);
            }
        }
        return out;
    }
}
