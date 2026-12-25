/**
 * 인사발령 API (#59 백엔드, #60 화면·일괄 발령). 백엔드: backend/ AppointmentController (Spring).
 * 응답 형식은 backend AppointmentDtos 와 같다. 날짜는 YYYY-MM-DD.
 * 발령유형은 공통코드(APPOINTMENT_TYPE)이고, 입력 칸은 코드의 처리방식(sysType), 사유 필수 여부는 코드의 사유 규칙(#142)이 정한다.
 * 사유 규칙 근거: 근로기준법 제23조 제1항(전직·휴직·징벌의 정당한 이유), 제27조(해고사유 서면통지). 실제 검사는 서버가 한다.
 */
import { APPT_DEFAULT_RULES, CODES } from '../data/codes';
import type { Code } from './codes';
import { toCreateBody, validateEmployee, type EmployeeCreate } from './employees';
import { call } from './http';
import { ApiError } from './types';

/** 발령유형 처리방식(백엔드 CodeSysTypes.AppointmentType). 발령코드는 관리자가 더할 수 있고 로직은 이 값을 본다. */
export type ApptSysType = 'HIRE' | 'TRANSFER' | 'GRADE_CHANGE' | 'TITLE_CHANGE' | 'LEAVE' | 'RETURN' | 'RETIREMENT' | 'RECORD_ONLY';

/**
 * 화면에서 등록하는 발령코드. #446부터 입사 처리방식도 고를 수 있다: 신규 입사자 정보와 함께 사원을 만들거나(채용 → 발령),
 * 인사정보에서 이미 등록한 사원을 골라 입사 발령을 낸다.
 */
export const registerTypes = (codes: Code[]) => codes;

/** 처리방식마다 입력하는 이후 값(백엔드 CodeSysTypes.AppointmentType.changes 와 같다). */
export const typeFields = (sysType: string | null | undefined) => ({
  dept: sysType === 'TRANSFER' || sysType === 'HIRE',
  grade: sysType === 'GRADE_CHANGE' || sysType === 'HIRE',
  title: sysType === 'TITLE_CHANGE' || sysType === 'HIRE',
  leave: sysType === 'LEAVE',
  retireReason: sysType === 'RETIREMENT',
});

/** 사유가 필수인데 비었을 때의 문구(백엔드 AppointmentTypeRules.Effective.missingMessage 와 같다). */
export const reasonMissingMessage = (t: Pick<Code, 'lawRef'> | undefined) => `발령 사유를 입력해 주세요${t?.lawRef ? `(${t.lawRef})` : ''}`;

/** 사유란 이름. 필수면 '발령 사유 (근거)', 선택이면 '발령 사유 (선택)', 조건부면 언제 필수인지 적는다. */
export function reasonLabel(t: Pick<Code, 'reasonRule' | 'lawRef'> | undefined): string {
  const law = t?.lawRef ? `, ${t.lawRef}` : '';
  if (t?.reasonRule === 'REQUIRED') return t.lawRef ? `발령 사유 (${t.lawRef})` : '발령 사유 (필수)';
  if (t?.reasonRule === 'CONDITIONAL') return `발령 사유 (직급 하향·직책 해제·해고면 필수${law})`;
  return '발령 사유 (선택)';
}

/** 재직상태(백엔드 appointment.EmpStatus). */
export type ApptEmpStatus = 'ACTIVE' | 'ON_LEAVE' | 'RETIRED';
export const APPT_STATUS_LABEL: Record<ApptEmpStatus, string> = { ACTIVE: '재직', ON_LEAVE: '휴직', RETIRED: '퇴직' };
export interface Snapshot { deptId: number | null; jobGradeCode: string | null; jobTitleCode: string | null; status: ApptEmpStatus | null }

