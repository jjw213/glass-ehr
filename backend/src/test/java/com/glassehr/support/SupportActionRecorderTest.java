package com.glassehr.support;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import com.glassehr.auth.AuthUser;
import com.glassehr.auth.Permission;
import com.glassehr.auth.SupportContext;
import jakarta.persistence.Column;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.hibernate.annotations.Immutable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.repository.CrudRepository;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.springframework.web.servlet.HandlerMapping;

/**
 * 지원 전환 작업 기록(#198, docs/support-login-design.md 4.1·4.2). 관리자·대상자를 함께 남기고 개인정보 값은 가리며,
 * 전환이 아닐 때는 기록이 생기지 않고, 기록을 고치거나 지우는 경로가 없는지 본다.
 */
class SupportActionRecorderTest {

    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-03T01:00:00Z"), ZoneId.of("Asia/Seoul"));

    private final AuthUser plain = new AuthUser("T001", "C001", "C001", "emp1", 5L, Set.of("EMPLOYEE"),
            EnumSet.of(Permission.EMP_READ_SELF), Set.of(), "127.0.0.1");
    private final AuthUser subject = plain.withSupport(new SupportContext(77L, "boss", 1L, "관리자예시", "사원예시",
            LocalDateTime.of(2026, 12, 3, 10, 30)));

    private final SupportLoginActionRepository repo = mock(SupportLoginActionRepository.class);
    private final SupportActionRecorder recorder = new SupportActionRecorder(repo, CLOCK);

    @AfterEach
    void clear() {
        RequestContextHolder.resetRequestAttributes();
    }

