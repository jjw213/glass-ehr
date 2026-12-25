/**
 * 급여 차수와 단계 API (#416). 백엔드: PayRunController(`/api/pay-runs`, PAYROLL_CLOSE, 되돌리기는 PAYROLL_CLOSE_REVERT).
 * 법인은 세션의 현재 법인. 정기 차수 단계는 서버가 급여 월(work_period PAYROLL_MONTH)과 함께 움직인다(설계 3.3 D4).
 * 금액·계좌는 이 API 에 없다.
 */
import { call } from './http';
import type { TargetRule } from './targetRules';
import { ApiError } from './types';

export type RunKind = 'REGULAR' | 'BONUS' | 'OTHER';
export type CalcMode = 'INTERNAL' | 'EXTERNAL';
export type RunStage = 'INPUT' | 'CALCULATED' | 'CONFIRMED' | 'PAID';

export const RUN_KIND_LABEL: Record<RunKind, string> = { REGULAR: '정기', BONUS: '상여', OTHER: '기타' };
export const CALC_MODE_LABEL: Record<CalcMode, string> = { INTERNAL: '우리 계산', EXTERNAL: '외부 결과 확정' };
export const STAGE_LABEL: Record<RunStage, string> = { INPUT: '입력', CALCULATED: '계산', CONFIRMED: '확정', PAID: '지급' };

/** 목록 한 행. payMonth 는 YYYY-MM, 날짜는 YYYY-MM-DD. targetRule 은 서버 저장 JSON 문자열(목록에서는 쓰지 않는다). */
export interface PayRun {
  runId: number; payMonth: string; runSeq: number; runKind: RunKind; runName: string; payDate: string;
  calcMode: CalcMode; stage: RunStage; targetRule: string | null; targetsLoadedAt: string | null;
}

export interface RunCheck { code: string; level: 'WARN' | 'BLOCK'; message: string }
export interface RunTarget {
  empId: number; empNo: string | null; name: string | null; hireDate: string; retireDate: string | null;
  joined: boolean; retired: boolean; onLeave: boolean;
}
export interface RunHist { action: 'ADVANCE' | 'REVERT'; fromStage: RunStage; toStage: RunStage; reason: string | null; actorLoginId: string; actedAt: string }

export interface PayRunDetail {
  runId: number; payMonth: string; runSeq: number; runKind: RunKind; runName: string; payDate: string; calcMode: CalcMode;
  stage: RunStage; stages: RunStage[]; editable: boolean; targetRule: TargetRule | null; targetsLoadedAt: string | null;
  targetCount: number; targets: RunTarget[]; checks: RunCheck[]; history: RunHist[];
}

/** 만들기·수정. 수정에서 payMonth·runKind·calcMode 는 서버가 보지 않는다. targetRule null = 귀속월 재직자 전체. */
export interface PayRunSave {
  payMonth: string; runKind: RunKind; runName: string; payDate: string; calcMode: CalcMode; targetRule: TargetRule | null;
}

export interface PaySetting { startMonth: string | null }

/** 저장 전 검사(서버 PayRunService 와 같은 기준). 통과하면 null, 아니면 문구. */
/** 'YYYY-MM' 에 n 달을 더한다(차수 조회 기간). */
export function addMonths(ym: string, n: number): string {
  const [y, m] = ym.split('-').map(Number);
  const t = y * 12 + (m - 1) + n;
  return `${String(Math.floor(t / 12)).padStart(4, '0')}-${String((t % 12) + 1).padStart(2, '0')}`;
}

/** 귀속월 말일(YYYY-MM-DD). 서버 PayRunService.loadTargets 가 대상자 조건을 이 날짜로 본다. */
export function monthEnd(ym: string): string {
  const [y, m] = ym.split('-').map(Number);
  return `${ym}-${String(new Date(Date.UTC(y, m, 0)).getUTCDate()).padStart(2, '0')}`;
}

