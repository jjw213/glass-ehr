package com.glassehr.support;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.glassehr.auth.AuthUser;
import com.glassehr.auth.Permission;
import com.glassehr.employee.Employee;
import com.glassehr.employee.EmployeeRepository;
import com.glassehr.auth.AuthUserResolver;
import com.glassehr.support.SupportLoginSessionRepository.NewRow;
import com.glassehr.support.SupportLoginSessionRepository.Row;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.glassehr.support.SupportLoginSessionRepository.CandidateRow;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;

/**
 * 지원 전환 시작·재검사(#197, docs/support-login-design.md 1·2장). DB 없이 저장소·사용자 조회를 가짜로 둔다.
 * 다른 고객사·더 높은(같은) 권한·사유 없음 거부와 만료 후 자동 종료를 본다.
 */
class SupportLoginServiceTest {

    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    private static final LocalDateTime T0 = LocalDateTime.of(2026, 12, 3, 10, 0);
    private static final String IP = "127.0.0.1";

    private AuthUserResolver resolver;
    private SupportLoginSessionRepository sessions;
    private EmployeeRepository employees;
    private SupportLoginNotifier notifier;

    /** 관리자: 지원 전환 + 전체 조회 + 사원 수정. */
    private final AuthUser actor = user("T001", "boss", 1L, Set.of("HR"),
            EnumSet.of(Permission.USER_SUPPORT_LOGIN, Permission.EMP_READ_ALL, Permission.EMP_WRITE));
    /** 일반 사원: 본인 조회만. */
    private final AuthUser emp = user("T001", "emp1", 5L, Set.of("EMPLOYEE"), EnumSet.of(Permission.EMP_READ_SELF));

    private static AuthUser user(String tenant, String loginId, Long empId, Set<String> roles, Set<Permission> perms) {
        return new AuthUser(tenant, "C001", "C001", loginId, empId, roles, perms, Set.of(), IP);
    }

    private static CandidateRow row(String loginId, long empId, String empNo, String name) {
        return new CandidateRow(loginId, empId, empNo, name, false);
    }

    private static CandidateRow row(String loginId, long empId, String empNo, String name, boolean retired) {
        return new CandidateRow(loginId, empId, empNo, name, retired);
    }

    private SupportLoginService service(LocalDateTime now) {
        Clock clock = Clock.fixed(now.atZone(SEOUL).toInstant(), SEOUL);
        return new SupportLoginService(resolver, sessions, employees, notifier, 30, clock);
    }

    private static Employee employee(String name) {
        Employee e = mock(Employee.class);
        when(e.getName()).thenReturn(name);
        when(e.getEmpStatus()).thenReturn("ACTIVE");
        return e;
    }

    @BeforeEach
    void setUp() {
        resolver = mock(AuthUserResolver.class);
        sessions = mock(SupportLoginSessionRepository.class);
        employees = mock(EmployeeRepository.class);
        notifier = mock(SupportLoginNotifier.class);
        when(resolver.resolve(eq("C001"), anyString(), eq("C001"), anyString())).thenReturn(Optional.empty());
        when(resolver.resolve("C001", "emp1", "C001", IP)).thenReturn(Optional.of(emp));
        Employee boss = employee("관리자예시");
        Employee emp1 = employee("사원예시");
        when(employees.findByEnterCdAndEmpId("C001", 1L)).thenReturn(Optional.of(boss));
        when(employees.findByEnterCdAndEmpId("C001", 5L)).thenReturn(Optional.of(emp1));
        when(sessions.insert(any())).thenReturn(77L);
    }

    @Test
    void 낮은_권한_같은_고객사_사용자로_사유와_함께_시작하면_30분_뒤_만료() {
        SupportLoginService.Started s = service(T0).start(actor, "emp1", "  급여명세서 화면 문의 확인  ", IP);

        assertThat(s.supportId()).isEqualTo(77L);
        assertThat(s.subjectName()).isEqualTo("사원예시");
        assertThat(s.expiresAt()).isEqualTo(T0.plusMinutes(30));
        ArgumentCaptor<NewRow> row = ArgumentCaptor.forClass(NewRow.class);
        verify(sessions).insert(row.capture());
        // 기록에는 관리자·대상자 둘 다 남긴다
        assertThat(row.getValue().actorLoginId()).isEqualTo("boss");
        assertThat(row.getValue().subjectLoginId()).isEqualTo("emp1");
        assertThat(row.getValue().reason()).isEqualTo("급여명세서 화면 문의 확인");
    }

