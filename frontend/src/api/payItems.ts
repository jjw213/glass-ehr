/**
 * 급여항목(지급·공제) 마스터 API (#297). 백엔드: PayItemController(`/api/pay-items`, PAYROLL_CLOSE).
 * 법인은 세션의 현재 법인(요청에 넣지 않는다). 비과세 종류·한도는 서버의 법령 데이터(payroll_nontax_kind·legal_rate)에서 읽고
 * 화면은 값을 들고 있지 않는다. 과세 구분 기본값은 과세 — 비과세는 관리자가 종류를 고른 경우만.
 */
import type { TargetRule } from './targetRules';
import { call } from './http';
import { ApiError } from './types';

export type ItemKind = 'PAY' | 'DEDUCT';
export type TaxType = 'TAXABLE' | 'NONTAX' | 'REDUCED';

/** 한 버전. effectiveTo 는 적용 마지막 날(포함), null 이면 계속. 날짜는 YYYY-MM-DD. */
export interface PayItem {
  payItemId: number; itemCode: string; itemName: string; itemKind: ItemKind; taxType: TaxType; nontaxKind: string | null;
  insurance: boolean; ordinaryWage: boolean; averageWage: boolean; use: boolean; effectiveFrom: string; effectiveTo: string | null;
  /** 지급 항목 계산 방식(#417, 서버 PayCalcEngine.CalcMethod). 공제는 INPUT 만. */
  carryPriority?: number; carryCount?: number;
  calcMethod: CalcMethod; formula: string | null; premiumKind: PremiumKind | null; prorate: boolean; payDuringLeave: boolean;
}

export type CalcMethod = 'WAGE' | 'FIXED' | 'INPUT' | 'FORMULA' | 'PREMIUM';
/** 가산수당이 읽는 원장 수량 항목(서버 PayrollInputItem). ANNUAL_LEAVE_UNUSED_DAY 는 일수 × 1일 임금(#426, 가산 없음). */
export type PremiumKind = 'OVERTIME_MIN' | 'NIGHT_MIN' | 'HOLIDAY_MIN' | 'HOLIDAY_EXCESS_MIN' | 'COMP_LEAVE_EXPIRED_MIN' | 'ANNUAL_LEAVE_UNUSED_DAY';
export const CALC_METHOD_LABEL: Record<CalcMethod, string> = {
  WAGE: '임금(연봉·월급)', FIXED: '고정 수당', INPUT: '원장 금액', FORMULA: '계산식', PREMIUM: '가산수당',
};
export const PREMIUM_LABEL: Record<PremiumKind, string> = {
  OVERTIME_MIN: '연장근로', NIGHT_MIN: '야간근로', HOLIDAY_MIN: '휴일근로(8시간 이내)', HOLIDAY_EXCESS_MIN: '휴일근로(8시간 초과)',
  COMP_LEAVE_EXPIRED_MIN: '보상휴가 기한 경과 미사용', ANNUAL_LEAVE_UNUSED_DAY: '연차 미사용 수당',
};

/** itemCode 는 새로 만들 때만 쓴다(수정에서는 서버가 보지 않는다). */
export type PayItemSave = Omit<PayItem, 'payItemId'>;

/** 비과세 종류와 기준일 한도. limitMissing = 한도 legal_rate 값이 아직 없음(화면은 "한도 미등록"). */
export interface NontaxKind {
  kindCode: string; kindName: string; legalBasis: string; limitPeriod: 'MONTH' | 'YEAR' | null;
  limitItemCode: string | null; limitWon: number | null; limitMissing: boolean;
}

export const KIND_LABEL: Record<ItemKind, string> = { PAY: '지급', DEDUCT: '공제' };
export const TAX_LABEL: Record<TaxType, string> = { TAXABLE: '과세', NONTAX: '비과세', REDUCED: '감면' };

export function limitText(k: NontaxKind) {
  if (k.limitItemCode == null) return '한도 없음';
  if (k.limitMissing || k.limitWon == null) return '한도 미등록';
  return `${k.limitPeriod === 'YEAR' ? '연' : '월'} ${k.limitWon.toLocaleString('ko-KR')}원`;
}

const CODE = /^[A-Z][A-Z0-9_]*$/;

