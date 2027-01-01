/**
 * 급여관리 > 사원 급여 정보 > 급여표 API (#513). 백엔드: PaySalaryTableController(`/api/pay-salary-tables`, PAYROLL_CLOSE + 화면 payEmpInfo).
 * 적용 시작일별 버전과 직급(공통코드 JOB_GRADE)×호봉 금액. 회사가 정하는 임금표라 법정 수치가 없다.
 * 새 버전이 열린 앞 버전 뒤에서 시작하면 서버가 앞 버전을 전날로 닫고, 겹치면 409.
 */
import { call } from './http';
import { ApiError } from './types';

export interface SalaryVersion { id: number; effectiveFrom: string; effectiveTo: string | null; note: string | null; cellCount: number }
export interface SalaryCell { jobGradeCode: string; step: number; amount: number }
export interface JobGrade { code: string; name: string }
export type RaiseMode = 'RATE' | 'AMOUNT';
export type Rounding = 'DOWN' | 'HALF_UP' | 'UP';
export interface Raise { baseTableId: number; mode: RaiseMode; value: number; unit: number; rounding: Rounding }
export interface VersionRequest { effectiveFrom: string; note: string | null; cells: SalaryCell[] | null; raise: Raise | null }
export interface CellDiff { jobGradeCode: string; step: number; before: number | null; after: number }
export interface EmpDiff {
  empId: number; empNo: string; empName: string; wageType: string; jobGradeCode: string; step: number; from: string;
  before: number | null; after: number | null;
}
export interface Preview { effectiveFrom: string; closePrevious: SalaryVersion | null; cells: CellDiff[]; employees: EmpDiff[]; warnings: string[] }
export interface Overview { versions: SalaryVersion[]; grades: JobGrade[] }
export interface VersionDetail { version: SalaryVersion; cells: SalaryCell[] }

export const RAISE_UNITS = [1, 10, 100, 1000, 10000] as const;
export const ROUNDING_LABEL: Record<Rounding, string> = { DOWN: '버림', HALF_UP: '반올림', UP: '올림' };

export interface PaySalaryTableApi {
  list(): Promise<Overview>;
  detail(id: number): Promise<VersionDetail>;
  preview(req: VersionRequest): Promise<Preview>;
  create(req: VersionRequest): Promise<VersionDetail>;
  remove(id: number): Promise<void>;
}

/** 저장 전 형식 검사(서버 PaySalaryTableService 와 같은 기준). 통과하면 null. */
export function validateVersion(r: VersionRequest): string | null {
  if (!r.effectiveFrom) return '적용 시작일을 넣어 주세요';
  if (r.raise) {
    if (!Number.isFinite(r.raise.value)) return '인상률이나 인상 금액을 넣어 주세요';
    if (r.raise.mode === 'AMOUNT' && !Number.isInteger(r.raise.value)) return '인상 금액은 원 단위 정수로 넣어 주세요';
    if (r.raise.mode === 'RATE' && (r.raise.value <= -100 || r.raise.value > 1000 || Math.round(r.raise.value * 100) !== r.raise.value * 100)) {
      return '인상률(%)은 -100 초과 1000 이하, 소수 둘째 자리까지 넣어 주세요';
    }
    return null;
  }
  const cells = r.cells ?? [];
  if (cells.length === 0) return '직급·호봉 금액을 하나 이상 넣어 주세요';
  const seen = new Set<string>();
  for (const c of cells) {
    if (!c.jobGradeCode) return '직급을 골라 주세요';
    if (!Number.isInteger(c.step) || c.step < 1 || c.step > 999) return '호봉은 1~999 사이 정수로 넣어 주세요';
    if (!Number.isInteger(c.amount) || c.amount < 0) return '급여표 금액은 0 이상 원 단위 정수로 넣어 주세요';
    const k = `${c.jobGradeCode}#${c.step}`;
    if (seen.has(k)) return `${c.jobGradeCode} ${c.step}호봉이 두 번 있어요`;
    seen.add(k);
  }
  return null;
}

export const httpPaySalaryTableApi: PaySalaryTableApi = {
  list: () => call('GET', '/pay-salary-tables'),
  detail: (id) => call('GET', `/pay-salary-tables/${id}`),
  preview: (req) => call('POST', '/pay-salary-tables/preview', req),
  create: (req) => call('POST', '/pay-salary-tables', req),
  remove: (id) => call('DELETE', `/pay-salary-tables/${id}`),
};