export interface AppointmentView {
  apptId: number; apptNo: string; apptTypeCode: string; empId: number; effectiveDate: string;
  before: Snapshot; after: Snapshot; reason: string | null; leaveStartDate: string | null; leaveEndDate: string | null;
  /** 퇴직 처리방식 발령의 퇴직사유 코드(RETIREMENT_REASON) */
  retireReasonCode?: string | null;
  /** 휴직 기간이 있는 발령의 휴직 유형 코드(LEAVE_OF_ABSENCE_TYPE, #115) */
  leaveTypeCode?: string | null;
  confirmed: boolean; confirmedAt: string | null; createdAt: string; updatedAt: string;
  /** 이 발령이 취소 발령이면 원 발령 ID */
  cancelOfApptId: number | null;
  /** 이 발령을 되돌리는 취소 발령 ID(미확정 포함) */
  cancelledByApptId: number | null;
  /** 신규 입사자 정보와 함께 사원을 만든 입사 발령(#446). 확정 전에 지우면 사원도 지워진다. */
  newHire?: boolean;
}

/**
 * 신규 입사자 정보(#446). 사원 등록(EmployeeCreate)의 근로자 명부 항목 중 이 화면에서 받는 것.
 * 입사일은 발령일, 소속·직급·직책은 발령 칸 값이다(확정 때 반영). 주민등록번호는 받지 않는다(인사정보의 보호 흐름에서 입력).
 * 연락처(전화) 칸은 사원 정보에 아직 없어서 받지 않는다.
 */
export interface NewHireInput {
  name: string; gender: '' | 'M' | 'F'; birthDate: string; siteCode: string; employmentTypeCode: string;
  workLocationCode: string; address: string; jobDescription: string; workEmail: string;
  /** 계약기간. 기간제 고용형태(isFixedTermType)일 때만 입력받는다 */
  contractStartDate: string; contractEndDate: string;
}

/** 고용형태 처리방식이 기간제인지(백엔드 CodeSysTypes.EmploymentType.fixedTerm 과 같다). */
export const isFixedTermType = (sysType: string | null | undefined) => sysType === 'FIXED_TERM' || sysType === 'FIXED_TERM_PART_TIME';

export const emptyNewHire = (): NewHireInput => ({
  name: '', gender: '', birthDate: '', siteCode: 'S01', employmentTypeCode: '', workLocationCode: '', address: '', jobDescription: '', workEmail: '',
  contractStartDate: '', contractEndDate: '',
});

/** 서버 EmployeeCreateRequest 형식(입사일 = 발령일, 소속·직급·직책·주민등록번호 없음). */
export function toNewHireEmployee(n: NewHireInput, effectiveDate: string): EmployeeCreate {
  return {
    siteCode: n.siteCode.trim().toUpperCase(), name: n.name, gender: n.gender, birthDate: n.birthDate, address: n.address,
    careerHistory: null, jobDescription: n.jobDescription, jobFamilyCode: null, hireDate: effectiveDate, renewalDate: null,
    contractStartDate: n.contractStartDate || null, contractEndDate: n.contractEndDate || null, employmentTypeCode: n.employmentTypeCode, weeklyContractMinutes: null,
    workLocationCode: n.workLocationCode || null, employmentNote: null, otherNote: null, deptId: null, jobGradeCode: null,
    jobTitleCode: null, rrn: null, workEmail: n.workEmail.trim() || null,
  };
}

/**
 * 신규 입사자 입력 검사: 사원 등록 규칙(validateEmployee) + 입사 발령은 부서·직급 필수(서버 AppointmentService.resolve 와 같음).
 * employmentSysType 은 고른 고용형태의 처리방식이다(기간제면 계약기간 필수).
 */