    @Test
    void 사유가_없거나_짧으면_400() {
        for (String reason : new String[] {null, "", "   ", "확인"}) {
            assertThatThrownBy(() -> service(T0).start(actor, "emp1", reason, IP))
                    .isInstanceOf(SupportLoginException.class)
                    .satisfies(e -> assertThat(((SupportLoginException) e).status()).isEqualTo(HttpStatus.BAD_REQUEST));
        }
        verify(sessions, never()).insert(any());
    }

    @Test
    void 다른_고객사_사용자는_없는_사용자와_같은_404() {
        // 같은 법인 코드로 찾았더라도 고객사가 다르면 숨긴다
        when(resolver.resolve("C001", "far1", "C001", IP))
                .thenReturn(Optional.of(user("T002", "far1", 9L, Set.of("EMPLOYEE"), EnumSet.of(Permission.EMP_READ_SELF))));
        for (String target : new String[] {"far1", "nobody"}) {
            assertThatThrownBy(() -> service(T0).start(actor, target, "근태 화면 문의 확인", IP))
                    .isInstanceOf(SupportLoginException.class)
                    .satisfies(e -> assertThat(((SupportLoginException) e).status()).isEqualTo(HttpStatus.NOT_FOUND));
        }
        verify(sessions, never()).insert(any());
    }

    @Test
    void 더_높거나_같은_권한_관리자_역할_대상은_403() {
        AuthUser higher = user("T001", "hi1", 6L, Set.of("HR"), EnumSet.of(Permission.USER_SUPPORT_LOGIN,
                Permission.EMP_READ_ALL, Permission.EMP_WRITE, Permission.EMP_EXPORT));
        AuthUser same = user("T001", "same1", 7L, Set.of("HR"), EnumSet.of(Permission.EMP_READ_ALL, Permission.EMP_WRITE,
                Permission.USER_SUPPORT_LOGIN));
        AuthUser sideways = user("T001", "side1", 8L, Set.of("PAYROLL"), EnumSet.of(Permission.EMP_EXPORT));
        AuthUser admin = user("T001", "adm1", 10L, Set.of("ADMIN"), EnumSet.of(Permission.EMP_READ_SELF));
        for (AuthUser target : new AuthUser[] {higher, same, sideways, admin}) {
            when(resolver.resolve("C001", target.loginId(), "C001", IP)).thenReturn(Optional.of(target));
            Employee targetEmp = employee("예시");
            when(employees.findByEnterCdAndEmpId("C001", target.empId())).thenReturn(Optional.of(targetEmp));
            assertThatThrownBy(() -> service(T0).start(actor, target.loginId(), "근태 화면 문의 확인", IP))
                    .as(target.loginId())
                    .isInstanceOf(SupportLoginException.class)
                    .satisfies(e -> assertThat(((SupportLoginException) e).status()).isEqualTo(HttpStatus.FORBIDDEN));
        }
        verify(sessions, never()).insert(any());
    }

    @Test
    void 전환_권한이_없으면_403_이미_전환_중이면_409() {
        AuthUser noPerm = user("T001", "hr2", 2L, Set.of("HR"), EnumSet.of(Permission.EMP_READ_ALL, Permission.EMP_WRITE));
        assertThatThrownBy(() -> service(T0).start(noPerm, "emp1", "근태 화면 문의 확인", IP))
                .satisfies(e -> assertThat(((SupportLoginException) e).status()).isEqualTo(HttpStatus.FORBIDDEN));
        AuthUser inSupport = emp.withSupport(new com.glassehr.auth.SupportContext(1, "boss", 1L, "관리자예시", "사원예시",
                T0.plusMinutes(30)));
        assertThatThrownBy(() -> service(T0).start(inSupport, "emp1", "근태 화면 문의 확인", IP))
                .satisfies(e -> assertThat(((SupportLoginException) e).status()).isEqualTo(HttpStatus.CONFLICT));
    }

    private Row openRow(LocalDateTime expires) {
        return new Row(77L, "T001", "C001", "boss", "C001", 1L, "관리자예시", "emp1", 5L, "사원예시", "근태 화면 문의 확인",
                T0, expires, null, null);
    }

    @Test
    void 만료_전에는_대상자로_바뀌고_남은_시간을_준다() {
        when(sessions.find("C001", 77L)).thenReturn(Optional.of(openRow(T0.plusMinutes(30))));
        Optional<AuthUser> s = service(T0.plusMinutes(10)).subjectFor(actor, 77L, IP);

        assertThat(s).isPresent();
        assertThat(s.get().loginId()).isEqualTo("emp1");
        assertThat(s.get().permissions()).containsExactly(Permission.EMP_READ_SELF);
        assertThat(s.get().support().actorLoginId()).isEqualTo("boss");
        assertThat(s.get().support().status("emp1", T0.plusMinutes(10)).remainingSeconds()).isEqualTo(20 * 60);
        verify(sessions, never()).end(anyString(), any(Long.class), anyString(), any());
    }

