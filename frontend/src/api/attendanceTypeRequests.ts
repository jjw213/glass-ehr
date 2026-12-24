/**
 * 근태 구분 신청(출장·외근·재택·교육 등, #374). 백엔드: AttendanceTypeRequestController (Spring), 응답 형식은
 * AttendanceTypeRequestDtos 와 같다. 고를 수 있는 구분은 근태코드 중 처리방식 근무(WORK)이고 결재 필요로 표시한 코드다.
 * 공통 결재(ATTENDANCE_TYPE_REQUEST)로 승인되면 코드 속성의 근무 인정 방식대로 근무 집계에 반영된다.
 * 승인된 신청은 취소 결재(ATTENDANCE_TYPE_CANCEL)로 없앤다. 같은 날 휴가·다른 근태 구분과 겹치거나 마감된 달이면 서버가 거부한다.
 */
import { call } from './http';
import { REASON_MAX, type RequestStatus } from './overtime';
import type { ProofUpload } from './leave';

export type WorkUnit = 'DAY' | 'HALF_DAY' | 'HOUR';
export type HalfPart = 'AM' | 'PM';
export type Recognition = 'SCHEDULE' | 'RECORD' | 'NONE';

export const UNIT_LABEL: Record<WorkUnit, string> = { DAY: '종일', HALF_DAY: '반일', HOUR: '시간' };
export const HALF_LABEL: Record<HalfPart, string> = { AM: '앞 반일', PM: '뒤 반일' };
export const RECOGNITION_LABEL: Record<Recognition, string> = {
  SCHEDULE: '근무일정대로 인정', RECORD: '출퇴근 기록대로 인정', NONE: '근무로 보지 않음',
};

export type TypeRequestStatus = RequestStatus | 'CANCELED';

export interface TypeCodeOption {
  code: string;
  name: string;
  recognition: Recognition | null;
  units: WorkUnit[];
  recordExempt: boolean;
  placeRequired: boolean;
  proofRequired: boolean;
}

export interface TypeRequestInput {
  /** 대리 등록 대상 사원(근태 담당자만). 본인 신청이면 null. */
  empId: number | null;
  code: string;
  fromDate: string;
  toDate: string;
  unit: WorkUnit;
  half: HalfPart | null;
  /** 'HH:MM' (시간 단위만) */
  start: string;
  end: string;
  place: string;
  reason: string;
  proof: ProofUpload | null;
}

export interface TypeRequestView {
  requestId: number;
  empId: number;
  code: string;
  fromDate: string;
  toDate: string;
  unit: WorkUnit;
  half: HalfPart | null;
  startMin: number | null;
  endMin: number | null;
  place: string | null;
  reason: string;
  hasProof: boolean;
  proofFileName: string | null;
  status: TypeRequestStatus;
  requestedAt: string;
  decidedAt: string | null;
  approvalId: number | null;
  registeredBy: string | null;
  cancelStatus: RequestStatus | null;
}

/** 취소 결재 문서 상세(결재함). */
export interface TypeCancelView {
  cancelId: number;
  reason: string;
  status: RequestStatus;
  requestedBy: string;
  requestedAt: string;
  decidedAt: string | null;
  request: TypeRequestView;
}

export interface TypeRequestApi {
  codes(): Promise<TypeCodeOption[]>;
  mine(): Promise<TypeRequestView[]>;
  ofEmployee(empId: number): Promise<TypeRequestView[]>;
  create(input: TypeRequestInput): Promise<TypeRequestView>;
  cancel(requestId: number, reason: string): Promise<void>;
}

const hmToMin = (v: string): number | null => {
  const m = /^(\d{2}):(\d{2})$/.exec(v);
  if (!m) return null;
  const h = Number(m[1]);
  const min = Number(m[2]);
  return h < 24 && min < 60 ? h * 60 + min : null;
};

/** 시간 단위 구간(근무일 0시부터 분). 끝이 시작 이하면 다음 날 끝으로 본다. */
export function hourRange(start: string, end: string): [number, number] | null {
  const s = hmToMin(start);
  const e = hmToMin(end);
  if (s === null || e === null) return null;
  return [s, e > s ? e : e + 1440];
}

export const fmtMin = (m: number) => {
  const day = m >= 1440 ? '다음 날 ' : '';
  const r = m % 1440;
  return `${day}${String(Math.floor(r / 60)).padStart(2, '0')}:${String(r % 60).padStart(2, '0')}`;
};

/** 신청 한 건의 기간·단위 글. */
export function periodOf(r: Pick<TypeRequestView, 'fromDate' | 'toDate' | 'unit' | 'half' | 'startMin' | 'endMin'>): string {
  const period = r.fromDate === r.toDate ? r.fromDate : `${r.fromDate} ~ ${r.toDate}`;
  if (r.unit === 'HALF_DAY' && r.half) return `${period} ${HALF_LABEL[r.half]}`;
  if (r.unit === 'HOUR' && r.startMin !== null && r.endMin !== null) return `${period} ${fmtMin(r.startMin)}~${fmtMin(r.endMin)}`;
  return `${period} ${UNIT_LABEL[r.unit]}`;
}