export function validateNewHire(n: NewHireInput, i: AppointmentInput, employmentSysType?: string | null): string | null {
  const err = validateEmployee(toNewHireEmployee(n, i.effectiveDate));
  if (err) return err;
  // 기간제법 제2조 제1호: 기간제근로자는 기간의 정함이 있는 근로계약 → 계약기간 필수(서버 EmployeeService.validate 와 같음)
  if (isFixedTermType(employmentSysType) && (!n.contractStartDate || !n.contractEndDate)) return '기간제 근로자는 계약기간(시작일·종료일)을 입력해 주세요';
  if (n.contractEndDate && !n.contractStartDate) return '계약 종료일을 쓰려면 계약 시작일도 입력해 주세요';
  if (n.birthDate >= i.effectiveDate) return '생년월일은 입사일(발령일)보다 앞이어야 해요';
  if (i.afterDeptId === null) return '입사 발령은 소속 부서를 선택해 주세요';
  if (!i.afterJobGradeCode) return '입사 발령은 직급을 선택해 주세요';
  return null;
}

/** 채용 모듈의 합격자 정보(나중에 채용 모듈이 정한다). 이 화면 입력을 미리 채우는 데 쓰는 항목만. */
export interface ApplicantForHire {
  name: string; birthDate?: string | null; gender?: 'M' | 'F' | null; address?: string | null;
  jobDescription?: string | null; employmentTypeCode?: string | null; siteCode?: string | null;
}

/**
 * 채용 모듈 연결점(#446): 합격자 정보로 신규 입사자 입력을 미리 채운다. 지금은 화면에서 쓰지 않는다.
 * 회사 이메일은 입사 뒤 회사가 정하는 값이라 비워 둔다(지원서의 개인 이메일을 옮기지 않는다).
 */
export function hireDraftFromApplicant(a: ApplicantForHire): NewHireInput {
  return {
    ...emptyNewHire(),
    name: a.name.trim(), birthDate: a.birthDate ?? '', gender: a.gender ?? '', address: a.address?.trim() ?? '',
    jobDescription: a.jobDescription?.trim() ?? '', employmentTypeCode: a.employmentTypeCode ?? '', siteCode: a.siteCode ?? 'S01',
  };
}

export interface AppointmentInput {
  apptTypeCode: string; effectiveDate: string;
  afterDeptId: number | null; afterJobGradeCode: string | null; afterJobTitleCode: string | null;
  reason: string; leaveStartDate: string | null; leaveEndDate: string | null;
  /** 퇴직 처리방식만. 해고(처리방식 DISMISSAL)면 조건부 사유 규칙이 사유를 요구한다 */
  retireReasonCode?: string | null;
  /** 휴직 처리방식만. 휴직 유형(LEAVE_OF_ABSENCE_TYPE, #115) — 연차 출근율 처리를 가른다 */
  leaveTypeCode?: string | null;
}

/** 휴직 유형 공통코드 그룹(V078, #115). 백엔드 CodeGroups.LEAVE_OF_ABSENCE_TYPE 와 같다. */
export const LEAVE_OF_ABSENCE_TYPE = 'LEAVE_OF_ABSENCE_TYPE';

export interface AppointmentFilter { confirmed: boolean | null; type: string; from: string; to: string; deptId: number | null }

export interface BulkItemResult { empId: number; ok: boolean; appointment: AppointmentView | null; error: string | null }
export interface BulkResult { succeeded: number; failed: number; items: BulkItemResult[] }

export interface AppointmentApi {
  search(f: AppointmentFilter): Promise<AppointmentView[]>;
  /** 사원 발령 이력. 일반 사원은 본인 것·확정분만 온다(서버 검사). */
  byEmployee(empId: number): Promise<AppointmentView[]>;
  confirm(apptId: number): Promise<AppointmentView>;
  /** 취소 발령(미확정)을 만든다. 확정해야 반영된다. 사유 필수 여부는 회사 설정(기본 필수)을 서버가 본다. */
  cancel(apptId: number, reason: string | null): Promise<AppointmentView>;
  /** 미확정 발령 삭제 */
  remove(apptId: number): Promise<void>;
  /** 등록(한 명이어도 이것을 쓴다). confirm 이면 바로 확정. 실패한 사원만 되돌리고 사원별 결과를 준다. */
  bulk(empIds: number[], input: AppointmentInput, confirm: boolean): Promise<BulkResult>;
  /** 신규 입사자 사원 + 미확정 입사 발령을 한 묶음으로 저장(#446). 사번은 서버가 매긴다. */
  newHire(employee: EmployeeCreate, input: AppointmentInput): Promise<AppointmentView>;
}

