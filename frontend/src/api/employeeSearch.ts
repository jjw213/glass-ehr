/**
 * 사원 선택 공통 부품(#393)의 서버 검색. 백엔드: backend/ EmployeeSearchController.
 * 이름·사번·부서명으로 서버에서 거르고 한 번에 50명씩 나눠 받는다. 볼 수 있는 범위(전체·관할 부서·본인)는 서버가 사원 목록과 같게 거른다.
 */
import { DEMO_DEPTS, DEMO_EMPLOYEES } from '../data/org';
import { call } from './http';
import type { EmployeeSummary } from './org';

export const EMPLOYEE_PAGE_SIZE = 50;

/** 검색 결과 한 줄(주소·주민등록번호 없음). 부서명은 오늘 기준 이름. */
export interface EmployeeSearchItem {
  empId: number; empNo: string; name: string; deptId: number | null; deptName: string | null;
  jobGradeCode: string | null; hireDate: string; retireDate: string | null;
}
/** total 은 조건에 맞는 볼 수 있는 사원 수, items 는 그중 page·size 만큼. */
export interface EmployeeSearchPage { items: EmployeeSearchItem[]; total: number; page: number; size: number }

export interface EmployeeSearchQuery {
  q?: string; deptId?: number | null; includeChildren?: boolean; includeRetired?: boolean;
  /** 이 날짜(YYYY-MM-DD)까지 입사한 사람만 */
  hiredBy?: string;
  /** 이 날짜(YYYY-MM-DD)에 재직한 사람만(입사일 ≤ 날짜 ≤ 퇴직일). 지금은 퇴직한 사람도 그날 재직했으면 나온다. */
  employedOn?: string;
  page?: number; size?: number;
}

export interface EmployeeSearchApi {
  search(query: EmployeeSearchQuery): Promise<EmployeeSearchPage>;
  /** 이미 고른 사원의 이름표용. 볼 수 없는 id 는 빠진다. */
  byIds(ids: number[]): Promise<EmployeeSearchItem[]>;
}

function queryString(query: EmployeeSearchQuery): string {
  const p = new URLSearchParams();
  if (query.q?.trim()) p.set('q', query.q.trim());
  if (query.deptId != null) p.set('deptId', String(query.deptId));
  if (query.includeChildren === false) p.set('includeChildren', 'false');
  if (query.includeRetired) p.set('includeRetired', 'true');
  if (query.hiredBy) p.set('hiredBy', query.hiredBy);
  if (query.employedOn) p.set('employedOn', query.employedOn);
  p.set('page', String(query.page ?? 0));
  p.set('size', String(query.size ?? EMPLOYEE_PAGE_SIZE));
  return p.toString();
}

export const httpEmployeeSearchApi: EmployeeSearchApi = {
  search: (query) => call('GET', `/employees/search?${queryString(query)}`),
  byIds: async (ids) => {
    if (ids.length === 0) return [];
    const page: EmployeeSearchPage = await call('GET', `/employees/search?ids=${ids.join(',')}&size=200`);
    return page.items;
  },
};

/**
 * 브라우저 안의 가짜 검색(VITE_API=mock·테스트). 서버와 같은 규칙(이름·사번·부서명 포함 검색, 기본은 재직자만)으로 거른다.
 * visible 을 주면 그 사원만 보이는 것으로 친다(부서장 범위 테스트용).
 */
export function createMockEmployeeSearchApi(
  employees: EmployeeSummary[] = DEMO_EMPLOYEES,
  deptNames: Record<number, string> = Object.fromEntries(DEMO_DEPTS.map((d) => [d.deptId, d.hist[0].name])),
  visible?: (e: EmployeeSummary) => boolean,
): EmployeeSearchApi & { calls: EmployeeSearchQuery[] } {
  const seen = employees.filter((e) => !visible || visible(e));
  const toItem = (e: EmployeeSummary): EmployeeSearchItem => ({
    empId: e.empId, empNo: e.empNo, name: e.name, deptId: e.currentDeptId,
    deptName: e.currentDeptId == null ? null : deptNames[e.currentDeptId] ?? null,
    jobGradeCode: e.jobGradeCode, hireDate: e.hireDate, retireDate: e.retireDate,
  });
  const calls: EmployeeSearchQuery[] = [];
  return {
    calls,
    async search(query) {
      calls.push(query);
      const page = query.page ?? 0;
      const size = query.size ?? EMPLOYEE_PAGE_SIZE;
      const needle = (query.q ?? '').trim().toLowerCase();
      const on = query.employedOn;
      const hits = seen.filter((e) => (on
        ? e.hireDate <= on && (e.retireDate === null || on <= e.retireDate)
        : (query.includeRetired || !e.retireDate))
        && (!query.hiredBy || e.hireDate <= query.hiredBy)
        && (query.deptId == null || e.currentDeptId === query.deptId)
        && (!needle || [e.name, e.empNo, e.currentDeptId == null ? '' : deptNames[e.currentDeptId] ?? '']
          .some((t) => t.toLowerCase().includes(needle))));
      return { items: hits.slice(page * size, page * size + size).map(toItem), total: hits.length, page, size };
    },
    async byIds(ids) {
      return seen.filter((e) => ids.includes(e.empId)).map(toItem);
    },
  };
}

export const employeeSearchApi: EmployeeSearchApi =
  import.meta.env.VITE_API === 'mock' ? createMockEmployeeSearchApi() : httpEmployeeSearchApi;
