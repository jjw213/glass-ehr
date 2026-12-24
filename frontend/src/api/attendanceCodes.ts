/**
 * 근태코드 API (#143). 백엔드: backend/ AttendanceCodeController. 응답 형식은 AttendanceCodeDtos 와 같다.
 * 설계: docs/attendance-code-design.md. 사용처 보기는 공통코드 API(codeApi.usages)를 그대로 쓴다.
 */
import { ATTENDANCE_CODES } from '../data/attendanceCodes';
import { IN_USE_MESSAGE, validateCode, type UsageTable } from './codes';
import { call } from './http';
import { ApiError } from './types';

export type AttendanceGroup = 'LEAVE_TYPE' | 'ATTENDANCE_TYPE';
export const ATTENDANCE_GROUPS: { group: AttendanceGroup; label: string }[] = [
  { group: 'LEAVE_TYPE', label: '휴가 종류' },
  { group: 'ATTENDANCE_TYPE', label: '근태 구분' },
];

/** 그룹별 처리방식. 백엔드 AttendanceCodeService.PROCESS_TYPES, DB CHECK ck_common_code_process 와 같다. */
export const PROCESS_TYPES: Record<AttendanceGroup, { value: string; label: string }[]> = {
  LEAVE_TYPE: [
    { value: 'ANNUAL', label: '연차' }, { value: 'STATUTORY', label: '법정휴가' },
    { value: 'COMPANY', label: '회사 약정휴가' }, { value: 'UNPAID', label: '무급휴가' },
  ],
  ATTENDANCE_TYPE: [
    // 근무 인정 구분(#373, V116). 동작은 코드별 속성(work: 근무 인정 방식·단위·기록 면제 등)이 정한다.
    { value: 'WORK', label: '근무 인정(코드 속성대로)' },
    // 근태 예외 신청 구분(#286, V103). 근태 예외 신청 화면에서 고른다.
    { value: 'ABSENT', label: '결근(예외 신청)' }, { value: 'LATE', label: '지각(예외 신청)' },
    { value: 'EARLY_LEAVE', label: '조퇴(예외 신청)' }, { value: 'OUTING', label: '외출(예외 신청)' },
  ],
};
/** 화면에서 추가할 수 있는 휴가 처리방식. 연차·법정휴가는 기본 코드만(백엔드 USER_LEAVE_PROCESS_TYPES). */
export const USER_LEAVE_PROCESS_TYPES = ['COMPANY', 'UNPAID'];

export const processLabel = (group: AttendanceGroup, value: string) =>
  PROCESS_TYPES[group].find((p) => p.value === value)?.label ?? value;

/** 법정 기준값(legal_rate, 조회일 기준). value=null 이면 아직 등록되지 않았다. 화면에서 고치지 않는다. */
export interface LegalValue { itemCode: string; label: string; value: number | null; unit: string; effectiveFrom: string | null }

/**
 * 휴가 종류 상세 설정.
 * @property paid null = 법정휴가(유급 기간은 legalValues)
 * @property annualLimitDays null = 한도 없음
 * @property unitQuarterDay 반반차(2시간) 허용(#162)
 * @property displayName 팀원(본인·결재선·인사담당자 밖)에게 보일 이름. null = 실제 이름(#162)
 * @property hideReason 신청 사유를 결재선 밖 사람에게 숨김(#162)
 * @property minConsecutiveDays·maxConsecutiveDays 한 번(이어진 신청 포함)에 쓰는 휴가일 수 제한. null = 제한 없음.
 *   회사 운영 설정이고 법정 수치가 아니다(법정 일수는 legalValues)
 */