export function validatePayRun(f: PayRunSave, startMonth: string | null): string | null {
  if (!/^\d{4}-\d{2}$/.test(f.payMonth)) return '귀속월을 골라 주세요';
  if (startMonth && f.payMonth < startMonth) return `급여 시작 귀속월(${startMonth}) 전 달은 차수를 만들 수 없어요`;
  const name = f.runName.trim();
  if (!name || name.length > 100) return '차수 이름은 1~100자로 적어 주세요';
  if (!f.payDate) return '지급일을 넣어 주세요';
  // 외부 결과 확정은 값만 두고 아직 고를 수 없다(후속 이슈에서 연다).
  if (f.calcMode !== 'INTERNAL') return '외부 결과 확정은 아직 고를 수 없어요';
  return null;
}

export interface PayRunApi {
  list(from?: string, to?: string): Promise<PayRun[]>;
  detail(id: number): Promise<PayRunDetail>;
  create(req: PayRunSave): Promise<PayRunDetail>;
  update(id: number, req: PayRunSave): Promise<PayRunDetail>;
  remove(id: number): Promise<void>;
  reloadTargets(id: number): Promise<PayRunDetail>;
  advance(id: number, from: RunStage): Promise<PayRunDetail>;
  revert(id: number, from: RunStage, reason: string): Promise<PayRunDetail>;
  setting(): Promise<PaySetting>;
  saveSetting(s: PaySetting): Promise<PaySetting>;
}

export const httpPayRunApi: PayRunApi = {
  list: (from, to) => {
    const q = new URLSearchParams();
    if (from) q.set('from', from);
    if (to) q.set('to', to);
    const s = q.toString();
    return call('GET', `/pay-runs${s ? `?${s}` : ''}`);
  },
  detail: (id) => call('GET', `/pay-runs/${id}`),
  create: (req) => call('POST', '/pay-runs', req),
  update: (id, req) => call('PUT', `/pay-runs/${id}`, req),
  remove: (id) => call('DELETE', `/pay-runs/${id}`),
  reloadTargets: (id) => call('POST', `/pay-runs/${id}/targets/reload`),
  advance: (id, from) => call('POST', `/pay-runs/${id}/advance`, { from }),
  revert: (id, from, reason) => call('POST', `/pay-runs/${id}/revert`, { from, reason }),
  setting: () => call('GET', '/pay-runs/setting'),
  saveSetting: (s) => call('PUT', '/pay-runs/setting', s),
};

const STAGES: RunStage[] = ['INPUT', 'CALCULATED', 'CONFIRMED', 'PAID'];

