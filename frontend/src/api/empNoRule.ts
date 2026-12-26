/**
 * 법인별 사번 규칙 API(V143). 백엔드: EmpNoRuleController `/api/enter-settings/emp-no-rule`(EMP_WRITE, 회사 설정 화면).
 * 형식 토큰: {YYYY} 입사연도 · {YY} 입사연도 뒤 2자리 · {SITE} 사업장코드 · {SEQ} 순번(자릿수만큼 0 채움).
 * 그 밖의 글자는 영문·숫자·. _ - 만 쓸 수 있고, 만들어지는 사번은 영문·숫자로 시작하는 2~20자다.
 * 규칙을 바꾸면 그 뒤 등록하는 사원부터 적용되고 이미 있는 사번은 그대로다.
 */
import { call } from './http';
import { ApiError } from './types';

export interface EmpNoRuleView {
  pattern: string; seqDigits: number; custom: boolean; sample: string; defaultPattern: string; defaultSeqDigits: number;
}
export interface EmpNoRuleApi {
  get(): Promise<EmpNoRuleView>;
  /** pattern 이 비면 기본 형식으로 되돌린다. */
  save(pattern: string, seqDigits: number): Promise<EmpNoRuleView>;
}

const BASE = '/enter-settings/emp-no-rule';
export const httpEmpNoRuleApi: EmpNoRuleApi = {
  get: () => call('GET', BASE),
  save: (pattern, seqDigits) => call('PUT', BASE, { pattern, seqDigits }),
};

const TOKEN = /\{(YYYY|YY|SITE|SEQ)\}|[A-Za-z0-9._-]/y;

/** 백엔드 EmpNoRule.problems 와 같은 검사(화면에서 미리 알려 주는 용도, 최종 판단은 서버). */
export function empNoRuleProblems(pattern: string, seqDigits: number): string[] {
  const p = pattern.trim();
  if (!p) return ['형식을 넣어 주세요'];
  const out: string[] = [];
  if (!Number.isInteger(seqDigits) || seqDigits < 1 || seqDigits > 6) out.push('순번 자릿수는 1~6자리예요');
  let pos = 0; let seq = 0; let len = 0;
  while (pos < p.length) {
    TOKEN.lastIndex = pos;
    const m = TOKEN.exec(p);
    if (!m) { out.push(`쓸 수 없는 글자가 있어요: '${p[pos]}' (영문·숫자·. _ - 와 {YYYY}·{YY}·{SITE}·{SEQ}만)`); return out; }
    if (m[1] === 'YYYY') len += 4;
    else if (m[1] === 'YY') len += 2;
    else if (m[1] === 'SITE') len += 3;
    else if (m[1] === 'SEQ') { seq += 1; len += Math.max(seqDigits, 1); } else {
      if (pos === 0 && !/[A-Za-z0-9]/.test(m[0])) out.push('사번은 영문이나 숫자로 시작해야 해요');
      len += 1;
    }
    pos = TOKEN.lastIndex;
  }
  if (seq !== 1) out.push('{SEQ}(순번)를 한 번 넣어 주세요');
  if (len > 20) out.push(`만들어지는 사번이 20자를 넘어요(${len}자)`);
  if (len < 2) out.push('사번은 2자 이상이어야 해요');
  return out;
}

/** 예시 사번(사업장 S01, year, 순번 1). */
export function empNoSample(pattern: string, seqDigits: number, year: number): string {
  return pattern.trim().replaceAll('{YYYY}', String(year).padStart(4, '0')).replaceAll('{YY}', String(year % 100).padStart(2, '0'))
    .replaceAll('{SITE}', 'S01').replaceAll('{SEQ}', '1'.padStart(seqDigits, '0'));
}

export const DEFAULT_EMP_NO_PATTERN = '{SITE}-{YYYY}-{SEQ}';

export function createMockEmpNoRuleApi(initial?: { pattern: string; seqDigits: number }, year = 2026): EmpNoRuleApi {
  let rule = initial ?? null;
  const view = (): EmpNoRuleView => {
    const r = rule ?? { pattern: DEFAULT_EMP_NO_PATTERN, seqDigits: 3 };
    return { ...r, custom: rule !== null, sample: empNoSample(r.pattern, r.seqDigits, year), defaultPattern: DEFAULT_EMP_NO_PATTERN, defaultSeqDigits: 3 };
  };
  return {
    async get() { return view(); },
    async save(pattern, seqDigits) {
      if (!pattern.trim()) { rule = null; return view(); }
      const problems = empNoRuleProblems(pattern, seqDigits);
      if (problems.length) throw new ApiError(400, problems.join(' · '));
      rule = { pattern: pattern.trim(), seqDigits };
      return view();
    },
  };
}

export const empNoRuleApi: EmpNoRuleApi = import.meta.env.VITE_API === 'mock' ? createMockEmpNoRuleApi() : httpEmpNoRuleApi;
