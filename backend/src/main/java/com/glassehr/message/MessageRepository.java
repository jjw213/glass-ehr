package com.glassehr.message;

import com.glassehr.message.MessageDtos.Member;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;

/**
 * 메시지 테이블(V030·V040) 조회·저장. 메시지는 추가만 하고 수정·삭제하지 않는다.
 * 모든 쿼리에 현재 법인(enter_cd) 조건을 건다(docs/tenant-design.md 3.2, #128). 법인은 세션에서만 받는다.
 */
@Repository
public class MessageRepository {

    /** 대화방 한 줄(나 기준). */
    public record ThreadRow(long threadId, String preview, LocalDateTime lastSentAt, int unread) {
    }

    /** kind: USER 또는 시스템 메시지 종류(V070 msg_kind). */
    public record MessageRow(long messageId, long senderEmpId, String body, LocalDateTime sentAt, String kind) {
    }

    public static final String KIND_USER = "USER";

    private final NamedParameterJdbcTemplate jdbc;

    public MessageRepository(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** 현재 법인에서 내가 참여한 대화방. 마지막 메시지가 최근인 것부터(메시지 없는 방은 뒤). */
    public List<ThreadRow> threadsOf(String enterCd, long empId) {
        String sql = """
                SELECT t.thread_id,
                       (SELECT m.body FROM msg_message m WHERE m.enter_cd = t.enter_cd AND m.thread_id = t.thread_id
                         ORDER BY m.message_id DESC FETCH FIRST 1 ROW ONLY) AS preview,
                       (SELECT MAX(m.sent_at) FROM msg_message m
                         WHERE m.enter_cd = t.enter_cd AND m.thread_id = t.thread_id) AS last_sent_at,
                       (SELECT COUNT(*) FROM msg_message m
                         WHERE m.enter_cd = t.enter_cd AND m.thread_id = t.thread_id AND m.sender_emp_id <> :emp
                           AND NOT EXISTS (SELECT 1 FROM msg_read r
                                            WHERE r.enter_cd = m.enter_cd AND r.message_id = m.message_id
                                              AND r.emp_id = :emp)) AS unread
                  FROM msg_thread_member t
                 WHERE t.enter_cd = :enter AND t.emp_id = :emp
                 ORDER BY last_sent_at DESC NULLS LAST, t.thread_id DESC
                """;
        return jdbc.query(sql, Map.of("enter", enterCd, "emp", empId), (rs, i) -> new ThreadRow(
                rs.getLong("thread_id"),
                rs.getString("preview"),
                toLocal(rs.getTimestamp("last_sent_at")),
                rs.getInt("unread")));
    }

    /** 현재 법인에서 내가 참여한 대화방마다 나를 뺀 참여자(이름순). */
    public Map<Long, List<Member>> othersInThreadsOf(String enterCd, long empId) {
        String sql = """
                SELECT mm.thread_id, e.emp_id, e.emp_name, e.current_dept_id
                  FROM msg_thread_member mm
                  JOIN employee e ON e.enter_cd = mm.enter_cd AND e.emp_id = mm.emp_id
                 WHERE mm.enter_cd = :enter AND mm.emp_id <> :emp
                   AND mm.thread_id IN (SELECT me.thread_id FROM msg_thread_member me
                                         WHERE me.enter_cd = :enter AND me.emp_id = :emp)
                 ORDER BY mm.thread_id, e.emp_name, e.emp_id
                """;
        Map<Long, List<Member>> out = new LinkedHashMap<>();
        jdbc.query(sql, Map.of("enter", enterCd, "emp", empId), rs -> {
            long deptId = rs.getLong("current_dept_id");
            Long dept = rs.wasNull() ? null : deptId;
            out.computeIfAbsent(rs.getLong("thread_id"), k -> new ArrayList<>())
                    .add(new Member(rs.getLong("emp_id"), rs.getString("emp_name"), dept));
        });
        return out;
    }

    /** 현재 법인의 대화방인지. 다른 법인 대화방은 없는 것과 같다(404, 존재 여부를 드러내지 않음). */
    public boolean threadExists(String enterCd, long threadId) {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM msg_thread WHERE enter_cd = :enter AND thread_id = :t",
                Map.of("enter", enterCd, "t", threadId), Integer.class);
        return n != null && n > 0;
    }