/** 화면 입력 검사. 서버가 다시 검사한다. */
export function validateTypeRequest(i: TypeRequestInput, code: TypeCodeOption | undefined): string | null {
  if (!code) return '구분을 골라 주세요';
  if (!code.units.includes(i.unit)) return `${code.name}은(는) 이 단위로 신청할 수 없어요`;
  if (!i.fromDate || !i.toDate) return '기간을 입력해 주세요';
  if (i.toDate < i.fromDate) return '종료일은 시작일과 같거나 뒤여야 해요';
  if (i.unit === 'HALF_DAY' && !i.half) return '앞·뒤 반일 중 하나를 골라 주세요';
  if (i.unit === 'HOUR') {
    if (i.fromDate !== i.toDate) return '시간 단위는 하루만 신청할 수 있어요';
    if (!hourRange(i.start, i.end)) return '시작·끝 시각을 입력해 주세요';
  }
  if (code.placeRequired && !i.place.trim()) return '장소를 입력해 주세요';
  if (!i.reason.trim()) return '사유를 입력해 주세요';
  if (i.reason.trim().length > REASON_MAX) return `사유는 ${REASON_MAX}자 이내로 써 주세요`;
  if (code.proofRequired && !i.proof) return '증빙 파일을 함께 내 주세요';
  return null;
}

export const toTypeRequestBody = (i: TypeRequestInput) => {
  const range = i.unit === 'HOUR' ? hourRange(i.start, i.end) : null;
  return {
    empId: i.empId,
    code: i.code,
    fromDate: i.fromDate,
    toDate: i.unit === 'HOUR' ? i.fromDate : i.toDate,
    unit: i.unit,
    half: i.unit === 'HALF_DAY' ? i.half : null,
    startMin: range ? range[0] : null,
    endMin: range ? range[1] : null,
    place: i.place.trim() || null,
    reason: i.reason.trim(),
    proof: i.proof,
  };
};

const BASE = '/attendance/type-requests';

/** 증빙 내려받기 주소(신청자·근태 담당자·결재자만). */
export const typeProofUrl = (requestId: number) => `/api${BASE}/${requestId}/proof`;

export const httpTypeRequestApi: TypeRequestApi = {
  codes: () => call('GET', `${BASE}/codes`),
  mine: () => call('GET', `${BASE}/mine`),
  ofEmployee: (empId) => call('GET', `${BASE}/proxy?empId=${empId}`),
  create: (input) => call('POST', input.empId === null ? BASE : `${BASE}/proxy`, toTypeRequestBody(input)),
  cancel: (requestId, reason) => call('POST', `${BASE}/${requestId}/cancel`, { reason: reason.trim() }),
};

/** VITE_API=mock 데모용 코드(가짜 회사 설정). */
export const DEMO_TYPE_CODES: TypeCodeOption[] = [
  { code: 'BIZ_TRIP', name: '출장', recognition: 'SCHEDULE', units: ['DAY', 'HALF_DAY'], recordExempt: true, placeRequired: true, proofRequired: false },
  { code: 'FIELD_WORK', name: '외근', recognition: 'RECORD', units: ['DAY', 'HOUR'], recordExempt: false, placeRequired: true, proofRequired: false },
];

/** VITE_API=mock 데모용(서버 없이 목록에만 쌓는다). */
export function createMockTypeRequestApi(): TypeRequestApi {
  const rows: TypeRequestView[] = [];
  return {
    codes: async () => structuredClone(DEMO_TYPE_CODES),
    mine: async () => structuredClone(rows.filter((r) => r.registeredBy === null)),
    ofEmployee: async (empId) => structuredClone(rows.filter((r) => r.empId === empId)),
    create: async (input) => {
      const err = validateTypeRequest(input, DEMO_TYPE_CODES.find((c) => c.code === input.code));
      if (err) throw new Error(err);
      const { empId, proof, ...body } = toTypeRequestBody(input);
      const v: TypeRequestView = {
        requestId: rows.length + 1, empId: empId ?? 1, ...body, reason: body.reason, hasProof: !!proof,
        proofFileName: proof?.fileName ?? null, status: 'IN_PROGRESS', requestedAt: new Date().toISOString().slice(0, 19),
        decidedAt: null, approvalId: null, registeredBy: empId === null ? null : 'admin', cancelStatus: null,
      };
      rows.unshift(v);
      return structuredClone(v);
    },
    cancel: async (requestId, reason) => {
      const r = rows.find((x) => x.requestId === requestId);
      if (!r || r.status !== 'APPROVED') throw new Error('승인된 신청만 취소할 수 있어요');
      if (!reason.trim()) throw new Error('취소 사유를 입력해 주세요');
      r.cancelStatus = 'IN_PROGRESS';
    },
  };
}

export const typeRequestApi: TypeRequestApi = import.meta.env.VITE_API === 'mock' ? createMockTypeRequestApi() : httpTypeRequestApi;