    @Test
    void 만료_시각이_되면_다음_요청에서_EXPIRED로_끝내고_관리자로_돌아간다() {
        when(sessions.find("C001", 77L)).thenReturn(Optional.of(openRow(T0.plusMinutes(30))));
        LocalDateTime at = T0.plusMinutes(30);

        assertThat(service(at).subjectFor(actor, 77L, IP)).isEmpty();
        verify(sessions).end("C001", 77L, SupportLoginService.END_EXPIRED, at);
    }

    @Test
    void 전환_중_대상자_권한이_올라가면_ROLE_CHANGED로_끝낸다() {
        when(sessions.find("C001", 77L)).thenReturn(Optional.of(openRow(T0.plusMinutes(30))));
        when(resolver.resolve("C001", "emp1", "C001", IP)).thenReturn(Optional.of(user("T001", "emp1", 5L, Set.of("ADMIN"),
                EnumSet.of(Permission.EMP_READ_SELF))));
        LocalDateTime at = T0.plusMinutes(5);

        assertThat(service(at).subjectFor(actor, 77L, IP)).isEmpty();
        verify(sessions).end("C001", 77L, SupportLoginService.END_ROLE_CHANGED, at);
    }

    @Test
    void 다른_관리자의_전환_표시는_쓰지도_끝내지도_않는다() {
        when(sessions.find("C001", 77L)).thenReturn(Optional.of(openRow(T0.plusMinutes(30))));
        AuthUser otherAdmin = user("T001", "boss2", 3L, Set.of("HR"), actor.permissions());

        assertThat(service(T0).subjectFor(otherAdmin, 77L, IP)).isEmpty();
        verify(sessions, never()).end(anyString(), any(Long.class), anyString(), any());
    }