/** 원 발령의 취소 상태. 취소 발령이 확정돼야 '취소됨'. 조회 조건 때문에 취소 발령이 목록에 없으면 상태를 단정하지 않는다. */
export const cancelLabel = (rows: AppointmentView[], cancelApptId: number) => {
  const c = rows.find((r) => r.apptId === cancelApptId);
  return c === undefined ? '취소 발령 있음' : c.confirmed ? '취소됨' : '취소 대기';
};

/** 일괄 발령 한 번의 최대 인원(백엔드 BulkAppointmentRequest @Size 와 같다). */
export const BULK_MAX = 200;

/**
 * 입력 검사. type 은 고른 발령코드(처리방식·사유 규칙). 사유는 규칙이 필수(REQUIRED)일 때만 여기서 막고,
 * 조건부(직급 하향·직책 해제·해고 퇴직)는 이전 값이 필요해 서버가 판단한다.
 */
export function validateAppointment(i: AppointmentInput, type: Code | undefined): string | null {
  if (!i.apptTypeCode) return '발령 유형을 선택해 주세요';
  if (!type) return `없는 발령 유형이에요: ${i.apptTypeCode}`;
  if (!i.effectiveDate) return '발령일을 입력해 주세요';
  if (type.reasonRule === 'REQUIRED' && !i.reason.trim()) return reasonMissingMessage(type);
  if (i.reason.trim().length > 1000) return '발령 사유는 1000자 이내로 써 주세요';
  const f = typeFields(type.sysType);
  if (type.sysType === 'TRANSFER' && i.afterDeptId === null) return '전보할 부서를 선택해 주세요';
  if (type.sysType === 'GRADE_CHANGE' && !i.afterJobGradeCode) return '발령 직급을 선택해 주세요';
  if (f.leave) {
    if (!i.leaveTypeCode) return '휴직 발령은 휴직 유형을 선택해 주세요';
    if (!i.leaveStartDate || !i.leaveEndDate) return '휴직 발령은 휴직 시작일과 종료 예정일을 입력해 주세요';
    if (i.leaveStartDate < i.effectiveDate) return '휴직 시작일은 발령일 이후여야 해요';
    if (i.leaveEndDate < i.leaveStartDate) return '휴직 종료 예정일은 휴직 시작일 이후여야 해요';
  }
  return null;
}

/** 처리방식이 바꾸지 않는 항목은 비워서 보낸다(서버가 이전 값을 옮긴다). 빈 사유는 보낼 때 null 이 된다. */
export function toAppointmentBody(i: AppointmentInput, sysType: string | null | undefined): AppointmentInput {
  const f = typeFields(sysType);
  return {
    apptTypeCode: i.apptTypeCode,
    effectiveDate: i.effectiveDate,
    afterDeptId: f.dept ? i.afterDeptId : null,
    afterJobGradeCode: f.grade ? i.afterJobGradeCode || null : null,
    afterJobTitleCode: f.title ? i.afterJobTitleCode || null : null,
    reason: i.reason.trim(),
    leaveStartDate: f.leave ? i.leaveStartDate : null,
    leaveEndDate: f.leave ? i.leaveEndDate : null,
    retireReasonCode: f.retireReason ? i.retireReasonCode || null : null,
    leaveTypeCode: f.leave ? i.leaveTypeCode || null : null,
  };
}

export function searchQuery(f: AppointmentFilter) {
  const p = new URLSearchParams();
  if (f.confirmed !== null) p.set('confirmed', String(f.confirmed));
  if (f.type) p.set('type', f.type);
  if (f.from) p.set('from', f.from);
  if (f.to) p.set('to', f.to);
  if (f.deptId !== null) p.set('deptId', String(f.deptId));
  const s = p.toString();
  return s ? `?${s}` : '';
}

