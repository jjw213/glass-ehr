/**
 * 원천징수이행상황신고서 API (#555). 백엔드: WithholdingTaxController(`/api/withholding-tax/reports`, `/cycle-grants`),
 * 원천세 옵션 + 화면 withholdingTax + PAYROLL_CLOSE. 법인은 세션에서만(요청에 넣지 않는다). 주민번호·계좌는 오지 않는다.
 * 신고서는 내부 검토용이다(제출 불가). 공식 서식 출력·전자신고 파일은 후속 이슈.
 * 바꾸는 요청에는 화면이 본 lockNo 를 보낸다. 다른 사람이 먼저 바꿨거나 마감했으면 서버가 409 로 거부한다.
 */
import { call } from './http';

export type ReportCycle = 'MONTHLY' | 'SEMIANNUAL';
export type ReportStatus = 'DRAFT' | 'VERIFIED' | 'CLOSED';
export const CYCLE_LABEL: Record<ReportCycle, string> = { MONTHLY: '월별', SEMIANNUAL: '반기' };
export const STATUS_LABEL: Record<ReportStatus, string> = { DRAFT: '초안', VERIFIED: '검증 완료', CLOSED: '마감' };

export interface ReportHeader {
  reportId: number; siteCode: string; siteName: string; cycle: ReportCycle; periodFrom: string; periodTo: string;
  versionNo: number; parentId: number | null; status: ReportStatus; reason: string | null; diffNote: string | null; lockNo: number;
  createdBy: string; createdAt: string; verifiedBy: string | null; verifiedAt: string | null; closedBy: string | null; closedAt: string | null;
}
export interface ReportSum {
  count: number; empCount: number; noTaxEmpCount: number; gross: number; nontax: number; taxable: number;
  incomeTax: number; localTax: number; taxUnknown: number;
}
export interface ReportLine { payMonth: string; paidMonth: string; incomeKind: string; sum: ReportSum }
export interface ReportCheck { level: 'ERROR' | 'REVIEW' | 'WARN'; code: string; message: string; runId: number | null; empId: number | null }
export interface ReportDiff {
  kind: 'ADDED' | 'REMOVED' | 'CHANGED'; runId: number; empId: number; empNo: string | null; empName: string | null;
  beforeConfirmNo: number | null; afterConfirmNo: number | null; grossDiff: number; incomeTaxDiff: number; localTaxDiff: number;
}
export interface ReportSrc {
  runId: number; confirmNo: number; empId: number; empNo: string | null; empName: string | null; payMonth: string;
  payDate: string | null; paidDate: string | null; gross: number; nontax: number; taxable: number; incomeTax: number | null; localTax: number | null;
}
export interface ReportAdj {
  adjId: number; adjKind: 'REFUND' | 'ADJUST'; incomeTax: number; localTax: number; reason: string; basis: string | null;
  excludedClause: string | null; createdBy: string; createdAt: string;
}
export interface Reconcile {
  report: ReportSum; source: ReportSum; adjIncomeTax: number; adjLocalTax: number; unbasedIncomeTax: number; unbasedLocalTax: number;
  excludedIncomeTax: number; excludedLocalTax: number;
}
export interface ReportDetail {
  report: ReportHeader; deadline: string | null; lines: ReportLine[]; total: ReportSum; reconcile: Reconcile; adjustments: ReportAdj[];
  sources: ReportSrc[]; diffs: ReportDiff[]; checks: ReportCheck[]; closable: boolean; latest: boolean; changedAfterClose: boolean;
}
export interface ReportItem { report: ReportHeader; latest: boolean; changedAfterClose: boolean }
export interface ReportCreate { siteCode: string; cycle: ReportCycle; period: string; reason: string }
export interface AdjSave { adjKind: 'REFUND' | 'ADJUST'; incomeTax: string; localTax: string; reason: string; basis: string; excludedClause: string }
export interface CycleGrant {
  cycleId: number; siteCode: string; siteName: string; grantKind: 'APPROVED' | 'DESIGNATED'; basis: string;
  effectiveFrom: string; effectiveTo: string | null; clear: boolean;
}
export interface GrantSave { siteCode: string; grantKind: 'APPROVED' | 'DESIGNATED'; basis: string; effectiveFrom: string; effectiveTo: string; clear: boolean }

