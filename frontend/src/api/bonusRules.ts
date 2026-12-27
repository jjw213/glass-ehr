/**
 * 상여 지급 규칙 API(2026-12-27). 백엔드: BonusRuleController(`/api/pay-bonus-rules`, PAYROLL_CLOSE + 화면 payItems).
 * 정기 차수 계산이 지급월에 그 달 원장 입력이 없는 원장 금액 항목에 월 임금 × 지급률을 넣는다(원 미만 절사, 일할 없음).
 * 원장 입력(수기·업로드)이 있으면 입력이 먼저다. 지급률은 회사가 정하는 값(법정 수치 아님).
 */
import { call } from './http';
import { ApiError } from './types';

export interface BonusRule {
  ruleId: number; itemCode: string; ruleName: string; ratePct: number; payMonths: number[];
  effectiveFrom: string; effectiveTo: string | null; use: boolean; memo: string | null;
}
export type BonusRuleSave = Omit<BonusRule, 'ruleId'>;

export interface BonusRuleApi {
  list(): Promise<BonusRule[]>;
  create(req: BonusRuleSave): Promise<BonusRule>;
  update(id: number, req: BonusRuleSave): Promise<BonusRule>;
  remove(id: number): Promise<void>;
}

export const httpBonusRuleApi: BonusRuleApi = {
  list: () => call('GET', '/pay-bonus-rules'),
  create: (req) => call('POST', '/pay-bonus-rules', req),
  update: (id, req) => call('PUT', `/pay-bonus-rules/${id}`, req),
  remove: (id) => call('DELETE', `/pay-bonus-rules/${id}`),
};

export const monthsText = (months: number[]) => [...months].sort((a, b) => a - b).map((m) => `${m}월`).join(', ');

/** 저장 전 검사(서버 BonusRuleService 와 같은 기준, 항목 방식은 서버가 본다). 통과하면 null, 아니면 문구. */
export function validateBonusRule(f: BonusRuleSave): string | null {
  if (!f.itemCode) return '급여항목을 골라 주세요';
  const name = f.ruleName.trim();
  if (!name || name.length > 100) return '규칙 이름은 1~100자로 써 주세요';
  if (!Number.isFinite(f.ratePct) || f.ratePct <= 0 || f.ratePct > 10000 || !/^\d+(\.\d{1,4})?$/.test(String(f.ratePct))) {
    return '지급률은 0보다 크고 10000% 이하, 소수 넷째 자리까지 써 주세요';
  }
  if (f.payMonths.length === 0) return '지급월을 하나 이상 골라 주세요';
  if (!f.effectiveFrom) return '적용 시작일을 넣어 주세요';
  if (f.effectiveTo && f.effectiveTo < f.effectiveFrom) return '적용 종료일은 시작일보다 앞일 수 없어요';
  if ((f.memo ?? '').trim().length > 200) return '메모는 200자까지 쓸 수 있어요';
  return null;
}

const overlaps = (a: BonusRuleSave, b: BonusRuleSave) =>
  !(a.effectiveTo != null && a.effectiveTo < b.effectiveFrom) && !(b.effectiveTo != null && b.effectiveTo < a.effectiveFrom);

/** 데모·테스트용(빈 목록에서 시작). */
export function createMockBonusRuleApi(): BonusRuleApi {
  let seq = 1;
  const rules: BonusRule[] = [];
  const check = (r: BonusRuleSave, id: number) => {
    if (!r.use) return;
    const o = rules.find((x) => x.ruleId !== id && x.use && x.itemCode === r.itemCode && overlaps(x, r)
      && x.payMonths.some((m) => r.payMonths.includes(m)));
    if (o) throw new ApiError(409, `같은 항목에 기간·지급월이 겹치는 상여 규칙이 있어요: ${o.ruleName}`);
  };
  const clean = (r: BonusRuleSave): BonusRuleSave => ({
    ...r, ruleName: r.ruleName.trim(), payMonths: [...new Set(r.payMonths)].sort((a, b) => a - b), memo: r.memo?.trim() || null,
  });
  return {
    async list() { return structuredClone(rules); },
    async create(req) {
      const r = clean(req);
      check(r, 0);
      const row = { ...r, ruleId: seq++ };
      rules.push(row);
      return structuredClone(row);
    },
    async update(id, req) {
      const cur = rules.find((x) => x.ruleId === id);
      if (!cur) throw new ApiError(404, '상여 규칙을 찾을 수 없어요');
      const r = clean(req);
      check(r, id);
      Object.assign(cur, r);
      return structuredClone(cur);
    },
    async remove(id) {
      const i = rules.findIndex((x) => x.ruleId === id);
      if (i < 0) throw new ApiError(404, '상여 규칙을 찾을 수 없어요');
      rules.splice(i, 1);
    },
  };
}

export const bonusRuleApi: BonusRuleApi = import.meta.env.VITE_API === 'mock' ? createMockBonusRuleApi() : httpBonusRuleApi;
