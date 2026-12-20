package com.glassehr.formula;

import com.glassehr.auth.Permission;
import com.glassehr.auth.RequiresModule;
import com.glassehr.auth.RequiresPermission;
import com.glassehr.auth.Screen;
import com.glassehr.auth.ScreenAction;
import com.glassehr.tenant.TenantModules;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 계산식 편집기용 API(docs/common-parts-design.md 2.2·2.4, 화면 부품 #215).
 * <ul>
 *   <li>GET /api/formulas/variables — 등록된 고정 변수(이름·단위)와 동적 변수 접두어. 편집기 자동완성에 쓴다.</li>
 *   <li>POST /api/formulas/test — 본문 {@code {formula, unit, sample}}. 저장 검증({@link Formula#compile})을 하고,
 *       sample 이 있으면 그 값으로 시험 계산해 결과와 단계별 값을 준다. sample 이 없으면 검증만.</li>
 * </ul>
 * 고객사·법인 데이터를 읽지 않는 순수 계산이다(표본 값은 요청이 준 것만 쓴다). 오류는 400 {@code {error, code, line, column}}.
 * 권한은 설정 화면을 쓰는 사람(대상자 조건 미리보기와 같은 사원 수정·공통코드 수정).
 */
@RestController
@RequiresModule(TenantModules.HR)
@RequestMapping("/api/formulas")
// 아직 화면이 없는 식 편집 부품. 지금 요구하는 EMP_WRITE·CODE_WRITE 와 같은 사람이 쓰도록 그 작업 권한을 저장에 쓰는 화면을 나열한다
// (공통코드·양식 = CODE_WRITE, 인사정보 = EMP_WRITE).
@Screen({"codes", "forms", "people"})
public class FormulaController {

    /** 변수 하나. unitLabel 은 화면에 같이 보여 줄 단위 이름(설계 2.3). */
    public record VariableInfo(String name, FormulaVariable.Unit unit, String unitLabel) {
        static VariableInfo of(FormulaVariable.Definition d) {
            return new VariableInfo(d.name(), d.unit(), d.unit().label());
        }
    }

    public record Variables(List<VariableInfo> variables, List<String> dynamicPrefixes) {}

    /** unit 생략 시 원(WON) — 첫 사용처가 급여 비법정 수당 금액이라서(설계 2.5). */
    public record TestRequest(String formula, FormulaVariable.Unit unit, Map<String, BigDecimal> sample) {}

    /** 계산 결과. 금액 자릿수를 잃지 않게 값은 문자열로 준다. */
    public record Evaluation(String value, Map<String, String> variables, List<FormulaResult.Step> steps) {}

    /** variables: 식이 쓰는 변수(나온 순서). result: sample 이 없으면 null(검증만). */
    public record TestResponse(List<VariableInfo> variables, Evaluation result) {}

    @GetMapping("/variables")
    @RequiresPermission({Permission.EMP_WRITE, Permission.CODE_WRITE})
    public Variables variables() {
        List<VariableInfo> list = new ArrayList<>();
        for (FormulaVariable v : FormulaVariable.values()) {
            list.add(VariableInfo.of(new FormulaVariable.Definition(v.name(), v.unit(), v.source())));
        }
        return new Variables(list, List.of(FormulaVariable.INPUT_PREFIX, FormulaVariable.ITEM_PREFIX));
    }

    @PostMapping("/test")
    @Screen(value = {"codes", "forms", "people"}, action = ScreenAction.WRITE) // 시험 계산이지만 식을 편집하는 사람만(설계 3.4)
    @RequiresPermission({Permission.EMP_WRITE, Permission.CODE_WRITE})
    public TestResponse test(@RequestBody TestRequest req) {
        String source = req.formula() == null ? "" : req.formula();
        Formula formula = Formula.compile(source, req.unit() == null ? FormulaVariable.Unit.WON : req.unit());
        List<VariableInfo> used = formula.variables().stream()
                .map(name -> VariableInfo.of(FormulaVariable.lookup(name).orElseThrow()))
                .toList();
        if (req.sample() == null) {
            return new TestResponse(used, null);
        }
        FormulaResult r = formula.evaluate(FormulaVariables.sample(req.sample()));
        Map<String, String> values = new LinkedHashMap<>();
        r.variables().forEach((k, v) -> values.put(k, v.toPlainString()));
        return new TestResponse(used, new Evaluation(r.value().toPlainString(), values, r.steps()));
    }
}
