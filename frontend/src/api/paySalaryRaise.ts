/**
 * 급여관리 > 사원 급여 정보 > 연봉 구성·인상 시뮬레이션 API (#514). 백엔드: PaySalaryRaiseController(`/api/pay-salary-raise`,
 * PAYROLL_CLOSE + 화면 payEmpInfo). 시뮬레이션은 저장하지 않고, 승인(apply)한 안만 사원 임금 이력에 새 행으로 들어간다.
 * 월 환산은 설계 D3 ①(연봉 ÷ 12, 원 미만 절사). 회사 부담은 4대보험 추정치(산재·퇴직급여 제외).
 */
import { call } from './http';
import { ApiError } from './types';
import { raiseCells, type RaiseMode, type Rounding } from './paySalaryTables';

export interface RaiseTarget { empId: number; mode?: RaiseMode | null; value?: number | null }
export interface SimRequest {
  effectiveFrom: string; targets: RaiseTarget[]; mode: RaiseMode; value: number; unit: number; rounding: Rounding;
  reason: string | null; expectedAfterTotal: number | null; previewToken: string | null;
}
export interface SimRow {
  empId: number; empNo: string; empName: string; wageType: 'ANNUAL' | 'MONTHLY'; beforeAmount: number; afterAmount: number;
  fixedMonthly: number; beforeAnnual: number; afterAnnual: number; annualIncrease: number; increaseRate: number | null;
  employerBefore: number; employerAfter: number; laborBefore: number; laborAfter: number;
}
export interface SimTotals {
  count: number; beforeAnnual: number; afterAnnual: number; annualIncrease: number; employerBefore: number; employerAfter: number;
  laborBefore: number; laborAfter: number; laborIncrease: number;
}
export interface Skipped { empId: number; empNo: string; empName: string; reason: string }
export interface Simulation { previewToken: string; effectiveFrom: string; rows: SimRow[]; totals: SimTotals; skipped: Skipped[]; warnings: string[] }
export interface Applied { count: number; wageIds: number[] }
export interface FixedPart { itemCode: string; amount: number }
export interface CompositionPoint {
  from: string; to: string | null; wageType: string | null; wageAmount: number | null; baseAnnual: number; baseMonthly: number;
  fixedMonthly: number; annualTotal: number; monthlyTotal: number; fixed: FixedPart[]; reason: string | null; sourceRef: string | null;
}
export interface ContractWage { contractId: number; startDate: string; endDate: string | null; wageAmount: number | null; wageUnit: string | null }
export interface Composition { empId: number; empNo: string; empName: string; history: CompositionPoint[]; contracts: ContractWage[] }

export interface PaySalaryRaiseApi {
  composition(empId: number): Promise<Composition>;
  simulate(req: SimRequest): Promise<Simulation>;
  apply(req: SimRequest): Promise<Applied>;
}

/** 서버 PaySalaryTableService.raiser 와 같은 형식 검사. 통과하면 null. */
export function validateSim(r: SimRequest): string | null {
  if (!r.effectiveFrom) return '적용 시작일을 넣어 주세요';
  if (!Number.isFinite(r.value)) return '인상률이나 인상 금액을 넣어 주세요';
  if (r.mode === 'AMOUNT' && !Number.isInteger(r.value)) return '인상 금액은 원 단위 정수로 넣어 주세요';
  if (r.mode === 'RATE' && (r.value <= -100 || r.value > 1000 || Number(r.value.toFixed(2)) !== r.value)) {
    return '인상률(%)은 -100 초과 1000 이하, 소수 둘째 자리까지 넣어 주세요';
  }
  if ((r.reason ?? '').length > 200) return '변경 사유는 200자 이내로 넣어 주세요';
  return null;
}

export const httpPaySalaryRaiseApi: PaySalaryRaiseApi = {
  composition: (empId) => call('GET', `/pay-salary-raise/${empId}/composition`),
  simulate: (req) => call('POST', '/pay-salary-raise/simulate', req),
  apply: (req) => call('POST', '/pay-salary-raise/apply', req),
};

