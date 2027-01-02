package com.glassehr.auth;

import static org.assertj.core.api.Assertions.assertThat;

import com.glassehr.tenant.TenantModules;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.core.type.filter.AnnotationTypeFilter;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RestController;

/**
 * 읽기 전용 모듈(#428)에서 조회·쓰기 구분이 HTTP 메서드와 다른 API 를 빠뜨리지 않았는지. AuthInterceptor 는 GET·HEAD 를
 * 조회로, 그 밖을 쓰기로 본다. 예외는 {@link ReadOnlyQuery}(GET 이 아닌 조회)와 {@link ChangesState}(바꾸는 GET)로 표시한다.
 * <ul>
 *   <li>GET 이 아닌데 경로 끝이 조회 말(preview·check·verify·search 등)이면 {@link ReadOnlyQuery} 이거나 아래 쓰기 흐름 목록</li>
 *   <li>GET 인데 메서드 이름이 바꾸는 말(create·update·delete·run·send 등)로 시작하면 {@link ChangesState} 이거나 아래 목록</li>
 *   <li>표시 목록 자체를 고정해 새 표시·빠짐이 리뷰에 보이게 한다</li>
 * </ul>
 */
class ModuleReadOnlyCoverageTest {

    private static final Pattern QUERY_PATH = Pattern.compile(
            "(?i).*/(preview|check|verify|search|validate|simulate|lookup|estimate|calculate|location|query)$");
    private static final Pattern CHANGE_NAME = Pattern.compile(
            "^(create|save|update|delete|remove|run|recalc|issue|approve|reject|mark|send|reset|set|close|confirm|"
                    + "generate|sync|grant|cancel|apply|register|upload|import|enqueue|retry|toggle|enable|disable)([A-Z].*)?$");

    /**
     * GET 이 아니고 이름은 조회 같지만 쓰기 흐름의 한 단계라 읽기 전용에서 막는 API. 업로드 미리보기는 저장하지 않지만 다음 단계
     * (확정)가 쓰기라 읽기 전용에서 의미가 없다.
     */
    private static final Set<String> WRITE_FLOW = Set.of("EmployeeImportController.preview",
            "DataImportController.preview", "ExternalAttendanceController.preview",
            "WorkSummaryOverrideController.preview", "PayEmpInfoController.importPreview",
            // 급여 기초 데이터 가져오기 미리보기(#422)
            "PayOpeningController.preview",
            // 외부 급여 결과 업로드 미리보기(#423): 다음 단계(저장)가 쓰기
            "PayExtResultController.preview",
            // 4대보험 관리 보수월액·고지 금액 업로드 미리보기(2026-12-27)
            "SocialInsuranceAdminController.importPreview",
            // 급여 입력 원장 일괄 업로드 미리보기(2026-12-27)
            "PayrollInputController.importPreview",
            // 연말정산 종(전)근무지 일괄 등록 미리보기(#563): 다음 단계(확정)가 쓰기
            "YearEndSettlementController.importPreview",
            // 연말정산 공제 자료 일괄 등록 미리보기(#564): 다음 단계(확정)가 쓰기
            "YeDeductionController.importPreview",
            // 원천징수이행상황신고서 검증(#555): 검사 결과를 저장하고 상태를 검증 완료로 바꾸며 lock_no 를 올리는 쓰기
            "WithholdingTaxController.verify",
            // 근로소득 간이지급명세서 검증(#556): 상태를 검증 완료로 바꾸고 lock_no 를 올리는 쓰기
            "SimplePayStmtController.verify",
            // 급여 차수 계산(#417): 경로는 calculate 지만 계산 결과(pay_result)를 지우고 다시 저장하는 쓰기
            "PayRunController.calculate");

    /** GET 이고 이름은 바꾸는 말이지만 조회만 하는 API(사유). */
    private static final Set<String> GET_NOT_CHANGING = Set.of(
            // 사원 급여 정보 가져오기 양식 내려받기·가져오기 이력 목록(#415) — 이름만 import 로 시작하는 조회
            "PayEmpInfoController.importTemplate", "PayEmpInfoController.importBatches",
            // 4대보험 관리 업로드 양식·이력(2026-12-27) — 같은 이유
            "SocialInsuranceAdminController.importTemplate", "SocialInsuranceAdminController.importBatches",
            // 급여 입력 원장 업로드 양식·이력(2026-12-27) — 같은 이유
            "PayrollInputController.importTemplate", "PayrollInputController.importBatches",
            // 연말정산 종(전)근무지 일괄 등록 양식·이력(#563) — 같은 이유
            "YearEndSettlementController.importTemplate", "YearEndSettlementController.importBatches",
            // 연말정산 공제 자료 일괄 등록 양식·이력(#564) — 같은 이유
            "YeDeductionController.importTemplate", "YeDeductionController.importBatches");

