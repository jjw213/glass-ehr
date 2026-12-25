package com.glassehr.menu;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.glassehr.auth.AuthUser;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 메뉴·화면 권한 변경 기록(#252, docs/menu-permission-design.md 3.2·6장, V099 menu_perm_change_log).
 * <ul>
 *   <li>메뉴 관리·역할별 화면 권한 변경 API 가 같은 트랜잭션에서 {@link #record} 로 누가(주체 법인·아이디)·언제·무엇을
 *       (대상 종류·키)·전후(JSON)를 남긴다. 전후가 같으면(바뀐 것이 없으면) 남기지 않는다.</li>
 *   <li>법인 생성 복사·마이그레이션 초기값·관리 API 가 처음 넣는 기본 행은 남기지 않는다(6장).</li>
 *   <li>추가만 한다. 수정·삭제 API 는 없다. 조회는 현재 법인 기록만(다른 법인 기록은 보이지 않는다).</li>
 * </ul>
 * 전후 JSON 에는 개인정보가 없다(대메뉴·화면 이름, 화면 id, 조회·저장·삭제 여부).
 */
@Service
public class MenuChangeLog {

    public static final String MENU_GROUP = "MENU_GROUP";
    public static final String MENU_ITEM = "MENU_ITEM";
    public static final String MENU_ORDER = "MENU_ORDER";
    public static final String ROLE_SCREEN = "ROLE_SCREEN";
    /** 역할 정의(이름·기능 권한) 추가·변경·삭제. 키 = 역할 코드. */
    public static final String ROLE = "ROLE";
    /** 역할 부여·회수(현재 법인 계정). 키 = 역할 코드, 전후 = 계정 아이디. */
    public static final String ROLE_MEMBER = "ROLE_MEMBER";
    /** 관리자 비밀번호 초기화(#256, V101). 키 = 계정 아이디, 후 = 계정 아이디와 변경 필요 표시. 임시 비밀번호는 남기지 않는다. */
    public static final String PASSWORD_RESET = "PASSWORD_RESET";
    /** 로그인 계정 만들기·사용 중지·다시 사용·잠금 풀기(#444, V133). 키 = 계정 아이디. 비밀번호·토큰·메일 주소는 남기지 않는다. */
    public static final String APP_USER = "APP_USER";
    static final Set<String> KINDS = Set.of(MENU_GROUP, MENU_ITEM, MENU_ORDER, ROLE_SCREEN, ROLE, ROLE_MEMBER,
            PASSWORD_RESET, APP_USER);

    static final int PAGE_SIZE = 50;
    /** 한 번에 볼 수 있는 기간(일). 기간 없이 부르면 오늘까지 최근 이만큼. */
    static final int MAX_DAYS = 366;

    private static final ObjectMapper JSON = new ObjectMapper();

    private final JdbcTemplate jdbc;

    public MenuChangeLog(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** 기록 한 줄. before·after 는 JSON 원문을 객체로 돌려준다(없으면 null). */
    public record ChangeView(long logId, LocalDateTime changedAt, String actorEnterCd, String actorLoginId,
            String targetKind, String targetKey, JsonNode before, JsonNode after) {
    }

    public record ChangePage(List<ChangeView> items, int total, int page, int size) {
    }

    /**
     * 현재 법인에 변경 한 줄을 남긴다. before·after 는 JSON 으로 바꿔 저장한다(null = 없음: 추가·삭제).
     * 주체는 로그인한 법인·아이디다(법인 전환 중이면 주체 법인, 설계 3.2).
     */
    public void record(AuthUser user, String kind, String key, Object before, Object after) {
        if (!KINDS.contains(kind)) {
            throw new IllegalArgumentException("모르는 변경 종류: " + kind);
        }
        String b = toJson(before);
        String a = toJson(after);
        if (Objects.equals(b, a)) {
            return;
        }
        String actorEnter = user.homeEnterCd() == null ? user.enterCd() : user.homeEnterCd();
        jdbc.update("INSERT INTO menu_perm_change_log (enter_cd, actor_enter_cd, actor_login_id, target_kind, target_key,"
                + " before_json, after_json) VALUES (?, ?, ?, ?, ?, ?, ?)",
                user.enterCd(), actorEnter, user.loginId(), kind, key, b, a);
    }

    /**
     * 현재 법인 기록(최근순, 페이지). from·to 는 Asia/Seoul 날짜(포함). 비우면 to = 오늘, from = to 의 {@value #MAX_DAYS}일 전.
     * kind 를 비우면 모든 종류. 기간이 거꾸로이거나 {@value #MAX_DAYS}일보다 길면 400.
     */
    @Transactional(readOnly = true)
    public ChangePage list(AuthUser user, LocalDate from, LocalDate to, String kind, int page) {
        LocalDate end = to == null ? LocalDate.now(java.time.ZoneId.of("Asia/Seoul")) : to;
        LocalDate start = from == null ? end.minusDays(MAX_DAYS) : from;
        if (start.isAfter(end)) {
            throw new MenuService.MenuException(HttpStatus.BAD_REQUEST, "시작일이 종료일보다 늦어요");
        }
        if (start.plusDays(MAX_DAYS).isBefore(end)) {
            throw new MenuService.MenuException(HttpStatus.BAD_REQUEST, "기간은 " + MAX_DAYS + "일까지 볼 수 있어요");
        }
        String k = kind == null || kind.isBlank() ? null : kind.strip();
        if (k != null && !KINDS.contains(k)) {
            throw new MenuService.MenuException(HttpStatus.BAD_REQUEST, "모르는 변경 종류예요: " + k);
        }
        int p = Math.max(page, 0);
        List<Object> args = new ArrayList<>(List.of(user.enterCd(), Timestamp.valueOf(start.atStartOfDay()),
                Timestamp.valueOf(end.plusDays(1).atStartOfDay())));
        String filters = " AND changed_at >= ? AND changed_at < ?";
        if (k != null) {
            filters += " AND target_kind = ?";
            args.add(k);
        }
        Integer total = jdbc.queryForObject(
                "SELECT COUNT(*) FROM menu_perm_change_log WHERE enter_cd = ?" + filters, Integer.class,
                args.toArray());
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(p * PAGE_SIZE);
        pageArgs.add(PAGE_SIZE);
        List<ChangeView> items = jdbc.query("SELECT log_id, changed_at, actor_enter_cd, actor_login_id, target_kind,"
                + " target_key, before_json, after_json FROM menu_perm_change_log WHERE enter_cd = ?" + filters
                + " ORDER BY changed_at DESC, log_id DESC OFFSET ? ROWS FETCH NEXT ? ROWS ONLY",
                (rs, i) -> new ChangeView(rs.getLong("log_id"), rs.getTimestamp("changed_at").toLocalDateTime(),
                        rs.getString("actor_enter_cd"), rs.getString("actor_login_id"), rs.getString("target_kind"),
                        rs.getString("target_key"), fromJson(rs.getString("before_json")),
                        fromJson(rs.getString("after_json"))),
                pageArgs.toArray());
        return new ChangePage(List.copyOf(items), total == null ? 0 : total, p, PAGE_SIZE);
    }

    static String toJson(Object value) {
        if (value == null) {
            return null;
        }
        try {
            return JSON.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("변경 기록을 JSON 으로 바꾸지 못했어요", e);
        }
    }

    static JsonNode fromJson(String json) {
        if (json == null) {
            return null;
        }
        try {
            return JSON.readTree(json);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("변경 기록 JSON 을 읽지 못했어요", e);
        }
    }
}
