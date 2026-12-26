package com.glassehr.payroll;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;

/** payroll_input(V085) 읽기·쓰기. 행은 고치지 않고 취소 표시와 새 행 추가만 한다. 모든 조회는 법인 조건을 붙인다. */
@Repository
public class PayrollInputStore {

    private static final DateTimeFormatter MONTH = DateTimeFormatter.ofPattern("yyyyMM");
    private static final String COLUMNS = "input_id, emp_id, pay_month, item_code, amount, quantity, quantity_den,"
            + " unit, source_type, source_ref, reason, status, created_by, created_at, cancelled_by, cancelled_at,"
            + " cancel_reason";

    private final JdbcTemplate jdbc;

    public PayrollInputStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    static boolean isCarryRequest(Row row) {
        return isRequestSettlement(row)
                || (PayrollInputSource.REQUEST.name().equals(row.sourceType()) && row.amount() != null
                        && row.amount() > 0 && row.sourceRef() != null
                        && row.sourceRef().startsWith(PayrollInputSource.FORM_REF_PREFIX));
    }

    static boolean isRequestSettlement(PayrollInputStore.Row row) {
        return PayrollInputSource.REQUEST.name().equals(row.sourceType()) && row.amount() != null && row.amount() < 0;
    }

    /** quantityDen: 수량 분모(V141, 기본 1). 수량 = quantity / quantityDen(연차 일수 등 분수). 금액 행이면 1. */
    public record Row(long inputId, long empId, String payMonth, String itemCode, Long amount, Long quantity,
            long quantityDen, String unit, String sourceType, String sourceRef, String reason, String status,
            String createdBy, LocalDateTime createdAt, String cancelledBy, LocalDateTime cancelledAt,
            String cancelReason) {

        /** 분모 1(정수 수량·금액) 행. */
        public Row(long inputId, long empId, String payMonth, String itemCode, Long amount, Long quantity,
                String unit, String sourceType, String sourceRef, String reason, String status, String createdBy,
                LocalDateTime createdAt, String cancelledBy, LocalDateTime cancelledAt, String cancelReason) {
            this(inputId, empId, payMonth, itemCode, amount, quantity, 1L, unit, sourceType, sourceRef, reason, status,
                    createdBy, createdAt, cancelledBy, cancelledAt, cancelReason);
        }

        /** 금액 항목이면 금액, 수량 항목이면 수량(분자). */
        public long value() {
            return amount != null ? amount : quantity;
        }
    }

    static String month(YearMonth m) {
        return m.format(MONTH);
    }

    public Optional<Row> findActive(String enterCd, long empId, YearMonth payMonth, PayrollInputSource source,
            String sourceRef, String itemCode) {
        return jdbc.query("SELECT " + COLUMNS + " FROM payroll_input WHERE enter_cd = ? AND emp_id = ? AND pay_month = ?"
                + " AND source_type = ? AND source_ref = ? AND item_code = ? AND status = 'ACTIVE'", PayrollInputStore::map,
                enterCd, empId, month(payMonth), source.name(), sourceRef, itemCode).stream().findFirst();
    }

    /** 한 출처(종류 + 출처 ID)의 ACTIVE 행 전부(신청서 승인 후 취소, #298). */
    public List<Row> activeBySource(String enterCd, PayrollInputSource source, String sourceRef) {
        return jdbc.query("SELECT " + COLUMNS + " FROM payroll_input WHERE enter_cd = ? AND source_type = ?"
                + " AND source_ref = ? AND status = 'ACTIVE' ORDER BY input_id", PayrollInputStore::map,
                enterCd, source.name(), sourceRef);
    }

    public Optional<Row> find(String enterCd, long inputId) {
        return jdbc.query("SELECT " + COLUMNS + " FROM payroll_input WHERE enter_cd = ? AND input_id = ?",
                PayrollInputStore::map, enterCd, inputId).stream().findFirst();
    }

