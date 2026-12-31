/**
 * 급여관리 > 4대보험 관리 API(2026-12-27). 백엔드: SocialInsuranceAdminController(`/api/social-insurance`, PAYROLL_CLOSE + 화면 socialInsurance).
 * 요율은 법령 데이터(읽기 전용). 산재보험료율은 사업장마다 회사가 근로복지공단이 알려 준 최종 요율(천분율 ‰)을 넣는다.
 */
import { call } from './http';
import type { Member } from './insuranceOverview';
import { downloadPost, saveFile, importApiAt, type ImportApi } from './employeeImport';
import { INSURANCE_LABEL, type InsuranceKind } from './payEmpInfo';

export type InsuranceGroup = 'NATIONAL_PENSION' | 'HEALTH' | 'LONG_TERM_CARE' | 'EMPLOYMENT' | 'INDUSTRIAL_ACCIDENT' | 'OTHER';
export const GROUP_LABEL: Record<InsuranceGroup, string> = {
  NATIONAL_PENSION: '국민연금', HEALTH: '건강보험', LONG_TERM_CARE: '장기요양보험', EMPLOYMENT: '고용보험',
  INDUSTRIAL_ACCIDENT: '산재보험', OTHER: '기타',
};
export const UNIT_LABEL: Record<string, string> = { PERCENT: '%', WON: '원', DAYS: '일', MONTHS: '개월', YEARS: '세', MINUTES: '분' };

/** effectiveUntil: 마지막 적용일(포함). value=null 이면 그날 값이 없다. */
export interface InsuranceRate {
  group: InsuranceGroup; itemCode: string; itemName: string; value: number | null; unit: string | null;
  effectiveFrom: string | null; effectiveUntil: string | null; legalBasis: string | null; sourceUrl: string | null;
  /** LEGAL=법령 데이터, COMPANY=법령 데이터가 없어 회사 임시 기준값을 씀 */
  source?: 'LEGAL' | 'COMPANY';
}
/** 회사 임시 기준값(V152). 법령 데이터가 없을 때만 급여 계산이 쓴다. effectiveTo 는 마지막 적용일(포함). */
export interface RateOverride {
  overrideId: number; itemCode: string; value: number; effectiveFrom: string; effectiveTo: string | null; memo: string; createdBy: string | null;
}
export interface OverrideSave { itemCode: string; value: string; effectiveFrom: string; effectiveTo: string; memo: string }
export interface InsuranceRates { date: string; stabilityTier: number | null; rates: InsuranceRate[]; overrides?: RateOverride[] }

const OVERRIDE_CODE = /^(NATIONAL_PENSION|HEALTH|LONG_TERM_CARE|EMPLOYMENT|INDUSTRIAL_ACCIDENT)_[A-Z0-9_]+$/;
/** 화면 검사(서버가 다시 검사한다). 문제가 없으면 null. */
export function validateOverride(s: OverrideSave): string | null {
  const code = s.itemCode.trim().toUpperCase();
  if (!OVERRIDE_CODE.test(code) || code.length > 64) return '4대보험 기준값 항목 코드를 골라 주세요';
  if (!/^\d{1,13}(\.\d{1,6})?$/.test(s.value.trim())) return '값은 0 이상, 소수 여섯째 자리까지 넣어 주세요';
  if (/^NATIONAL_PENSION_BASE_(MIN|MAX)$/.test(code) && /\.\d*[1-9]/.test(s.value)) {
    return '국민연금 기준소득월액 상하한은 원 단위 정수로 넣어 주세요';
  }
  if (/_(LOSS_LOOKBACK_DAYS|ACQUIRE_MONTH_DAY|AGE|CONTINUOUS_MONTHS)$/.test(code) && /\.\d*[1-9]/.test(s.value)) {
    return '일수·취득일·나이·개월 수는 정수로 넣어 주세요';
  }
  if (code.endsWith('_TRUNC_UNIT') && Number(s.value) === 0) return '끝수 처리 단위는 0보다 커야 해요';
  if (!s.effectiveFrom) return '적용 시작일을 넣어 주세요';
  if (s.effectiveTo && s.effectiveTo < s.effectiveFrom) return '종료일은 시작일 이후여야 해요';
  if (!s.memo.trim()) return '출처 메모를 넣어 주세요(예: 고시 번호·공단 안내)';
  if (s.memo.trim().length > 200) return '메모는 200자까지예요';
  return null;
}
const overrideBody = (s: OverrideSave) => ({
  itemCode: s.itemCode.trim().toUpperCase(), value: s.value.trim(), effectiveFrom: s.effectiveFrom,
  effectiveTo: s.effectiveTo || null, memo: s.memo.trim(),
});