/** 저장 전 검사(서버 PayItemService 와 같은 기준). 통과하면 null, 아니면 문구. */
export function validatePayItem(f: PayItemSave, isNew: boolean): string | null {
  if (isNew && (!CODE.test(f.itemCode) || f.itemCode.length > 50)) return '항목 코드는 영문 대문자로 시작하고 대문자·숫자·_ 로 50자까지 적어 주세요';
  const name = f.itemName.trim();
  if (!name || name.length > 100) return '항목 이름은 1~100자로 적어 주세요';
  if (f.taxType === 'NONTAX' && !f.nontaxKind) return '비과세는 비과세 종류를 골라야 해요';
  if (f.itemKind === 'DEDUCT' && (f.taxType !== 'TAXABLE' || f.insurance || f.ordinaryWage || f.averageWage)) {
    return '공제 항목에는 과세 구분·4대보험·통상임금·평균임금을 정하지 않아요';
  }
  if (f.itemKind === 'DEDUCT' && f.calcMethod !== 'INPUT' && f.calcMethod !== 'FORMULA') return '공제 항목의 계산 방식은 원장 금액·계산식 중 하나예요';
  if (f.calcMethod === 'FORMULA' && (!f.formula?.trim() || f.formula.trim().length > 1000)) return '계산식을 1~1000자로 적어 주세요';
  if (f.calcMethod === 'PREMIUM' && !f.premiumKind) return '가산수당은 원장의 연장·야간·휴일·휴일 초과·보상휴가 소멸 분 중 하나를 골라 주세요';
  if (f.calcMethod === 'PREMIUM' && f.ordinaryWage) return '가산수당은 통상임금으로 계산하므로 통상임금 포함으로 둘 수 없어요';
  if (f.prorate && (f.calcMethod === 'INPUT' || f.calcMethod === 'PREMIUM')) return '원장 금액·가산수당 항목은 일할하지 않아요(그 달 값 그대로)';
  if (!f.effectiveFrom) return '적용 시작일을 넣어 주세요';
  if (f.effectiveTo && f.effectiveTo < f.effectiveFrom) return '적용 종료일은 시작일과 같거나 뒤여야 해요';
  return null;
}

/** 원장 귀속월(YYYY-MM) 말일에 적용되는 사용 중인 지급·공제 항목(코드별 하나). */
export function itemsForMonth(items: PayItem[], month: string): PayItem[] {
  const [y, m] = month.split('-').map(Number);
  const last = `${month}-${String(new Date(y, m, 0).getDate()).padStart(2, '0')}`;
  return items.filter((i) => i.use && i.effectiveFrom <= last && (i.effectiveTo == null || i.effectiveTo >= last));
}

export interface ItemRule {
  kind: 'INCLUDE' | 'EXCLUDE' | 'OMIT' | 'AMOUNT';
  target: TargetRule | null; empId: number | null; amount: number | null;
  start: string; end: string; reason: string;
}
export interface RuleEntry {
  id: number; itemId: number; rule: ItemRule; employee: string | null;
  createdBy: string; createdAt: string; revokedBy: string | null; revokedAt: string | null;
}
export interface PayItemApi {
  history(id: number): Promise<RuleEntry[]>;
  addRule(id: number, rule: ItemRule): Promise<void>;
  revokeRule(id: number, ruleId: number): Promise<void>;
  list(): Promise<PayItem[]>;
  nontaxKinds(asOf: string): Promise<NontaxKind[]>;
  create(req: PayItemSave): Promise<PayItem>;
  update(id: number, req: PayItemSave): Promise<PayItem>;
  remove(id: number): Promise<void>;
}

export const httpPayItemApi: PayItemApi = {
  history: (id) => call('GET', `/pay-items/${id}/rules`),
  addRule: (id, rule) => call('POST', `/pay-items/${id}/rules`, rule),
  revokeRule: (id, ruleId) => call('DELETE', `/pay-items/${id}/rules/${ruleId}`),
  list: () => call('GET', '/pay-items'),
  nontaxKinds: (asOf) => call('GET', `/pay-items/nontax-kinds?asOf=${asOf}`),
  create: (req) => call('POST', '/pay-items', req),
  update: (id, req) => call('PUT', `/pay-items/${id}`, req),
  remove: (id) => call('DELETE', `/pay-items/${id}`),
};

