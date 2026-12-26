package com.glassehr.employee;

import java.time.LocalDate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 사번 채번. 형식은 법인별 규칙({@link EmpNoRule}, V143)이고 없으면 {@code 사업장코드-입사연도-순번}(예: S01-2026-001, #9 결정).
 *
 * <ul>
 *   <li>순번은 형식에 들어 있는 범위마다 1부터(사업장이 있으면 사업장별, 입사연도가 있으면 연도별). 사원 등록 트랜잭션 안에서
 *       사업장 행(형식에 사업장이 없으면 법인 행)과 채번 행을 잠그고 last_seq + 1을 쓴다. 등록이 롤백되면 순번도 함께 롤백된다.</li>
 *   <li>규칙을 바꾸기 전 형식으로 이미 있는 사번과 겹치면 다음 순번으로 건너뛴다.</li>
 *   <li>사번에는 개인정보를 넣지 않는다(입사연도·순번·사업장만).</li>
 *   <li>순번이 자릿수를 넘으면 거부한다.</li>
 * </ul>
 */
@Component
public class EmpNoGenerator {

    /** 만든 사번이 따라야 하는 규칙(DB CHECK ck_employee_emp_no). */
    public static final String EMP_NO_PATTERN = EmpNoRule.EMP_NO_PATTERN;
    /** 형식에 사업장·입사연도가 없을 때 쓰는 채번 범위 값. */
    static final String ANY_SITE = "*";
    static final int ANY_YEAR = 0;

    private final BizSiteRepository sites;
    private final EmpNoSeqRepository seqs;
    private final EmpNoRules rules;
    private final EmployeeRepository employees;

    @Autowired
    public EmpNoGenerator(BizSiteRepository sites, EmpNoSeqRepository seqs, EmpNoRules rules,
            EmployeeRepository employees) {
        this.sites = sites;
        this.seqs = seqs;
        this.rules = rules;
        this.employees = employees;
    }

    /** 시험용: 기본 형식, 겹침 검사 없음. */
    EmpNoGenerator(BizSiteRepository sites, EmpNoSeqRepository seqs) {
        this(sites, seqs, EmpNoRules.DEFAULT_ONLY, null);
    }

    /**
     * 다음 사번. 호출한 트랜잭션 안에서만 쓴다(잠금은 그 트랜잭션이 끝날 때 풀림).
     * 순번은 법인 안에서 센다(#121). 다른 법인과는 서로 영향이 없다(사번이 같아도 된다).
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public String next(String enterCd, String siteCode, LocalDate hireDate) {
        EmpNoRule rule = rules.find(enterCd);
        if (!rule.bySite()) {
            rules.lockEnter(enterCd);   // 여러 사업장 일괄 등록과 단건 등록 모두 법인 → 사업장 순서로 잠근다
        }
        BizSite site = sites.findForUpdate(enterCd, siteCode)
                .orElseThrow(() -> EmployeeException.badRequest("사업장이 없어요: " + siteCode));
        if (!site.isActive()) {
            throw EmployeeException.badRequest("사용하지 않는 사업장이에요: " + siteCode);
        }
        String scopeSite = rule.bySite() ? siteCode : ANY_SITE;
        int year = hireDate.getYear();
        int scopeYear = rule.byYear() ? year : ANY_YEAR;
        EmpNoSeq seq = seqs.findForUpdate(enterCd, scopeSite, scopeYear).orElse(null);
        int next = seq == null ? 1 : seq.getLastSeq() + 1;
        // 규칙을 바꾸기 전에 만든 사번과 겹치면 다음 순번으로 건너뛴다
        while (next <= rule.maxSeq() && employees != null
                && employees.findByEnterCdAndEmpNo(enterCd, rule.format(siteCode, year, next)).isPresent()) {
            next++;
        }
        if (next > rule.maxSeq()) {
            throw EmployeeException.conflict((rule.byYear() ? year + "년 입사자 " : "") + "사번 순번(" + rule.maxSeq()
                    + ")이 모두 쓰였어요. 회사 설정의 사번 규칙에서 순번 자릿수를 늘려 주세요");
        }
        String empNo = rule.format(siteCode, year, next);
        if (seq == null) {
            seqs.saveAndFlush(new EmpNoSeq(enterCd, scopeSite, scopeYear, next));
        } else {
            seq.advanceTo(next);
            seqs.saveAndFlush(seq);
        }
        return empNo;
    }

    static String format(String siteCode, int year, int seq) {
        return EmpNoRule.DEFAULT.format(siteCode, year, seq);
    }
}
