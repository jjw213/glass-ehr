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
  /** 휴대폰 GPS 타각(#73): 사업장 반경 밖 기록 허용(기본 허용)과 정확도 기준(m, 기본 100). 없으면 서버 기본값. */
  gpsOutsideAllowed?: boolean; gpsAccuracyLimitM?: number;
  /** 타각 시 바로 개인 집계(#313, 타각 정책만). 없으면 끔. */
  aggregateOnPunch?: boolean;
}
/** 휴대폰 GPS 정확도 기준 기본값·범위(m). backend AttendanceRecordPolicyService 와 같다(회사 운영 설정). */
export const GPS_ACCURACY_DEFAULT_M = 100;
export const GPS_ACCURACY_MIN_M = 10;
export const GPS_ACCURACY_MAX_M = 1000;
export interface PolicyVersion extends Omit<PolicyRequest, 'changeReason'> {
  changeReason: string | null; createdBy: string; createdAt: string | null;
}
/**
 * current = 오늘 적용 중인 내용(시작 전·종료 후면 null), versions = 적용 시작일 순 이력(변경 기록).
 * applied = 이미 적용된 적 있음(끝낼 때 "종료", 아니면 "삭제", #310). effectiveTo = 이 날부터 적용 안 함(null = 계속).
 */
export interface RecordPolicy {
  policyId: number; defaultPolicy: boolean; applied: boolean; effectiveTo: string | null; endReason: string | null;
  endedBy: string | null; endedAt: string | null; current: PolicyVersion | null; versions: PolicyVersion[];
}
/** minEffectiveFrom = 고를 수 있는 가장 이른 적용 시작일·종료일. hasDefault = 끝나지 않은 기본 정책이 있음. */
export interface RecordPolicyList { today: string; minEffectiveFrom: string | null; hasDefault: boolean; policies: RecordPolicy[] }
/** policyId·version 이 null 이면 적용 정책 없음(기본 정책이 없는 법인에서 어느 정책에도 안 걸림). */
export interface AppliedPolicy { empId: number; date: string; policyId: number | null; defaultPolicy: boolean; version: PolicyVersion | null }

/** 정책이 없는 사원(사번·이름·소속). people 은 사번 순 앞 50명, count 는 총 인원. */
export interface UncoveredPerson { empId: number; empNo: string | null; name: string | null; deptName: string | null }
export interface UncoveredResult { date: string; count: number; people: UncoveredPerson[] }
/** 종료·삭제 전 점검. allowed = false 면 message 가 막는 이유, uncovered = 이 정책을 빼면 정책이 없는 사원. */
export interface EndCheck { date: string; policyId: number; defaultPolicy: boolean; allowed: boolean; message: string | null; uncovered: UncoveredResult }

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
export interface CoverageRequest { date?: string; policyId?: number | null; defaultPolicy?: boolean; draft?: PolicyRequest }

export interface RecordPolicyApi {
  list(): Promise<RecordPolicyList>;
  create(req: PolicyRequest): Promise<RecordPolicy>;
  change(policyId: number, req: PolicyRequest): Promise<RecordPolicy>;
  applied(empId: number, date?: string): Promise<AppliedPolicy>;
  /** 정책별 인원·겹침. draft 가 있으면 저장하지 않고 그 내용으로 계산(미리보기). 없으면 화면에서 인원을 숨긴다. */
  coverage?(req?: CoverageRequest): Promise<PolicyCoverageResult>;
  /** 기본 정책 만들기(끝나지 않은 기본 정책이 없을 때, #310). */
  createDefault(req: PolicyRequest): Promise<RecordPolicy>;
  /** 이미 적용된 정책 종료: effectiveTo 부터 적용 안 함. */
  end(policyId: number, effectiveTo: string, reason: string | null): Promise<RecordPolicy>;
  /** 아직 적용 전인 정책 삭제(적용된 적 있으면 409). */
  remove(policyId: number): Promise<void>;
  /** 종료·삭제 전 점검(date 없으면 적용된 정책은 오늘, 적용 전 정책은 처음 적용 시작일). */
  endCheck(policyId: number, date?: string): Promise<EndCheck>;
  /** 기준일에 어느 정책도 받지 못하는 재직 사원. 없으면 화면에서 경고를 숨긴다. */
  uncovered?(date?: string): Promise<UncoveredResult>;
}

