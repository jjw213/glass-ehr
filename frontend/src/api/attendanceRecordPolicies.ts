/**
 * 근태 실적 기준 정책 API (#284). 백엔드: AttendanceRecordPolicyController. 법인은 세션의 현재 법인(요청에 넣지 않는다).
 * 정책 변경은 고치지 않고 새 적용 시작일 행으로 남긴다. 설정 저장·조회까지(판정 반영은 일별 근무 실적 생성 이슈).
 * 법령 수치 없음(회사 운영 설정).
 */
import { call } from './http';
import { ApiError } from './types';
import type { TargetRule } from './targetRules';

/** SCHEDULE 근무일정에서 실적을 만든다(간주) / PUNCH 출퇴근 기록에서 만든다(타각). */
export type RecordMode = 'SCHEDULE' | 'PUNCH';
/** 타각 정책에서 출근 기록 없는 소정근로일: 간주 / 확인 필요 / 결근. */
export type MissingPunch = 'DEEM_PRESENT' | 'NEEDS_REVIEW' | 'ABSENT';

export const RECORD_MODE_LABEL: Record<RecordMode, string> = { SCHEDULE: '간주(근무일정 기준)', PUNCH: '타각(출퇴근 기록 기준)' };
export const MISSING_PUNCH_LABEL: Record<MissingPunch, string> = { DEEM_PRESENT: '정상 출근 간주', NEEDS_REVIEW: '확인 필요', ABSENT: '결근' };
export const SCHEDULE_NOTICE = '간주 모드는 실제 근로시간을 자동으로 잡지 않으며, 연장·야간·휴일근로는 신청 기준으로 관리돼요(주 52시간 관리는 신청 기준).';

export interface PolicyRequest {
  name: string; priority: number | null; target: TargetRule | null; recordMode: RecordMode; missingPunch: MissingPunch | null;
  lateAuto: boolean; lateGraceMinutes: number; earlyLeaveAuto: boolean; earlyLeaveGraceMinutes: number; mobileGps: boolean;
  active: boolean; effectiveFrom: string; changeReason: string | null;
}
export interface PolicyVersion extends Omit<PolicyRequest, 'changeReason'> {
  changeReason: string | null; createdBy: string; createdAt: string | null;
}
/** current = 오늘 적용 중인 내용(시작 전이면 null), versions = 적용 시작일 순 이력(변경 기록). */
export interface RecordPolicy { policyId: number; defaultPolicy: boolean; current: PolicyVersion | null; versions: PolicyVersion[] }
/** minEffectiveFrom = 고를 수 있는 가장 이른 적용 시작일(마감된 근태 월 다음 달 1일, 마감 없으면 null). */
export interface RecordPolicyList { today: string; minEffectiveFrom: string | null; policies: RecordPolicy[] }
export interface AppliedPolicy { empId: number; date: string; policyId: number; defaultPolicy: boolean; version: PolicyVersion }

/** 겹친 사원: 이 정책 조건에도 걸리지만 앞선 정책(policyId, 저장 전 새 정책이면 0)을 받는다. */
export interface CoveragePerson { empId: number; empNo: string | null; name: string | null; policyId: number; policyName: string }
/**
 * 정책 하나의 기준일 인원(재직 사원). matched = 조건에 걸리는 수, applied = 실제로 받는 수,
 * shadowedCount = 조건엔 걸리지만 앞선 정책을 받는 수(shadowed 는 앞 50명). policyId null = 저장 전 새 정책.
 */
export interface PolicyCoverage {
  policyId: number | null; name: string; defaultPolicy: boolean; priority: number | null; draft: boolean;
  matched: number; applied: number; shadowedCount: number; shadowed: CoveragePerson[];
}
/** uncovered = 기본 정책이 없어 정책을 못 받는 재직 사원 수, warnings = 저장 전 내용의 문제(같은 우선순위 등). */
export interface PolicyCoverageResult { date: string; employees: number; uncovered: number; policies: PolicyCoverage[]; warnings: string[] }
export interface CoverageRequest { date?: string; policyId?: number | null; draft?: PolicyRequest }

export interface RecordPolicyApi {
  list(): Promise<RecordPolicyList>;
  create(req: PolicyRequest): Promise<RecordPolicy>;
  change(policyId: number, req: PolicyRequest): Promise<RecordPolicy>;
  applied(empId: number, date?: string): Promise<AppliedPolicy>;
  /** 정책별 인원·겹침. draft 가 있으면 저장하지 않고 그 내용으로 계산(미리보기). 없으면 화면에서 인원을 숨긴다. */
  coverage?(req?: CoverageRequest): Promise<PolicyCoverageResult>;
}

export const httpRecordPolicyApi: RecordPolicyApi = {
  list: () => call('GET', '/attendance/record-policies'),
  create: (req) => call('POST', '/attendance/record-policies', req),
  change: (id, req) => call('POST', `/attendance/record-policies/${id}/versions`, req),
  applied: (empId, date) => call('GET', `/attendance/record-policies/applied?empId=${empId}${date ? `&date=${date}` : ''}`),
  coverage: (req) => call('POST', '/attendance/record-policies/coverage', req ?? {}),
};

const DATE = /^\d{4}-\d{2}-\d{2}$/;