export interface WithholdingReportApi {
  list(from: string, to: string): Promise<ReportItem[]>;
  detail(id: number): Promise<ReportDetail>;
  create(r: ReportCreate): Promise<ReportDetail>;
  refresh(id: number, lockNo: number): Promise<ReportDetail>;
  addAdjustment(id: number, lockNo: number, a: AdjSave): Promise<ReportDetail>;
  deleteAdjustment(id: number, adjId: number, lockNo: number): Promise<ReportDetail>;
  verify(id: number, lockNo: number): Promise<ReportDetail>;
  close(id: number, lockNo: number): Promise<ReportDetail>;
  grants(): Promise<CycleGrant[]>;
  createGrant(g: GrantSave): Promise<CycleGrant[]>;
  updateGrant(id: number, g: GrantSave): Promise<CycleGrant[]>;
  deleteGrant(id: number): Promise<CycleGrant[]>;
}

const B = '/withholding-tax';
const amount = (s: string) => (s.trim() === '' || s === '-' ? 0 : Number(s));
const grantBody = (g: GrantSave) => ({ ...g, effectiveTo: g.effectiveTo || null });

export const withholdingReportApi: WithholdingReportApi = {
  list: (from, to) => call('GET', `${B}/reports?${new URLSearchParams({ from, to }).toString()}`),
  detail: (id) => call('GET', `${B}/reports/${id}`),
  create: (r) => call('POST', `${B}/reports`, { ...r, reason: r.reason.trim() || null }),
  refresh: (id, lockNo) => call('POST', `${B}/reports/${id}/refresh`, { lockNo }),
  addAdjustment: (id, lockNo, a) => call('POST', `${B}/reports/${id}/adjustments`, {
    lockNo, adjKind: a.adjKind, incomeTax: amount(a.incomeTax), localTax: amount(a.localTax), reason: a.reason,
    basis: a.basis.trim() || null, excludedClause: a.excludedClause.trim() || null,
  }),
  deleteAdjustment: (id, adjId, lockNo) => call('DELETE', `${B}/reports/${id}/adjustments/${adjId}?lockNo=${lockNo}`),
  verify: (id, lockNo) => call('POST', `${B}/reports/${id}/verify`, { lockNo }),
  close: (id, lockNo) => call('POST', `${B}/reports/${id}/close`, { lockNo }),
  grants: () => call('GET', `${B}/cycle-grants`),
  createGrant: (g) => call('POST', `${B}/cycle-grants`, grantBody(g)),
  updateGrant: (id, g) => call('PUT', `${B}/cycle-grants/${id}`, grantBody(g)),
  deleteGrant: (id) => call('DELETE', `${B}/cycle-grants/${id}`),
};

/** 화면 검사(서버가 다시 검사한다). */
export function validateAdj(a: AdjSave): string | null {
  if (amount(a.incomeTax) === 0 && amount(a.localTax) === 0) return '소득세나 지방소득세 금액을 입력해 주세요';
  if (!a.reason.trim()) return '사유를 입력해 주세요';
  return null;
}
export function validateGrant(g: GrantSave): string | null {
  if (!g.siteCode) return '사업장을 골라 주세요';
  if (!g.basis.trim()) return '승인·지정 근거를 입력해 주세요';
  if (!g.effectiveFrom) return '적용 시작일을 입력해 주세요';
  if (g.effectiveTo && g.effectiveTo < g.effectiveFrom) return '적용 종료일이 시작일보다 앞이에요';
  return null;
}

/** YYYYMM → YYYY-MM */
export const ymLabel = (ym: string) => (ym.length === 6 ? `${ym.slice(0, 4)}-${ym.slice(4)}` : ym);
export const periodLabel = (h: Pick<ReportHeader, 'cycle' | 'periodFrom' | 'periodTo'>) =>
  h.periodFrom === h.periodTo ? ymLabel(h.periodFrom) : `${ymLabel(h.periodFrom)} ~ ${ymLabel(h.periodTo)}`;