export interface Site { siteCode: string; siteName: string }
export interface AccidentRate {
  rateId: number; siteCode: string; siteName: string; industryCode: string | null; industryName: string;
  industryRate: number; commuteRate: number; effectiveFrom: string; effectiveTo: string | null; memo: string | null;
}
export interface AccidentRates { sites: Site[]; rates: AccidentRate[] }
export interface AccidentSave {
  siteCode: string; industryCode: string; industryName: string; industryRate: string; commuteRate: string;
  effectiveFrom: string; effectiveTo: string; memo: string;
}

/** 귀속월 공단 고지 금액. mode: 회사 공제 방식(0 기준 금액으로 계산, 1 고지 금액). */
export interface NoticeTotal { insurance: InsuranceKind; count: number; employeeAmount: number; employerAmount: number }
export interface NoticeRow {
  noticeId: number; empId: number; empNo: string; empName: string; insurance: InsuranceKind; employeeAmount: number; employerAmount: number;
}
export interface Notices { month: string; mode: number; totals: NoticeTotal[]; rows: NoticeRow[] }
export { INSURANCE_LABEL };

/** 예수금(2026-12-27). diff = 급여대장 합계 − 고지 총액(고지 총액이 없으면 null). balance = 이월 + 이번 달 차액. */
export interface LedgerRow {
  insurance: InsuranceKind; employee: number; employer: number; total: number; noticeTotal: number | null;
  uploadedNotice: number | null; diff: number | null; carriedBefore: number; balance: number; memo: string | null;
}
export interface LedgerCc { code: string | null; name: string; insurance: InsuranceKind; empCount: number; employee: number; employer: number }
export interface LedgerRun { runId: number; runName: string; stage: string; included: boolean }
export interface Ledger { month: string; runs: LedgerRun[]; rows: LedgerRow[]; costCenters: LedgerCc[] }
export interface RemitSave { insurance: InsuranceKind; noticeTotal: number | null; memo: string | null }

export interface AdjustmentHistory {
  id: number; ref: string; kind: 'ANNUAL' | 'GENERAL'; empId: number; empNo: string; name: string;
  insurance: InsuranceKind; payer: 'EMPLOYEE' | 'EMPLOYER'; start: string; end: string;
  amount: number; plan: string; runId: number | null; month: string | null;
  installment: number; applied: number; included: number; balance: number;
}

export interface LedgerReview { empId: number; status: 'OPEN' | 'CHECKING' | 'DONE'; memo: string | null }
export interface LedgerDetail {
  member: Member; noticeEmployee: number | null; noticeEmployer: number | null; included: number;
  employee: number | null; employer: number | null; settlement: number;
  leave: { worker: number; company: number; inNotice: number; inInput: number; separateCompany: number } | null;
  employeeDiff: number; employerDiff: number; direct: boolean; missingNotice: boolean; missingPay: boolean;
  changed: boolean; directRuns: number; status: LedgerReview['status']; memo: string | null;
}
const detailsPath = (month: string, kind: InsuranceKind, suffix = '') =>
  '/social-insurance/ledger/details' + suffix + '?month=' + encodeURIComponent(month) + '&insurance=' + kind;