export interface LeaveDetail {
  unitDay: boolean; unitHalfDay: boolean; unitHour: boolean; paid: boolean | null; proofRequired: boolean;
  annualLimitDays: number | null; genderLimit: 'F' | 'M' | null; legalBasis: string | null; legalValues: LegalValue[];
  unitQuarterDay: boolean; displayName: string | null; hideReason: boolean;
  minConsecutiveDays: number | null; maxConsecutiveDays: number | null;
}
/** 근무 인정 방식(백엔드 WorkRecognition). */
export type WorkRecognition = 'SCHEDULE' | 'RECORD' | 'NONE';
export const WORK_RECOGNITIONS: { value: WorkRecognition; label: string; hint: string }[] = [
  { value: 'SCHEDULE', label: '근무일정대로 인정', hint: '출퇴근 기록과 관계없이 그날 근무일정 시간을 근무로 봐요(간주)' },
  { value: 'RECORD', label: '출퇴근 기록대로', hint: '출퇴근 기록으로 계산한 시간만 근무로 봐요' },
  { value: 'NONE', label: '근무로 보지 않음', hint: '근무 시간에 넣지 않아요' },
];
export const workRecognitionLabel = (v: string) => WORK_RECOGNITIONS.find((w) => w.value === v)?.label ?? v;

/**
 * 근태 구분(처리방식 WORK) 코드별 속성(#373). 백엔드 AttendanceCodeDtos.WorkDetail 과 같다.
 * @property recordExempt 출퇴근 기록 면제(미출근·퇴근 누락으로 표시하지 않음)
 * @property displayName 근태 현황·근태표 칸 이름. null = 코드명
 */
export interface WorkDetail {
  workRecognition: WorkRecognition; unitDay: boolean; unitHalfDay: boolean; unitHour: boolean; recordExempt: boolean;
  approvalRequired: boolean; proofRequired: boolean; placeRequired: boolean; displayName: string | null;
}
/**
 * @property sameNameActiveElsewhere 같은 이름 코드가 다른 그룹(휴가 종류↔근태 구분)에서도 사용 중(#373 경고).
 *   훈련·공민권 행사·건강검진은 회사가 한쪽만 켜서 쓴다.
 */
export interface AttendanceCode {
  groupCode: string; code: string; name: string; description: string | null; sortOrder: number; active: boolean;
  system: boolean; processType: string; inUse: boolean; usageCount: number; leave: LeaveDetail | null;
  work: WorkDetail | null; sameNameActiveElsewhere: boolean;
}
export type LeaveDetailInput = Pick<LeaveDetail, 'unitDay' | 'unitHalfDay' | 'unitHour' | 'paid' | 'proofRequired' | 'annualLimitDays'
  | 'unitQuarterDay' | 'displayName' | 'hideReason' | 'minConsecutiveDays' | 'maxConsecutiveDays'>;
export interface AttendanceCodeUpdate {
  name: string; description: string | null; sortOrder: number; active: boolean; processType: string; leave: LeaveDetailInput | null;
  /** 근태 구분(처리방식 WORK)일 때만 둔다(#373). */
  work?: WorkDetail | null;
}
export interface AttendanceCodeCreate extends AttendanceCodeUpdate { code: string }

export interface AttendanceCodeApi {
  list(group: AttendanceGroup): Promise<AttendanceCode[]>;
  create(group: AttendanceGroup, input: AttendanceCodeCreate): Promise<AttendanceCode>;
  update(group: AttendanceGroup, code: string, input: AttendanceCodeUpdate): Promise<AttendanceCode>;
  remove(group: AttendanceGroup, code: string): Promise<void>;
}

const enc = encodeURIComponent;
export const httpAttendanceCodeApi: AttendanceCodeApi = {
  list: (group) => call('GET', `/attendance-codes/${enc(group)}`),
  create: (group, input) => call('POST', `/attendance-codes/${enc(group)}`, input),
  update: (group, code, input) => call('PUT', `/attendance-codes/${enc(group)}/${enc(code)}`, input),
  remove: (group, code) => call('DELETE', `/attendance-codes/${enc(group)}/${enc(code)}`),
};

