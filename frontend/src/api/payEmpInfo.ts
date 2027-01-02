/**
 * 급여관리 > 사원 급여 정보 API (#415). 백엔드: PayEmpInfoController(`/api/pay-emp-info`, PAYROLL_CLOSE + 화면 payEmpInfo).
 * 법인은 세션의 현재 법인(요청에 넣지 않는다). 목록에는 금액이 없고 계좌는 가린 값만 온다. 상세를 열 때마다 서버가 조회 기록을 남기고,
 * 계좌번호 원문은 사유를 보낸 원문 보기로만 받는다(조회 기록 PAY_ACCOUNT). 법정 수치(보험 기준 금액 상하한, 원천징수 비율 선택지)는
 * 화면이 들고 있지 않다 — 형식만 검사하고 서버가 다시 검사한다.
 */
import { call } from './http';
import { ApiError } from './types';
import { codeApi } from './codes';
import { importApiAt, type ImportApi } from './employeeImport';

export type WageType = 'ANNUAL' | 'MONTHLY' | 'DAILY' | 'HOURLY';
export type InsuranceKind = 'NATIONAL_PENSION' | 'HEALTH' | 'LONG_TERM_CARE' | 'EMPLOYMENT' | 'INDUSTRIAL_ACCIDENT';
export type InsuranceStatus = 'ACQUIRED' | 'LOST' | 'EXEMPT';
export type Missing = 'WAGE' | 'ACCOUNT' | 'TAX_FAMILY' | 'INSURANCE';
export type Kind = 'wages' | 'fixed-items' | 'tax-families' | 'insurances' | 'accounts' | 'foreign-flats';

export const WAGE_LABEL: Record<WageType, string> = { ANNUAL: '연봉', MONTHLY: '월급', DAILY: '일급', HOURLY: '시급' };
export const INSURANCE_LABEL: Record<InsuranceKind, string> = {
  NATIONAL_PENSION: '국민연금', HEALTH: '건강보험', LONG_TERM_CARE: '장기요양보험', EMPLOYMENT: '고용보험', INDUSTRIAL_ACCIDENT: '산재보험',
};
export const STATUS_LABEL: Record<InsuranceStatus, string> = { ACQUIRED: '취득', LOST: '상실', EXEMPT: '적용 제외' };
export const MISSING_LABEL: Record<Missing, string> = { WAGE: '임금', ACCOUNT: '계좌', TAX_FAMILY: '가족 수', INSURANCE: '보험' };

/** 적용 기간. effectiveTo 는 마지막 날(포함), null 이면 계속. 날짜는 YYYY-MM-DD. */
interface Period { effectiveFrom: string; effectiveTo: string | null }
/**
 * followTable(#513)이면 급여 계산이 그 달 유효한 급여표 버전의 jobGradeCode·step 금액을 쓰고 amount 는 저장 당시 급여표 금액(참고)이다.
 * 아니면(기본) 개인 임금 이력 amount 가 우선이다.
 */
export interface Wage extends Period {
  id: number; empId: number; wageType: WageType; amount: number; reason: string | null; sourceRef: string | null;
  followTable?: boolean; jobGradeCode?: string | null; step?: number | null;
}
export interface FixedItem extends Period { id: number; empId: number; itemCode: string; amount: number }
export interface TaxFamily extends Period { id: number; empId: number; familyCount: number; childCount: number; withholdingRatio: number | null }
export interface Insurance extends Period {
  id: number; empId: number; insurance: InsuranceKind; status: InsuranceStatus; baseAmount: number | null; eventDate: string; reason: string | null;
}
export interface Account extends Period { id: number; empId: number; bankCode: string; accountNoMasked: string; holderName: string }
/**
 * 외국인근로자 단일세율 신청(#570, 조세특례제한법 제18조의2제2항). 정기 급여만 받는다(상여·기타는 국세청 해석 확인 전 보류).
 * 적용 요건(개시 시한·적용 기간)과 세율은 서버가 legal_rate 로 확인한다.
 */
