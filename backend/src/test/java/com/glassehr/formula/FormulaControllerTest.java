package com.glassehr.formula;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.glassehr.auth.TestAuth;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

/** 계산식 편집기 API(#215): 변수 목록·검증(줄·칸)·시험 계산·권한. 기본 요청자는 인사담당(hr1). 값은 가짜. */
@WebMvcTest(FormulaController.class)
@Import(TestAuth.class)
class FormulaControllerTest {

    @Autowired
    private MockMvc mvc;

    @Test
    void 변수_목록은_이름_단위와_동적_접두어() throws Exception {
        mvc.perform(get("/api/formulas/variables"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.variables[?(@.name == 'WORKED_MIN')].unitLabel").value("분"))
                .andExpect(jsonPath("$.variables[?(@.name == 'ORDINARY_HOURLY_WAGE')].unit").value("WON"))
                .andExpect(jsonPath("$.dynamicPrefixes[0]").value("INPUT_"))
                .andExpect(jsonPath("$.dynamicPrefixes[1]").value("ITEM_"));
    }

    @Test
    void 예시_값이_없으면_검증만_하고_쓰는_변수를_준다() throws Exception {
        mvc.perform(post("/api/formulas/test").contentType(MediaType.APPLICATION_JSON)
                .content("{\"formula\":\"round(WORKED_MIN / 60 * INPUT_RATE, 0)\",\"unit\":\"WON\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.variables[0].name").value("WORKED_MIN"))
                .andExpect(jsonPath("$.variables[1].name").value("INPUT_RATE"))
                .andExpect(jsonPath("$.variables[1].unitLabel").value("항목 단위"))
                .andExpect(jsonPath("$.result").doesNotExist());
    }

    @Test
    void 예시_값으로_시험_계산하면_결과와_단계별_값() throws Exception {
        mvc.perform(post("/api/formulas/test").contentType(MediaType.APPLICATION_JSON)
                .content("{\"formula\":\"round(WORKED_MIN / 60 * 10000, 0)\","
                        + "\"sample\":{\"WORKED_MIN\":\"90\"}}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.value").value("15000"))
                .andExpect(jsonPath("$.result.variables.WORKED_MIN").value("90"))
                .andExpect(jsonPath("$.result.steps").isNotEmpty());
    }

    @Test
    void 문법_오류는_400과_줄_칸() throws Exception {
        mvc.perform(post("/api/formulas/test").contentType(MediaType.APPLICATION_JSON)
                .content("{\"formula\":\"WORKED_MIN +\\n* 2\",\"unit\":\"MINUTE\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("SYNTAX"))
                .andExpect(jsonPath("$.line").value(2))
                .andExpect(jsonPath("$.error").exists());
    }

    @Test
    void 모르는_변수_원단위_처리_누락_예시값_누락은_400() throws Exception {
        mvc.perform(post("/api/formulas/test").contentType(MediaType.APPLICATION_JSON)
                .content("{\"formula\":\"SALARY * 2\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("UNKNOWN_VARIABLE"));
        mvc.perform(post("/api/formulas/test").contentType(MediaType.APPLICATION_JSON)
                .content("{\"formula\":\"WORKED_MIN / 60\",\"unit\":\"WON\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("ROUNDING_REQUIRED"));
        mvc.perform(post("/api/formulas/test").contentType(MediaType.APPLICATION_JSON)
                .content("{\"formula\":\"WORKED_MIN * 2\",\"sample\":{}}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VARIABLE_UNAVAILABLE"));
        mvc.perform(post("/api/formulas/test").contentType(MediaType.APPLICATION_JSON)
                .content("{\"formula\":\"1\",\"unit\":\"PERCENT\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").exists());
    }

    @Test
    void 일반_사원은_부를_수_없다() throws Exception {
        mvc.perform(get("/api/formulas/variables").header("X-Actor-Id", "emp1"))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/formulas/test").header("X-Actor-Id", "emp1")
                .contentType(MediaType.APPLICATION_JSON).content("{\"formula\":\"1\"}"))
                .andExpect(status().isForbidden());
    }
}