/** 빈 사유는 null 로 보낸다(DB CHECK: NULL 이거나 공백 아님). */
const wire = (i: AppointmentInput) => ({ ...i, reason: i.reason.trim() || null, retireReasonCode: i.retireReasonCode || null, leaveTypeCode: i.leaveTypeCode || null });

/** 서버 API. bulk 의 input 은 화면이 toAppointmentBody 로 처리방식에 맞게 정리한 값이다. */
export const httpAppointmentApi: AppointmentApi = {
  search: (f) => call('GET', `/appointments${searchQuery(f)}`),
  byEmployee: (empId) => call('GET', `/employees/${empId}/appointments`),
  confirm: (apptId) => call('POST', `/appointments/${apptId}/confirm`),
  cancel: (apptId, reason) => call('POST', `/appointments/${apptId}/cancel`, { reason: reason?.trim() || null }),
  remove: async (apptId) => { await call('DELETE', `/appointments/${apptId}`); },
  bulk: (empIds, input, confirm) => call('POST', '/appointments/bulk', { empIds, appointment: wire(input), confirm }),
  newHire: (employee, input) => call('POST', '/appointments/new-hire', { employee: toCreateBody(employee), appointment: wire(input) }),
};

/** 데모 발령코드(시드 APPOINTMENT_TYPE + 처리방식 기본 사유 규칙) */
const demoApptTypes = () => CODES.filter((c) => c.groupCode === 'APPOINTMENT_TYPE')
  .map((c) => ({ ...c, ...(APPT_DEFAULT_RULES[c.sysType ?? ''] ?? { reasonRule: 'OPTIONAL', lawRef: null }) }));

/**
 * 데모·테스트용 메모리 구현. 서버 규칙 중 화면 확인에 필요한 것만 흉내 낸다
 * (사원 존재, 사유 필수 규칙(REQUIRED만), 취소 사유 필수(회사 설정 기본값), 취소 대상은 확정분만, 확정분 삭제 불가).
 * 이후 값 계산·소속 반영·조건부 사유 판단은 하지 않는다. types 를 빼면 시드 발령코드를 쓴다.
 */