/** 데모·테스트용. 가짜 사원(2099년)만 쓴다. 근태 연계·월 잠금은 흉내 내지 않는다(서버가 한다). */
export function createMockPayRunApi(): PayRunApi {
  let seq = 1;
  let setting: PaySetting = { startMonth: null };
  const runs: PayRunDetail[] = [];
  const demoTargets: RunTarget[] = [
    { empId: 1, empNo: 'D0001', name: '가나다', hireDate: '2099-01-01', retireDate: null, joined: false, retired: false, onLeave: false },
    { empId: 2, empNo: 'D0002', name: '라마바', hireDate: '2099-01-01', retireDate: null, joined: false, retired: false, onLeave: true },
  ];
  const find = (id: number) => {
    const r = runs.find((x) => x.runId === id);
    if (!r) throw new ApiError(404, '급여 차수를 찾을 수 없어요');
    return r;
  };
  const withChecks = (r: PayRunDetail): PayRunDetail => {
    const checks: RunCheck[] = [];
    if (!r.targetsLoadedAt || r.targets.length === 0) checks.push({ code: 'NO_TARGETS', level: 'BLOCK', message: '대상자 명단이 비어 있어요' });
    const leave = r.targets.filter((t) => t.onLeave).length;
    if (leave > 0) checks.push({ code: 'ON_LEAVE', level: 'WARN', message: `휴직 기간이 겹치는 대상자가 ${leave}명 있어요` });
    return structuredClone({ ...r, checks, editable: r.stage === 'INPUT', targetCount: r.targets.length });
  };
  const load = (r: PayRunDetail) => { r.targets = structuredClone(demoTargets); r.targetsLoadedAt = '2099-01-01T00:00:00'; };
  const editableOrThrow = (r: PayRunDetail) => {
    if (r.stage !== 'INPUT') throw new ApiError(409, `차수가 ${r.stage} 단계라 고칠 수 없어요. 먼저 입력 단계로 되돌려 주세요`);
  };
  const sameFrom = (r: PayRunDetail, from: RunStage) => {
    if (r.stage !== from) throw new ApiError(409, `차수 단계가 이미 ${r.stage}(으)로 바뀌었어요. 새로 불러온 뒤 다시 시도해 주세요`);
  };
  return {
    async list(from, to) {
      return runs.filter((r) => (!from || r.payMonth >= from) && (!to || r.payMonth <= to))
        .sort((a, b) => b.payMonth.localeCompare(a.payMonth) || a.runSeq - b.runSeq)
        .map((r) => ({ runId: r.runId, payMonth: r.payMonth, runSeq: r.runSeq, runKind: r.runKind, runName: r.runName, payDate: r.payDate,
          calcMode: r.calcMode, stage: r.stage, targetRule: r.targetRule ? JSON.stringify(r.targetRule) : null, targetsLoadedAt: r.targetsLoadedAt }));
    },
    async detail(id) { return withChecks(find(id)); },
    async create(req) {
      if (!setting.startMonth) throw new ApiError(409, '급여 시작 귀속월을 먼저 정해 주세요');
      const err = validatePayRun(req, setting.startMonth);
      if (err) throw new ApiError(400, err);
      if (req.runKind === 'REGULAR' && runs.some((r) => r.payMonth === req.payMonth && r.runKind === 'REGULAR')) {
        throw new ApiError(409, `${req.payMonth} 정기 차수가 이미 있어요`);
      }
      const r: PayRunDetail = {
        ...structuredClone(req), runName: req.runName.trim(), runId: seq++,
        runSeq: runs.filter((x) => x.payMonth === req.payMonth).length + 1, stage: 'INPUT', stages: STAGES, editable: true,
        targetsLoadedAt: null, targetCount: 0, targets: [], checks: [], history: [],
      };
      load(r);
      runs.push(r);
      return withChecks(r);
    },
    async update(id, req) {
      const r = find(id);
      editableOrThrow(r);
      Object.assign(r, { runName: req.runName.trim(), payDate: req.payDate, targetRule: structuredClone(req.targetRule) });
      return withChecks(r);
    },
    async remove(id) {
      const r = find(id);
      editableOrThrow(r);
      runs.splice(runs.indexOf(r), 1);
    },
    async reloadTargets(id) {
      const r = find(id);
      editableOrThrow(r);
      load(r);
      return withChecks(r);
    },
    async advance(id, from) {
      const r = find(id);
      sameFrom(r, from);
      const i = STAGES.indexOf(r.stage);
      if (i === STAGES.length - 1) throw new ApiError(409, `이미 마지막 단계(${r.stage})예요`);
      if (r.stage === 'INPUT' && r.targets.length === 0) throw new ApiError(409, '대상자 명단이 비어 있어요');
      r.history.push({ action: 'ADVANCE', fromStage: r.stage, toStage: STAGES[i + 1], reason: null, actorLoginId: 'demo', actedAt: '2099-01-01T00:00:00' });
      r.stage = STAGES[i + 1];
      return withChecks(r);
    },
    async revert(id, from, reason) {
      const r = find(id);
      sameFrom(r, from);
      const why = reason.trim();
      if (!why) throw new ApiError(400, '되돌리는 사유를 적어 주세요');
      const i = STAGES.indexOf(r.stage);
      if (i === 0) throw new ApiError(409, `첫 단계(${r.stage})라 되돌릴 수 없어요`);
      if (r.stage === 'PAID') throw new ApiError(409, '지급한 차수는 되돌릴 수 없어요');
      r.history.push({ action: 'REVERT', fromStage: r.stage, toStage: STAGES[i - 1], reason: why, actorLoginId: 'demo', actedAt: '2099-01-01T00:00:00' });
      r.stage = STAGES[i - 1];
      return withChecks(r);
    },
    async setting() { return { ...setting }; },
    async saveSetting(s) { setting = { ...s }; return { ...setting }; },
  };
}

export const payRunApi: PayRunApi = import.meta.env.VITE_API === 'mock' ? createMockPayRunApi() : httpPayRunApi;
