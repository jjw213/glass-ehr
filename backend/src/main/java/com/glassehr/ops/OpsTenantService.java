package com.glassehr.ops;

import com.glassehr.tenant.DbTenantModuleResolver;
import com.glassehr.tenant.ModuleEndings;
import com.glassehr.tenant.ModulePendingWork;
import com.glassehr.tenant.ModulePolicies;
import com.glassehr.tenant.TenantModuleOptions;
import com.glassehr.tenant.TenantModules;
import java.sql.Date;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 운영자 콘솔의 고객사 관리(#177, docs/saas-design.md 2.2·2.4): 상세 조회, 상태 변경, 모듈 켜기/끄기.
 * 운영자는 고객사 밖에 있으므로 고객사 ID 는 경로로 받는다(고객사 세션의 "세션에서만" 규칙은 고객사 사용자용).
 * 바뀐 상태·모듈은 고객사 사용자의 다음 요청부터 적용된다(DbAuthUserResolver·DbTenantModuleResolver 가 요청마다 읽음).
 */
@Service
public class OpsTenantService {

    /** 운영자가 고를 수 있는 상태. TERMINATED(해지)는 데이터 내보내기·파기 절차로만 바꾼다(이슈 #177). */
    static final Set<String> SETTABLE_STATUS = Set.of("TRIAL", "ACTIVE", "SUSPENDED");
    static final int MAX_REASON = 150;

    /** 잘못된 입력(400). */
    public static class InvalidException extends RuntimeException {
        public InvalidException(String msg) {
            super(msg);
        }
    }

    /** 없는 고객사·모듈(404). */
    public static class NotFoundException extends RuntimeException {
        public NotFoundException(String msg) {
            super(msg);
        }
    }

    public record EnterRow(String enterCd, String enterName, boolean active, long employeeCount) {
    }

    /** 모듈 한 줄. 행이 없는 선택 모듈은 꺼짐(enabled=false, 기간 없음). */
    public record ModuleRow(String moduleId, boolean required, boolean enabled, LocalDate startedAt, LocalDate endsAt) {
    }

    /** 모듈 하위 옵션 한 줄(#283). moduleId = 부모 모듈. 행이 없으면 꺼짐(기간 없음). 부모 모듈이 꺼지면 켜져 있어도 쓰지 못한다. */
    public record OptionRow(String optionKey, String moduleId, boolean enabled, LocalDate startedAt, LocalDate endsAt) {
    }

    public record Detail(String tenantId, String tenantName, String slug, String status, LocalDateTime trialEndsAt,
            LocalDateTime createdAt, List<EnterRow> enters, long employeeCount, LocalDateTime lastLoginAt,
            List<ModuleRow> modules, List<OptionRow> options) {
    }

    private final JdbcTemplate jdbc;
    private final OpsAudit audit;
    private final Clock clock;
    private final ModuleEndings endings;
    private final ModulePolicies policies;

    public OpsTenantService(JdbcTemplate jdbc, OpsAudit audit, ModuleEndings endings, ModulePolicies policies) {
        this.jdbc = jdbc;
        this.audit = audit;
        this.endings = endings;
        this.policies = policies;
        this.clock = Clock.system(ZoneId.of("Asia/Seoul"));
    }

    public Optional<Detail> detail(String tenantId) {
        List<Map<String, Object>> t = jdbc.queryForList("SELECT tenant_id, tenant_name, slug, status, trial_ends_at,"
                + " created_at FROM tenant WHERE tenant_id = ?", tenantId);
        if (t.isEmpty()) {
            return Optional.empty();
        }
        Map<String, Object> row = t.get(0);
        List<EnterRow> enters = jdbc.query("SELECT c.enter_cd, c.enter_name, c.use_yn,"
                + " (SELECT COUNT(*) FROM employee e WHERE e.enter_cd = c.enter_cd"
                + "   AND NVL(e.emp_status, 'ACTIVE') <> 'RETIRED') AS emp_count"
                + " FROM enter_company c WHERE c.tenant_id = ? ORDER BY c.sort_order, c.enter_cd",
                (rs, i) -> new EnterRow(rs.getString("enter_cd"), rs.getString("enter_name"),
                        "Y".equals(rs.getString("use_yn")), rs.getLong("emp_count")), tenantId);
        Timestamp last = jdbc.queryForObject("SELECT MAX(l.occurred_at) FROM login_access_log l"
                + " JOIN enter_company c ON c.enter_cd = l.enter_cd"
                + " WHERE c.tenant_id = ? AND l.event_code = 'LOGIN_SUCCESS'", Timestamp.class, tenantId);
        return Optional.of(new Detail((String) row.get("tenant_id"), (String) row.get("tenant_name"),
                (String) row.get("slug"), (String) row.get("status"), time(row.get("trial_ends_at")),
                time(row.get("created_at")), enters, enters.stream().mapToLong(EnterRow::employeeCount).sum(),
                last == null ? null : last.toLocalDateTime(), modules(tenantId), options(tenantId)));
    }

    /** {@link TenantModuleOptions#ALL} 순서의 옵션 목록(#283). */
    List<OptionRow> options(String tenantId) {
        Map<String, OptionRow> rows = new HashMap<>();
        jdbc.query("SELECT option_key, enabled, started_at, ends_at FROM tenant_module_option WHERE tenant_id = ?", rs -> {
            String key = rs.getString("option_key");
            rows.put(key, new OptionRow(key, TenantModuleOptions.moduleOf(key), "Y".equals(rs.getString("enabled")),
                    day(rs.getDate("started_at")), day(rs.getDate("ends_at"))));
        }, tenantId);
        return TenantModuleOptions.ALL.stream()
                .map(k -> rows.getOrDefault(k, new OptionRow(k, TenantModuleOptions.moduleOf(k), false, null, null)))
                .toList();
    }

    /**
     * 옵션 켜기/끄기와 기간(#283). 켤 때 시작일이 없으면 오늘(Asia/Seoul). 끈 행도 지우지 않는다.
     * 부모 모듈 구독은 따로 본다(옵션만 켜도 부모 모듈이 꺼져 있으면 쓰지 못한다, DbTenantModuleResolver).
     * 감사 기록은 모듈 변경(TENANT_MODULE_CHANGE)과 같은 종류로 남기고 detail 에 옵션 키를 적는다.
     */
    @Transactional
    public OptionRow setOption(String tenantId, String optionKey, boolean enabled, LocalDate startedAt,
            LocalDate endsAt, OpsUser user, String clientIp) {
        if (!TenantModuleOptions.ALL.contains(optionKey)) {
            throw new NotFoundException("없는 옵션이에요");
        }
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM tenant WHERE tenant_id = ?", Integer.class, tenantId);
        if (n == null || n == 0) {
            throw new NotFoundException("고객사를 찾을 수 없어요");
        }
        LocalDate start = startedAt != null ? startedAt : LocalDate.now(clock);
        if (endsAt != null && endsAt.isBefore(start)) {
            throw new InvalidException("종료일은 시작일보다 앞설 수 없어요");
        }
        String mergeSql = "MERGE INTO tenant_module_option m USING (SELECT ? AS tenant_id, ? AS option_key FROM dual) s"
                + " ON (m.tenant_id = s.tenant_id AND m.option_key = s.option_key)"
                + " WHEN MATCHED THEN UPDATE SET enabled = ?, started_at = ?, ends_at = ?, updated_at = SYSTIMESTAMP"
                + " WHEN NOT MATCHED THEN INSERT (tenant_id, option_key, enabled, started_at, ends_at)"
                + " VALUES (s.tenant_id, s.option_key, ?, ?, ?)";
        jdbc.update(mergeSql,
                new Object[] { tenantId, optionKey, yn(enabled), Date.valueOf(start), date(endsAt),
                        yn(enabled), Date.valueOf(start), date(endsAt) },
                new int[] { Types.VARCHAR, Types.VARCHAR, Types.CHAR, Types.DATE, Types.DATE,
                        Types.CHAR, Types.DATE, Types.DATE });
        audit.record(user.loginId(), tenantId, OpsAudit.Action.TENANT_MODULE_CHANGE,
                "옵션 " + optionKey + " " + (enabled ? "켬" : "끔") + " " + start + "~" + (endsAt == null ? "" : endsAt),
                clientIp);
        return new OptionRow(optionKey, TenantModuleOptions.moduleOf(optionKey), enabled, start, endsAt);
    }

    /** {@link TenantModules#ALL} 순서의 모듈 목록. 필수 모듈은 행과 상관없이 늘 켜짐(DbTenantModuleResolver 와 같다). */
    List<ModuleRow> modules(String tenantId) {
        Map<String, ModuleRow> rows = new HashMap<>();
        jdbc.query("SELECT module_id, enabled, started_at, ends_at FROM tenant_module WHERE tenant_id = ?", rs -> {
            String id = rs.getString("module_id");
            rows.put(id, new ModuleRow(id, TenantModules.isRequired(id), "Y".equals(rs.getString("enabled")),
                    day(rs.getDate("started_at")), day(rs.getDate("ends_at"))));
        }, tenantId);
        return TenantModules.ALL.stream().map(id -> {
            ModuleRow r = rows.get(id);
            if (TenantModules.isRequired(id)) {
                return new ModuleRow(id, true, true, r == null ? null : r.startedAt(), null);
            }
            return r != null ? r : new ModuleRow(id, false, false, null, null);
        }).toList();
    }

    /**
     * 상태 변경. 사유 필수, TERMINATED 로도·TERMINATED 에서도 바꾸지 않는다. TRIAL 은 체험 종료 시각(미래)이 필요하고
     * TRIAL 이 아니면 체험 종료 시각을 지운다(V051 ck_tenant_trial).
     */
    @Transactional
    public void changeStatus(String tenantId, String newStatus, LocalDateTime trialEndsAt, String reason,
            OpsUser user, String clientIp) {
        String why = reason == null ? "" : reason.strip();
        if (why.isEmpty()) {
            throw new InvalidException("상태를 바꾸는 사유를 입력해 주세요");
        }
        if (why.length() > MAX_REASON) {
            throw new InvalidException("사유는 " + MAX_REASON + "자 이하로 입력해 주세요");
        }
        if ("TERMINATED".equals(newStatus)) {
            throw new InvalidException("해지는 데이터 내보내기·파기 절차로만 할 수 있어요");
        }
        if (newStatus == null || !SETTABLE_STATUS.contains(newStatus)) {
            throw new InvalidException("상태는 TRIAL·ACTIVE·SUSPENDED 중 하나여야 해요");
        }
        List<String> cur = jdbc.queryForList("SELECT status FROM tenant WHERE tenant_id = ? FOR UPDATE", String.class,
                tenantId);
        if (cur.isEmpty()) {
            throw new NotFoundException("고객사를 찾을 수 없어요");
        }
        String old = cur.get(0);
        if ("TERMINATED".equals(old)) {
            throw new InvalidException("해지된 고객사는 상태를 바꿀 수 없어요");
        }
        LocalDateTime trial = null;
        if ("TRIAL".equals(newStatus)) {
            if (trialEndsAt == null || !trialEndsAt.isAfter(LocalDateTime.now(clock))) {
                throw new InvalidException("무료체험은 지금 이후의 체험 종료 시각이 필요해요");
            }
            trial = trialEndsAt;
        } else if (newStatus.equals(old)) {
            throw new InvalidException("이미 같은 상태예요");
        }
        jdbc.update("UPDATE tenant SET status = ?, trial_ends_at = ?, updated_at = SYSTIMESTAMP WHERE tenant_id = ?",
                newStatus, trial == null ? null : Timestamp.valueOf(trial), tenantId);
        if ("TRIAL".equals(old) && "SUSPENDED".equals(newStatus)) {
            jdbc.update("UPDATE trial_application SET expired_at = ? WHERE tenant_id = ? AND status = 'CREATED'",
                    Timestamp.valueOf(LocalDateTime.now(clock)), tenantId);
        } else if ("TRIAL".equals(newStatus) || "ACTIVE".equals(newStatus)) {
            jdbc.update("UPDATE trial_application SET expired_at = NULL WHERE tenant_id = ? AND status = 'CREATED'",
                    tenantId);
        }
        audit.record(user.loginId(), tenantId, OpsAudit.Action.TENANT_STATUS_CHANGE,
                old + "→" + newStatus + (trial == null ? "" : "(체험 종료 " + trial.toLocalDate() + ")") + ": " + why,
                clientIp);
    }

    /**
     * 모듈 켜기/끄기와 기간. 필수 모듈은 끄거나 종료일을 둘 수 없다(V054 ck_tenant_module_required).
     * 켤 때 시작일이 없으면 오늘(Asia/Seoul). 끈 행도 지우지 않는다(다시 켜면 데이터 그대로, 2.4).
     */
    @Transactional
    public ModuleRow setModule(String tenantId, String moduleId, boolean enabled, LocalDate startedAt,
            LocalDate endsAt, OpsUser user, String clientIp) {
        if (!TenantModules.ALL.contains(moduleId)) {
            throw new NotFoundException("없는 모듈이에요");
        }
        // 고객사 행 잠금: 민감정보 삭제 배치(SensitivePurgeJob, #432)와 같은 잠금. 배치가 상태를 확인하고 지우는 사이에
        // 재구독(켜기)·기간 변경이 끼어들지 못하게 한다.
        List<String> locked = jdbc.queryForList("SELECT tenant_id FROM tenant WHERE tenant_id = ? FOR UPDATE",
                String.class, tenantId);
        if (locked.isEmpty()) {
            throw new NotFoundException("고객사를 찾을 수 없어요");
        }
        if (TenantModules.isRequired(moduleId) && (!enabled || endsAt != null)) {
            throw new InvalidException("필수 모듈은 끄거나 종료일을 둘 수 없어요");
        }
        // 시작일을 생략하면 기존 행의 시작일을 그대로 둔다(#428: 끌 때 시작일을 오늘로 덮으면 마지막 사용일보다 늦어져
        // 읽기 전용 기간 없이 바로 꺼진다). 행이 없을 때만 오늘(Asia/Seoul).
        LocalDate start = startedAt;
        if (start == null) {
            start = jdbc.query("SELECT started_at FROM tenant_module WHERE tenant_id = ? AND module_id = ?",
                    rs -> rs.next() ? day(rs.getDate(1)) : null, tenantId, moduleId);
        }
        if (start == null) {
            start = LocalDate.now(clock);
        }
        if (endsAt != null && endsAt.isBefore(start)) {
            throw new InvalidException("종료일은 시작일보다 앞설 수 없어요");
        }
        // 끈 날(disabled_on, V129 #428): 켜짐 → 꺼짐으로 바뀔 때만 오늘로 둔다. 이미 꺼진 행을 다시 저장해도 끈 날은
        // 그대로(읽기 전용 기간이 늘어나지 않게), 켜면 비운다(재구독하면 데이터 그대로 켜짐).
        Date today = Date.valueOf(LocalDate.now(clock));
        if (enabled) {
            recordGap(tenantId, moduleId, start, LocalDate.now(clock));
        }
        String mergeSql = "MERGE INTO tenant_module m USING (SELECT ? AS tenant_id, ? AS module_id FROM dual) s"
                + " ON (m.tenant_id = s.tenant_id AND m.module_id = s.module_id)"
                + " WHEN MATCHED THEN UPDATE SET disabled_on = CASE WHEN ? = 'Y' THEN NULL"
                + " WHEN m.enabled = 'Y' THEN ? ELSE m.disabled_on END,"
                + " enabled = ?, started_at = ?, ends_at = ?, updated_at = SYSTIMESTAMP"
                + " WHEN NOT MATCHED THEN INSERT (tenant_id, module_id, enabled, started_at, ends_at)"
                + " VALUES (s.tenant_id, s.module_id, ?, ?, ?)";
        jdbc.update(mergeSql,
                new Object[] { tenantId, moduleId, yn(enabled), today, yn(enabled), Date.valueOf(start), date(endsAt),
                        yn(enabled), Date.valueOf(start), date(endsAt) },
                new int[] { Types.VARCHAR, Types.VARCHAR, Types.CHAR, Types.DATE, Types.CHAR, Types.DATE, Types.DATE,
                        Types.CHAR, Types.DATE, Types.DATE });
        audit.record(user.loginId(), tenantId, OpsAudit.Action.TENANT_MODULE_CHANGE,
                moduleId + " " + (enabled ? "켬" : "끔") + " " + start + "~" + (endsAt == null ? "" : endsAt), clientIp);
        return new ModuleRow(moduleId, TenantModules.isRequired(moduleId), enabled, start, endsAt);
    }

    /**
     * 재구독(#430): 이미 끝난 모듈을 다시 켜면 마지막으로 켜져 있던 날 다음 날 ~ 다시 켜지는 날 전날을 비어 있는 기간
     * (tenant_module_gap, V137)으로 남긴다. 근태는 이 기간을 집계하지 않는다 — 출퇴근 기록이 없다고 결근으로 만들지 않는다.
     * 다시 켜지는 날 = 새 시작일이 오늘 뒤면 그날, 아니면 오늘(시작일을 생략하면 옛 시작일이 그대로 남기 때문).
     */
    private void recordGap(String tenantId, String moduleId, LocalDate start, LocalDate today) {
        LocalDate reopen = start.isAfter(today) ? start : today;
        // 미래 시작일로 재구독하면서 미리 남긴 빈 기간(끝이 오늘 이후)이 있으면, 시작일이 바뀐 만큼 그 끝을 다시 맞춘다.
        // 시작일을 앞당겼는데 옛 빈 기간을 두면 실제로 켜진 날의 출퇴근까지 집계에서 빠진다(#430 리뷰).
        List<LocalDate> pending = jdbc.query("SELECT off_from FROM tenant_module_gap WHERE tenant_id = ?"
                + " AND module_id = ? AND off_to >= ?", (rs, i) -> day(rs.getDate(1)), tenantId, moduleId,
                Date.valueOf(today));
        if (!pending.isEmpty()) {
            for (LocalDate from : pending) {
                if (reopen.minusDays(1).isBefore(from)) {
                    jdbc.update("DELETE FROM tenant_module_gap WHERE tenant_id = ? AND module_id = ? AND off_from = ?",
                            tenantId, moduleId, Date.valueOf(from));
                } else {
                    jdbc.update("UPDATE tenant_module_gap SET off_to = ? WHERE tenant_id = ? AND module_id = ?"
                            + " AND off_from = ?", Date.valueOf(reopen.minusDays(1)), tenantId, moduleId,
                            Date.valueOf(from));
                }
            }
            return;
        }
        List<LocalDate[]> rows = jdbc.query("SELECT enabled, started_at, ends_at, disabled_on FROM tenant_module"
                + " WHERE tenant_id = ? AND module_id = ?", (rs, i) -> {
                    boolean on = "Y".equals(rs.getString("enabled"));
                    LocalDate oldStart = day(rs.getDate("started_at"));
                    return new LocalDate[] { on ? oldStart : null, DbTenantModuleResolver.lastOnDay(on, oldStart,
                            day(rs.getDate("ends_at")), day(rs.getDate("disabled_on"))) };
                }, tenantId, moduleId);
        LocalDate runningSince = rows.isEmpty() ? null : rows.get(0)[0];
        LocalDate last = rows.isEmpty() ? null : rows.get(0)[1];
        if (last == null || !last.isBefore(today)) {
            // 쓰는 중(재구독 뒤 포함)에 시작일을 뒤로 미루면, 새로 쓰지 않게 된 날 = max(옛 시작일, 오늘) ~ 새 시작일 전날.
            // 오늘 전은 실제로 켜져 있던 날이라 빈 기간에 넣지 않는다. 가장 최근 빈 기간이 그 바로 전날에 끝나 현재 구독에
            // 이어질 때만 늘리고, 아니면(과거 빈 기간 뒤 정상 사용) 새로 빈 날만 따로 남긴다(#430 리뷰).
            // 재구독한 적이 없으면(빈 기간 없음) 남길 것이 없다 — 첫 시작일 전은 원래 집계 대상이 아니다.
            // (끝이 오늘 이후인 빈 기간은 위에서 처리하고 돌아갔으므로 남은 빈 기간은 모두 어제까지 끝나 겹치지 않는다.)
            LocalDate newFrom = runningSince == null || runningSince.isBefore(today) ? today : runningSince;
            LocalDate newTo = start.minusDays(1);
            if (runningSince != null && !newTo.isBefore(newFrom)) {
                List<LocalDate[]> latest = jdbc.query("SELECT off_from, off_to FROM tenant_module_gap"
                        + " WHERE tenant_id = ? AND module_id = ? ORDER BY off_from DESC",
                        (rs, i) -> new LocalDate[] { day(rs.getDate(1)), day(rs.getDate(2)) }, tenantId, moduleId);
                if (latest.isEmpty()) {
                    return;
                }
                if (latest.get(0)[1].equals(newFrom.minusDays(1))) {
                    jdbc.update("UPDATE tenant_module_gap SET off_to = ? WHERE tenant_id = ? AND module_id = ?"
                            + " AND off_from = ?", Date.valueOf(newTo), tenantId, moduleId,
                            Date.valueOf(latest.get(0)[0]));
                } else {
                    jdbc.update("INSERT INTO tenant_module_gap (tenant_id, module_id, off_from, off_to)"
                            + " VALUES (?, ?, ?, ?)", tenantId, moduleId, Date.valueOf(newFrom), Date.valueOf(newTo));
                }
            }
            return; // 끝난 적 없음·아직 쓰는 중
        }
        LocalDate offFrom = last.plusDays(1);
        LocalDate offTo = reopen.minusDays(1);
        if (offTo.isBefore(offFrom)) {
            return;
        }
        jdbc.update("INSERT INTO tenant_module_gap (tenant_id, module_id, off_from, off_to) VALUES (?, ?, ?, ?)",
                tenantId, moduleId, Date.valueOf(offFrom), Date.valueOf(offTo));
    }

    /**
     * 모듈 해지 예약 화면 데이터(#429). endsAt = 지금 종료일(없으면 예약 없음), readOnlyUntil = 지금 종료일 기준 읽기 전용
     * 마지막 날(정책 0일이면 null), pending = 진행 중 작업 건수(개인정보 없음).
     */
    public record Termination(String moduleId, boolean enabled, LocalDate startedAt, LocalDate endsAt, int readOnlyDays,
            LocalDate readOnlyUntil, List<ModulePendingWork.Item> pending, long pendingTotal, List<String> warnings) {
    }

    /** 근태 읽기 전용 기간이 0일일 때 해지 예약 화면 경고(#430). */
    public static final String NO_FINAL_CLOSE_WARNING = "읽기 전용 기간이 0일이라 종료일 다음 날부터 근태 월 마감을 할 수"
            + " 없어요. 종료일이 속한 달의 근태 마감은 종료일까지 끝내 주세요";

    static List<String> warnings(String moduleId, int readOnlyDays) {
        return TenantModules.ATTENDANCE.equals(moduleId) && readOnlyDays <= 0 ? List.of(NO_FINAL_CLOSE_WARNING)
                : List.of();
    }

    /** 진행 중 작업이 있는데 운영자가 확인(acknowledged)하지 않았다(409). 건수를 함께 돌려준다. */
    public static class PendingWorkException extends RuntimeException {
        private final transient List<ModulePendingWork.Item> pending;

        public PendingWorkException(List<ModulePendingWork.Item> pending) {
            super("진행 중인 작업이 있어요. 확인하고 진행하려면 '알고 진행'을 골라 주세요");
            this.pending = List.copyOf(pending);
        }

        public List<ModulePendingWork.Item> pending() {
            return pending;
        }
    }

    private record ModuleState(boolean enabled, LocalDate startedAt, LocalDate endsAt) {
    }

    /** 해지 예약 확인(#429). 없는 고객사·모듈 404, 필수 모듈 400. */
    public Termination termination(String tenantId, String moduleId) {
        requireOptionalModule(moduleId);
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM tenant WHERE tenant_id = ?", Integer.class, tenantId);
        if (n == null || n == 0) {
            throw new NotFoundException("고객사를 찾을 수 없어요");
        }
        return termination(tenantId, moduleId, moduleState(tenantId, moduleId), LocalDate.now(clock));
    }

    private Termination termination(String tenantId, String moduleId, ModuleState s, LocalDate today) {
        List<ModulePendingWork.Item> pending = endings.pending(tenantId, moduleId, today);
        int days = Math.max(0, policies.policy(tenantId, moduleId).readOnlyDays());
        LocalDate endsAt = s == null ? null : s.endsAt();
        return new Termination(moduleId, s != null && s.enabled(), s == null ? null : s.startedAt(), endsAt, days,
                endsAt == null ? null : endings.readOnlyUntil(tenantId, moduleId, endsAt), pending, total(pending),
                warnings(moduleId, days));
    }

    /**
     * 모듈 해지 예약·종료일 변경(#429). 켜져 있고 아직 끝나지 않은(종료일 전·당일) 선택 모듈만. 종료일은 오늘 이후(오늘 포함),
     * 사유 필수. 진행 중 작업(마감 안 된 근태 월·확정·지급 안 된 급여 차수·결재 중 문서)이 있으면 acknowledged 가
     * 있어야 진행한다(경고만, 막지 않음). 종료일 다음 날부터 읽기 전용(#428)·꺼짐은 DbTenantModuleResolver 가 정한다.
     */
    @Transactional
    public Termination scheduleEnd(String tenantId, String moduleId, LocalDate endsAt, String reason,
            boolean acknowledged, OpsUser user, String clientIp) {
        requireOptionalModule(moduleId);
        String why = reason(reason, "해지 예약 사유를 입력해 주세요");
        if (endsAt == null) {
            throw new InvalidException("종료일을 입력해 주세요");
        }
        lockTenant(tenantId);
        LocalDate today = LocalDate.now(clock);
        ModuleState s = requireNotEnded(moduleState(tenantId, moduleId), today);
        if (endsAt.isBefore(today)) {
            throw new InvalidException("종료일은 오늘이나 그 뒤여야 해요");
        }
        if (s.startedAt() != null && endsAt.isBefore(s.startedAt())) {
            throw new InvalidException("종료일은 시작일보다 앞설 수 없어요");
        }
        List<ModulePendingWork.Item> pending = endings.pending(tenantId, moduleId, today);
        long total = total(pending);
        if (total > 0 && !acknowledged) {
            throw new PendingWorkException(pending);
        }
        jdbc.update("UPDATE tenant_module SET ends_at = ?, updated_at = SYSTIMESTAMP WHERE tenant_id = ? AND module_id = ?",
                Date.valueOf(endsAt), tenantId, moduleId);
        audit.record(user.loginId(), tenantId, OpsAudit.Action.TENANT_MODULE_CHANGE,
                moduleId + " 해지 예약 " + (s.endsAt() == null ? "" : s.endsAt() + "→") + endsAt
                        + (total > 0 ? " (진행 중 " + total + "건 알고 진행)" : "") + ": " + why,
                clientIp);
        return termination(tenantId, moduleId, new ModuleState(true, s.startedAt(), endsAt), today);
    }

    /** 해지 예약 취소(#429). 종료일 전·당일까지만, 사유 필수. 종료일을 비워 계속 켜 둔다. */
    @Transactional
    public Termination cancelEnd(String tenantId, String moduleId, String reason, OpsUser user, String clientIp) {
        requireOptionalModule(moduleId);
        String why = reason(reason, "해지 예약을 취소하는 사유를 입력해 주세요");
        lockTenant(tenantId);
        LocalDate today = LocalDate.now(clock);
        ModuleState s = requireNotEnded(moduleState(tenantId, moduleId), today);
        if (s.endsAt() == null) {
            throw new InvalidException("취소할 해지 예약이 없어요");
        }
        jdbc.update("UPDATE tenant_module SET ends_at = NULL, updated_at = SYSTIMESTAMP WHERE tenant_id = ? AND module_id = ?",
                tenantId, moduleId);
        audit.record(user.loginId(), tenantId, OpsAudit.Action.TENANT_MODULE_CHANGE,
                moduleId + " 해지 예약 취소(" + s.endsAt() + "): " + why, clientIp);
        return termination(tenantId, moduleId, new ModuleState(true, s.startedAt(), null), today);
    }

    private static void requireOptionalModule(String moduleId) {
        if (!TenantModules.ALL.contains(moduleId)) {
            throw new NotFoundException("없는 모듈이에요");
        }
        if (TenantModules.isRequired(moduleId)) {
            throw new InvalidException("필수 모듈은 해지할 수 없어요");
        }
    }

    private static String reason(String reason, String emptyMsg) {
        String why = reason == null ? "" : reason.strip();
        if (why.isEmpty()) {
            throw new InvalidException(emptyMsg);
        }
        if (why.length() > MAX_REASON) {
            throw new InvalidException("사유는 " + MAX_REASON + "자 이하로 입력해 주세요");
        }
        return why;
    }

    /** 고객사 행 잠금(setModule·SensitivePurgeJob 과 같은 잠금). 없으면 404. */
    private void lockTenant(String tenantId) {
        if (jdbc.queryForList("SELECT tenant_id FROM tenant WHERE tenant_id = ? FOR UPDATE", String.class, tenantId)
                .isEmpty()) {
            throw new NotFoundException("고객사를 찾을 수 없어요");
        }
    }

    /** 켜져 있고 종료일이 지나지 않은 모듈만 예약·변경·취소할 수 있다(이슈: 종료일 전까지). */
    private static ModuleState requireNotEnded(ModuleState s, LocalDate today) {
        if (s == null || !s.enabled()) {
            throw new InvalidException("켜져 있는 모듈만 해지 예약할 수 있어요");
        }
        if (s.endsAt() != null && s.endsAt().isBefore(today)) {
            throw new InvalidException("이미 종료일이 지난 모듈이에요. 종료일 전까지만 바꿀 수 있어요");
        }
        return s;
    }

    private ModuleState moduleState(String tenantId, String moduleId) {
        List<ModuleState> rows = jdbc.query("SELECT enabled, started_at, ends_at FROM tenant_module"
                + " WHERE tenant_id = ? AND module_id = ?", (rs, i) -> new ModuleState("Y".equals(rs.getString("enabled")),
                        day(rs.getDate("started_at")), day(rs.getDate("ends_at"))), tenantId, moduleId);
        return rows.isEmpty() ? null : rows.get(0);
    }

    private static long total(List<ModulePendingWork.Item> items) {
        return items.stream().mapToLong(ModulePendingWork.Item::count).sum();
    }

    private static String yn(boolean b) {
        return b ? "Y" : "N";
    }

    private static Date date(LocalDate d) {
        return d == null ? null : Date.valueOf(d);
    }

    private static LocalDate day(java.sql.Date d) {
        return d == null ? null : d.toLocalDate();
    }

    private static LocalDateTime time(Object o) {
        if (o instanceof Timestamp ts) {
            return ts.toLocalDateTime();
        }
        if (o instanceof LocalDateTime ldt) {
            return ldt;
        }
        return null;
    }
}
