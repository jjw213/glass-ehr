package com.glassehr.tenant;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 모듈 구독 정책(#414). 운영자가 정한 전체 기본값(V127 module_policy_default)과 고객사별 덮어쓰기(tenant_module_policy).
 * 다른 코드는 {@link #policy(String, String)} 하나로 지금 적용되는 값을 읽는다. 이 이슈는 저장·조회만 하고, 값을 읽어
 * 내보내기·읽기 전용·민감정보 삭제를 하는 동작은 후속 이슈가 만든다.
 * <p>
 * 적용 순서: 고객사 행 → 기본값 행 → 초기값({@link #INITIAL}, 지금 동작과 같음). 법정 수치가 아닌 서비스 운영 정책이다.
 */
@Service
public class ModulePolicies {

    /** 급여 미구독 고객사의 '급여 연계 자료 내보내기' 허용(Y/N). {@link TenantModules#PAYROLL} 에만 있다. */
    public static final String EXPORT_WITHOUT_PAYROLL = "EXPORT_WITHOUT_PAYROLL";
    /** 모듈 해지 후 읽기 전용 기간(일). */
    public static final String READONLY_DAYS = "READONLY_DAYS";
    /** 읽기 전용 기간이 끝난 뒤 민감정보(지급 계좌 등) 처리: KEEP 유지 / DELETE 삭제. */
    public static final String SENSITIVE_AFTER_READONLY = "SENSITIVE_AFTER_READONLY";

    public static final String KEEP = "KEEP";
    public static final String DELETE = "DELETE";

    /** 읽기 전용 기간 입력 상한(일). 입력 실수(자릿수 오타)를 막는 화면 검사값이다(법정 수치 아님). */
    public static final int MAX_READONLY_DAYS = 3650;

    /** 운영자가 바꾸기 전 값. 지금 동작과 같다: 내보내기 막음, 해지하면 바로 닫힘(0일), 민감정보 유지. */
    static final Map<String, String> INITIAL = Map.of(EXPORT_WITHOUT_PAYROLL, "N", READONLY_DAYS, "0",
            SENSITIVE_AFTER_READONLY, KEEP);

    /** 값 출처. */
    public enum Source { INITIAL, DEFAULT, TENANT }

    /** 다른 코드가 읽는 한 모듈의 정책. exportWithoutPayroll 은 급여 모듈에서만 뜻이 있고 다른 모듈은 늘 false. */
    public record Policy(String moduleId, boolean exportWithoutPayroll, int readOnlyDays, boolean deleteSensitiveAfter) {
    }

    /** 화면 한 줄. tenantValue 는 고객사 화면에서만(비우면 null). */
    public record Item(String moduleId, String policyKey, String defaultValue, Source defaultSource, String tenantValue,
            String value, Source source) {
    }

    /** 바꾼 결과(감사 기록용 전·후 값. before/after 가 null 이면 비어 있음). */
    public record Change(String moduleId, String policyKey, String before, String after) {
    }

    /** 잘못된 입력(400). */
    public static class InvalidException extends RuntimeException {
        public InvalidException(String msg) {
            super(msg);
        }
    }

    /** 없는 고객사·모듈·정책(404). */
    public static class NotFoundException extends RuntimeException {
        public NotFoundException(String msg) {
            super(msg);
        }
    }

    private final JdbcTemplate jdbc;

    public ModulePolicies(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** 정책을 둘 수 있는 모듈: 끌 수 있는 선택 모듈(필수 모듈은 해지되지 않는다). {@link TenantModules#ALL} 순서. */
    public static List<String> modules() {
        return TenantModules.ALL.stream().filter(m -> !TenantModules.isRequired(m)).toList();
    }

    /** 모듈에 있는 정책 키. 내보내기는 급여 모듈에만 있다. */
    public static List<String> keys(String moduleId) {
        return TenantModules.PAYROLL.equals(moduleId)
                ? List.of(EXPORT_WITHOUT_PAYROLL, READONLY_DAYS, SENSITIVE_AFTER_READONLY)
                : List.of(READONLY_DAYS, SENSITIVE_AFTER_READONLY);
    }

    /**
     * 고객사·모듈 → 지금 적용되는 정책. 필수 모듈이나 모르는 모듈은 초기값(해지되지 않으므로 읽기 전용·삭제가 없다).
     */
    public Policy policy(String tenantId, String moduleId) {
        Map<String, String> v = new HashMap<>(INITIAL);
        if (modules().contains(moduleId)) {
            jdbc.query("SELECT policy_key, policy_value FROM module_policy_default WHERE module_id = ?",
                    rs -> { v.put(rs.getString(1), rs.getString(2)); }, moduleId);
            jdbc.query("SELECT policy_key, policy_value FROM tenant_module_policy WHERE tenant_id = ? AND module_id = ?",
                    rs -> { v.put(rs.getString(1), rs.getString(2)); }, tenantId, moduleId);
        }
        return new Policy(moduleId, TenantModules.PAYROLL.equals(moduleId) && "Y".equals(v.get(EXPORT_WITHOUT_PAYROLL)),
                Integer.parseInt(v.get(READONLY_DAYS)), DELETE.equals(v.get(SENSITIVE_AFTER_READONLY)));
    }

    /**
     * 지금 적용되는 값을 정한 운영자 아이디(고객사 행 → 기본값 행). 초기값이면 null. 민감정보 삭제 감사 기록용(#432).
     */
    public String setBy(String tenantId, String moduleId, String policyKey) {
        List<String> t = jdbc.queryForList("SELECT updated_by FROM tenant_module_policy WHERE tenant_id = ?"
                + " AND module_id = ? AND policy_key = ?", String.class, tenantId, moduleId, policyKey);
        if (!t.isEmpty()) {
            return t.get(0);
        }
        List<String> d = jdbc.queryForList("SELECT updated_by FROM module_policy_default WHERE module_id = ?"
                + " AND policy_key = ?", String.class, moduleId, policyKey);
        return d.isEmpty() ? null : d.get(0);
    }

    /** 화면용 목록. tenantId 가 null 이면 전체 기본값 화면. 없는 고객사는 비어 있음. */
    public Optional<List<Item>> items(String tenantId) {
        if (tenantId != null && !tenantExists(tenantId)) {
            return Optional.empty();
        }
        Map<String, String> defaults = new HashMap<>();
        jdbc.query("SELECT module_id, policy_key, policy_value FROM module_policy_default",
                rs -> { defaults.put(rs.getString(1) + "." + rs.getString(2), rs.getString(3)); });
        Map<String, String> tenant = new HashMap<>();
        if (tenantId != null) {
            jdbc.query("SELECT module_id, policy_key, policy_value FROM tenant_module_policy WHERE tenant_id = ?",
                    rs -> { tenant.put(rs.getString(1) + "." + rs.getString(2), rs.getString(3)); }, tenantId);
        }
        List<Item> out = new ArrayList<>();
        for (String m : modules()) {
            for (String k : keys(m)) {
                String d = defaults.get(m + "." + k);
                Source ds = d == null ? Source.INITIAL : Source.DEFAULT;
                String dv = d == null ? INITIAL.get(k) : d;
                String t = tenant.get(m + "." + k);
                out.add(new Item(m, k, dv, ds, t, t == null ? dv : t, t == null ? ds : Source.TENANT));
            }
        }
        return Optional.of(out);
    }

    /** 전체 기본값 바꾸기. value 는 비울 수 없다(초기값으로 되돌리려면 초기값을 넣는다). */
    @Transactional
    public Change setDefault(String moduleId, String policyKey, String value, String opsLoginId) {
        String v = validate(moduleId, policyKey, value);
        if (v == null) {
            throw new InvalidException("기본값은 비울 수 없어요");
        }
        // 모든 고객사 행 잠금: 기본값(읽기 전용 일수·민감정보 처리)은 덮어쓰기가 없는 모든 고객사에 적용되므로, 고객사 행을
        // 잠그고 판단·삭제하는 민감정보 삭제 배치(SensitivePurgeJob, #432)와 직렬화한다. 고객사 행을 먼저, 기본값 행을
        // 나중에 잠근다(배치·setTenant 는 고객사 행 하나만 잠그므로 잠금 순서가 엇갈리지 않는다).
        jdbc.queryForList("SELECT tenant_id FROM tenant FOR UPDATE", String.class);
        List<String> cur = jdbc.queryForList("SELECT policy_value FROM module_policy_default"
                + " WHERE module_id = ? AND policy_key = ? FOR UPDATE", String.class, moduleId, policyKey);
        String before = cur.isEmpty() ? INITIAL.get(policyKey) : cur.get(0);
        if (cur.isEmpty()) {
            jdbc.update("INSERT INTO module_policy_default (module_id, policy_key, policy_value, updated_by)"
                    + " VALUES (?, ?, ?, ?)", moduleId, policyKey, v, opsLoginId);
        } else {
            jdbc.update("UPDATE module_policy_default SET policy_value = ?, updated_by = ?, updated_at = SYSTIMESTAMP"
                    + " WHERE module_id = ? AND policy_key = ?", v, opsLoginId, moduleId, policyKey);
        }
        return new Change(moduleId, policyKey, before, v);
    }

    /** 고객사별 덮어쓰기. value 가 null·빈 값이면 덮어쓰기를 지워 기본값을 따른다. */
    @Transactional
    public Change setTenant(String tenantId, String moduleId, String policyKey, String value, String opsLoginId) {
        String v = validate(moduleId, policyKey, value);
        List<String> t = jdbc.queryForList("SELECT tenant_id FROM tenant WHERE tenant_id = ? FOR UPDATE", String.class,
                tenantId);
        if (t.isEmpty()) {
            throw new NotFoundException("고객사를 찾을 수 없어요");
        }
        List<String> cur = jdbc.queryForList("SELECT policy_value FROM tenant_module_policy"
                + " WHERE tenant_id = ? AND module_id = ? AND policy_key = ?", String.class, tenantId, moduleId, policyKey);
        String before = cur.isEmpty() ? null : cur.get(0);
        if (v == null) {
            jdbc.update("DELETE FROM tenant_module_policy WHERE tenant_id = ? AND module_id = ? AND policy_key = ?",
                    tenantId, moduleId, policyKey);
        } else if (cur.isEmpty()) {
            jdbc.update("INSERT INTO tenant_module_policy (tenant_id, module_id, policy_key, policy_value, updated_by)"
                    + " VALUES (?, ?, ?, ?, ?)", tenantId, moduleId, policyKey, v, opsLoginId);
        } else {
            jdbc.update("UPDATE tenant_module_policy SET policy_value = ?, updated_by = ?, updated_at = SYSTIMESTAMP"
                    + " WHERE tenant_id = ? AND module_id = ? AND policy_key = ?", v, opsLoginId, tenantId, moduleId,
                    policyKey);
        }
        return new Change(moduleId, policyKey, before, v);
    }

    /** 모듈·키를 확인하고 값을 저장 형식으로 바꾼다. 비어 있으면 null. */
    static String validate(String moduleId, String policyKey, String value) {
        if (!modules().contains(moduleId)) {
            throw new NotFoundException("정책을 둘 수 없는 모듈이에요");
        }
        if (!keys(moduleId).contains(policyKey)) {
            throw new NotFoundException("없는 정책이에요");
        }
        String v = value == null ? "" : value.strip();
        if (v.isEmpty()) {
            return null;
        }
        switch (policyKey) {
            case EXPORT_WITHOUT_PAYROLL -> {
                if (!v.equals("Y") && !v.equals("N")) {
                    throw new InvalidException("내보내기는 허용(Y)·막음(N) 중 하나예요");
                }
            }
            case READONLY_DAYS -> {
                if (!v.matches("[0-9]{1,4}") || Integer.parseInt(v) > MAX_READONLY_DAYS) {
                    throw new InvalidException("읽기 전용 기간은 0~" + MAX_READONLY_DAYS + "일로 입력해 주세요");
                }
                v = Integer.toString(Integer.parseInt(v));
            }
            default -> {
                if (!v.equals(KEEP) && !v.equals(DELETE)) {
                    throw new InvalidException("민감정보 처리는 유지(KEEP)·삭제(DELETE) 중 하나예요");
                }
            }
        }
        return v;
    }

    private boolean tenantExists(String tenantId) {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM tenant WHERE tenant_id = ?", Integer.class, tenantId);
        return n != null && n > 0;
    }
}