    private static MockHttpServletRequest request(AuthUser user, String method, String pattern, Map<String, String> vars) {
        MockHttpServletRequest req = new MockHttpServletRequest(method, "/api/x");
        req.setAttribute(AuthUser.class.getName(), user);
        req.setAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE, pattern);
        req.setAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE, vars);
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(req));
        return req;
    }

    private SupportLoginAction saved() {
        ArgumentCaptor<SupportLoginAction> c = ArgumentCaptor.forClass(SupportLoginAction.class);
        verify(repo).save(c.capture());
        return c.getValue();
    }

    @Test
    void 전환_중_변경은_관리자와_대상자_변경_전후를_가려서_남긴다() {
        MockHttpServletRequest req = request(subject, "PUT", "/api/employees/{empId}", Map.of("empId", "1023"));
        SupportActionContext.change("EMPLOYEE", 1023L,
                SupportActionContext.fields("이름", "홍길동", "주소", "서울시 종로구 1", "주민등록번호", "900101-1234567",
                        "휴대전화", "010-1234-5678", "생년월일", LocalDate.of(1990, 1, 1), "메모", "계좌 1234567890123"),
                SupportActionContext.fields("이름", "홍길동", "주소", "부산시 해운대구 2", "주민등록번호", "900101-2234567",
                        "휴대전화", "010-9999-8888", "생년월일", LocalDate.of(1990, 1, 1), "메모", "없음"));

        recorder.record(subject, req, 200, false);

        SupportLoginAction a = saved();
        assertThat(a.getActorLoginId()).isEqualTo("boss");
        assertThat(a.getSubjectLoginId()).isEqualTo("emp1");
        assertThat(a.getSupportId()).isEqualTo(77L);
        assertThat(a.getEnterCd()).isEqualTo("C001");
        assertThat(a.getTenantId()).isEqualTo("T001");
        assertThat(a.getHttpMethod()).isEqualTo("PUT");
        assertThat(a.getApiPattern()).isEqualTo("/api/employees/{empId}");
        assertThat(a.getTargetType()).isEqualTo("EMPLOYEE");
        assertThat(a.getTargetId()).isEqualTo("1023");
        assertThat(a.getResult()).isEqualTo(SupportLoginAction.Result.SUCCESS);
        assertThat(a.getHttpStatus()).isEqualTo(200);
        assertThat(a.getActedAt()).isEqualTo(LocalDateTime.of(2026, 12, 3, 10, 0));
        String s = a.getChangeSummary();
        assertThat(s).startsWith("EMPLOYEE#1023 ")
                .contains("주소: 서울시 *** → 부산시 ***")
                .contains("주민등록번호: (변경됨) → (변경됨)")
                .contains("휴대전화: 010-****-**** → 010-****-****")
                .doesNotContain("이름:").doesNotContain("생년월일:") // 바뀐 항목만
                .doesNotContain("1234567").doesNotContain("5678").doesNotContain("8888")
                .doesNotContain("종로구").doesNotContain("해운대구");
    }

    @Test
    void 서비스가_변경을_남기지_않은_요청은_본문_키_이름만_남긴다() {
        MockHttpServletRequest req = request(subject, "POST", "/api/punches", Map.of());
        SupportRequestBodyKeys advice = new SupportRequestBodyKeys();
        advice.afterBodyRead(Map.of("rrn", "900101-1234567"), null, null, null, null);

        recorder.record(subject, req, 422, false);

        SupportLoginAction a = saved();
        assertThat(a.getResult()).isEqualTo(SupportLoginAction.Result.FAILED);
        assertThat(a.getTargetType()).isNull();
        assertThat(a.getChangeSummary()).isEqualTo(SupportSummaryMasker.REQUEST_ONLY + " 키: rrn")
                .doesNotContain("900101");
    }

    @Test
    void 막은_요청은_BLOCKED_로_경로_변수로_대상을_잡는다() {
        MockHttpServletRequest req = request(subject, "POST", "/api/approvals/{docId}/approve", Map.of("docId", "9"));
        recorder.record(subject, req, 403, true);
        SupportLoginAction a = saved();
        assertThat(a.getResult()).isEqualTo(SupportLoginAction.Result.BLOCKED);
        assertThat(a.getTargetType()).isEqualTo("DOC");
        assertThat(a.getTargetId()).isEqualTo("9");
        assertThat(a.getChangeSummary()).isEqualTo(SupportSummaryMasker.REQUEST_ONLY);
    }

    @Test
    void 전환이_아니면_서비스가_change_를_불러도_기록이_생기지_않는다() {
        MockHttpServletRequest req = request(plain, "PUT", "/api/employees/{empId}", Map.of("empId", "1"));
        SupportActionContext.change("EMPLOYEE", 1L, Map.of("이름", "가"), Map.of("이름", "나"));
        new SupportRequestBodyKeys().afterBodyRead(Map.of("name", "나"), null, null, null, null);
        assertThat(req.getAttribute(SupportActionContext.CHANGES)).isNull();
        assertThat(req.getAttribute(SupportActionContext.BODY_KEYS)).isNull();

        recorder.record(plain, req, 200, false);
        verify(repo, never()).save(any());
    }

    @Test
    void 요청_밖_예약작업에서_change_는_아무것도_안_한다() {
        SupportActionContext.change("DEPT", 1L, null, Map.of("부서명", "가"));
        assertThat(RequestContextHolder.getRequestAttributes()).isNull();
    }

    @Test
    void 요약은_2000자를_넘지_않고_값은_50자에서_자른다() {
        StringBuilder big = new StringBuilder();
        Map<String, Object> before = new java.util.LinkedHashMap<>();
        Map<String, Object> after = new java.util.LinkedHashMap<>();
        for (int i = 0; i < 100; i++) {
            before.put("항목" + i, "가".repeat(80));
            after.put("항목" + i, "나".repeat(80));
        }
        big.append(SupportSummaryMasker.summarize(
                List.of(new SupportActionContext.Change("X", "1", before, after)), null));
        assertThat(big.length()).isEqualTo(SupportSummaryMasker.MAX_TOTAL);
        assertThat(big.toString()).endsWith(SupportSummaryMasker.OMITTED).doesNotContain("가".repeat(51));
        assertThat(SupportSummaryMasker.mask("기본급", 3_000_000)).isEqualTo("***원");
        assertThat(SupportSummaryMasker.mask("이메일", "abc@example.com")).isEqualTo("a***@***");
        assertThat(SupportSummaryMasker.mask("주소", "가상시 예시구 샘플로 1")).isEqualTo("가상시 ***");
        assertThat(SupportSummaryMasker.mask("주소", "가상시예시구샘플로1")).isEqualTo("***");
        assertThat(SupportSummaryMasker.mask("비밀번호", "pw")).isEqualTo(SupportSummaryMasker.CHANGED);
        assertThat(SupportSummaryMasker.mask("비고", "9001011234567")).doesNotContain("9001011234567");
    }

    // ------------------------------------------------------------ 추가만(수정·삭제 경로 없음)

    @Test
    void 기록_저장소에는_추가와_조회만_있다() {
        assertThat(CrudRepository.class.isAssignableFrom(SupportLoginActionRepository.class)).isFalse();
        for (Method m : SupportLoginActionRepository.class.getMethods()) {
            assertThat(m.getName()).as(m.toString()).matches("save|find.*");
        }
    }

    @Test
    void 기록_엔티티는_불변이고_모든_열이_수정되지_않는다() {
        assertThat(SupportLoginAction.class.isAnnotationPresent(Immutable.class)).isTrue();
        for (Field f : SupportLoginAction.class.getDeclaredFields()) {
            if (Modifier.isStatic(f.getModifiers())) {
                continue;
            }
            Column c = f.getAnnotation(Column.class);
            assertThat(c).as(f.getName()).isNotNull();
            assertThat(c.updatable()).as(f.getName()).isFalse();
        }
        for (Method m : SupportLoginAction.class.getDeclaredMethods()) {
            if (Modifier.isPublic(m.getModifiers())) {
                assertThat(m.getName()).as(m.toString()).startsWith("get");
            }
        }
    }

    @Test
    void 지원_전환_API에는_기록을_고치거나_지우는_경로가_없다() {
        assertThat(Arrays.stream(SupportLoginController.class.getDeclaredMethods())
                .filter(m -> m.isAnnotationPresent(PutMapping.class) || m.isAnnotationPresent(PatchMapping.class)
                        || m.isAnnotationPresent(DeleteMapping.class))
                .toList()).isEmpty();
    }
}