export function createMockAppointmentApi(seed: AppointmentView[] = [], knownEmpIds?: number[], types: Code[] = demoApptTypes()): AppointmentApi {
  let rows = structuredClone(seed);
  let seq = rows.reduce((m, r) => Math.max(m, r.apptId), 0);
  let empSeq = 900000;
  const now = () => new Date().toISOString().slice(0, 19);
  const find = (id: number) => {
    const a = rows.find((r) => r.apptId === id);
    if (!a) throw new ApiError(404, '발령이 없어요');
    return a;
  };
  const make = (empId: number, input: AppointmentInput, cancelOf: number | null = null): AppointmentView => {
    if (knownEmpIds && !knownEmpIds.includes(empId)) throw new ApiError(404, `사원이 없어요: ${empId}`);
    const type = types.find((t) => t.code === input.apptTypeCode && t.active);
    const err = cancelOf === null ? validateAppointment(input, type)
      : !input.reason.trim() ? '발령 사유를 입력해 주세요' : null;   // 취소 사유: 회사 설정 기본값(필수)
    if (err) throw new ApiError(400, err);
    const b = cancelOf === null ? toAppointmentBody(input, type?.sysType) : input;
    const none: Snapshot = { deptId: null, jobGradeCode: null, jobTitleCode: null, status: null };
    const v: AppointmentView = {
      apptId: ++seq, apptNo: `A-${String(seq).padStart(5, '0')}`, apptTypeCode: input.apptTypeCode, empId,
      effectiveDate: b.effectiveDate, before: none,
      after: { deptId: b.afterDeptId, jobGradeCode: b.afterJobGradeCode, jobTitleCode: b.afterJobTitleCode, status: null },
      reason: b.reason.trim() || null, leaveStartDate: b.leaveStartDate, leaveEndDate: b.leaveEndDate, confirmed: false, confirmedAt: null,
      createdAt: now(), updatedAt: now(), cancelOfApptId: cancelOf, cancelledByApptId: null, retireReasonCode: b.retireReasonCode ?? null,
      leaveTypeCode: b.leaveTypeCode ?? null,
    };
    rows.push(v);
    return v;
  };
  const confirm = (id: number) => {
    const a = find(id);
    if (a.confirmed) throw new ApiError(409, '이미 확정된 발령이에요');
    a.confirmed = true;
    a.confirmedAt = now();
    return structuredClone(a);
  };
  const sorted = (l: AppointmentView[]) => [...l].sort((x, y) => (x.effectiveDate < y.effectiveDate ? -1 : x.effectiveDate > y.effectiveDate ? 1 : x.apptId - y.apptId));
  return {
    search: async (f) => structuredClone(sorted(rows.filter((a) =>
      (f.confirmed === null || a.confirmed === f.confirmed) && (!f.type || a.apptTypeCode === f.type)
      && (!f.from || a.effectiveDate >= f.from) && (!f.to || a.effectiveDate <= f.to)
      && (f.deptId === null || a.before.deptId === f.deptId || a.after.deptId === f.deptId)))),
    byEmployee: async (empId) => structuredClone(sorted(rows.filter((a) => a.empId === empId))),
    confirm: async (id) => confirm(id),
    cancel: async (id, reason) => {
      const a = find(id);
      if (!a.confirmed) throw new ApiError(409, '미확정 발령은 취소 대신 삭제해 주세요');
      if (a.cancelledByApptId !== null) throw new ApiError(409, '이미 취소 발령이 있어요');
      const c = make(a.empId, { apptTypeCode: a.apptTypeCode, effectiveDate: a.effectiveDate, afterDeptId: null, afterJobGradeCode: null, afterJobTitleCode: null, reason: reason ?? '', leaveStartDate: a.leaveStartDate, leaveEndDate: a.leaveEndDate, leaveTypeCode: a.leaveTypeCode ?? null }, a.apptId);
      a.cancelledByApptId = c.apptId;
      return structuredClone(c);
    },
    remove: async (id) => {
      const a = find(id);
      if (a.confirmed) throw new ApiError(409, '확정된 발령은 삭제할 수 없어요. 취소 발령을 등록해 주세요');
      rows = rows.filter((r) => r.apptId !== id);
      for (const r of rows) if (r.cancelledByApptId === id) r.cancelledByApptId = null;
    },
    newHire: async (employee, input) => {
      const type = types.find((t) => t.code === input.apptTypeCode && t.active);
      if (type?.sysType !== 'HIRE') throw new ApiError(400, '신규 입사자는 입사 처리방식 발령으로만 등록할 수 있어요');
      const err = validateEmployee(employee);
      if (err) throw new ApiError(400, err);
      const empId = ++empSeq;
      knownEmpIds?.push(empId);
      const v = make(empId, input);
      v.newHire = true;
      return structuredClone(v);
    },
    bulk: async (empIds, input, doConfirm) => {
      const items: BulkItemResult[] = [];
      for (const empId of [...new Set(empIds)]) {
        try {
          const c = make(empId, input);
          items.push({ empId, ok: true, appointment: doConfirm ? confirm(c.apptId) : structuredClone(c), error: null });
        } catch (e) {
          items.push({ empId, ok: false, appointment: null, error: e instanceof Error ? e.message : '처리하지 못했어요' });
        }
      }
      const ok = items.filter((i) => i.ok).length;
      return { succeeded: ok, failed: items.length - ok, items };
    },
  };
}

export const appointmentApi: AppointmentApi = import.meta.env.VITE_API === 'mock' ? createMockAppointmentApi() : httpAppointmentApi;