export interface SocialInsuranceApi {
  adjustments(month: string): Promise<AdjustmentHistory[]>;
  adjustmentImports: ImportApi;
  details(month: string, kind: InsuranceKind): Promise<LedgerDetail[]>;
  review(month: string, kind: InsuranceKind, review: LedgerReview): Promise<void>;
  exportDetails(month: string, kind: InsuranceKind, ids: number[]): Promise<void>;
  ledger(month: string): Promise<Ledger>;
  saveRemits(month: string, rows: RemitSave[]): Promise<Ledger>;
  notices(month: string): Promise<Notices>;
  deleteNoticeMonth(month: string): Promise<{ deleted: number }>;
  /** 보수월액(신고 기준 금액)·자격 일괄 업로드 */
  baseImports: ImportApi;
  /** 공단 고지 금액 업로드 */
  noticeImports: ImportApi;
  rates(date: string): Promise<InsuranceRates>;
  accidentRates(): Promise<AccidentRates>;
  createAccident(save: AccidentSave): Promise<AccidentRate>;
  updateAccident(rateId: number, save: AccidentSave): Promise<AccidentRate>;
  deleteAccident(rateId: number): Promise<void>;
  addOverride(save: OverrideSave): Promise<RateOverride>;
  deleteOverride(overrideId: number): Promise<void>;
}

/** 산재 요율 합계(‰). 소수 넷째 자리까지라 부동소수 끝자리를 정리한다. */
export const totalRate = (r: Pick<AccidentRate, 'industryRate' | 'commuteRate'>) =>
  Math.round((r.industryRate + r.commuteRate) * 10000) / 10000;

const RATE = /^\d{1,3}(\.\d{1,4})?$/;
/** 화면 검사(서버가 다시 검사한다). 문제가 없으면 null. */
export function validateAccident(s: AccidentSave): string | null {
  if (!s.siteCode) return '사업장을 골라 주세요';
  if (!s.industryName.trim()) return '사업종류 이름을 넣어 주세요';
  if (s.industryName.trim().length > 100) return '사업종류 이름은 100자까지예요';
  if (s.industryCode.trim().length > 20) return '사업종류 코드는 20자까지예요';
  if (!RATE.test(s.industryRate.trim())) return '사업종류 요율은 0 이상 1000 미만 천분율(‰)로, 소수 넷째 자리까지 써 주세요';
  if (s.commuteRate.trim() && !RATE.test(s.commuteRate.trim())) return '출퇴근재해 요율은 0 이상 1000 미만 천분율(‰)로 써 주세요';
  if (!s.effectiveFrom) return '적용 시작일을 넣어 주세요';
  if (s.effectiveTo && s.effectiveTo < s.effectiveFrom) return '적용 종료일은 시작일과 같거나 뒤여야 해요';
  if (s.memo.trim().length > 200) return '메모는 200자까지예요';
  return null;
}

const body = (s: AccidentSave) => ({
  siteCode: s.siteCode, industryCode: s.industryCode.trim() || null, industryName: s.industryName.trim(),
  industryRate: Number(s.industryRate), commuteRate: s.commuteRate.trim() ? Number(s.commuteRate) : 0,
  effectiveFrom: s.effectiveFrom, effectiveTo: s.effectiveTo || null, memo: s.memo.trim() || null,
});

