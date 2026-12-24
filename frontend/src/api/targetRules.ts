/**
 * 대상자 조건 API(#212, #213). 백엔드: backend/ TargetRuleController·TargetRule(docs/common-parts-design.md 1장).
 * 조건 = 그룹(OR) 안 규칙(AND) 두 단계, 최종 대상 = (조건 결과 ∪ include) − exclude. 그룹이 없으면 법인 전체 재직자.
 */
import { DEMO_DEPTS, DEMO_EMPLOYEES } from '../data/org';
import { call } from './http';

/** 백엔드 TargetField 와 같은 순서·이름. 성별·근로자 유형·근무유형은 서버 1차 구현에서 빠졌다(#212). */
export const TARGET_FIELDS = [
  'EMPLOYMENT_TYPE', 'JOB_FAMILY', 'JOB_GRADE', 'JOB_TITLE', 'DEPT', 'WORK_LOCATION', 'SITE', 'EMP_STATUS', 'TENURE',
] as const;
export type TargetField = (typeof TARGET_FIELDS)[number];

export const TARGET_FIELD_LABEL: Record<TargetField, string> = {
  EMPLOYMENT_TYPE: '고용형태', JOB_FAMILY: '직군', JOB_GRADE: '직급', JOB_TITLE: '직책', DEPT: '조직',
  WORK_LOCATION: '근무지', SITE: '사업장', EMP_STATUS: '재직 상태', TENURE: '재직기간',
};

/** 공통코드 항목의 그룹코드(백엔드 TargetField.codeGroup). 공통코드 항목이 아니면 없음. */
export const TARGET_CODE_GROUP: Partial<Record<TargetField, string>> = {
  EMPLOYMENT_TYPE: 'EMPLOYMENT_TYPE', JOB_FAMILY: 'JOB_FAMILY', JOB_GRADE: 'JOB_GRADE', JOB_TITLE: 'JOB_TITLE',
  WORK_LOCATION: 'WORK_LOCATION',
};

/** 재직 상태 값(백엔드 EmpStatus). */
export const EMP_STATUS_LABEL: Record<string, string> = { ACTIVE: '재직', ON_LEAVE: '휴직', RETIRED: '퇴직' };

export type TenureUnit = 'DAY' | 'MONTH' | 'YEAR';
export const TENURE_UNIT_LABEL: Record<TenureUnit, string> = { DAY: '일', MONTH: '개월', YEAR: '년' };

/** 코드형 항목은 op=IN/NOT_IN·values, 재직기간은 op=GTE/LT·value·unit. includeChildren 은 DEPT 에서만. */
export interface TargetRuleItem {
  field: TargetField;
  op: 'IN' | 'NOT_IN' | 'GTE' | 'LT';
  values?: string[];
  value?: number;
  unit?: TenureUnit;
  includeChildren?: boolean;
}
export interface TargetGroup { rules: TargetRuleItem[] }
export interface TargetRule { version: 1; groups: TargetGroup[]; include: number[]; exclude: number[] }

export const EMPTY_TARGET_RULE: TargetRule = { version: 1, groups: [], include: [], exclude: [] };

export interface TargetPreviewItem { empId: number; empNo: string; name: string; deptId: number | null; deptName: string | null }
/** items 는 전체 사원 조회 권한이 없으면 null(인원만). */
export interface TargetPreview {
  date: string; count: number; page: number; size: number; items: TargetPreviewItem[] | null;
  /** 검색어에 맞는 대상자 수(검색어가 없으면 count). 없으면 count 로 본다. */
  matched?: number;
}

/** 사업장 선택지(GET /api/target-rules/sites, 사용 중인 사업장만). */
export interface SiteOption { code: string; name: string }

export interface TargetRuleApi {
  /** q 를 주면 대상자 중 이름·사번이 맞는 사람만 명단에 담는다(count 는 그대로 전체 대상 수, matched 는 맞는 수, #393). */
  preview(rule: TargetRule, date: string, page?: number, size?: number, q?: string): Promise<TargetPreview>;
  /** 없으면 사업장 목록 없이 이미 고른 코드만 보인다(테스트용 가짜 API). */
  sites?(): Promise<SiteOption[]>;
}

