/**
 * 급여관리 > 인건비 통계 (#516). 백엔드: PayLaborCostController `/api/pay-labor-cost`.
 * 화면 payLaborCost + PAYROLL_CLOSE. 법인은 세션에서만(요청에 넣지 않는다). 확정 이후 차수의 급여대장 확정본만 모은다.
 */
import { call } from './http';
import { download, type DownloadedFile } from './employeeImport';

export type Basis = 'PERIOD' | 'CURRENT';
export type GroupBy = 'DEPT' | 'GRADE' | 'DEPT_GRADE';
export type Source = 'OPENING' | 'CALC' | 'EXTERNAL';

export const BASIS_LABEL: Record<Basis, string> = { PERIOD: '귀속월 당시 조직', CURRENT: '현재 조직' };
export const GROUP_LABEL: Record<GroupBy, string> = { DEPT: '부서별', GRADE: '직급별', DEPT_GRADE: '부서·직급별' };
export const SOURCE_LABEL: Record<Source, string> = { CALC: '우리 계산', EXTERNAL: '외부 결과', OPENING: '기초 데이터' };

/** 금액은 원 단위 정수. 인건비 = 지급 합계 + 회사 부담. empCount 는 중복 없는 사원 수. */
export interface Amounts { empCount: number; gross: number; deduction: number; net: number; employer: number; laborCost: number }
export interface Row { deptId: number | null; deptName: string | null; gradeCode: string | null; gradeName: string | null; amounts: Amounts }
export interface SourceTotal { source: Source; records: number; amounts: Amounts }
export interface RunCheck { runId: number; confirmNo: number; payMonth: string; runName: string; ledger: Amounts; stats: Amounts; matched: boolean }
export interface Report {
  fromMonth: string; toMonth: string; basis: Basis; groupBy: GroupBy; rows: Row[]; total: Amounts;
  bySource: SourceTotal[]; checks: RunCheck[]; ledgerMatched: boolean; skippedOpening: number;
}
/** from·to 는 YYYY-MM. */
export interface Query { from: string; to: string; basis: Basis; groupBy: GroupBy }

export interface PayLaborCostApi {
  report(q: Query): Promise<Report>;
  exportReport(q: Query): Promise<DownloadedFile>;
}

const qs = (q: Query) => `?${new URLSearchParams({ from: q.from, to: q.to, basis: q.basis, groupBy: q.groupBy })}`;

export const payLaborCostApi: PayLaborCostApi = {
  report: (q) => call('GET', `/pay-labor-cost${qs(q)}`),
  exportReport: (q) => download(`/pay-labor-cost/export${qs(q)}`, `pay-labor-cost-${q.from}-${q.to}.xlsx`),
};