export interface ForeignFlat extends Period { id: number; empId: number; payKind: 'REGULAR'; firstWorkDate: string; reentryWorkDate: string | null; appliedOn: string; withdrawnOn?: string | null }
/** 근로계약 임금(참고만, 자동 반영하지 않음). */
export interface ContractWage { contractId: number; startDate: string; endDate: string | null; wageAmount: number | null; wageUnit: string | null }

export interface Summary {
  empId: number; empNo: string; empName: string; wageType: WageType | null; bankCode: string | null; accountNoMasked: string | null;
  familyCount: number | null; insuranceCount: number; fixedItemCount: number; missing: Missing[];
}
export interface Detail {
  empId: number; empNo: string; empName: string; asOf: string; wages: Wage[]; fixedItems: FixedItem[]; taxFamilies: TaxFamily[];
  insurances: Insurance[]; accounts: Account[]; contractWages: ContractWage[]; missing: Missing[]; foreignFlats: ForeignFlat[];
}

export type WageSave = Omit<Wage, 'id' | 'empId'>;
export type FixedItemSave = Omit<FixedItem, 'id' | 'empId'>;
export type TaxFamilySave = Omit<TaxFamily, 'id' | 'empId'>;
export type InsuranceSave = Omit<Insurance, 'id' | 'empId'>;
export interface AccountSave extends Period { bankCode: string; accountNo: string; holderName: string }
export type ForeignFlatSave = Omit<ForeignFlat, 'id' | 'empId'>;
export interface SaveMap {
  wages: WageSave; 'fixed-items': FixedItemSave; 'tax-families': TaxFamilySave; insurances: InsuranceSave; accounts: AccountSave;
  'foreign-flats': ForeignFlatSave;
}

export interface Bank { code: string; name: string }

export interface PayEmpInfoApi {
  list(asOf: string, missingOnly: boolean): Promise<Summary[]>;
  detail(empId: number, asOf: string): Promise<Detail>;
  create<K extends Kind>(empId: number, kind: K, req: SaveMap[K]): Promise<unknown>;
  /** 기존 이력 수정(종료일로 기간을 끝낼 때). 계좌는 accountNo 를 비우면 번호를 그대로 둔다. */
  update<K extends Kind>(kind: K, id: number, req: SaveMap[K]): Promise<unknown>;
  remove(kind: Kind, id: number): Promise<void>;
  /** 계좌번호 원문. 사유 2~200자. */
  reveal(accountId: number, reason: string): Promise<{ accountId: number; accountNo: string }>;
  banks(): Promise<Bank[]>;
  imports: ImportApi;
}

export const REASON_MIN = 2;
export const REASON_MAX = 200;
const AMOUNT_MAX = 999_999_999_999_999;

const amountOk = (v: number | null | undefined) => v != null && Number.isInteger(v) && v >= 0 && v <= AMOUNT_MAX;
const periodErr = (p: Period) => (!p.effectiveFrom ? '적용 시작일을 넣어 주세요'
  : p.effectiveTo && p.effectiveTo < p.effectiveFrom ? '적용 종료일은 시작일과 같거나 뒤여야 해요' : null);