    /** 같은 출처·항목의 ACTIVE 행이 다른 귀속월에 있는가(한 출처를 두 달에 넣지 않게). */
    public boolean activeInOtherMonth(String enterCd, long empId, YearMonth payMonth, PayrollInputSource source,
            String sourceRef, String itemCode) {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM payroll_input WHERE enter_cd = ? AND emp_id = ?"
                + " AND pay_month <> ? AND source_type = ? AND source_ref = ? AND item_code = ? AND status = 'ACTIVE'",
                Integer.class, enterCd, empId, month(payMonth), source.name(), sourceRef, itemCode);
        return n != null && n > 0;
    }

    /** 귀속월 행. empId 가 null 이면 전체 사원, includeCancelled 가 false 면 ACTIVE 만. */
    public List<Row> list(String enterCd, YearMonth payMonth, Long empId, boolean includeCancelled) {
        StringBuilder sql = new StringBuilder("SELECT " + COLUMNS + " FROM payroll_input WHERE enter_cd = ?"
                + " AND pay_month = ?");
        List<Object> args = new ArrayList<>(List.of(enterCd, month(payMonth)));
        if (empId != null) {
            sql.append(" AND emp_id = ?");
            args.add(empId);
        }
        if (!includeCancelled) {
            sql.append(" AND status = 'ACTIVE'");
        }
        sql.append(" ORDER BY emp_id, item_code, input_id");
        return jdbc.query(sql.toString(), PayrollInputStore::map, args.toArray());
    }

    public long insert(String enterCd, long empId, YearMonth payMonth, PayrollInputItem item, long value,
            PayrollInputSource source, String sourceRef, String reason, String actor) {
        return insert(enterCd, empId, payMonth, item.name(), item.unit(), value, 1L, source, sourceRef, reason, actor);
    }

    /** 분수 수량 행(value / den). den 은 1 이상(Writer 가 기약분수로 맞춰 넘긴다). */
    public long insert(String enterCd, long empId, YearMonth payMonth, PayrollInputItem item, long value, long den,
            PayrollInputSource source, String sourceRef, String reason, String actor) {
        return insert(enterCd, empId, payMonth, item.name(), item.unit(), value, den, source, sourceRef, reason, actor);
    }

    /** 급여항목 관리(pay_item) 금액 항목 행(원 정수). */
    public long insertAmount(String enterCd, long empId, YearMonth payMonth, String itemCode, long amount,
            PayrollInputSource source, String sourceRef, String reason, String actor) {
        return insert(enterCd, empId, payMonth, itemCode, null, amount, 1L, source, sourceRef, reason, actor);
    }

    /** unit 이 null 이면 금액(원), 있으면 수량. */
    private long insert(String enterCd, long empId, YearMonth payMonth, String itemCode, String unit, long value,
            long den, PayrollInputSource source, String sourceRef, String reason, String actor) {
        boolean amount = unit == null;
        KeyHolder keys = new GeneratedKeyHolder();
        jdbc.update(con -> {
            PreparedStatement ps = con.prepareStatement("INSERT INTO payroll_input (enter_cd, emp_id, pay_month,"
                    + " item_code, amount, quantity, quantity_den, unit, source_type, source_ref, reason, created_by)"
                    + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)", new String[] {"input_id"});
            ps.setString(1, enterCd);
            ps.setLong(2, empId);
            ps.setString(3, month(payMonth));
            ps.setString(4, itemCode);
            ps.setObject(5, amount ? value : null);
            ps.setObject(6, amount ? null : value);
            ps.setLong(7, amount ? 1L : den);
            ps.setString(8, unit);
            ps.setString(9, source.name());
            ps.setString(10, sourceRef);
            ps.setString(11, reason);
            ps.setString(12, actor);
            return ps;
        }, keys);
        Number key = keys.getKey();
        if (key == null) {
            throw new IllegalStateException("payroll_input 키를 받지 못했어요");
        }
        return key.longValue();
    }

    /** ACTIVE 행을 취소한다. 바뀐 행 수(이미 취소됐으면 0). */
    public int cancel(String enterCd, long inputId, String actor, String reason) {
        return jdbc.update("UPDATE payroll_input SET status = 'CANCELLED', cancelled_by = ?, cancelled_at = SYSTIMESTAMP,"
                + " cancel_reason = ? WHERE enter_cd = ? AND input_id = ? AND status = 'ACTIVE'", actor, reason, enterCd,
                inputId);
    }

    private static Row map(ResultSet rs, int i) throws SQLException {
        return new Row(rs.getLong("input_id"), rs.getLong("emp_id"), rs.getString("pay_month"),
                rs.getString("item_code"), nullableLong(rs, "amount"), nullableLong(rs, "quantity"),
                rs.getLong("quantity_den"), rs.getString("unit"), rs.getString("source_type"),
                rs.getString("source_ref"), rs.getString("reason"), rs.getString("status"), rs.getString("created_by"),
                time(rs.getTimestamp("created_at")), rs.getString("cancelled_by"), time(rs.getTimestamp("cancelled_at")),
                rs.getString("cancel_reason"));
    }

    private static Long nullableLong(ResultSet rs, String col) throws SQLException {
        long v = rs.getLong(col);
        return rs.wasNull() ? null : v;
    }

    private static LocalDateTime time(Timestamp t) {
        return t == null ? null : t.toLocalDateTime();
    }
}