export const httpSocialInsuranceApi: SocialInsuranceApi = {
  details: (month, kind) => call('GET', detailsPath(month, kind)),
  review: (month, kind, review) => call('PUT', detailsPath(month, kind), review),
  exportDetails: async (month, kind, ids) => {
    saveFile(await downloadPost(detailsPath(month, kind, '/export'), ids, 'insurance-details.csv'));
  },
  notices: (month) => call('GET', `/social-insurance/notices?month=${encodeURIComponent(month)}`),
  deleteNoticeMonth: (month) => call('DELETE', `/social-insurance/notices?month=${encodeURIComponent(month)}`),
  ledger: (month) => call('GET', `/social-insurance/ledger?month=${encodeURIComponent(month)}`),
  saveRemits: (month, rows) => call('PUT', `/social-insurance/ledger/remits?month=${encodeURIComponent(month)}`, rows),
  baseImports: importApiAt('/social-insurance/bases/import', 'insurance-base-import-template.csv'),
  adjustments: (month) => call('GET', `/social-insurance/adjustments?month=${encodeURIComponent(month)}`),
  adjustmentImports: importApiAt('/social-insurance/adjustments/import', 'insurance-adjustment.csv'),
  noticeImports: importApiAt('/social-insurance/notices/import', 'insurance-notice-import-template.csv'),
  rates: (date) => call('GET', `/social-insurance/rates?date=${encodeURIComponent(date)}`),
  accidentRates: () => call('GET', '/social-insurance/accident-rates'),
  createAccident: (s) => call('POST', '/social-insurance/accident-rates', body(s)),
  updateAccident: (id, s) => call('PUT', `/social-insurance/accident-rates/${id}`, body(s)),
  deleteAccident: (id) => call('DELETE', `/social-insurance/accident-rates/${id}`),
  addOverride: (s) => call('POST', '/social-insurance/overrides', overrideBody(s)),
  deleteOverride: (id) => call('DELETE', `/social-insurance/overrides/${id}`),
};