/** 저장 전 형식 검사(서버 PayEmpInfoService·PayEmpAccountService 와 같은 기준). 통과하면 null. */
export function validateSave<K extends Kind>(kind: K, r: SaveMap[K]): string | null {
  switch (kind) {
    case 'wages': {
      const w = r as WageSave;
      if (w.followTable) {
        // 급여표 따름(#513): 금액은 서버가 적용 시작일의 급여표에서 읽는다
        if (!w.jobGradeCode) return '급여표 따름은 직급을 골라 주세요';
        if (w.step == null || !Number.isInteger(w.step) || w.step < 1 || w.step > 999) return '호봉은 1~999 사이 정수로 넣어 주세요';
      } else if (!amountOk(w.amount)) return '임금 금액은 0 이상 원 단위 정수로 넣어 주세요';
      break;
    }
    case 'fixed-items': {
      const f = r as FixedItemSave;
      if (!/^[A-Z][A-Z0-9_]*$/.test(f.itemCode)) return '고정 수당의 급여항목 코드를 넣어 주세요';
      if (!amountOk(f.amount)) return '고정 수당 금액은 0 이상 원 단위 정수로 넣어 주세요';
      break;
    }
    case 'tax-families': {
      const t = r as TaxFamilySave;
      if (!Number.isInteger(t.familyCount) || t.familyCount < 0) return '공제대상 가족 수는 0 이상 정수로 넣어 주세요';
      if (!Number.isInteger(t.childCount) || t.childCount < 0) return '자녀 수는 0 이상 정수로 넣어 주세요';
      if (t.withholdingRatio != null && (!Number.isInteger(t.withholdingRatio) || t.withholdingRatio <= 0)) return '원천징수 비율은 % 단위 양의 정수로 넣어 주세요';
      break;
    }
    case 'insurances': {
      const i = r as InsuranceSave;
      if (i.baseAmount != null && !amountOk(i.baseAmount)) return '신고 기준 금액은 0 이상 원 단위 정수로 넣어 주세요';
      if (!i.eventDate) return '취득·상실·변경일을 넣어 주세요';
      break;
    }
    case 'accounts': {
      const a = r as AccountSave;
      if (!a.bankCode) return '은행을 골라 주세요';
      const digits = a.accountNo.replace(/[-\s]/g, '');
      if (!/^\d{1,30}$/.test(digits)) return '계좌번호는 숫자와 - 로 30자리까지 넣어 주세요';
      if (!a.holderName.trim()) return '예금주를 적어 주세요';
      break;
    }
    case 'foreign-flats': {
      const x = r as ForeignFlatSave;
      if (!x.firstWorkDate) return '국내 최초 근로일을 넣어 주세요';
      if (!x.appliedOn) return '적용신청서 제출일을 넣어 주세요';
      if (x.withdrawnOn && x.withdrawnOn < x.appliedOn) return '포기신청서 제출일은 적용신청서 제출일보다 빠를 수 없어요';
      if (x.effectiveFrom && x.firstWorkDate > x.effectiveFrom) return '적용 시작일은 국내 최초 근로일과 같거나 뒤여야 해요';
      if (x.reentryWorkDate && x.reentryWorkDate <= x.firstWorkDate) return '재입국 근무일은 국내 최초 근로일 뒤여야 해요';
      if (x.reentryWorkDate && x.effectiveFrom && x.reentryWorkDate > x.effectiveFrom) return '적용 시작일은 재입국 근무일과 같거나 뒤여야 해요';
      break;
    }
  }
  return periodErr(r);
}

export const httpPayEmpInfoApi: PayEmpInfoApi = {
  list: (asOf, missingOnly) => call('GET', `/pay-emp-info?asOf=${asOf}&missingOnly=${missingOnly}`),
  detail: (empId, asOf) => call('GET', `/pay-emp-info/${empId}?asOf=${asOf}`),
  create: (empId, kind, req) => call('POST', `/pay-emp-info/${empId}/${kind}`, req),
  update: (kind, id, req) => call('PUT', `/pay-emp-info/${kind}/${id}`, req),
  remove: (kind, id) => call('DELETE', `/pay-emp-info/${kind}/${id}`),
  reveal: (accountId, reason) => call('POST', `/pay-emp-info/accounts/${accountId}/reveal`, { reason }),
  banks: async () => ((await codeApi.activeCodes(['PAY_BANK'])).PAY_BANK ?? []).map((c) => ({ code: c.code, name: c.name })),
  imports: importApiAt('/pay-emp-info/import', 'pay-emp-info-import-template.csv'),
};

const covers = (p: Period, day: string) => p.effectiveFrom <= day && (p.effectiveTo == null || day <= p.effectiveTo);
const dayBefore = (day: string) => {
  const d = new Date(`${day}T00:00:00Z`);
  d.setUTCDate(d.getUTCDate() - 1);
  return d.toISOString().slice(0, 10);
};

const overlaps = (a: Period, b: Period) =>
  !(a.effectiveTo != null && a.effectiveTo < b.effectiveFrom) && !(b.effectiveTo != null && b.effectiveTo < a.effectiveFrom);