/** 휴가 상세 설정 입력 검사. 백엔드 LeaveDetailRequest·AttendanceCodeService 와 같은 규칙(서버도 다시 검사한다). */
export function validateLeave(processType: string, d: LeaveDetailInput, system: boolean): string | null {
  if (!d.unitDay && !d.unitHalfDay && !d.unitQuarterDay && !d.unitHour) return '사용 단위를 하나 이상 골라 주세요';
  if ((d.displayName?.trim().length ?? 0) > 50) return '표시 이름은 50자 이내로 써 주세요';
  const days = (n: number | null, label: string) => {
    if (n === null) return null;
    if (!Number.isFinite(n) || n < 0.5) return `${label}는 0.5일 이상이어야 해요`;
    if (n > 366) return `${label}는 366일 이하여야 해요`;
    if (Math.round(n * 10) !== n * 10) return `${label}는 소수 첫째 자리까지 써 주세요`;
    return null;
  };
  const consec = days(d.minConsecutiveDays, '최소 연속 사용 일수') ?? days(d.maxConsecutiveDays, '최대 연속 사용 일수');
  if (consec) return consec;
  if (d.minConsecutiveDays !== null && d.maxConsecutiveDays !== null && d.minConsecutiveDays > d.maxConsecutiveDays) {
    return '최소 연속 사용 일수는 최대 연속 사용 일수보다 클 수 없어요';
  }
  if (system) return null;   // 기본 코드의 유급 여부·한도는 바꾸지 않는다
  if (d.paid === null) return '유급 여부를 정해 주세요';
  if (processType === 'UNPAID' && d.paid) return '무급휴가는 유급으로 둘 수 없어요';
  return days(d.annualLimitDays, '연간 한도');
}

/** 근태 구분 속성 입력 검사. 백엔드 WorkDetailRequest·AttendanceCodeService.saveWork 와 같은 규칙. */
export function validateWork(d: WorkDetail): string | null {
  if (!WORK_RECOGNITIONS.some((w) => w.value === d.workRecognition)) return '근무 인정 방식을 골라 주세요';
  if (!d.unitDay && !d.unitHalfDay && !d.unitHour) return '사용 단위(종일·반일·시간)를 하나 이상 골라 주세요';
  if ((d.displayName?.trim().length ?? 0) > 50) return '표시 이름은 50자 이내로 써 주세요';
  return null;
}

const clean = (s: string | null) => (s && s.trim() ? s.trim() : null);
/** 표시 이름·사유 숨김·반반차·연속 일수(#162). 기본 코드도 회사가 정한다(백엔드 AttendanceCodeService.applyUsage). */
const usage = (d: LeaveDetailInput) => ({
  unitQuarterDay: d.unitQuarterDay, displayName: clean(d.displayName), hideReason: d.hideReason,
  minConsecutiveDays: d.minConsecutiveDays, maxConsecutiveDays: d.maxConsecutiveDays,
});