const overlaps = (a: Pick<PayItem, 'effectiveFrom' | 'effectiveTo'>, b: Pick<PayItem, 'effectiveFrom' | 'effectiveTo'>) =>
  !(a.effectiveTo != null && a.effectiveTo < b.effectiveFrom) && !(b.effectiveTo != null && b.effectiveTo < a.effectiveFrom);

/**
 * 데모·테스트용. 가짜 항목(2099년)으로 시작한다. 비과세 종류는 데모용 가짜 종류 하나(한도 미등록) — 실제 종류·한도는
 * 법령 데이터 시드가 서버에 넣는다.
 */
export function createMockPayItemApi(): PayItemApi {
  let seq = 3;
  const history: RuleEntry[] = [];
  const items: PayItem[] = [
    { payItemId: 1, itemCode: 'BASE_PAY', itemName: '기본급', itemKind: 'PAY', taxType: 'TAXABLE', nontaxKind: null, insurance: true,
      ordinaryWage: true, averageWage: true, use: true, effectiveFrom: '2099-01-01', effectiveTo: null,
      calcMethod: 'WAGE', formula: null, premiumKind: null, prorate: true, payDuringLeave: false },
    { payItemId: 2, itemCode: 'UNION_FEE', itemName: '노조회비', itemKind: 'DEDUCT', taxType: 'TAXABLE', nontaxKind: null, insurance: false,
      ordinaryWage: false, averageWage: false, use: true, effectiveFrom: '2099-01-01', effectiveTo: null,
      calcMethod: 'INPUT', formula: null, premiumKind: null, prorate: false, payDuringLeave: false },
  ];
  const kinds: NontaxKind[] = [
    { kindCode: 'DEMO_NONTAX', kindName: '데모 비과세 종류', legalBasis: '데모(법령 데이터 시드 전)', limitPeriod: 'MONTH',
      limitItemCode: 'DEMO_NONTAX_LIMIT', limitWon: null, limitMissing: true },
  ];
  const check = (r: PayItemSave, id: number) => {
    for (const o of items.filter((x) => x.itemCode === r.itemCode && x.payItemId !== id)) {
      if (o.itemKind !== r.itemKind) throw new ApiError(400, '같은 코드의 다른 기간과 지급/공제 구분이 달라요');
      if (overlaps(o, r)) throw new ApiError(409, `같은 코드의 적용 기간(${o.effectiveFrom}~${o.effectiveTo ?? ''})과 겹쳐요`);
    }
  };
  return {
    async history(id) { return structuredClone(history.filter((r) => r.itemId === id)); },
    async addRule(itemId, rule) {
      history.push({ itemId, id: history.length + 1, rule, employee: rule.empId ? '데모 사원' : null,
        createdBy: 'DEMO', createdAt: '2099-01-01', revokedAt: null, revokedBy: null });
    },
    async revokeRule(id, ruleId) {
      const r = history.find((x) => x.itemId === id && x.id === ruleId);
      if (r) { r.revokedAt = '2099-01-01'; r.revokedBy = 'DEMO'; }
    },
    async list() { return structuredClone([...items].sort((a, b) => a.itemCode.localeCompare(b.itemCode) || a.effectiveFrom.localeCompare(b.effectiveFrom))); },
    async nontaxKinds() { return structuredClone(kinds); },
    async create(req) {
      check(req, 0);
      const r = { ...req, payItemId: seq++ };
      items.push(r);
      return structuredClone(r);
    },
    async update(id, req) {
      const cur = items.find((x) => x.payItemId === id);
      if (!cur) throw new ApiError(404, '급여항목을 찾을 수 없어요');
      const next = { ...req, itemCode: cur.itemCode, payItemId: id };
      check(next, id);
      Object.assign(cur, next);
      return structuredClone(cur);
    },
    async remove(id) {
      const i = items.findIndex((x) => x.payItemId === id);
      if (i < 0) throw new ApiError(404, '급여항목을 찾을 수 없어요');
      items.splice(i, 1);
    },
  };
}

export const payItemApi: PayItemApi = import.meta.env.VITE_API === 'mock' ? createMockPayItemApi() : httpPayItemApi;
