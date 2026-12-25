package com.glassehr.menu;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.glassehr.auth.AuthUser;
import com.glassehr.menu.MenuChangeLog.ChangePage;
import com.glassehr.menu.MenuService.GroupSnap;
import com.glassehr.menu.MenuService.ItemSnap;
import com.glassehr.menu.MenuService.MenuException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

/** 메뉴·화면 권한 변경 기록(#252). DB 없이 돈다. 법인 격리는 TenantIsolationTest. */
class MenuChangeLogTest {

    private static final AuthUser USER = new AuthUser("T001", "C001", "C001", "admin", null, Set.of("GROUP_ADMIN"),
            Set.of(), Set.of(), "127.0.0.1");
    /** 법인 전환 중: 지금 법인 C002, 주체 법인 C001. */
    private static final AuthUser SWITCHED = new AuthUser("T001", "C002", "C001", "admin", null,
            Set.of("GROUP_ADMIN"), Set.of(), Set.of(), "127.0.0.1");

    @Test
    void 바뀐_것이_있으면_누가_무엇을_전후를_남긴다() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);

        new MenuChangeLog(jdbc).record(USER, MenuChangeLog.MENU_GROUP, "7", new GroupSnap("인사"),
                new GroupSnap("인사관리"));

        verify(jdbc).update(contains("INSERT INTO menu_perm_change_log"), eq("C001"), eq("C001"), eq("admin"),
                eq("MENU_GROUP"), eq("7"), eq("{\"name\":\"인사\"}"), eq("{\"name\":\"인사관리\"}"));
    }

    @Test
    void 법인_전환_중이면_기록은_지금_법인에_주체는_원래_법인이다() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);

        new MenuChangeLog(jdbc).record(SWITCHED, MenuChangeLog.ROLE_SCREEN, "HR", null, List.of("hr:VIEW"));

        verify(jdbc).update(contains("INSERT INTO menu_perm_change_log"), eq("C002"), eq("C001"), eq("admin"),
                eq("ROLE_SCREEN"), eq("HR"), eq(null), eq("[\"hr:VIEW\"]"));
    }

    @Test
    void 전후가_같으면_남기지_않는다() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);

        new MenuChangeLog(jdbc).record(USER, MenuChangeLog.MENU_ITEM, "home", new ItemSnap(null, null, false),
                new ItemSnap(null, null, false));

        verifyNoInteractions(jdbc);
    }

    @Test
    void 모르는_종류는_남기지_않는다() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);

        assertThatThrownBy(() -> new MenuChangeLog(jdbc).record(USER, "EMPLOYEE", "1", null, "x"))
                .isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(jdbc);
    }

    @Test
    @SuppressWarnings("unchecked")
    void 조회는_지금_법인_기간_종류로_거른다() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForObject(anyString(), eq(Integer.class), any(Object[].class))).thenReturn(3);
        when(jdbc.query(anyString(), any(RowMapper.class), any(Object[].class))).thenReturn(List.of());

        ChangePage page = new MenuChangeLog(jdbc).list(SWITCHED, LocalDate.of(2026, 2, 1), LocalDate.of(2026, 2, 28),
                "ROLE_SCREEN", 1);

        ArgumentCaptor<Object[]> args = ArgumentCaptor.forClass(Object[].class);
        verify(jdbc).query(contains("WHERE enter_cd = ? AND changed_at >= ? AND changed_at < ? AND target_kind = ?"),
                any(RowMapper.class), args.capture());
        // 종료일 포함: 3월 1일 0시 전까지. 두 번째 쪽 = 50개 건너뜀.
        assertThat(args.getValue()).containsExactly("C002", Timestamp.valueOf("2026-02-01 00:00:00"),
                Timestamp.valueOf("2026-03-01 00:00:00"), "ROLE_SCREEN", 50, 50);
        assertThat(page.total()).isEqualTo(3);
        assertThat(page.page()).isEqualTo(1);
    }

    @Test
    void 기간이_거꾸로거나_너무_길거나_모르는_종류면_400() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        MenuChangeLog log = new MenuChangeLog(jdbc);

        assertThatThrownBy(() -> log.list(USER, LocalDate.of(2026, 3, 2), LocalDate.of(2026, 3, 1), null, 0))
                .isInstanceOfSatisfying(MenuException.class, e -> assertThat(e.status()).isEqualTo(HttpStatus.BAD_REQUEST));
        assertThatThrownBy(() -> log.list(USER, LocalDate.of(2024, 1, 1), LocalDate.of(2025, 1, 2), null, 0))
                .isInstanceOf(MenuException.class);
        assertThatThrownBy(() -> log.list(USER, null, null, "EMPLOYEE", 0)).isInstanceOf(MenuException.class);
        verifyNoInteractions(jdbc);
    }

    @Test
    void 마이그레이션_종류_제약이_코드와_같고_중괄호가_없다() throws IOException {
        String sql = new ClassPathResource("db/oracle/V099__menu_perm_change_log.sql")
                .getContentAsString(StandardCharsets.UTF_8);
        assertThat(sql).doesNotContain("{").doesNotContain("}");
        assertThat(sql).containsIgnoringWhitespaces("changed_at TIMESTAMP(6) DEFAULT CAST(SYSTIMESTAMP AT TIME ZONE 'Asia/Seoul' AS TIMESTAMP) NOT NULL");
        // 종류 제약은 V133(#444, APP_USER 추가)이 마지막으로 다시 만든다(이전: V101 PASSWORD_RESET)
        // — 최신 제약이 코드의 종류를 모두 담아야 한다.
        String latest = new ClassPathResource("db/oracle/V133__app_user_admin.sql")
                .getContentAsString(StandardCharsets.UTF_8);
        assertThat(latest).doesNotContain("{").doesNotContain("}");
        assertThat(latest).contains("ADD CONSTRAINT ck_menu_perm_change_kind");
        for (String kind : MenuChangeLog.KINDS) {
            assertThat(latest).contains("'" + kind + "'");
        }
    }
}