    public boolean isMember(String enterCd, long threadId, long empId) {
        Integer n = jdbc.queryForObject(
                "SELECT COUNT(*) FROM msg_thread_member WHERE enter_cd = :enter AND thread_id = :t AND emp_id = :emp",
                Map.of("enter", enterCd, "t", threadId, "emp", empId), Integer.class);
        return n != null && n > 0;
    }

    /** beforeId(없으면 맨 끝)보다 앞선 메시지를 최신부터 limit 건. */
    public List<MessageRow> messagesBefore(String enterCd, long threadId, Long beforeId, int limit) {
        MapSqlParameterSource p = new MapSqlParameterSource()
                .addValue("enter", enterCd).addValue("t", threadId).addValue("n", limit);
        String cond = "";
        if (beforeId != null) {
            cond = " AND message_id < :before";
            p.addValue("before", beforeId);
        }
        String sql = "SELECT message_id, sender_emp_id, body, sent_at, msg_kind FROM msg_message"
                + " WHERE enter_cd = :enter AND thread_id = :t" + cond
                + " ORDER BY message_id DESC FETCH FIRST :n ROWS ONLY";
        return jdbc.query(sql, p, (rs, i) -> new MessageRow(
                rs.getLong("message_id"), rs.getLong("sender_emp_id"), rs.getString("body"),
                toLocal(rs.getTimestamp("sent_at")), rs.getString("msg_kind")));
    }

    /** 사용자가 보낸 메시지. 종류는 항상 USER(설계 5.1 — 보내기 API 는 종류를 받지 않는다). */
    public long insertMessage(String enterCd, long threadId, long senderEmpId, String body, LocalDateTime sentAt) {
        KeyHolder keys = new GeneratedKeyHolder();
        jdbc.update("""
                INSERT INTO msg_message (enter_cd, thread_id, sender_emp_id, body, sent_at, msg_kind)
                VALUES (:enter, :t, :sender, :body, :sentAt, 'USER')
                """, new MapSqlParameterSource()
                .addValue("enter", enterCd)
                .addValue("t", threadId)
                .addValue("sender", senderEmpId)
                .addValue("body", body)
                .addValue("sentAt", Timestamp.valueOf(sentAt)), keys, new String[] {"message_id"});
        return Optional.ofNullable(keys.getKey()).orElseThrow().longValue();
    }

    /**
     * 시스템 메시지(지원 전환 알림, #200). {@code com.glassehr.support.SupportLoginNotifier} 만 부른다.
     * 보낸 사람은 대화방 참여자(관리자)여야 한다(FK). 수정·삭제 메서드는 없다.
     *
     * @param kind  USER 가 아닌 종류(V070 ck_msg_message_kind)
     * @param refId 근거 행(support_id)
     */
    public long insertSystemMessage(String enterCd, long threadId, long senderEmpId, String body, LocalDateTime sentAt,
            String kind, long refId) {
        if (KIND_USER.equals(kind)) {
            throw new IllegalArgumentException("시스템 메시지 종류가 아니에요");
        }
        KeyHolder keys = new GeneratedKeyHolder();
        jdbc.update("""
                INSERT INTO msg_message (enter_cd, thread_id, sender_emp_id, body, sent_at, msg_kind, ref_id)
                VALUES (:enter, :t, :sender, :body, :sentAt, :kind, :ref)
                """, new MapSqlParameterSource()
                .addValue("enter", enterCd)
                .addValue("t", threadId)
                .addValue("sender", senderEmpId)
                .addValue("body", body)
                .addValue("sentAt", Timestamp.valueOf(sentAt))
                .addValue("kind", kind)
                .addValue("ref", refId), keys, new String[] {"message_id"});
        return Optional.ofNullable(keys.getKey()).orElseThrow().longValue();
    }