const dayBefore = (day: string) => {
  const d = new Date(`${day}T00:00:00Z`);
  d.setUTCDate(d.getUTCDate() - 1);
  return d.toISOString().slice(0, 10);
};

/** 율 인상은 정수 산술(만분율)로 계산한다(부동소수점 금액 계산 금지). 서버 raise 와 같은 규칙. */
export function raiseCells(base: SalaryCell[], r: Raise): SalaryCell[] {
  if (r.mode === 'AMOUNT') return base.map((c) => ({ ...c, amount: c.amount + r.value }));
  const factor = BigInt(Math.round((100 + r.value) * 100));
  const div = 10000n * BigInt(r.unit);
  return base.map((c) => {
    const num = BigInt(c.amount) * factor;
    let q = num / div;
    const rem = num % div;
    if (rem > 0n && (r.rounding === 'UP' || (r.rounding === 'HALF_UP' && rem * 2n >= div))) q += 1n;
    return { ...c, amount: Number(q * BigInt(r.unit)) };
  });
}

/** 데모·테스트용. 가짜 직급·가짜 금액, 2099년 날짜만 쓴다. */
export function createMockPaySalaryTableApi(): PaySalaryTableApi {
  let seq = 10;
  const grades: JobGrade[] = [{ code: 'STAFF', name: '사원' }, { code: 'SENIOR_STAFF', name: '주임' }];
  const versions: SalaryVersion[] = [{ id: 1, effectiveFrom: '2099-01-01', effectiveTo: null, note: '예시', cellCount: 2 }];
  const cells = new Map<number, SalaryCell[]>([[1, [{ jobGradeCode: 'STAFF', step: 1, amount: 2_000_000 }, { jobGradeCode: 'STAFF', step: 2, amount: 2_100_000 }]]]);
  const plan = (req: VersionRequest) => {
    const err = validateVersion(req);
    if (err) throw new ApiError(400, err);
    const open = versions.find((v) => v.effectiveTo == null);
    if (versions.some((v) => v.effectiveFrom >= req.effectiveFrom)) throw new ApiError(409, '다른 급여표 기간과 겹쳐요');
    let next = req.cells ?? [];
    if (req.raise) {
      const base = cells.get(req.raise.baseTableId);
      if (!base) throw new ApiError(404, '급여표 버전을 찾을 수 없어요');
      next = raiseCells(base, req.raise);
    }
    const cur = versions.find((v) => v.effectiveFrom <= req.effectiveFrom && (v.effectiveTo == null || req.effectiveFrom <= v.effectiveTo));
    const before = cur ? cells.get(cur.id) ?? [] : [];
    const preview: Preview = {
      effectiveFrom: req.effectiveFrom,
      closePrevious: open ? { ...open, effectiveTo: dayBefore(req.effectiveFrom) } : null,
      cells: next.map((c) => ({ ...c, before: before.find((b) => b.jobGradeCode === c.jobGradeCode && b.step === c.step)?.amount ?? null, after: c.amount })),
      employees: [], warnings: [],
    };
    return { next, open, preview };
  };
  return {
    async list() { return structuredClone({ versions, grades }); },
    async detail(id) {
      const v = versions.find((x) => x.id === id);
      if (!v) throw new ApiError(404, '급여표 버전을 찾을 수 없어요');
      return structuredClone({ version: v, cells: cells.get(id) ?? [] });
    },
    async preview(req) { return plan(req).preview; },
    async create(req) {
      const { next, open } = plan(req);
      if (open) open.effectiveTo = dayBefore(req.effectiveFrom);
      const v = { id: seq++, effectiveFrom: req.effectiveFrom, effectiveTo: null, note: req.note, cellCount: next.length };
      versions.push(v);
      cells.set(v.id, next);
      return structuredClone({ version: v, cells: next });
    },
    async remove(id) {
      const v = versions.find((x) => x.id === id);
      if (!v) throw new ApiError(404, '급여표 버전을 찾을 수 없어요');
      if (versions.some((x) => x.effectiveFrom > v.effectiveFrom)) throw new ApiError(409, '가장 최근 급여표 버전만 지울 수 있어요');
      const prev = versions.find((x) => x.effectiveTo === dayBefore(v.effectiveFrom));
      if (prev) prev.effectiveTo = null;
      versions.splice(versions.indexOf(v), 1);
      cells.delete(id);
    },
  };
}

export const paySalaryTableApi: PaySalaryTableApi = import.meta.env.VITE_API === 'mock' ? createMockPaySalaryTableApi() : httpPaySalaryTableApi;