/** 목 API(VITE_API=mock·테스트). 요율 값은 화면 확인용 가상 값이다. */
export function createMockSocialInsuranceApi(): SocialInsuranceApi {
  const sites: Site[] = [{ siteCode: 'S01', siteName: '본사 사업장(예시)' }, { siteCode: 'S02', siteName: '공장(예시)' }];
  let rates: AccidentRate[] = [{
    rateId: 1, siteCode: 'S01', siteName: sites[0].siteName, industryCode: '00000', industryName: '가상 업종(예시)',
    industryRate: 7, commuteRate: 0.6, effectiveFrom: '2026-01-01', effectiveTo: null, memo: null,
  }];
  let seq = 2;
  let overrides: RateOverride[] = [];
  const rateRow = (group: InsuranceGroup, itemCode: string, itemName: string, value: number | null, unit: string): InsuranceRate => ({
    group, itemCode, itemName, value, unit, effectiveFrom: value == null ? null : '2026-01-01', effectiveUntil: null,
    legalBasis: value == null ? null : '예시 근거', sourceUrl: null,
  });
  const overlap = (site: string, from: string, to: string | null, self: number) => rates.find((r) => r.siteCode === site && r.rateId !== self
    && r.effectiveFrom <= (to ?? '9999-12-31') && from <= (r.effectiveTo ?? '9999-12-31'));
  const save = (s: AccidentSave, self: number): AccidentRate => {
    const err = validateAccident(s);
    if (err) throw new Error(err);
    const b = body(s);
    if (overlap(b.siteCode, b.effectiveFrom, b.effectiveTo, self)) throw new Error('같은 사업장에 기간이 겹치는 요율이 있어요');
    return { rateId: self, siteName: sites.find((x) => x.siteCode === b.siteCode)?.siteName ?? b.siteCode, ...b,
      industryCode: b.industryCode, effectiveTo: b.effectiveTo, memo: b.memo };
  };
  let notices: (NoticeRow & { month: string })[] = [
    { month: '2026-12', noticeId: 1, empId: 1, empNo: '2015001', empName: '김예시', insurance: 'NATIONAL_PENSION', employeeAmount: 120_000, employerAmount: 120_000 },
    { month: '2026-12', noticeId: 2, empId: 1, empNo: '2015001', empName: '김예시', insurance: 'HEALTH', employeeAmount: 90_000, employerAmount: 90_000 },
    { month: '2026-12', noticeId: 3, empId: 2, empNo: '2015002', empName: '이예시', insurance: 'HEALTH', employeeAmount: 80_000, employerAmount: 80_000 },
  ];
  const noImport = (name: string): ImportApi => ({
    template: async () => ({ blob: new Blob(['\uFEFF'], { type: 'text/csv' }), filename: name }),
    preview: async () => ({ totalRows: 0, errorRows: 0, confirmable: false, fileErrors: ['데모에서는 가져오기를 쓸 수 없어요'], shownColumns: [], rows: [] }),
    confirm: async () => { throw new Error('데모에서는 가져오기를 쓸 수 없어요'); },
    batches: async () => [],
    undo: async () => { throw new Error('되돌리지 않아요'); },
  });
  let remits: (RemitSave & { month: string })[] = [];
  const ledgerOf = (month: string): Ledger => {
    const base: Record<string, [number, number]> = { NATIONAL_PENSION: [120_000, 120_000], HEALTH: [170_000, 170_000] };
    const rows: LedgerRow[] = (Object.keys(base) as InsuranceKind[]).map((k) => {
      const [employee, employer] = base[k];
      const r = remits.find((x) => x.month === month && x.insurance === k);
      const total = employee + employer;
      const diff = r && r.noticeTotal != null ? total - r.noticeTotal : null;
      return { insurance: k, employee, employer, total, noticeTotal: r?.noticeTotal ?? null, uploadedNotice: null, diff, carriedBefore: 0, balance: diff ?? 0, memo: r?.memo ?? null };
    });
    return {
      month, rows,
      runs: [{ runId: 1, runName: `${month} 정기급여(예시)`, stage: 'CONFIRMED', included: true }],
      costCenters: [
        { code: 'CC100', name: '경영지원(예시)', insurance: 'HEALTH', empCount: 1, employee: 90_000, employer: 90_000 },
        { code: null, name: '미지정', insurance: 'HEALTH', empCount: 1, employee: 80_000, employer: 80_000 },
      ],
    };
  };
  const reviews = new Map<string, LedgerReview>();
  return {
    details: async (month, kind) => {
      const row = ledgerOf(month).rows.find((r) => r.insurance === kind);
      if (!row) return [];
      const review = reviews.get(month + kind);
      return [{ member: { empId: 1, empNo: 'TEST-01', empName: '예시사원', siteCode: 'S01', siteName: '예시 본사' },
        noticeEmployee: null, noticeEmployer: null, employee: row.employee, employer: row.employer, included: 0,
        employeeDiff: row.employee, employerDiff: row.employer, settlement: 0, leave: null, direct: false,
        missingNotice: true, missingPay: false, changed: false, directRuns: 0,
        status: review?.status ?? 'OPEN', memo: review?.memo ?? null }];
    },
    review: async (month, kind, review) => { reviews.set(month + kind, review); },
    exportDetails: async () => { throw new Error('내려받기는 서버 연결이 필요해요'); },
    ledger: async (month) => ledgerOf(month),
    saveRemits: async (month, rows) => {
      for (const r of rows) {
        if (r.noticeTotal != null && (!Number.isInteger(r.noticeTotal) || r.noticeTotal < 0)) throw new Error('고지 총액은 0 이상 원 단위로 넣어 주세요');
        remits = [...remits.filter((x) => !(x.month === month && x.insurance === r.insurance)), ...(r.noticeTotal == null ? [] : [{ ...r, month }])];
      }
      return ledgerOf(month);
    },
    notices: async (month) => {
      const rows = notices.filter((n) => n.month === month).map((n) => ({ noticeId: n.noticeId, empId: n.empId, empNo: n.empNo, empName: n.empName, insurance: n.insurance, employeeAmount: n.employeeAmount, employerAmount: n.employerAmount }));
      const totals = new Map<InsuranceKind, NoticeTotal>();
      for (const r of rows) {
        const t = totals.get(r.insurance) ?? { insurance: r.insurance, count: 0, employeeAmount: 0, employerAmount: 0 };
        totals.set(r.insurance, { ...t, count: t.count + 1, employeeAmount: t.employeeAmount + r.employeeAmount, employerAmount: t.employerAmount + r.employerAmount });
      }
      return { month, mode: 0, totals: [...totals.values()], rows };
    },
    deleteNoticeMonth: async (month) => { const before = notices.length; notices = notices.filter((n) => n.month !== month); return { deleted: before - notices.length }; },
    baseImports: noImport('insurance-base-import-template.csv'),
    adjustments: async () => [],
    adjustmentImports: noImport('insurance-adjustment.csv'),
    noticeImports: noImport('insurance-notice-import-template.csv'),
    rates: async (date) => {
      const legal: InsuranceRate[] = [
        rateRow('NATIONAL_PENSION', 'NATIONAL_PENSION_EMPLOYEE_RATE', '국민연금 근로자 요율', 4.75, 'PERCENT'),
        rateRow('NATIONAL_PENSION', 'NATIONAL_PENSION_BASE_MAX', '국민연금 기준소득월액 상한', 6_370_000, 'WON'),
        rateRow('HEALTH', 'HEALTH_EMPLOYEE_RATE', '건강보험 근로자 요율', 3.595, 'PERCENT'),
        rateRow('LONG_TERM_CARE', 'LONG_TERM_CARE_INCOME_RATE', '장기요양보험 소득 대비 요율', 0.9448, 'PERCENT'),
        rateRow('EMPLOYMENT', 'EMPLOYMENT_UNEMPLOYMENT_EMPLOYEE_RATE', '고용보험 실업급여 근로자 요율', 0.9, 'PERCENT'),
        rateRow('EMPLOYMENT', 'EMPLOYMENT_PREMIUM_TRUNC_UNIT', '고용보험료 끝수 버림 단위', null, 'WON'),
      ];
      const rates = legal.map((r) => {
        const o = r.value == null ? overrides.find((x) => x.itemCode === r.itemCode && x.effectiveFrom <= date && (x.effectiveTo == null || x.effectiveTo >= date)) : undefined;
        return o ? { ...r, value: o.value, effectiveFrom: o.effectiveFrom, effectiveUntil: o.effectiveTo, legalBasis: `회사 임시 기준값: ${o.memo}`, source: 'COMPANY' as const }
          : { ...r, source: 'LEGAL' as const };
      });
      return { date, stabilityTier: null, rates, overrides: structuredClone(overrides) };
    },
    addOverride: async (s) => {
      const err = validateOverride(s);
      if (err) throw new Error(err);
      const b = overrideBody(s);
      if (overrides.some((x) => x.itemCode === b.itemCode && x.effectiveFrom <= (b.effectiveTo ?? '9999-12-31') && b.effectiveFrom <= (x.effectiveTo ?? '9999-12-31'))) {
        throw new Error('같은 항목에 기간이 겹치는 회사 임시 기준값이 있어요');
      }
      const r: RateOverride = { overrideId: seq++, ...b, value: Number(b.value), createdBy: 'demo' };
      overrides = [r, ...overrides];
      return structuredClone(r);
    },
    deleteOverride: async (id) => { overrides = overrides.filter((x) => x.overrideId !== id); },
    accidentRates: async () => ({ sites: structuredClone(sites), rates: structuredClone(rates) }),
    createAccident: async (s) => { const r = save(s, seq++); rates = [r, ...rates]; return structuredClone(r); },
    updateAccident: async (id, s) => {
      if (!rates.some((r) => r.rateId === id)) throw new Error('산재보험료율을 찾을 수 없어요');
      const r = save(s, id); rates = rates.map((x) => (x.rateId === id ? r : x)); return structuredClone(r);
    },
    deleteAccident: async (id) => { rates = rates.filter((r) => r.rateId !== id); },
  };
}

export const socialInsuranceApi: SocialInsuranceApi = import.meta.env.VITE_API === 'mock'
  ? createMockSocialInsuranceApi() : httpSocialInsuranceApi;