    @Test
    void 운영값_분은_1_이상() {
        assertThatThrownBy(() -> new SupportLoginService(resolver, sessions, employees, notifier, 0,
                Clock.fixed(Instant.EPOCH, SEOUL))).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void 시작하면_같은_흐름에서_시작_알림을_넣는다() {
        Row row = openRow(T0.plusMinutes(30));
        when(sessions.find("C001", 77L)).thenReturn(Optional.of(row));
        service(T0).start(actor, "emp1", "근태 화면 문의 확인", IP);
        verify(notifier).notifyStart(row);
    }

    @Test
    void 종료는_이번에_끝냈을_때만_종료_알림_한_번() {
        when(sessions.end("C001", 77L, SupportLoginService.END_MANUAL, T0)).thenReturn(true, false);
        SupportLoginService s = service(T0);
        s.end("C001", 77L, SupportLoginService.END_MANUAL);
        s.end("C001", 77L, SupportLoginService.END_MANUAL);
        // 트랜잭션 밖(단위 테스트)이라 바로 부른다. 두 번째 종료는 이미 끝난 행이라 알리지 않는다.
        verify(notifier, times(1)).notifyEnd("C001", 77L);
    }

    @Test
    void 만료_종료도_알림_한_번_알림_실패는_종료를_되돌리지_않는다() {
        when(sessions.end("C001", 77L, SupportLoginService.END_EXPIRED, T0.plusMinutes(31))).thenReturn(true);
        when(notifier.notifyEnd("C001", 77L)).thenThrow(new IllegalStateException("방 생성 실패"));
        assertThat(service(T0.plusMinutes(31)).expire("C001", 77L)).isTrue();
        verify(notifier, times(1)).notifyEnd("C001", 77L);
    }

    @Test
    void 사원_미연결_관리자는_자격_없음_이유와_다음_할_일을_받고_검색은_403() {
        AuthUser noEmp = user("T001", "admin", null, Set.of("ADMIN"), actor.permissions());
        SupportLoginService.Eligibility e = service(T0).eligibility(noEmp);

        assertThat(e.eligible()).isFalse();
        assertThat(e.reason()).isEqualTo("사원과 연결된 계정만 지원 전환을 할 수 있어요");
        assertThat(e.nextStep()).contains("관리자 계정에 사원을 연결하려면");
        assertThatThrownBy(() -> service(T0).candidates(noEmp, "사원", IP)).isInstanceOf(SupportLoginException.class)
                .hasMessage("사원과 연결된 계정만 지원 전환을 할 수 있어요");
        verify(sessions, never()).searchCandidates(anyString(), anyString(), any(Integer.class));
    }

    @Test
    void 다른_법인으로_전환한_관리자는_자격_없음() {
        AuthUser switched = new AuthUser("T001", "C002", "C001", "boss", 1L, Set.of("HR"), actor.permissions(), Set.of(), IP);
        SupportLoginService.Eligibility e = service(T0).eligibility(switched);
        assertThat(e.eligible()).isFalse();
        assertThat(e.reason()).isEqualTo("로그인한 회사의 사용자로만 지원 전환을 할 수 있어요");
        assertThat(service(T0).eligibility(actor)).isEqualTo(new SupportLoginService.Eligibility(true, null, null));
    }

    @Test
    void 검색에서_빠진_사원은_이유별_인원수만_돌려주고_이름_아이디는_없다() throws Exception {
        // 관리자에게 없는 권한(법인 전환)이 있어 진부분집합이 아님 → 권한이 같거나 넓음
        AuthUser peer = user("T001", "peer1", 3L, Set.of("HR"), EnumSet.of(Permission.EMP_READ_ALL, Permission.ENTER_SWITCH));
        AuthUser admin = user("T001", "admin9", 9L, Set.of("ADMIN"), EnumSet.of(Permission.EMP_READ_SELF));
        when(resolver.resolve("C001", "peer1", "C001", IP)).thenReturn(Optional.of(peer));
        when(resolver.resolve("C001", "admin9", "C001", IP)).thenReturn(Optional.of(admin));
        when(resolver.resolve("C001", "boss", "C001", IP)).thenReturn(Optional.of(actor));
        when(sessions.searchCandidates("C001", "예시", SupportLoginService.CANDIDATE_SCAN)).thenReturn(List.of(
                row("emp1", 5L, "E005", "사원예시"),
                row("peer1", 3L, "E003", "동급예시"),
                row("peer1b", 4L, "E004", "동급둘예시"),
                row(null, 6L, "E006", "무계정예시"),
                row(null, 7L, "E007", "무계정둘예시"),
                row(null, 10L, "E010", "무계정셋예시"),
                row("old1", 8L, "E008", "퇴직예시", true),
                row("admin9", 9L, "E009", "관리자둘예시"),
                row("boss", 1L, "E001", "관리자예시")));
        AuthUser peer2 = user("T001", "peer1b", 4L, Set.of("HR"),
                EnumSet.of(Permission.EMP_READ_ALL, Permission.EMP_WRITE, Permission.ENTER_SWITCH));
        when(resolver.resolve("C001", "peer1b", "C001", IP)).thenReturn(Optional.of(peer2));

        SupportLoginService.CandidateResult r = service(T0).candidates(actor, "예시", IP);

        assertThat(r.candidates()).extracting(SupportLoginService.Candidate::loginId).containsExactly("emp1");
        assertThat(r.excluded()).containsExactly(
                new SupportLoginService.Excluded("NOT_LOWER", "권한이 같거나 넓어서", 2),
                new SupportLoginService.Excluded("FORBIDDEN_TARGET", "본인·관리자 등 전환할 수 없는 계정이라서", 2),
                new SupportLoginService.Excluded("NO_ACCOUNT", "로그인 계정이 없어서", 3),
                new SupportLoginService.Excluded("RETIRED", "퇴직해서", 1));
        // 빠진 사람의 개인정보(이름·사번·아이디·사원 ID)는 응답에 없다.
        String json = new ObjectMapper().writeValueAsString(r);
        assertThat(json).contains("사원예시");
        for (String leak : List.of("동급", "무계정", "퇴직예시", "관리자예시", "관리자둘예시", "peer1", "old1", "admin9", "boss", "E003", "E006",
                "E008", "E009")) {
            assertThat(json).doesNotContain(leak);
        }
    }

    @Test
    void 계정이_여럿인_사원은_하나라도_후보면_빠진_사람으로_세지_않는다() {
        when(resolver.resolve("C001", "emp1old", "C001", IP)).thenReturn(Optional.of(
                user("T001", "emp1old", 5L, Set.of("HR"), actor.permissions())));
        when(sessions.searchCandidates("C001", "사원", SupportLoginService.CANDIDATE_SCAN)).thenReturn(List.of(
                row("emp1", 5L, "E005", "사원예시"), row("emp1old", 5L, "E005", "사원예시")));

        SupportLoginService.CandidateResult r = service(T0).candidates(actor, "사원", IP);
        assertThat(r.candidates()).hasSize(1);
        assertThat(r.excluded()).isEmpty();
    }
}
