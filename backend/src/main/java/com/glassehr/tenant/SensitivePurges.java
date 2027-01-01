package com.glassehr.tenant;

import java.sql.Date;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * 읽기 전용 기간 뒤 민감정보 삭제 안내·실행 기록(#432, V132 sensitive_purge). 판단은 {@link #plan} 한 곳(순수 함수)이고,
 * 실제 실행은 ops.SensitivePurgeJob 이 고객사 행을 잠근 뒤 이 판단을 따른다.
 * <p>
 * 흐름(고객사·모듈마다, 정책 '삭제'이고 모듈이 꺼진 뒤):
 * <ol>
 *   <li>안내: 지우는 날(읽기 전용 마지막 날 다음 날) 7일 전부터. 정책을 늦게 '삭제'로 바꿔 7일이 안 남았으면 안내한 날 + 7일</li>
 *   <li>삭제: 지우는 날 이후 첫 실행. 실행 직전 같은 트랜잭션에서 정책·모듈 상태를 다시 읽어 판단한다</li>
 *   <li>취소: 안내 중 재구독(마지막 날이 바뀜·켜짐)이나 정책이 '유지'로 바뀌면 지우지 않는다</li>
 * </ol>
 */
@Service
public class SensitivePurges {

    /** 지우기 전 안내 일수. 이슈 #432 가 정한 서비스 운영값(법정 수치 아님). */
    public static final int NOTICE_DAYS = 7;

    public static final String NOTICED = "NOTICED";
    public static final String PURGED = "PURGED";
    public static final String CANCELLED = "CANCELLED";

    /** 한 회차 기록. */
    public record Row(LocalDate readonlyEnd, String status, LocalDate purgeOn) {
    }

    public enum Kind { NOTICE, CANCEL, PURGE }

    /** 할 일. NOTICE 의 purgeOn = 새로 정한 지우는 날. */
    public record Step(Kind kind, LocalDate readonlyEnd, LocalDate purgeOn) {
    }

    private final JdbcTemplate jdbc;

    public SensitivePurges(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * 오늘 할 일.
     *
     * @param end    지금 읽기 전용 마지막 날(모듈이 아직 켜져 있거나 모르면 null)
     * @param delete 지금 정책이 '삭제'인가
     * @param rows   이 고객사·모듈의 기록(모든 회차)
     */
    public static List<Step> plan(LocalDate today, LocalDate end, boolean delete, List<Row> rows) {
        List<Step> out = new ArrayList<>();
        Row cur = null;
        for (Row r : rows) {
            boolean current = delete && end != null && r.readonlyEnd().equals(end);
            if (current) {
                cur = r;
            } else if (NOTICED.equals(r.status())) {
                out.add(new Step(Kind.CANCEL, r.readonlyEnd(), r.purgeOn()));
            }
        }
        if (!delete || end == null) {
            return out;
        }
        LocalDate due = end.plusDays(1);
        if (cur != null && PURGED.equals(cur.status())) {
            return out; // 이미 지웠다(재실행 안전)
        }
        if (cur != null && NOTICED.equals(cur.status())) {
            if (!today.isBefore(cur.purgeOn())) {
                out.add(new Step(Kind.PURGE, end, cur.purgeOn()));
            }
            return out;
        }
        // 기록 없음·취소됨: 지우는 날 7일 전부터 안내. 늦게 '삭제'로 바뀌었으면 오늘부터 7일.
        if (!today.isBefore(due.minusDays(NOTICE_DAYS))) {
            LocalDate fromToday = today.plusDays(NOTICE_DAYS);
            out.add(new Step(Kind.NOTICE, end, fromToday.isAfter(due) ? fromToday : due));
        }
        return out;
    }

    /** 이 고객사·모듈의 기록. */
    public List<Row> rows(String tenantId, String moduleId) {
        return jdbc.query("SELECT readonly_end, status, purge_on FROM sensitive_purge WHERE tenant_id = ? AND module_id = ?",
                (rs, i) -> new Row(rs.getDate(1).toLocalDate(), rs.getString(2), rs.getDate(3).toLocalDate()),
                tenantId, moduleId);
    }

    /** 고객사 관리자 안내: 안내 중인 모듈 → 지우는 날. 없으면 빈 값. */
    public Map<String, LocalDate> noticed(String tenantId) {
        Map<String, LocalDate> out = new LinkedHashMap<>();
        if (tenantId == null) {
            return out;
        }
        jdbc.query("SELECT module_id, purge_on FROM sensitive_purge WHERE tenant_id = ? AND status = 'NOTICED'"
                + " ORDER BY purge_on, module_id", rs -> {
                    out.put(rs.getString(1), rs.getDate(2).toLocalDate());
                }, tenantId);
        return out;
    }

    /** 안내 시작(새 행 또는 취소된 행을 다시). */
    public void notice(String tenantId, String moduleId, LocalDate end, LocalDate today, LocalDate purgeOn) {
        int n = jdbc.update("UPDATE sensitive_purge SET status = 'NOTICED', noticed_on = ?, purge_on = ?,"
                + " updated_at = SYSTIMESTAMP WHERE tenant_id = ? AND module_id = ? AND readonly_end = ?"
                + " AND status = 'CANCELLED'", Date.valueOf(today), Date.valueOf(purgeOn), tenantId, moduleId,
                Date.valueOf(end));
        if (n == 0) {
            jdbc.update("INSERT INTO sensitive_purge (tenant_id, module_id, readonly_end, status, noticed_on, purge_on)"
                    + " VALUES (?, ?, ?, 'NOTICED', ?, ?)", tenantId, moduleId, Date.valueOf(end), Date.valueOf(today),
                    Date.valueOf(purgeOn));
        }
    }

    public void cancel(String tenantId, String moduleId, LocalDate end) {
        jdbc.update("UPDATE sensitive_purge SET status = 'CANCELLED', updated_at = SYSTIMESTAMP WHERE tenant_id = ?"
                + " AND module_id = ? AND readonly_end = ? AND status = 'NOTICED'", tenantId, moduleId, Date.valueOf(end));
    }

    /**
     * 칸을 지우고 기록한다. 고객사의 모든 법인 행. 돌려주는 값 = 칸 종류 → 지운 건수({@link SensitiveFields} 순서).
     * 행째 지울 표 이름은 {@link SensitiveFields#ALL} 상수에서만 온다(입력값이 아니다).
     */
    public Map<String, Integer> purge(String tenantId, String moduleId, LocalDate end, String policySetBy) {
        Map<String, Integer> counts = new LinkedHashMap<>();
        String companies = "(SELECT enter_cd FROM enter_company WHERE tenant_id = ?)";
        for (SensitiveFields f : SensitiveFields.of(moduleId)) {
            int n = jdbc.update("DELETE FROM " + f.table() + " WHERE enter_cd IN " + companies, tenantId);
            counts.merge(f.kind(), n, Integer::sum);
        }
        if (TenantModules.PAYROLL.equals(moduleId)) {
            // #512 공통 신청서 이력은 남기고 V168의 암호문과 키 버전을 함께 비운다.
            int n = jdbc.update("UPDATE form_request SET account_no_enc = NULL, account_key_version = NULL"
                    + " WHERE enter_cd IN " + companies + " AND account_no_enc IS NOT NULL", tenantId);
            counts.merge("PAY_ACCOUNT", n, Integer::sum);
        }
        jdbc.update("UPDATE sensitive_purge SET status = 'PURGED', policy_set_by = ?, counts = ?, done_at = SYSTIMESTAMP,"
                + " updated_at = SYSTIMESTAMP WHERE tenant_id = ? AND module_id = ? AND readonly_end = ?",
                policySetBy, countsText(counts), tenantId, moduleId, Date.valueOf(end));
        return counts;
    }

    /** 감사 기록용 "PAY_ACCOUNT=3" 형식(값 없음). */
    public static String countsText(Map<String, Integer> counts) {
        StringBuilder b = new StringBuilder();
        counts.forEach((k, v) -> b.append(b.length() > 0 ? "," : "").append(k).append('=').append(v));
        return b.length() == 0 ? "-" : b.toString();
    }
}