/** 입력 검사. 백엔드 AttendanceRecordPolicyService.validate 와 같은 규칙(서버도 다시 검사한다). */
export function validatePolicy(r: PolicyRequest, isDefault: boolean, minEffectiveFrom: string | null): string | null {
  if (!r.name.trim() || r.name.trim().length > 100) return '정책명은 1~100자로 적어 주세요';
  if (!DATE.test(r.effectiveFrom)) return '적용 시작일을 골라 주세요';
  if (minEffectiveFrom && r.effectiveFrom < minEffectiveFrom) {
    return `적용 시작일은 마감된 근태 월 이전으로 둘 수 없어요. ${minEffectiveFrom} 이후로 골라 주세요`;
  }
  const punch = r.recordMode === 'PUNCH';
  if (punch && !r.missingPunch) return '타각 정책은 미타각 처리를 골라 주세요';
  if (!punch && (r.missingPunch || r.lateAuto || r.earlyLeaveAuto)) return '간주 정책에는 미타각 처리·지각·조퇴 자동 판정을 쓸 수 없어요';
  for (const [on, m, label] of [[r.lateAuto, r.lateGraceMinutes, '지각'], [r.earlyLeaveAuto, r.earlyLeaveGraceMinutes, '조퇴']] as const) {
    if (on && (!Number.isInteger(m) || m < 0 || m > 240)) return `${label} 허용 분은 0~240분으로 적어 주세요`;
  }
  if (isDefault) {
    if (r.priority !== null || r.target !== null) return '기본 정책에는 우선순위·적용 대상을 두지 않아요';
    if (!r.active) return '기본 정책은 끌 수 없어요';
  } else if (r.priority === null || !Number.isInteger(r.priority) || r.priority < 1 || r.priority > 9999) {
    return '우선순위는 1~9999 사이로 적어 주세요';
  }
  if ((r.changeReason ?? '').length > 300) return '변경 사유는 300자까지 적을 수 있어요';
  return null;
}

/** 데모 모드·테스트용 메모리 구현. 대상 조건은 평가하지 않는다(조건 없는 정책만 걸린다). */
export function createMockRecordPolicyApi(today: () => string = () => new Date().toISOString().slice(0, 10),
  minEffectiveFrom: string | null = null): RecordPolicyApi {
  const versions = new Map<number, { defaultPolicy: boolean; rows: PolicyVersion[] }>();
  // 기존 법인(데모)은 지금 동작(타각·미타각 결근)을 유지한다(V089).
  versions.set(1, { defaultPolicy: true, rows: [{ name: '기본 정책', priority: null, target: null, recordMode: 'PUNCH', missingPunch: 'ABSENT',
    lateAuto: false, lateGraceMinutes: 0, earlyLeaveAuto: false, earlyLeaveGraceMinutes: 0, mobileGps: false, active: true,
    effectiveFrom: '2000-01-01', changeReason: '기존 동작 유지(V089)', createdBy: 'V089', createdAt: null }] });
  let seq = 1;
  const at = (rows: PolicyVersion[], d: string) => rows.filter((v) => v.effectiveFrom <= d).pop() ?? null;
  const view = (id: number): RecordPolicy => {
    const p = versions.get(id)!;
    return { policyId: id, defaultPolicy: p.defaultPolicy, current: at(p.rows, today()), versions: [...p.rows] };
  };
  const save = (id: number, req: PolicyRequest) => {
    const p = versions.get(id)!;
    const err = validatePolicy(req, p.defaultPolicy, minEffectiveFrom);
    if (err) throw new ApiError(400, err);
    if (p.rows.some((v) => v.effectiveFrom === req.effectiveFrom)) throw new ApiError(409, `${req.effectiveFrom} 부터 적용하는 변경이 이미 있어요`);
    p.rows.push({ ...req, name: req.name.trim(), createdBy: 'demo', createdAt: new Date().toISOString() });
    p.rows.sort((a, b) => a.effectiveFrom.localeCompare(b.effectiveFrom));
    return view(id);
  };
  return {
    list: async () => ({ today: today(), minEffectiveFrom, policies: [...versions.keys()].map(view) }),
    create: async (req) => {
      const err = validatePolicy(req, false, minEffectiveFrom);
      if (err) throw new ApiError(400, err);
      const id = ++seq;
      versions.set(id, { defaultPolicy: false, rows: [] });
      return save(id, req);
    },
    change: async (id, req) => {
      if (!versions.has(id)) throw new ApiError(404, '정책을 찾을 수 없어요');
      return save(id, req);
    },
    applied: async (empId, date) => {
      const d = date ?? today();
      const cands = [...versions.entries()].map(([id, p]) => ({ id, p, v: at(p.rows, d) }))
        .filter((c) => c.v && c.v.active);
      const hit = cands.filter((c) => !c.p.defaultPolicy && c.v!.target === null)
        .sort((a, b) => (a.v!.priority ?? 0) - (b.v!.priority ?? 0) || a.id - b.id)[0] ?? cands.find((c) => c.p.defaultPolicy);
      if (!hit) throw new ApiError(409, `${d} 에 적용되는 기본 정책이 없어요`);
      return { empId, date: d, policyId: hit.id, defaultPolicy: hit.p.defaultPolicy, version: hit.v! };
    },
  };
}

export const recordPolicyApi = import.meta.env.VITE_API === 'mock' ? createMockRecordPolicyApi() : httpRecordPolicyApi;