export const httpRecordPolicyApi: RecordPolicyApi = {
  list: () => call('GET', '/attendance/record-policies'),
  create: (req) => call('POST', '/attendance/record-policies', req),
  change: (id, req) => call('POST', `/attendance/record-policies/${id}/versions`, req),
  applied: (empId, date) => call('GET', `/attendance/record-policies/applied?empId=${empId}${date ? `&date=${date}` : ''}`),
  coverage: (req) => call('POST', '/attendance/record-policies/coverage', req ?? {}),
  createDefault: (req) => call('POST', '/attendance/record-policies/default', req),
  end: (id, effectiveTo, reason) => call('POST', `/attendance/record-policies/${id}/end`, { effectiveTo, reason }),
  remove: (id) => call('DELETE', `/attendance/record-policies/${id}`),
  endCheck: (id, date) => call('GET', `/attendance/record-policies/${id}/end-check${date ? `?date=${date}` : ''}`),
  uncovered: (date) => call('GET', `/attendance/record-policies/uncovered${date ? `?date=${date}` : ''}`),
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
  if (!punch && r.aggregateOnPunch) return '간주 정책에는 타각 시 바로 개인 집계를 쓸 수 없어요';
  for (const [on, m, label] of [[r.lateAuto, r.lateGraceMinutes, '지각'], [r.earlyLeaveAuto, r.earlyLeaveGraceMinutes, '조퇴']] as const) {
    if (on && (!Number.isInteger(m) || m < 0 || m > 240)) return `${label} 허용 분은 0~240분으로 적어 주세요`;
  }
  const acc = r.gpsAccuracyLimitM;
  if (acc !== undefined && (!Number.isInteger(acc) || acc < GPS_ACCURACY_MIN_M || acc > GPS_ACCURACY_MAX_M)) {
    return `정확도 기준은 ${GPS_ACCURACY_MIN_M}~${GPS_ACCURACY_MAX_M}m 로 적어 주세요`;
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
  const versions = new Map<number, { defaultPolicy: boolean; rows: PolicyVersion[]; effectiveTo: string | null; endReason: string | null }>();
  // 기존 법인(데모)은 지금 동작(타각·미타각 결근)을 유지한다(V089).
  versions.set(1, { defaultPolicy: true, effectiveTo: null, endReason: null, rows: [{ name: '기본 정책', priority: null, target: null, recordMode: 'PUNCH', missingPunch: 'ABSENT',
    lateAuto: false, lateGraceMinutes: 0, earlyLeaveAuto: false, earlyLeaveGraceMinutes: 0, mobileGps: false, active: true,
    effectiveFrom: '2000-01-01', changeReason: '기존 동작 유지(V089)', createdBy: 'V089', createdAt: null }] });
  let seq = 1;
  const atRows = (rows: PolicyVersion[], d: string) => rows.filter((v) => v.effectiveFrom <= d).pop() ?? null;
  const atPolicy = (id: number, d: string) => {
    const p = versions.get(id)!;
    return p.effectiveTo !== null && d >= p.effectiveTo ? null : atRows(p.rows, d);
  };
  const view = (id: number): RecordPolicy => {
    const p = versions.get(id)!;
    return { policyId: id, defaultPolicy: p.defaultPolicy, applied: (p.rows[0]?.effectiveFrom ?? '9999') <= today(), effectiveTo: p.effectiveTo,
      endReason: p.endReason, endedBy: p.effectiveTo ? 'demo' : null, endedAt: null, current: atPolicy(id, today()), versions: [...p.rows] };
  };
  const find = (id: number) => {
    const p = versions.get(id);
    if (!p) throw new ApiError(404, '정책을 찾을 수 없어요');
    return p;
  };
  // 메모리 구현은 대상 조건을 평가하지 않으므로, 조건 없는 사용 중 정책이 남아 있을 때만 모두가 걸린다고 본다.
  const check = (id: number, d: string): EndCheck => {
    const p = find(id);
    const others = [...versions.entries()].filter(([oid, o]) => oid !== id && (o.effectiveTo === null || o.effectiveTo > d));
    const everyone = others.some(([oid]) => { const v = atPolicy(oid, d); return v !== null && v.active && v.target === null; });
    const message = !p.defaultPolicy ? null
      : others.length === 0 ? '정책이 하나뿐이라 기본 정책을 지울 수 없어요. 다른 정책을 먼저 만들어 주세요'
        : everyone ? null : `${d} 기준으로 남은 정책 어디에도 안 걸리는 재직 사원이 있어 기본 정책을 지울 수 없어요`;
    return { date: d, policyId: id, defaultPolicy: p.defaultPolicy, allowed: message === null, message, uncovered: { date: d, count: 0, people: [] } };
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
  const hasDefault = () => [...versions.values()].some((p) => p.defaultPolicy && p.effectiveTo === null);
  return {
    list: async () => ({ today: today(), minEffectiveFrom, hasDefault: hasDefault(), policies: [...versions.keys()].map(view) }),
    create: async (req) => {
      const err = validatePolicy(req, false, minEffectiveFrom);
      if (err) throw new ApiError(400, err);
      const id = ++seq;
      versions.set(id, { defaultPolicy: false, rows: [], effectiveTo: null, endReason: null });
      return save(id, req);
    },
    createDefault: async (req) => {
      if (hasDefault()) throw new ApiError(409, '기본 정책이 이미 있어요');
      const err = validatePolicy(req, true, minEffectiveFrom);
      if (err) throw new ApiError(400, err);
      const lastEnd = [...versions.values()].filter((p) => p.defaultPolicy).map((p) => p.effectiveTo!).sort().pop();
      if (lastEnd && req.effectiveFrom < lastEnd) throw new ApiError(400, `적용 시작일은 이전 기본 정책의 종료일(${lastEnd}) 이후로 골라 주세요`);
      const id = ++seq;
      versions.set(id, { defaultPolicy: true, rows: [], effectiveTo: null, endReason: null });
      return save(id, req);
    },
    change: async (id, req) => {
      if (find(id).effectiveTo) throw new ApiError(409, '종료된 정책은 바꿀 수 없어요');
      return save(id, req);
    },
    end: async (id, effectiveTo, reason) => {
      const p = find(id);
      if (p.effectiveTo) throw new ApiError(409, `이미 ${p.effectiveTo} 부터 종료된 정책이에요`);
      if (!view(id).applied) throw new ApiError(409, '아직 적용 전인 정책은 종료하지 않고 삭제해요');
      if (!DATE.test(effectiveTo)) throw new ApiError(400, '종료일을 골라 주세요');
      if (minEffectiveFrom && effectiveTo < minEffectiveFrom) throw new ApiError(400, `종료일은 마감된 근태 월 이전으로 둘 수 없어요. ${minEffectiveFrom} 이후로 골라 주세요`);
      if (effectiveTo <= p.rows[0].effectiveFrom) throw new ApiError(400, `종료일은 처음 적용 시작일(${p.rows[0].effectiveFrom}) 뒤로 골라 주세요`);
      const c = check(id, effectiveTo);
      if (!c.allowed) throw new ApiError(409, c.message ?? '종료할 수 없어요');
      p.effectiveTo = effectiveTo;
      p.endReason = reason?.trim() || null;
      return view(id);
    },
    remove: async (id) => {
      const p = find(id);
      if (view(id).applied) throw new ApiError(409, '이미 적용된 적이 있는 정책은 지울 수 없어요. 종료일을 정해 끝내 주세요');
      const c = check(id, p.rows[0].effectiveFrom);
      if (!c.allowed) throw new ApiError(409, c.message ?? '지울 수 없어요');
      versions.delete(id);
    },
    endCheck: async (id, date) => {
      const p = find(id);
      return check(id, date ?? (view(id).applied ? today() : p.rows[0].effectiveFrom));
    },
    uncovered: async (date) => ({ date: date ?? today(), count: 0, people: [] }),
    applied: async (empId, date) => {
      const d = date ?? today();
      const cands = [...versions.entries()].map(([id, p]) => ({ id, p, v: atPolicy(id, d) }))
        .filter((c) => c.v && c.v.active);
      const hit = cands.filter((c) => !c.p.defaultPolicy && c.v!.target === null)
        .sort((a, b) => (a.v!.priority ?? 0) - (b.v!.priority ?? 0) || a.id - b.id)[0] ?? cands.find((c) => c.p.defaultPolicy);
      if (!hit) return { empId, date: d, policyId: null, defaultPolicy: false, version: null };
      return { empId, date: d, policyId: hit.id, defaultPolicy: hit.p.defaultPolicy, version: hit.v! };
    },
  };
}

export const recordPolicyApi = import.meta.env.VITE_API === 'mock' ? createMockRecordPolicyApi() : httpRecordPolicyApi;