    /**
     * 같은 법인 두 사원의 1:1 대화방(설계 5.1). 없으면 만든다.
     * <ol>
     *   <li>msg_direct_thread(V070)에 등록된 방</li>
     *   <li>등록 전에 만든, 참여자가 정확히 이 두 명인 방(가장 오래된 것)을 등록해 쓴다</li>
     *   <li>둘 다 없으면 새 방 + 참여자 2행</li>
     * </ol>
     * 같은 쌍을 동시에 만들면 msg_direct_thread PK 가 하나만 받아 준다. 진 쪽은 방금 만든 빈 방(참여자 없음)을 지우고 이긴 쪽 방을 쓴다.
     */
    public long findOrCreateDirectThread(String enterCd, long empA, long empB) {
        if (empA == empB) {
            throw new IllegalArgumentException("1:1 대화방은 서로 다른 두 사원이어야 해요");
        }
        long lo = Math.min(empA, empB);
        long hi = Math.max(empA, empB);
        MapSqlParameterSource p = new MapSqlParameterSource().addValue("enter", enterCd).addValue("lo", lo)
                .addValue("hi", hi);
        Optional<Long> registered = directThread(p);
        if (registered.isPresent()) {
            return registered.get();
        }
        Long existing = jdbc.query("""
                SELECT t.thread_id FROM msg_thread t
                 WHERE t.enter_cd = :enter
                   AND (SELECT COUNT(*) FROM msg_thread_member m WHERE m.enter_cd = t.enter_cd AND m.thread_id = t.thread_id) = 2
                   AND EXISTS (SELECT 1 FROM msg_thread_member m
                                WHERE m.enter_cd = t.enter_cd AND m.thread_id = t.thread_id AND m.emp_id = :lo)
                   AND EXISTS (SELECT 1 FROM msg_thread_member m
                                WHERE m.enter_cd = t.enter_cd AND m.thread_id = t.thread_id AND m.emp_id = :hi)
                 ORDER BY t.thread_id FETCH FIRST 1 ROW ONLY
                """, p, rs -> rs.next() ? rs.getLong(1) : null);
        boolean created = existing == null;
        long threadId;
        if (created) {
            KeyHolder keys = new GeneratedKeyHolder();
            jdbc.update("INSERT INTO msg_thread (enter_cd, created_at) VALUES (:enter, SYSTIMESTAMP)", p, keys,
                    new String[] {"thread_id"});
            threadId = Optional.ofNullable(keys.getKey()).orElseThrow().longValue();
        } else {
            threadId = existing;
        }
        p.addValue("t", threadId);
        try {
            jdbc.update("INSERT INTO msg_direct_thread (enter_cd, emp_lo, emp_hi, thread_id) VALUES (:enter, :lo, :hi, :t)",
                    p);
        } catch (DuplicateKeyException e) {
            if (created) {
                jdbc.update("DELETE FROM msg_thread WHERE enter_cd = :enter AND thread_id = :t", p);
            }
            return directThread(p).orElseThrow(() -> e);
        }
        if (created) {
            for (long emp : new long[] {lo, hi}) {
                jdbc.update("INSERT INTO msg_thread_member (enter_cd, thread_id, emp_id) VALUES (:enter, :t, :emp)",
                        new MapSqlParameterSource(p.getValues()).addValue("emp", emp));
            }
        }
        return threadId;
    }

    private Optional<Long> directThread(MapSqlParameterSource p) {
        return jdbc.query("SELECT thread_id FROM msg_direct_thread WHERE enter_cd = :enter AND emp_lo = :lo AND emp_hi = :hi",
                p, (rs, i) -> rs.getLong(1)).stream().findFirst();
    }

    /** 남이 보낸 메시지 중 아직 읽지 않은 것을 모두 읽음으로. 동시에 두 번 눌려 겹치면 한 번 더 시도한다. */
    public int markRead(String enterCd, long threadId, long empId, LocalDateTime readAt) {
        String sql = """
                INSERT INTO msg_read (enter_cd, message_id, thread_id, emp_id, read_at)
                SELECT m.enter_cd, m.message_id, m.thread_id, :emp, :readAt
                  FROM msg_message m
                 WHERE m.enter_cd = :enter AND m.thread_id = :t AND m.sender_emp_id <> :emp
                   AND NOT EXISTS (SELECT 1 FROM msg_read r
                                    WHERE r.enter_cd = m.enter_cd AND r.message_id = m.message_id AND r.emp_id = :emp)
                """;
        MapSqlParameterSource p = new MapSqlParameterSource()
                .addValue("enter", enterCd).addValue("t", threadId).addValue("emp", empId)
                .addValue("readAt", Timestamp.valueOf(readAt));
        try {
            return jdbc.update(sql, p);
        } catch (DuplicateKeyException e) {
            return jdbc.update(sql, p);
        }
    }

    private static LocalDateTime toLocal(Timestamp ts) {
        return ts == null ? null : ts.toLocalDateTime();
    }
}