/** 브라우저 안의 가짜 백엔드. 새로 고치면 시드로 돌아간다. usages 는 `그룹/코드` → 사용처 테이블(공통코드 데모와 같은 키). */
export function createMockAttendanceCodeApi(opts: { usages?: Record<string, UsageTable[]> } = {}): AttendanceCodeApi {
  let codes = structuredClone(ATTENDANCE_CODES);
  const usages = opts.usages ?? {};
  const count = (g: string, code: string) => (usages[`${g}/${code}`] ?? []).reduce((n, t) => n + t.count, 0);
  const withUsage = (c: AttendanceCode): AttendanceCode => {
    const usageCount = count(c.groupCode, c.code);
    // 같은 이름 코드를 다른 그룹에서도 켰는지(#373, 백엔드 activeNamesInOtherGroup).
    const sameNameActiveElsewhere = c.active
      && codes.some((o) => o.groupCode !== c.groupCode && o.active && o.name.trim() === c.name.trim());
    return { ...structuredClone(c), inUse: usageCount > 0, usageCount, sameNameActiveElsewhere };
  };
  const find = (g: string, code: string) => {
    const found = codes.find((c) => c.groupCode === g && c.code === code);
    if (!found) throw new ApiError(404, `코드가 없어요: ${g}/${code}`);
    return found;
  };
  const check = (err: string | null) => { if (err) throw new ApiError(400, err); };
  const requireProcess = (g: AttendanceGroup, p: string) => {
    if (!PROCESS_TYPES[g].some((x) => x.value === p)) throw new ApiError(400, `이 그룹에 없는 처리방식이에요: ${p}`);
    if (g === 'LEAVE_TYPE' && !USER_LEAVE_PROCESS_TYPES.includes(p)) throw new ApiError(400, '연차·법정휴가는 기본 코드만 둘 수 있어요. 회사 약정휴가나 무급휴가로 추가해 주세요');
  };
  const leaveOf = (g: AttendanceGroup, input: AttendanceCodeUpdate, system: boolean, cur: LeaveDetail | null): LeaveDetail | null => {
    if (g !== 'LEAVE_TYPE') {
      if (input.leave) throw new ApiError(400, '근태 구분에는 휴가 상세 설정을 두지 않아요');
      return null;
    }
    if (!input.leave) throw new ApiError(400, '휴가 상세 설정을 입력해 주세요');
    check(validateLeave(input.processType, input.leave, system));
    const d = input.leave;
    if (system && cur) {
      if (d.paid !== cur.paid || d.annualLimitDays !== cur.annualLimitDays) throw new ApiError(409, '법정휴가·연차의 유급 여부와 일수는 법령 기준값을 따라요. 바꿀 수 없어요');
      return { ...cur, ...usage(d), unitDay: d.unitDay, unitHalfDay: d.unitHalfDay, unitHour: d.unitHour, proofRequired: d.proofRequired };
    }
    return { ...d, ...usage(d), genderLimit: cur?.genderLimit ?? null, legalBasis: cur?.legalBasis ?? null, legalValues: cur?.legalValues ?? [] };
  };
  /** 근태 구분 속성(#373). 처리방식 WORK 이면 꼭 있고, 예외 신청 구분·휴가 종류에는 없다(백엔드 saveWork). */
  const workOf = (g: AttendanceGroup, input: AttendanceCodeUpdate): WorkDetail | null => {
    const w = input.work ?? null;
    if (g === 'LEAVE_TYPE' || input.processType !== 'WORK') {
      if (w) throw new ApiError(400, g === 'LEAVE_TYPE' ? '휴가 종류에는 근무 인정 속성을 두지 않아요' : '근태 예외 신청 구분에는 근무 인정 속성을 두지 않아요');
      return null;
    }
    if (!w) throw new ApiError(400, '근무 인정 방식·사용 단위 같은 근태 구분 속성을 입력해 주세요');
    check(validateWork(w));
    return { ...w, displayName: clean(w.displayName) };
  };
  return {
    async list(g) {
      return codes.filter((c) => c.groupCode === g)
        .sort((a, b) => a.sortOrder - b.sortOrder || (a.code < b.code ? -1 : a.code > b.code ? 1 : 0)).map(withUsage);
    },
    async create(g, input) {
      requireProcess(g, input.processType);
      check(validateCode(input));
      if (codes.some((c) => c.groupCode === g && c.code === input.code)) throw new ApiError(409, `이미 있는 코드값이에요: ${g}/${input.code}`);
      const created: AttendanceCode = {
        groupCode: g, code: input.code, name: input.name.trim(), description: clean(input.description), sortOrder: input.sortOrder,
        active: input.active, system: false, processType: input.processType, inUse: false, usageCount: 0, leave: leaveOf(g, input, false, null),
        work: workOf(g, input), sameNameActiveElsewhere: false,
      };
      codes = [...codes, created];
      return withUsage(created);
    },
    async update(g, code, input) {
      const cur = find(g, code);
      check(validateCode(input));
      if (cur.system) {
        if (input.processType !== cur.processType) throw new ApiError(409, '기본 코드는 처리방식을 바꿀 수 없어요');
      } else requireProcess(g, input.processType);
      const next: AttendanceCode = {
        ...cur, name: input.name.trim(), description: clean(input.description), sortOrder: input.sortOrder, active: input.active,
        processType: input.processType, leave: leaveOf(g, input, cur.system, cur.leave), work: workOf(g, input),
      };
      codes = codes.map((c) => (c === cur ? next : c));
      return withUsage(next);
    },
    async remove(g, code) {
      const cur = find(g, code);
      if (cur.system) throw new ApiError(409, '기본 코드라 삭제할 수 없어요. 사용 안 함으로 바꿔 주세요');
      const used = usages[`${g}/${code}`] ?? [];
      if (used.length) throw new ApiError(409, `${IN_USE_MESSAGE} (${used.map((u) => `${u.label} ${u.count}건`).join(', ')})`);
      codes = codes.filter((c) => c !== cur);
    },
  };
}

export const attendanceCodeApi: AttendanceCodeApi = import.meta.env.VITE_API === 'mock' ? createMockAttendanceCodeApi() : httpAttendanceCodeApi;