/** 데모·테스트용. 가짜 사원·가짜 금액, 2099년 날짜만 쓴다. 회사 부담은 0(법령 기준값을 지어내지 않는다). */
export function createMockPaySalaryRaiseApi(): PaySalaryRaiseApi {
  const wages = [
    { empId: 1, empNo: 'E0001', empName: '가상 사원 1', wageType: 'ANNUAL' as const, amount: 36_000_000, fixed: 200_000 },
    { empId: 2, empNo: 'E0002', empName: '가상 사원 2', wageType: 'MONTHLY' as const, amount: 3_000_000, fixed: 0 },
  ];
  const annual = (t: 'ANNUAL' | 'MONTHLY', a: number) => (t === 'ANNUAL' ? a : a * 12);
  const simulate = (req: SimRequest): Simulation => {
    const err = validateSim(req);
    if (err) throw new ApiError(400, err);
    const ids = req.targets.map((t) => t.empId);
    const rows = wages.filter((w) => ids.length === 0 || ids.includes(w.empId)).map((w): SimRow => {
      const after = raiseCells([{ jobGradeCode: '', step: 0, amount: w.amount }],
        { baseTableId: 0, mode: req.mode, value: req.value, unit: req.unit, rounding: req.rounding })[0].amount;
      const beforeAnnual = annual(w.wageType, w.amount) + w.fixed * 12;
      const afterAnnual = annual(w.wageType, after) + w.fixed * 12;
      return {
        empId: w.empId, empNo: w.empNo, empName: w.empName, wageType: w.wageType, beforeAmount: w.amount, afterAmount: after,
        fixedMonthly: w.fixed, beforeAnnual, afterAnnual, annualIncrease: afterAnnual - beforeAnnual, increaseRate: null,
        employerBefore: 0, employerAfter: 0, laborBefore: beforeAnnual, laborAfter: afterAnnual,
      };
    });
    const sum = (f: (r: SimRow) => number) => rows.reduce((a, r) => a + f(r), 0);
    return {
      previewToken: JSON.stringify([req.effectiveFrom, rows]), effectiveFrom: req.effectiveFrom, rows, skipped: [], warnings: [],
      totals: {
        count: rows.length, beforeAnnual: sum((r) => r.beforeAnnual), afterAnnual: sum((r) => r.afterAnnual),
        annualIncrease: sum((r) => r.annualIncrease), employerBefore: 0, employerAfter: 0,
        laborBefore: sum((r) => r.laborBefore), laborAfter: sum((r) => r.laborAfter), laborIncrease: sum((r) => r.annualIncrease),
      },
    };
  };
  return {
    async composition(empId) {
      const w = wages.find((x) => x.empId === empId);
      if (!w) throw new ApiError(404, '사원이 없어요');
      const baseAnnual = annual(w.wageType, w.amount);
      const baseMonthly = w.wageType === 'ANNUAL' ? Math.floor(w.amount / 12) : w.amount;
      return {
        empId, empNo: w.empNo, empName: w.empName, contracts: [],
        history: [{
          from: '2099-01-01', to: null, wageType: w.wageType, wageAmount: w.amount, baseAnnual, baseMonthly, fixedMonthly: w.fixed,
          annualTotal: baseAnnual + w.fixed * 12, monthlyTotal: baseMonthly + w.fixed, fixed: w.fixed ? [{ itemCode: 'POS_ALLOW', amount: w.fixed }] : [],
          reason: null, sourceRef: null,
        }],
      };
    },
    async simulate(req) { return simulate(req); },
    async apply(req) {
      const s = simulate(req);
      if (req.expectedAfterTotal !== s.totals.afterAnnual || req.previewToken !== s.previewToken) {
        throw new ApiError(409, '미리보기 뒤에 임금 이력이 바뀌었어요. 다시 미리보기 해 주세요');
      }
      s.rows.forEach((r) => { const w = wages.find((x) => x.empId === r.empId); if (w) w.amount = r.afterAmount; });
      return { count: s.rows.length, wageIds: s.rows.map((r) => r.empId + 100) };
    },
  };
}

export const paySalaryRaiseApi: PaySalaryRaiseApi = import.meta.env.VITE_API === 'mock' ? createMockPaySalaryRaiseApi() : httpPaySalaryRaiseApi;