/** 데모·테스트용. 가짜 사원(예시사원)·가짜 금액·가짜 계좌번호, 2099년 날짜만 쓴다. */
export function createMockPayEmpInfoApi(): PayEmpInfoApi {
  let seq = 100;
  const emps = [{ empId: 1, empNo: 'D0001', empName: '예시사원01' }, { empId: 2, empNo: 'D0002', empName: '예시사원02' }];
  const rows: Record<Kind, (Period & { id: number; empId: number } & Record<string, unknown>)[]> = {
    wages: [{ id: 1, empId: 1, wageType: 'ANNUAL', amount: 1, effectiveFrom: '2099-01-01', effectiveTo: null, reason: null, sourceRef: null }],
    'fixed-items': [],
    'tax-families': [{ id: 2, empId: 1, familyCount: 1, childCount: 0, withholdingRatio: null, effectiveFrom: '2099-01-01', effectiveTo: null }],
    insurances: [{ id: 3, empId: 1, insurance: 'HEALTH', status: 'ACQUIRED', baseAmount: null, eventDate: '2099-01-01', effectiveFrom: '2099-01-01', effectiveTo: null, reason: null }],
    accounts: [{ id: 4, empId: 1, bankCode: 'BANK_A', accountNoMasked: '*******0000', holderName: '예시사원01', effectiveFrom: '2099-01-01', effectiveTo: null }],
    'foreign-flats': [],
  };
  const plain = new Map<number, string>([[4, '00000000000']]);
  const of = <T>(kind: Kind, empId: number) => structuredClone(rows[kind].filter((r) => r.empId === empId)) as unknown as T[];
  const missingOf = (empId: number, day: string): Missing[] => {
    const has = (k: Kind) => rows[k].some((r) => r.empId === empId && covers(r, day));
    return ([['WAGE', 'wages'], ['ACCOUNT', 'accounts'], ['TAX_FAMILY', 'tax-families'], ['INSURANCE', 'insurances']] as const)
      .filter(([, k]) => !has(k)).map(([m]) => m);
  };
  const on = (k: Kind, empId: number, day: string) => rows[k].find((r) => r.empId === empId && covers(r, day));
  return {
    async list(asOf, missingOnly) {
      return emps.map((e) => ({
        ...e, wageType: (on('wages', e.empId, asOf)?.wageType as WageType | undefined) ?? null,
        bankCode: (on('accounts', e.empId, asOf)?.bankCode as string | undefined) ?? null,
        accountNoMasked: (on('accounts', e.empId, asOf)?.accountNoMasked as string | undefined) ?? null,
        familyCount: (on('tax-families', e.empId, asOf)?.familyCount as number | undefined) ?? null,
        insuranceCount: rows.insurances.filter((r) => r.empId === e.empId && covers(r, asOf) && r.status === 'ACQUIRED').length,
        fixedItemCount: rows['fixed-items'].filter((r) => r.empId === e.empId && covers(r, asOf)).length,
        missing: missingOf(e.empId, asOf),
      })).filter((s) => !missingOnly || s.missing.length > 0);
    },
    async detail(empId, asOf) {
      const e = emps.find((x) => x.empId === empId);
      if (!e) throw new ApiError(404, '사원을 찾을 수 없어요');
      return { ...e, asOf, wages: of('wages', empId), fixedItems: of('fixed-items', empId), taxFamilies: of('tax-families', empId),
        insurances: of('insurances', empId), accounts: of('accounts', empId), contractWages: [], missing: missingOf(empId, asOf),
        foreignFlats: of('foreign-flats', empId) };
    },
    async create(empId, kind, req) {
      const err = validateSave(kind, req);
      if (err) throw new ApiError(400, err);
      const same = (r: Record<string, unknown>) => (kind === 'fixed-items' ? r.itemCode === (req as FixedItemSave).itemCode
        : kind === 'insurances' ? r.insurance === (req as InsuranceSave).insurance : true);
      // 앞 이력이 새 시작일까지 이어지면 새 시작일 전날로 닫는다(서버와 같은 규칙, 2026-12-30)
      const mine = rows[kind].filter((r) => r.empId === empId && same(r));
      const reaches = (r: Period) => r.effectiveFrom < req.effectiveFrom && (r.effectiveTo == null || r.effectiveTo >= req.effectiveFrom);
      const clash = mine.find((r) => (!reaches(r) || (kind === 'foreign-flats' && r.withdrawnOn)) && overlaps(r, req));
      if (clash) throw new ApiError(409, `다른 적용 기간(${clash.effectiveFrom}~${clash.effectiveTo ?? ''})과 겹쳐요`);
      mine.filter(reaches).forEach((r) => { r.effectiveTo = dayBefore(req.effectiveFrom); });
      const id = seq++;
      if (kind === 'accounts') {
        const { accountNo, ...rest } = req as AccountSave;
        const digits = accountNo.replace(/[-\s]/g, '');
        plain.set(id, digits);
        rows.accounts.push({ ...rest, id, empId, accountNoMasked: '*'.repeat(Math.max(0, digits.length - 4)) + digits.slice(-4) });
      } else {
        rows[kind].push({ ...(req as unknown as Period & Record<string, unknown>), id, empId });
      }
      return { id };
    },
    async update(kind, id, req) {
      const cur = rows[kind].find((r) => r.id === id);
      if (!cur) throw new ApiError(404, '급여 정보를 찾을 수 없어요');
      const keepNo = kind === 'accounts' && !(req as AccountSave).accountNo;
      const err = keepNo ? periodErr(req) : validateSave(kind, req);
      if (err) throw new ApiError(400, err);
      const same = (r: Record<string, unknown>) => (kind === 'fixed-items' ? r.itemCode === (req as FixedItemSave).itemCode
        : kind === 'insurances' ? r.insurance === (req as InsuranceSave).insurance : true);
      const clash = rows[kind].find((r) => r.id !== id && r.empId === cur.empId && same(r) && overlaps(r, req));
      if (clash) throw new ApiError(409, `다른 적용 기간(${clash.effectiveFrom}~${clash.effectiveTo ?? ''})과 겹쳐요`);
      if (kind === 'accounts') {
        const { accountNo, ...rest } = req as AccountSave;
        Object.assign(cur, rest);
        if (!keepNo) {
          const digits = accountNo.replace(/[-\s]/g, '');
          plain.set(id, digits);
          cur.accountNoMasked = '*'.repeat(Math.max(0, digits.length - 4)) + digits.slice(-4);
        }
      } else {
        Object.assign(cur, req);
      }
      return { id };
    },
    async remove(kind, id) {
      const i = rows[kind].findIndex((r) => r.id === id);
      if (i < 0) throw new ApiError(404, '급여 정보를 찾을 수 없어요');
      rows[kind].splice(i, 1);
    },
    async reveal(accountId, reason) {
      const r = reason.trim();
      if (r.length < REASON_MIN || r.length > REASON_MAX) throw new ApiError(400, `원문 보기 사유를 ${REASON_MIN}~${REASON_MAX}자로 적어 주세요`);
      const no = plain.get(accountId);
      if (no == null) throw new ApiError(404, '급여 정보를 찾을 수 없어요');
      return { accountId, accountNo: no };
    },
    async banks() { return [{ code: 'BANK_A', name: '예시은행A' }, { code: 'BANK_B', name: '예시은행B' }]; },
    imports: {
      template: async () => ({ blob: new Blob(['사번,적용시작일\r\n']), filename: 'pay-emp-info-import-template.csv' }),
      preview: async () => ({ totalRows: 0, errorRows: 0, confirmable: false, fileErrors: ['데모에서는 가져오기를 쓸 수 없어요'], shownColumns: [], rows: [] }),
      confirm: async () => { throw new ApiError(400, '데모에서는 가져오기를 쓸 수 없어요'); },
      batches: async () => [],
      undo: async () => { throw new ApiError(409, '사원 급여 정보 가져오기는 되돌리지 않아요'); },
    },
  };
}

export const payEmpInfoApi: PayEmpInfoApi = import.meta.env.VITE_API === 'mock' ? createMockPayEmpInfoApi() : httpPayEmpInfoApi;
