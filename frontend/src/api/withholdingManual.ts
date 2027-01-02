/**
 * 원천세 수기 지급 원장 API (#561). 백엔드: WithholdingManualController(`/api/withholding-tax/manual`),
 * 원천세 옵션 + 화면 withholdingTax + PAYROLL_CLOSE. 법인은 세션에서만 정한다. 주민번호·계좌는 오지 않는다.
 * 소득세·지방소득세는 서버가 legal_rate 로 지급일 기준 계산한다(화면은 세액을 보내지 않는다).
 * 승인본만 원천세 지급 자료·신고서 집계에 들어간다.
 */
import { call } from './http';

export type ManualKind = 'DAILY' | 'BUSINESS' | 'OTHER';
export type ManualStatus = 'DRAFT' | 'APPROVED' | 'SUPERSEDED' | 'CANCELED';
export const KIND_LABEL: Record<ManualKind, string> = { DAILY: '일용근로', BUSINESS: '사업', OTHER: '기타' };
export const MANUAL_STATUS_LABEL: Record<ManualStatus, string> = { DRAFT: '작성 중', APPROVED: '승인', SUPERSEDED: '정정됨', CANCELED: '취소' };

export interface ManualEntry {
  entryId: number; entryNo: number; revNo: number; parentId: number | null; status: ManualStatus; siteCode: string;
  empId: number; empNo: string; empName: string; incomeKind: ManualKind; incomeDetail: string | null; payMonth: string;
  payDate: string; withholdDate: string; gross: number; nontax: number; taxable: number; incomeTax: number; localTax: number;
  evidenceRef: string; evidenceKey: string; reason: string | null; lockNo: number; createdBy: string; approvedBy: string | null;
  canceledBy: string | null; cancelReason: string | null; workDays: number | null; necessaryExpense: number; expenseDeemed: boolean;
}
export interface ManualDetail { entry: ManualEntry; history: ManualEntry[] }

/** 입력 폼. 금액은 MoneyInput 문자열(쉼표 없는 숫자), 귀속월은 YYYY-MM. */
export interface ManualForm {
  siteCode: string; empId: number | null; incomeKind: ManualKind; incomeDetail: string; payMonth: string; payDate: string;
  withholdDate: string; gross: string; nontax: string; workDays: string; actualExpense: string; expenseDeemed: boolean;
  evidenceRef: string; reason: string;
}

export interface WithholdingManualApi {
  list(from: string, to: string): Promise<ManualEntry[]>;
  detail(id: number): Promise<ManualDetail>;
  create(f: ManualForm): Promise<ManualDetail>;
  update(id: number, lockNo: number, f: ManualForm): Promise<ManualDetail>;
  correct(id: number, f: ManualForm): Promise<ManualDetail>;
  approve(id: number, lockNo: number): Promise<ManualDetail>;
  cancel(id: number, lockNo: number, reason: string): Promise<ManualDetail>;
}

const num = (s: string) => (s.trim() === '' ? 0 : Number(s));

/** 서버로 보내는 본문. 소득 구분에 맞지 않는 칸(근로일수·필요경비)은 보내지 않는다. */
export function manualBody(f: ManualForm, lockNo?: number) {
  return {
    siteCode: f.siteCode, empId: f.empId, incomeKind: f.incomeKind, incomeDetail: f.incomeDetail.trim() || null,
    payMonth: f.payMonth, payDate: f.payDate, withholdDate: f.withholdDate, gross: num(f.gross), nontax: num(f.nontax),
    workDays: f.incomeKind === 'DAILY' ? num(f.workDays) : null,
    actualExpense: f.incomeKind === 'OTHER' ? num(f.actualExpense) : null,
    expenseDeemed: f.incomeKind === 'OTHER' ? f.expenseDeemed : null,
    evidenceRef: f.evidenceRef.trim(), reason: f.reason.trim() || null, lockNo: lockNo ?? null,
  };
}

/** 화면 먼저 검사(서버가 다시 검사한다). 문제가 없으면 null. */
export function validateManual(f: ManualForm, correcting: boolean): string | null {
  if (!f.siteCode) return '사업장을 골라 주세요.';
  if (f.empId == null) return '소득자를 골라 주세요.';
  if (!/^\d{4}-\d{2}$/.test(f.payMonth)) return '귀속월을 입력해 주세요.';
  if (!f.payDate) return '지급일을 입력해 주세요.';
  if (!f.withholdDate) return '징수일을 입력해 주세요.';
  if (num(f.gross) <= 0) return '지급액을 입력해 주세요.';
  if (num(f.nontax) > num(f.gross)) return '비과세액이 지급액보다 커요.';
  if (f.incomeKind === 'DAILY' && !(Number.isInteger(num(f.workDays)) && num(f.workDays) >= 1)) return '일용 근로일수를 입력해 주세요.';
  if (!f.evidenceRef.trim()) return '증빙 참조(전표·계약·영수증 번호)를 입력해 주세요.';
  if (correcting && !f.reason.trim()) return '정정 사유를 입력해 주세요.';
  return null;
}

export const toManualForm = (e: ManualEntry): ManualForm => ({
  siteCode: e.siteCode, empId: e.empId, incomeKind: e.incomeKind, incomeDetail: e.incomeDetail ?? '',
  payMonth: `${e.payMonth.slice(0, 4)}-${e.payMonth.slice(4, 6)}`, payDate: e.payDate, withholdDate: e.withholdDate,
  gross: String(e.gross), nontax: String(e.nontax), workDays: e.workDays == null ? '' : String(e.workDays),
  // 의제 적용 건은 실제 경비와 의제액 중 큰 값이 남아 있어, 같은 지급액이면 다시 계산해도 같은 필요경비가 된다.
  actualExpense: e.necessaryExpense === 0 ? '' : String(e.necessaryExpense), expenseDeemed: e.expenseDeemed,
  evidenceRef: e.evidenceRef, reason: '',
});

const B = '/withholding-tax/manual';

export const withholdingManualApi: WithholdingManualApi = {
  list: (from, to) => call('GET', `${B}?${new URLSearchParams({ from, to }).toString()}`),
  detail: (id) => call('GET', `${B}/${id}`),
  create: (f) => call('POST', B, manualBody(f)),
  update: (id, lockNo, f) => call('PUT', `${B}/${id}`, manualBody(f, lockNo)),
  correct: (id, f) => call('POST', `${B}/${id}/correct`, manualBody(f)),
  approve: (id, lockNo) => call('POST', `${B}/${id}/approve`, { lockNo }),
  cancel: (id, lockNo, reason) => call('POST', `${B}/${id}/cancel`, { lockNo, reason }),
};
