/**
 * 기본 인원현황 API (#293). 백엔드: backend/ HrStatsController (Spring). 응답 형식은 HrStatsDtos 레코드와 같다.
 *
 * - 법인은 세션에서만 꺼낸다 — 요청에 corp/enterCo드를 보내지 않는다.
 * - 권한: 인사담당(EMP_READ_ALL)은 법인 전체, 부서장(EMP_READ_DEPT)은 맡은 부서·하위. 범위 검사는 서버가 하고,
 *   응답의 deptOptions/siteOptions 도 보는 범위 안의 부서·사업장만 들어 있다.
 * - 기준일 인원은 확정 발령 이력 기준이라 전보·퇴직이 반영된 과거 기준일도 맞다.
 * - 내려받기는 개인 데이터가 없는 집계 CSV(UTF-8 BOM)라 다운로드 대상자 로그를 남기지 않는다(서버 주석 참고).
 */
import { call } from './http';
import { download, type DownloadedFile } from './employeeImport';

export interface DeptOption { deptId: number; name: string }
export interface SiteOption { code: string; name: string }
/** 한 차원 값의 집계 행. code 는 공통코드 값(부서별 행은 DeptCount 씀). */
export interface CountRow { code: string; name: string; count: number }
export interface DeptCount { deptId: number; name: string; count: number }

export interface HeadcountView {
  asOf: string;
  /** 재직(ACTIVE)+휴직(ON_LEAVE) 합. 퇴직자는 세지 않는다. */
  total: number;
  onLeaveCount: number;
  byDept: DeptCount[];
  byEmploymentType: CountRow[];
  bySite: CountRow[];
  byGender: CountRow[];
  byGrade: CountRow[];
  byTitle: CountRow[];
  deptOptions: DeptOption[];
  siteOptions: SiteOption[];
}

/** 인원 추이 한 달. headcount 는 그 달 말일 기준 인원, netChange = 입사 - 퇴사. */
export interface MonthRow { month: string; headcount: number; hires: number; retirements: number; netChange: number }

export interface TrendsView {
  from: string;
  to: string;
  months: MonthRow[];
  retireReasons: CountRow[];
  periodRetirements: number;
  /** 기간 중 각 달 말일 인원의 평균 */
  averageHeadcount: number;
  /** 기간 퇴사자 ÷ 평균 인원 × 100. 소수 첫째 자리에서 반올림(서버). */
  turnoverRatePercent: number;
}

export interface HeadcountQuery {
  asOf: string;
  deptId?: number | null;
  includeSub?: boolean;
  employmentTypeCode?: string | null;
  siteCode?: string | null;
  gender?: 'M' | 'F' | null;
  gradeCode?: string | null;
  titleCode?: string | null;
}

export interface TrendsQuery { from: string; to: string; deptId?: number | null; includeSub?: boolean }

export interface HrStatsApi {
  headcount(q: HeadcountQuery): Promise<HeadcountView>;
  exportHeadcount(q: HeadcountQuery): Promise<DownloadedFile>;
  trends(q: TrendsQuery): Promise<TrendsView>;
  exportTrends(q: TrendsQuery): Promise<DownloadedFile>;
}

/** null·빈 값은 빼고 보낸다(서버 기본값: includeSub=true). */
function qs(params: Record<string, string | number | boolean | null | undefined>): string {
  const p = new URLSearchParams();
  for (const [k, v] of Object.entries(params)) {
    if (v != null && v !== '') p.set(k, String(v));
  }
  const s = p.toString();
  return s ? `?${s}` : '';
}

const headcountQs = (q: HeadcountQuery) => qs({
  asOf: q.asOf, deptId: q.deptId, includeSub: q.deptId == null ? undefined : q.includeSub,
  employmentTypeCode: q.employmentTypeCode, siteCode: q.siteCode,
  gender: q.gender, gradeCode: q.gradeCode, titleCode: q.titleCode,
});
const trendsQs = (q: TrendsQuery) => qs({ from: q.from, to: q.to, deptId: q.deptId, includeSub: q.deptId == null ? undefined : q.includeSub });

export const httpHrStatsApi: HrStatsApi = {
  headcount: (q) => call('GET', `/hr-stats/headcount${headcountQs(q)}`),
  exportHeadcount: (q) => download(`/hr-stats/headcount/export${headcountQs(q)}`, 'hr-headcount.csv'),
  trends: (q) => call('GET', `/hr-stats/trends${trendsQs(q)}`),
  exportTrends: (q) => download(`/hr-stats/trends/export${trendsQs(q)}`, 'hr-trends.csv'),
};