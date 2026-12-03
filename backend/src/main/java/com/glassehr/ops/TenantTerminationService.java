package com.glassehr.ops;

import com.glassehr.employee.EmpRrn;
import com.glassehr.employee.EmpRrnRepository;
import com.glassehr.employee.RrnCrypto;
import com.glassehr.employee.RrnKeyMigration;
import com.glassehr.employee.TenantRrnKeys;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.sql.ResultSetMetaData;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.ResultSetExtractor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 계약 해지 고객사의 데이터 반환·파기(#181, docs/saas-design.md 2.2). 운영자만 쓴다.
 * <ol>
 *   <li>해지: 상태를 TERMINATED 로 바꾸고 해지 시각을 남긴다. 되돌릴 수 없다. 고객사 사용자는 다음 요청부터 끊긴다
 *       (DbAuthUserResolver 가 요청마다 고객사 상태를 읽음).</li>
 *   <li>내보내기: 고객사 데이터 전체(사원·조직·발령·근태·계약·첨부 등 고객사 법인의 모든 테이블)를 CSV + 첨부 파일로 담은
 *       AES-256 암호 zip. 주민등록번호 평문 포함 여부는 운영자가 고르고 감사 기록에 남긴다. 내려받기 링크는 1회·24시간
 *       (설정값).</li>
 *   <li>파기: 해지 뒤 보관 일수(설정값, 기본 30일)가 지나고 고객사가 내보내기 파일을 내려받은 기록이 있으면 고객사 행을
 *       모두 지우고 주민등록번호 키(DEK)를 파기한 뒤 파기 확인서를 만든다.</li>
 * </ol>
 * 근거: 개인정보 보호법 제26조(업무위탁 — 우리는 수탁자), 제21조(보유기간 경과 시 지체 없이 파기).
 * 근로기준법 제42조(근로자 명부·근로계약 서류 3년 보존)의 의무는 사용자인 고객사에 있으므로, 내보내기 파일을 고객사가
 * 가져간 것을 확인한 뒤 파기한다(저장소 주인 결정 2026-12-03). 3년이라는 기간 자체는 이 코드가 계산하지 않는다.
 */
@Service
public class TenantTerminationService {

    static final int MAX_REASON = 150;
    static final String DOWNLOAD_PATH = "/api/ops/tenant-exports/";
    /** 내보내기에서 뺄 열: 비밀번호 해시·OTP 비밀키·토큰·검색용 해시처럼 돌려줄 의미가 없고 새면 위험한 값. */
    static final Pattern SECRET_COLUMN = Pattern.compile(".*(PASSWORD|PASSWD|SECRET|TOTP|TOKEN|HASH).*");
    /** 내려받기 링크 주체(운영자 세션 없이 링크로 내려받는다). */
    static final String LINK_ACTOR = "export-link";

    /** 지금 상태에서 할 수 없는 작업(409). */
    public static class ConflictException extends RuntimeException {
        public ConflictException(String msg) {
            super(msg);
        }
    }

    public record ExportRow(long exportId, boolean includeRrn, String createdBy, LocalDateTime createdAt,
            LocalDateTime expiresAt, LocalDateTime downloadedAt, boolean fileAvailable, int tableCount, long rowCount,
            long attachCount, long fileBytes) {
    }

    public record Certificate(long certId, String tenantId, String tenantName, LocalDateTime terminatedAt,
            LocalDateTime destroyedAt, int retentionDays, long exportId, List<String> enterCds, long totalRows,
            Map<String, Long> tableCounts, boolean keyDestroyed, String backupNotice, String destroyedBy) {
    }

    /** 해지·내보내기·파기 상태. destroyAfter = 파기할 수 있는 가장 이른 시각(해지 전이면 null). */
    public record Overview(String tenantId, String status, LocalDateTime terminatedAt, int retentionDays,
            LocalDateTime destroyAfter, boolean exportDownloaded, LocalDateTime destroyedAt, List<ExportRow> exports,
            Certificate certificate) {
    }

    /** 만든 내보내기. password·downloadPath 는 이 응답에서 한 번만 준다(저장하지 않음 / 토큰은 해시만 저장). */
    public record Created(long exportId, String downloadPath, String password, LocalDateTime expiresAt,
            int tableCount, long rowCount, long attachCount, long fileBytes) {
    }

    public record Download(String tenantId, long exportId, byte[] zip) {
    }

    private final JdbcTemplate jdbc;
    private final OpsAudit audit;
    private final TenantDataTables tables;
    private final EmpRrnRepository rrns;
    private final TenantRrnKeys keys;
    private final RrnKeyMigration keyMigration;
    private final int retentionDays;
    private final int exportValidHours;
    private final String backupRetentionDays;
    private final Clock clock = Clock.system(ZoneId.of("Asia/Seoul"));
    private final SecureRandom random = new SecureRandom();

    public TenantTerminationService(JdbcTemplate jdbc, OpsAudit audit, TenantDataTables tables,
            EmpRrnRepository rrns, TenantRrnKeys keys, RrnKeyMigration keyMigration,
            @Value("${glassehr.tenant-termination.retention-days:30}") int retentionDays,
            @Value("${glassehr.tenant-termination.export-valid-hours:24}") int exportValidHours,
            @Value("${glassehr.tenant-termination.backup-retention-days:}") String backupRetentionDays) {
        if (retentionDays < 0 || exportValidHours < 1) {
            throw new IllegalArgumentException("glassehr.tenant-termination 설정값이 잘못되었어요");
        }
        this.jdbc = jdbc;
        this.audit = audit;
        this.tables = tables;
        this.rrns = rrns;
        this.keys = keys;
        this.keyMigration = keyMigration;
        this.retentionDays = retentionDays;
        this.exportValidHours = exportValidHours;
        this.backupRetentionDays = backupRetentionDays == null ? "" : backupRetentionDays.strip();
    }

    int retentionDays() {
        return retentionDays;
    }

    /** 해지. 사유 필수, 이미 해지된 고객사는 거부. 되돌리는 API 는 없다(OpsTenantService 가 TERMINATED 에서 바꾸기를 막음). */
    @Transactional
    public void terminate(String tenantId, String reason, OpsUser user, String clientIp) {
        String why = reason == null ? "" : reason.strip();
        if (why.isEmpty()) {
            throw new OpsTenantService.InvalidException("해지 사유를 입력해 주세요");
        }
        if (why.length() > MAX_REASON) {
            throw new OpsTenantService.InvalidException("사유는 " + MAX_REASON + "자 이하로 입력해 주세요");
        }
        String old = lockStatus(tenantId);
        if ("TERMINATED".equals(old)) {
            throw new ConflictException("이미 해지된 고객사예요");
        }
        Timestamp now = Timestamp.valueOf(LocalDateTime.now(clock));
        jdbc.update("UPDATE tenant SET status = 'TERMINATED', trial_ends_at = NULL, terminated_at = ?,"
                + " updated_at = SYSTIMESTAMP WHERE tenant_id = ?", now, tenantId);
        // 체험 담당자 정보 보유기간은 체험이 끝난 때부터 센다(TrialLifecycleJob, #178).
        jdbc.update("UPDATE trial_application SET expired_at = ? WHERE tenant_id = ? AND status = 'CREATED'"
                + " AND expired_at IS NULL", now, tenantId);
        audit.record(user.loginId(), tenantId, OpsAudit.Action.TENANT_TERMINATE, old + "→TERMINATED: " + why, clientIp);
    }

    public Overview overview(String tenantId, OpsUser user, String clientIp) {
        List<Map<String, Object>> t = jdbc.queryForList("SELECT status, terminated_at, updated_at, destroyed_at"
                + " FROM tenant WHERE tenant_id = ?", tenantId);
        if (t.isEmpty()) {
            throw new OpsTenantService.NotFoundException("고객사를 찾을 수 없어요");
        }
        Map<String, Object> row = t.get(0);
        String status = (String) row.get("status");
        LocalDateTime terminated = terminatedAt(status, row.get("terminated_at"), row.get("updated_at"));
        List<ExportRow> exports = jdbc.query("SELECT export_id, include_rrn, created_by, created_at, expires_at,"
                + " downloaded_at, CASE WHEN zip_file IS NULL THEN 'N' ELSE 'Y' END AS has_file, table_count,"
                + " row_count, attach_count, file_bytes FROM tenant_export WHERE tenant_id = ? ORDER BY export_id DESC",
                (rs, i) -> new ExportRow(rs.getLong("export_id"), "Y".equals(rs.getString("include_rrn")),
                        rs.getString("created_by"), time(rs.getTimestamp("created_at")),
                        time(rs.getTimestamp("expires_at")), time(rs.getTimestamp("downloaded_at")),
                        "Y".equals(rs.getString("has_file")), rs.getInt("table_count"), rs.getLong("row_count"),
                        rs.getLong("attach_count"), rs.getLong("file_bytes")), tenantId);
        audit.record(user.loginId(), tenantId, OpsAudit.Action.TENANT_TERMINATION_VIEW, null, clientIp);
        return new Overview(tenantId, status, terminated, retentionDays,
                terminated == null ? null : terminated.plusDays(retentionDays),
                exports.stream().anyMatch(e -> e.downloadedAt() != null), time(row.get("destroyed_at")), exports,
                certificate(tenantId).orElse(null));
    }

    /**
     * 내보내기 파일을 만든다. 해지(TERMINATED)·파기 전 고객사만. includeRrn 이면 주민등록번호를 고객사 키로 풀어
     * {@code rrn/emp_rrn_plain.csv} 에 넣는다(키가 파기되었으면 409).
     */
    @Transactional
    public Created createExport(String tenantId, boolean includeRrn, OpsUser user, String clientIp) {
        String status = lockStatus(tenantId);
        if (!"TERMINATED".equals(status)) {
            throw new ConflictException("해지(TERMINATED)한 고객사만 내보낼 수 있어요");
        }
        if (destroyedAt(tenantId) != null) {
            throw new ConflictException("이미 파기한 고객사예요");
        }
        List<String> enters = tables.enterCds(tenantId);
        String password = TenantExportZip.newPassword();
        int tableCount = 0;
        long rowCount = 0;
        long[] attachments = { 0 };
        int rrnCount = 0;
        byte[] zipBytes;
        try (TenantExportZip zip = new TenantExportZip(password)) {
            for (TenantDataTables.Table t : tables.tables()) {
                TenantDataTables.Where w = TenantDataTables.where(t, tenantId, enters);
                if (w == null) {
                    continue;
                }
                rowCount += dumpTable(zip, t, w, attachments);
                tableCount++;
            }
            if (includeRrn) {
                rrnCount = dumpRrn(zip, enters);
            }
            zip.putText("README.txt", readme(tenantId, enters, includeRrn));
            zipBytes = zip.finish();
        }
        String token = newToken();
        LocalDateTime now = LocalDateTime.now(clock);
        LocalDateTime expires = now.plusHours(exportValidHours);
        jdbc.update("INSERT INTO tenant_export (tenant_id, include_rrn, token_hash, zip_file, file_bytes, table_count,"
                + " row_count, attach_count, created_by, created_at, expires_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                tenantId, includeRrn ? "Y" : "N", sha256(token), zipBytes, (long) zipBytes.length, tableCount, rowCount,
                attachments[0], user.loginId(), Timestamp.valueOf(now), Timestamp.valueOf(expires));
        Long id = jdbc.queryForObject("SELECT export_id FROM tenant_export WHERE token_hash = ?", Long.class,
                sha256(token));
        audit.record(user.loginId(), tenantId, OpsAudit.Action.TENANT_EXPORT_CREATE, "내보내기 " + id + ": 주민등록번호 "
                + (includeRrn ? "평문 포함(" + rrnCount + "건)" : "미포함") + ", 테이블 " + tableCount + "개, 행 " + rowCount
                + "건, 첨부 " + attachments[0] + "건", clientIp);
        return new Created(id == null ? 0 : id, DOWNLOAD_PATH + token, password, expires, tableCount, rowCount,
                attachments[0], zipBytes.length);
    }

    /**
     * 링크로 내려받기(1회). 처음 부르면 내려받은 시각을 남기고 파일을 지운다. 없는·쓴·만료된 링크는 빈 값(404).
     */
    @Transactional
    public Optional<Download> download(String token, String clientIp) {
        if (token == null || token.isEmpty() || token.length() > 100) {
            return Optional.empty();
        }
        byte[] hash = sha256(token);
        Timestamp now = Timestamp.valueOf(LocalDateTime.now(clock));
        int n = jdbc.update("UPDATE tenant_export SET downloaded_at = ?, download_ip = ? WHERE token_hash = ?"
                + " AND downloaded_at IS NULL AND expires_at > ? AND zip_file IS NOT NULL", now,
                clientIp == null ? null : clientIp.substring(0, Math.min(45, clientIp.length())), hash, now);
        if (n == 0) {
            return Optional.empty();
        }
        Download d = jdbc.queryForObject("SELECT export_id, tenant_id, zip_file FROM tenant_export WHERE token_hash = ?",
                (rs, i) -> new Download(rs.getString("tenant_id"), rs.getLong("export_id"), rs.getBytes("zip_file")),
                hash);
        jdbc.update("UPDATE tenant_export SET zip_file = NULL WHERE export_id = ?", d.exportId());
        audit.record(LINK_ACTOR, d.tenantId(), OpsAudit.Action.TENANT_EXPORT_DOWNLOAD,
                "내보내기 " + d.exportId() + " 내려받음", clientIp);
        return Optional.of(d);
    }

    /** 만료된 내보내기 파일을 지운다(기록은 남김). */
    public int expireExportFiles(LocalDateTime now) {
        return jdbc.update("UPDATE tenant_export SET zip_file = NULL WHERE zip_file IS NOT NULL AND expires_at <= ?",
                Timestamp.valueOf(now));
    }

    /** 지금 파기할 수 있는 고객사(해지 + 보관 일수 지남 + 내려받은 내보내기 있음 + 아직 파기 전). */
    public List<String> dueForDestruction(LocalDateTime now) {
        return jdbc.queryForList("SELECT t.tenant_id FROM tenant t WHERE t.status = 'TERMINATED'"
                + " AND t.destroyed_at IS NULL AND NVL(t.terminated_at, t.updated_at) <= ?"
                + " AND EXISTS (SELECT 1 FROM tenant_export x WHERE x.tenant_id = t.tenant_id"
                + "   AND x.downloaded_at IS NOT NULL) ORDER BY t.tenant_id", String.class,
                Timestamp.valueOf(now.minusDays(retentionDays)));
    }

    /**
     * 파기. 고객사의 모든 데이터 행을 지우고(외래키 순서, 하나의 트랜잭션) 남은 행이 0건인지 다시 센 뒤 주민등록번호 키를
     * 파기하고 파기 확인서를 만든다. 하나라도 실패하면 전부 되돌린다.
     */
    @Transactional
    public Certificate destroy(String tenantId, LocalDateTime now, String actor) {
        List<Map<String, Object>> t = jdbc.queryForList("SELECT tenant_name, status, terminated_at, updated_at,"
                + " destroyed_at FROM tenant WHERE tenant_id = ? FOR UPDATE", tenantId);
        if (t.isEmpty()) {
            throw new OpsTenantService.NotFoundException("고객사를 찾을 수 없어요");
        }
        Map<String, Object> row = t.get(0);
        if (!"TERMINATED".equals(row.get("status"))) {
            throw new ConflictException("해지(TERMINATED)한 고객사만 파기할 수 있어요");
        }
        if (row.get("destroyed_at") != null) {
            throw new ConflictException("이미 파기한 고객사예요");
        }
        LocalDateTime terminated = terminatedAt("TERMINATED", row.get("terminated_at"), row.get("updated_at"));
        if (now.isBefore(terminated.plusDays(retentionDays))) {
            throw new ConflictException("보관 기간(해지 후 " + retentionDays + "일)이 아직 지나지 않았어요");
        }
        Long exportId = jdbc.queryForObject("SELECT MAX(export_id) FROM tenant_export WHERE tenant_id = ?"
                + " AND downloaded_at IS NOT NULL", Long.class, tenantId);
        if (exportId == null) {
            // 근로기준법 제42조: 근로자 명부·근로계약 서류 3년 보존 의무는 사용자(고객사)에 있다. 가져간 것을 확인해야 지운다.
            throw new ConflictException("고객사가 내보내기 파일을 내려받은 기록이 없어요(근로기준법 제42조 보존 대상)");
        }
        List<String> enters = tables.enterCds(tenantId);
        Map<String, TenantDataTables.Table> byName = new LinkedHashMap<>();
        tables.tables().forEach(x -> byName.put(x.name(), x));
        List<TenantDataTables.Step> plan = TenantDataTables.deletePlan(byName.keySet(),
                tables.foreignKeys(byName.keySet()));
        Map<String, Long> deleted = new TreeMap<>();
        for (TenantDataTables.Step step : plan) {
            TenantDataTables.Where w = TenantDataTables.where(byName.get(step.table()), tenantId, enters);
            if (w == null) {
                continue;
            }
            if (step instanceof TenantDataTables.Nullify nf) {
                String set = nf.columns().stream().map(c -> c + " = NULL").collect(Collectors.joining(", "));
                jdbc.update("UPDATE " + nf.table() + " SET " + set + " WHERE " + w.sql(), w.args().toArray());
            } else {
                int n = jdbc.update("DELETE FROM " + step.table() + " WHERE " + w.sql(), w.args().toArray());
                if (n > 0) {
                    deleted.put(step.table(), (long) n);
                }
            }
        }
        Map<String, Long> left = tables.counts(tenantId, enters);
        left.values().removeIf(v -> v == 0);
        if (!left.isEmpty()) {
            throw new IllegalStateException("파기 뒤에도 남은 행이 있어요: " + left.keySet());
        }
        Integer keyRows = jdbc.queryForObject("SELECT COUNT(*) FROM tenant_key WHERE tenant_id = ?", Integer.class,
                tenantId);
        boolean keyDestroyed = keyRows != null && keyRows > 0;
        if (keyDestroyed) {
            try {
                keyMigration.destroy(tenantId);
            } catch (RrnKeyMigration.Conflict e) {
                throw new ConflictException(e.getMessage());
            }
        }
        Timestamp at = Timestamp.valueOf(now);
        jdbc.update("UPDATE tenant SET destroyed_at = ?, updated_at = SYSTIMESTAMP WHERE tenant_id = ?", at, tenantId);
        jdbc.update("UPDATE tenant_export SET zip_file = NULL WHERE tenant_id = ?", tenantId);
        long total = deleted.values().stream().mapToLong(Long::longValue).sum();
        String counts = deleted.entrySet().stream().map(e -> e.getKey().toLowerCase(Locale.ROOT) + "=" + e.getValue())
                .collect(Collectors.joining("\n"));
        jdbc.update("INSERT INTO tenant_destruction_cert (tenant_id, tenant_name, terminated_at, destroyed_at,"
                + " retention_days, export_id, enter_cds, total_rows, table_counts, key_destroyed, backup_notice,"
                + " destroyed_by) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)", tenantId, row.get("tenant_name"),
                Timestamp.valueOf(terminated), at, retentionDays, exportId,
                enters.isEmpty() ? "-" : String.join(",", enters), total, counts.isEmpty() ? "-" : counts,
                keyDestroyed ? "Y" : "N", backupNotice(), actor);
        audit.record(actor, tenantId, OpsAudit.Action.TENANT_DESTROY, "법인 " + enters.size() + "개, 행 " + total
                + "건 삭제, 키 " + (keyDestroyed ? "파기" : "없음"), null);
        return certificate(tenantId).orElseThrow();
    }

    /** 파기 확인서에 넣는 백업 안내. 백업 보관 일수를 설정하면 일수를 함께 적는다. */
    String backupNotice() {
        String days = backupRetentionDays.isEmpty() ? "" : "(" + backupRetentionDays + "일)";
        return "서비스 DB 에서 위 데이터를 삭제하고 주민등록번호 암호화 키를 파기했습니다. 파기 전에 만든 DB 백업에는 데이터가"
                + " 남아 있을 수 있으며, 백업 보관기간" + days + "이 지나면 백업과 함께 사라집니다.";
    }

    public Optional<Certificate> certificate(String tenantId) {
        return jdbc.query("SELECT cert_id, tenant_id, tenant_name, terminated_at, destroyed_at, retention_days,"
                + " export_id, enter_cds, total_rows, table_counts, key_destroyed, backup_notice, destroyed_by"
                + " FROM tenant_destruction_cert WHERE tenant_id = ?", (rs, i) -> {
                    Map<String, Long> counts = new TreeMap<>();
                    String text = rs.getString("table_counts");
                    if (text != null && !"-".equals(text)) {
                        for (String line : text.split("\n")) {
                            int eq = line.lastIndexOf('=');
                            if (eq > 0) {
                                counts.put(line.substring(0, eq), Long.parseLong(line.substring(eq + 1).strip()));
                            }
                        }
                    }
                    String enters = rs.getString("enter_cds");
                    return new Certificate(rs.getLong("cert_id"), rs.getString("tenant_id"),
                            rs.getString("tenant_name"), time(rs.getTimestamp("terminated_at")),
                            time(rs.getTimestamp("destroyed_at")), rs.getInt("retention_days"), rs.getLong("export_id"),
                            "-".equals(enters) ? List.of() : Arrays.asList(enters.split(",")), rs.getLong("total_rows"),
                            counts, "Y".equals(rs.getString("key_destroyed")), rs.getString("backup_notice"),
                            rs.getString("destroyed_by"));
                }, tenantId).stream().findFirst();
    }

    /** 한 테이블을 CSV 로 넣는다. BLOB 은 첨부 파일로 따로 넣고 CSV 칸에는 zip 안 경로를 적는다. RAW·비밀 열은 뺀다. */
    private long dumpTable(TenantExportZip zip, TenantDataTables.Table t, TenantDataTables.Where w, long[] attachments) {
        String lower = t.name().toLowerCase(Locale.ROOT);
        StringBuilder csv = new StringBuilder("﻿");
        Long rows = jdbc.query("SELECT * FROM " + t.name() + " WHERE " + w.sql() + " ORDER BY 1",
                (ResultSetExtractor<Long>) rs -> {
                    ResultSetMetaData md = rs.getMetaData();
                    List<Integer> cols = new ArrayList<>();
                    List<String> header = new ArrayList<>();
                    int fileNameCol = -1;
                    for (int i = 1; i <= md.getColumnCount(); i++) {
                        String name = md.getColumnName(i).toUpperCase(Locale.ROOT);
                        int type = md.getColumnType(i);
                        if (type == Types.BINARY || type == Types.VARBINARY || type == Types.LONGVARBINARY
                                || SECRET_COLUMN.matcher(name).matches()) {
                            continue;
                        }
                        if ("FILE_NAME".equals(name)) {
                            fileNameCol = i;
                        }
                        cols.add(i);
                        header.add(name.toLowerCase(Locale.ROOT));
                    }
                    csv.append(TenantExportZip.csvLine(header));
                    long n = 0;
                    while (rs.next()) {
                        String fileName = fileNameCol > 0 ? rs.getString(fileNameCol) : null;
                        List<String> cells = new ArrayList<>(cols.size());
                        for (int i : cols) {
                            int type = md.getColumnType(i);
                            if (type == Types.BLOB) {
                                byte[] b = rs.getBytes(i);
                                if (b == null) {
                                    cells.add(null);
                                } else {
                                    attachments[0]++;
                                    String path = "attachments/" + lower + "/" + attachments[0] + "_"
                                            + TenantExportZip.safeFileName(fileName);
                                    zip.put(path, b);
                                    cells.add(path);
                                }
                            } else if (type == Types.DATE || type == Types.TIMESTAMP) {
                                Timestamp ts = rs.getTimestamp(i);
                                cells.add(ts == null ? null : ts.toLocalDateTime().toString());
                            } else if (type == Types.NUMERIC || type == Types.DECIMAL) {
                                BigDecimal bd = rs.getBigDecimal(i);
                                cells.add(bd == null ? null : bd.toPlainString());
                            } else {
                                cells.add(rs.getString(i));
                            }
                        }
                        csv.append(TenantExportZip.csvLine(cells));
                        n++;
                    }
                    return n;
                }, w.args().toArray());
        zip.putText("tables/" + lower + ".csv", csv.toString());
        return rows == null ? 0 : rows;
    }

    /** 주민등록번호 평문(운영자가 고른 경우만). 키가 파기되었거나 없으면 409. */
    private int dumpRrn(TenantExportZip zip, List<String> enters) {
        StringBuilder csv = new StringBuilder("﻿").append(TenantExportZip.csvLine(List.of("enter_cd", "emp_id",
                "rrn")));
        int n = 0;
        try {
            for (String e : enters) {
                for (EmpRrn r : rrns.findByEnterCdOrderByEmpIdAsc(e)) {
                    csv.append(TenantExportZip.csvLine(List.of(e, String.valueOf(r.getEmpId()), keys.open(r).plain())));
                    n++;
                }
            }
        } catch (RrnCrypto.KeyNotConfiguredException ex) {
            throw new ConflictException("주민등록번호를 풀 수 없어요: " + ex.getMessage());
        }
        zip.putText("rrn/emp_rrn_plain.csv", csv.toString());
        return n;
    }

    private String readme(String tenantId, List<String> enters, boolean includeRrn) {
        return "Glass HR 고객사 데이터 내보내기\r\n"
                + "고객사: " + tenantId + " / 법인: " + String.join(", ", enters) + "\r\n"
                + "만든 시각(Asia/Seoul): " + LocalDateTime.now(clock).withNano(0) + "\r\n\r\n"
                + "- tables/*.csv: 테이블마다 한 파일(UTF-8, 첫 줄 열 이름). 값은 저장된 그대로이며 날짜·시각은 ISO-8601 입니다.\r\n"
                + "  엑셀에서 열 때 '=, +, -, @' 로 시작하는 값은 수식으로 해석될 수 있으니 주의하세요.\r\n"
                + "- attachments/: 첨부 파일. CSV 의 해당 칸에 이 폴더 안 경로가 적혀 있습니다.\r\n"
                + "- 비밀번호 해시·인증 비밀값·검색용 해시·암호문 열은 넣지 않았습니다.\r\n"
                + (includeRrn ? "- rrn/emp_rrn_plain.csv: 주민등록번호 평문(법인·사원 ID 별). 안전하게 보관하세요.\r\n"
                        : "- 주민등록번호 평문은 넣지 않았습니다(emp_rrn.csv 에는 마스킹 값만 있습니다).\r\n")
                + "- 근로자 명부·근로계약 서류 등은 근로기준법 제42조에 따라 사용자(고객사)가 3년간 보존해야 합니다.\r\n"
                + "  보관 기간이 지나면 서비스의 데이터는 파기됩니다.\r\n";
    }

    private String lockStatus(String tenantId) {
        List<String> cur = jdbc.queryForList("SELECT status FROM tenant WHERE tenant_id = ? FOR UPDATE", String.class,
                tenantId);
        if (cur.isEmpty()) {
            throw new OpsTenantService.NotFoundException("고객사를 찾을 수 없어요");
        }
        return cur.get(0);
    }

    private Timestamp destroyedAt(String tenantId) {
        return jdbc.queryForObject("SELECT destroyed_at FROM tenant WHERE tenant_id = ?", Timestamp.class, tenantId);
    }

    private String newToken() {
        byte[] b = new byte[32];
        random.nextBytes(b);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(b);
    }

    static byte[] sha256(String s) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** 해지 시각. 이 기능 전에 해지된 고객사(terminated_at 없음)는 마지막 변경 시각으로 본다. */
    private static LocalDateTime terminatedAt(String status, Object terminatedAt, Object updatedAt) {
        if (!"TERMINATED".equals(status)) {
            return null;
        }
        LocalDateTime t = time(terminatedAt);
        return t != null ? t : time(updatedAt);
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