    private static List<Class<?>> controllers() throws ClassNotFoundException {
        ClassPathScanningCandidateComponentProvider scan = new ClassPathScanningCandidateComponentProvider(false);
        scan.addIncludeFilter(new AnnotationTypeFilter(RestController.class));
        List<Class<?>> out = new ArrayList<>();
        for (BeanDefinition d : scan.findCandidateComponents("com.glassehr")) {
            out.add(Class.forName(d.getBeanClassName()));
        }
        return out;
    }

    @Test
    void 조회_쓰기_구분이_HTTP_메서드와_다른_API_는_표시되어_있다() throws Exception {
        List<String> missingQuery = new ArrayList<>();
        List<String> missingChange = new ArrayList<>();
        List<String> misplaced = new ArrayList<>();
        List<String> readOnlyQueries = new ArrayList<>();
        List<String> changesState = new ArrayList<>();
        int checked = 0;
        for (Class<?> c : controllers()) {
            if (c.isAnnotationPresent(com.glassehr.ops.OpsApi.class)) {
                continue;
            }
            RequiresModule onClass = c.getAnnotation(RequiresModule.class);
            RequestMapping classMapping = AnnotatedElementUtils.findMergedAnnotation(c, RequestMapping.class);
            for (Method m : c.getDeclaredMethods()) {
                RequestMapping rm = AnnotatedElementUtils.findMergedAnnotation(m, RequestMapping.class);
                if (rm == null) {
                    continue;
                }
                String name = c.getSimpleName() + "." + m.getName();
                boolean q = m.isAnnotationPresent(ReadOnlyQuery.class);
                boolean ch = m.isAnnotationPresent(ChangesState.class);
                if (q) {
                    readOnlyQueries.add(name);
                }
                if (ch) {
                    changesState.add(name);
                }
                List<RequestMethod> methods = Arrays.asList(rm.method());
                boolean get = methods.contains(RequestMethod.GET);
                if ((q && get) || (ch && !get)) {
                    misplaced.add(name);
                }
                RequiresModule mod = m.isAnnotationPresent(RequiresModule.class) ? m.getAnnotation(RequiresModule.class)
                        : onClass;
                if (mod == null || TenantModules.isRequired(mod.value())) {
                    continue; // 필수 모듈은 해지되지 않아 읽기 전용이 없다
                }
                checked++;
                List<String> paths = new ArrayList<>(Arrays.asList(rm.path()));
                if (paths.isEmpty() && classMapping != null) {
                    paths.addAll(Arrays.asList(classMapping.path()));
                }
                if (!get && !q && !WRITE_FLOW.contains(name) && paths.stream().anyMatch(p -> QUERY_PATH.matcher(p).matches())) {
                    missingQuery.add(name + " " + paths);
                }
                if (get && !ch && !GET_NOT_CHANGING.contains(name) && CHANGE_NAME.matcher(m.getName()).matches()) {
                    missingChange.add(name);
                }
            }
        }
        assertThat(checked).isGreaterThan(30);
        assertThat(missingQuery).as("GET 이 아닌 조회처럼 보이는 API — @ReadOnlyQuery 를 붙이거나 WRITE_FLOW 에 사유와 함께 넣기")
                .isEmpty();
        assertThat(missingChange).as("바꾸는 이름의 GET — @ChangesState 를 붙이거나 GET_NOT_CHANGING 에 사유와 함께 넣기")
                .isEmpty();
        assertThat(misplaced).as("@ReadOnlyQuery 는 GET 이 아닌 것에만, @ChangesState 는 GET 에만").isEmpty();
        assertThat(readOnlyQueries).containsExactlyInAnyOrder(
                // 저장 없는 근무유형 법정 기준 검사
                "WorkPatternController.check",
                // 대상자 규칙 미리보기(저장 없음)
                "TargetRuleController.preview",
                // 발급 문서 진위 확인(파일 해시 대조)
                "DocumentController.verify",
                // 타각 좌표 원문 열람 — 열람 기록만 남긴다
                "PunchLogController.location",
                // 사원 급여 계좌 원문 열람 — 열람 기록만 남긴다(#415)
                "PayEmpInfoController.reveal",
                "PayTransferController.preview", // #506 계좌는 가리고 대사만 한다
                "SeveranceController.calculate", // #425 계산 결과를 저장하지 않는 조회
                "PayRetroController.preview", // #511 확정본을 보존한 모의 재산정(저장 없음, 조회 로그만)
                "PaySalaryTableController.preview", // #513 급여표 새 버전 변경 전후 비교(저장 없음, 조회 로그만)
                "PaySalaryRaiseController.simulate", // #514 연봉 인상 시뮬레이션(저장 없음, 조회 로그만)
                // 근태 실적 기준 적용 인원·겹침 계산(저장 없음)
                "AttendanceRecordPolicyController.coverage");
        assertThat(changesState).isEmpty();
    }
}