export const httpTargetRuleApi: TargetRuleApi = {
  preview: (rule, date, page = 0, size = 50, q) =>
    call('POST', '/target-rules/preview', { rule, date, page, size, ...(q?.trim() ? { q: q.trim() } : {}) }),
  sites: () => call('GET', '/target-rules/sites'),
};

/** 서버 검증(TargetEvaluator.validateShape)과 같은 형식 검사. 문제가 없으면 null. 법인 데이터 검사는 서버가 한다. */
export function validateTargetRule(rule: TargetRule): string | null {
  for (const [gi, g] of rule.groups.entries()) {
    if (g.rules.length === 0) return `조건 묶음 ${gi + 1}에 조건이 없어요`;
    let gte = 0;
    let lt = 0;
    for (const r of g.rules) {
      if (r.field === 'TENURE') {
        if (r.value === undefined || !Number.isInteger(r.value) || r.value < 0) return '재직기간은 0 이상의 정수로 적어 주세요';
        if (r.op === 'GTE') gte++;
        if (r.op === 'LT') lt++;
      } else if (!r.values || r.values.length === 0) {
        return `${TARGET_FIELD_LABEL[r.field]} 조건의 값을 하나 이상 골라 주세요`;
      }
    }
    if (gte > 1 || lt > 1) return `조건 묶음 ${gi + 1}: 재직기간 이상·미만은 각각 하나만 쓸 수 있어요`;
  }
  return null;
}

/**
 * 데모(mock) 미리보기: 데모 사원의 현재값으로 고용형태·직급·직책·조직(하위 제외)·재직기간(년·월·일 근사)만 평가한다.
 * 데모 데이터에 없는 항목(직군·근무지·사업장·재직 상태)은 맞는 것으로 본다. 실제 평가는 서버(TargetEvaluator).
 */
export function createMockTargetRuleApi(): TargetRuleApi {
  const DAY = 86_400_000;
  const tenureDays = (hire: string, date: string) => (Date.parse(date) - Date.parse(hire)) / DAY;
  const UNIT_DAYS: Record<TenureUnit, number> = { DAY: 1, MONTH: 30, YEAR: 365 };
  const pick = (e: (typeof DEMO_EMPLOYEES)[number], f: TargetField): string | null | undefined => ({
    EMPLOYMENT_TYPE: e.employmentTypeCode, JOB_GRADE: e.jobGradeCode, JOB_TITLE: e.jobTitleCode,
    DEPT: DEMO_DEPTS.find((d) => d.deptId === e.currentDeptId)?.deptCode ?? null,
  } as Partial<Record<TargetField, string | null>>)[f];
  const ok = (e: (typeof DEMO_EMPLOYEES)[number], r: TargetRuleItem, date: string) => {
    if (r.field === 'TENURE') {
      const d = tenureDays(e.hireDate, date);
      const v = (r.value ?? 0) * UNIT_DAYS[r.unit ?? 'DAY'];
      return r.op === 'GTE' ? d >= v : d < v;
    }
    const cur = pick(e, r.field);
    if (cur === undefined) return true;
    const hit = cur !== null && (r.values ?? []).includes(cur);
    return r.op === 'IN' ? hit : !hit;
  };
  return {
    async sites() {
      return [{ code: 'S01', name: '본사(예시)' }, { code: 'S02', name: '지사(예시)' }];
    },
    async preview(rule, date, page = 0, size = 50, q = '') {
      const all = DEMO_EMPLOYEES.filter((e) => !rule.exclude.includes(e.empId) && (
        rule.include.includes(e.empId)
        || (e.hireDate <= date && (rule.groups.length === 0 || rule.groups.some((g) => g.rules.every((r) => ok(e, r, date)))))
      ));
      const needle = q.trim().toLowerCase();
      const hits = needle ? all.filter((e) => `${e.name} ${e.empNo}`.toLowerCase().includes(needle)) : all;
      const items = hits.slice(page * size, page * size + size).map((e) => ({
        empId: e.empId, empNo: e.empNo, name: e.name, deptId: e.currentDeptId, deptName: null,
      }));
      return { date, count: all.length, matched: hits.length, page, size, items };
    },
  };
}

export const targetRuleApi: TargetRuleApi = import.meta.env.VITE_API === 'mock' ? createMockTargetRuleApi() : httpTargetRuleApi;
