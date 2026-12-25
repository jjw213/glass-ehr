package com.glassehr.target;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.glassehr.auth.TestAuth;
import com.glassehr.employee.BizSite;
import com.glassehr.employee.BizSiteRepository;
import com.glassehr.org.OrgDeptService;
import com.glassehr.target.TargetEvaluator.TargetPreview;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

/** 대상자 조건 미리보기 API 권한·형식. 기본 요청자는 인사담당(hr1). 값은 가짜. */
@WebMvcTest(TargetRuleController.class)
@Import(TestAuth.class)
class TargetRuleControllerTest {

    private static final LocalDate D = LocalDate.of(2099, 1, 31);

    @Autowired
    private MockMvc mvc;

    @MockitoBean
    private TargetEvaluator evaluator;

    @MockitoBean
    private OrgDeptService org;

    @MockitoBean
    private BizSiteRepository sites;

    @Test
    void 사업장_목록은_세션_법인의_사용_중인_사업장() throws Exception {
        BizSite s = mock(BizSite.class);
        when(s.getSiteCode()).thenReturn("S01");
        when(s.getSiteName()).thenReturn("가짜본사");
        when(sites.findByEnterCdAndActiveTrueOrderBySiteCode("C001")).thenReturn(List.of(s));
        mvc.perform(get("/api/target-rules/sites"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].code").value("S01"))
                .andExpect(jsonPath("$[0].name").value("가짜본사"));
    }

    @Test
    void 일반_사원은_사업장_목록을_못_본다() throws Exception {
        mvc.perform(get("/api/target-rules/sites").header("X-Actor-Id", "emp1"))
                .andExpect(status().isForbidden());
    }

    @Test
    void 인사담당은_명단까지_본다() throws Exception {
        when(evaluator.preview(eq("C001"), any(TargetRule.class), eq(D), eq(0), eq(50), eq(true)))
                .thenReturn(new TargetPreview(D, 1, 0, 50,
                        List.of(new TargetPreview.Item(1L, "E0001", "가짜사원", 10L, "인사팀"))));
        mvc.perform(post("/api/target-rules/preview").contentType(MediaType.APPLICATION_JSON)
                .content("{\"rule\":{\"version\":1,\"groups\":[{\"rules\":[{\"field\":\"TENURE\",\"op\":\"GTE\","
                        + "\"value\":1,\"unit\":\"YEAR\"}]}]},\"date\":\"2099-01-31\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.count").value(1))
                .andExpect(jsonPath("$.items[0].empNo").value("E0001"));
    }

    @Test
    void 명단은_이름_사번으로_찾고_다음_쪽을_부를_수_있다() throws Exception {
        when(evaluator.preview(eq("C001"), any(TargetRule.class), eq(D), eq(1), eq(50), eq(true), eq("E01")))
                .thenReturn(new TargetPreview(D, 300, 60, 1, 50,
                        List.of(new TargetPreview.Item(51L, "E0151", "가짜사원", 10L, "인사팀"))));
        mvc.perform(post("/api/target-rules/preview").contentType(MediaType.APPLICATION_JSON)
                .content("{\"rule\":{\"version\":1},\"date\":\"2099-01-31\",\"page\":1,\"q\":\"E01\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.count").value(300))
                .andExpect(jsonPath("$.matched").value(60))
                .andExpect(jsonPath("$.items[0].empNo").value("E0151"));
    }

    @Test
    void 날짜를_빼면_오늘_기준() throws Exception {
        when(org.today()).thenReturn(D);
        when(evaluator.preview(any(), any(), any(), anyInt(), anyInt(), eq(true)))
                .thenReturn(new TargetPreview(D, 0, 0, 50, List.of()));
        mvc.perform(post("/api/target-rules/preview").contentType(MediaType.APPLICATION_JSON)
                .content("{\"rule\":{\"version\":1}}"))
                .andExpect(status().isOk());
        verify(evaluator).preview(eq("C001"), any(TargetRule.class), eq(D), eq(0), eq(50), eq(true));
    }

    @Test
    void 일반_사원은_부를_수_없다() throws Exception {
        mvc.perform(post("/api/target-rules/preview").header("X-Actor-Id", "emp1")
                .contentType(MediaType.APPLICATION_JSON).content("{\"rule\":{\"version\":1}}"))
                .andExpect(status().isForbidden());
    }

    @Test
    void 급여_담당자는_사업장과_인원_미리보기를_쓰되_명단은_못_본다() throws Exception {
        when(sites.findByEnterCdAndActiveTrueOrderBySiteCode("C001")).thenReturn(List.of());
        mvc.perform(get("/api/target-rules/sites").header("X-Actor-Id", "payclose1"))
                .andExpect(status().isOk());
        when(evaluator.preview(eq("C001"), any(TargetRule.class), eq(D), eq(0), eq(50), eq(false)))
                .thenReturn(new TargetPreview(D, 3, 0, 50, null));
        mvc.perform(post("/api/target-rules/preview").header("X-Actor-Id", "payclose1")
                .contentType(MediaType.APPLICATION_JSON).content("{\"rule\":{\"version\":1},\"date\":\"2099-01-31\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.count").value(3));
        verify(evaluator).preview(eq("C001"), any(TargetRule.class), eq(D), eq(0), eq(50), eq(false));
    }

    @Test
    void 근태_실적_기준_담당자는_명단까지_미리본다() throws Exception {
        when(org.today()).thenReturn(D);
        when(evaluator.preview(eq("C001"), any(TargetRule.class), eq(D), eq(0), eq(50), eq(true)))
                .thenReturn(new TargetPreview(D, 0, 0, 50, List.of()));

        mvc.perform(post("/api/target-rules/preview").header("X-Actor-Id", "record1")
                .contentType(MediaType.APPLICATION_JSON).content("{\"rule\":{\"version\":1}}"))
                .andExpect(status().isOk());
    }

    @Test
    void 모르는_항목_연산과_잘못된_조건은_400() throws Exception {
        mvc.perform(post("/api/target-rules/preview").contentType(MediaType.APPLICATION_JSON)
                .content("{\"rule\":{\"version\":1,\"groups\":[{\"rules\":[{\"field\":\"SALARY\",\"op\":\"IN\","
                        + "\"values\":[\"A\"]}]}]}}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").exists());
        mvc.perform(post("/api/target-rules/preview").contentType(MediaType.APPLICATION_JSON)
                .content("{\"rule\":{\"version\":1},\"size\":500}"))
                .andExpect(status().isBadRequest());
        when(org.today()).thenReturn(D);
        when(evaluator.preview(any(), any(), any(), anyInt(), anyInt(), eq(true)))
                .thenThrow(new TargetRuleException("없는 부서예요: D999"));
        mvc.perform(post("/api/target-rules/preview").contentType(MediaType.APPLICATION_JSON)
                .content("{\"rule\":{\"version\":1}}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("없는 부서예요: D999"));
    }

    @Test
    void 조건_JSON의_알_수_없는_키는_중첩_단계마다_400() throws Exception {
        String[] bodies = {
                "{\"rule\":{\"version\":1,\"group\":[]}}",
                "{\"rule\":{\"version\":1,\"groups\":[{\"rule\":[]}]}}",
                "{\"rule\":{\"version\":1,\"groups\":[{\"rules\":[{\"field\":\"DEPT\",\"op\":\"IN\","
                        + "\"values\":[\"D100\"],\"includesChildren\":true}]}]}}"
        };

        for (String body : bodies) {
            mvc.perform(post("/api/target-rules/preview").contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.error").exists());
        }
    }
}
