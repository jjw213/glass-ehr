/**
 * 연차 사용 촉진 통지 API (#35, 근로기준법 제61조). 백엔드: backend/ AnnualLeavePromotionController. 응답 형식은
 * AnnualLeavePromotionDtos 와 같다.
 *
 * - 통지 기한(1차 촉구 가능 기간, 2차 지정 통보 기한, 사원 회신 기한)은 서버가 legal_rate 기준값으로 계산한다. 화면은 계산하지 않는다.
 * - 1차 촉구: 미사용 일수를 알리고 사용 시기 통보를 요구한다. 사원은 받은 날 다음 날부터 회신 기한까지 사용 시기를 제출한다.
 * - 2차 지정 통보: 회신 기한까지 제출이 없으면 회사가 사용 시기를 정해 통보한다.
 * - 서면(PAPER)은 인사담당이 수령일을 기록하고, 전자(ELECTRONIC)는 사원이 화면에서 수신 확인한다.
 * - 일수는 서버가 분수 문자열("12", "3/2")로 준다.
 */
import { call } from './http';

export type PromotionTrack = 'ONE_YEAR_OR_MORE' | 'UNDER_ONE_YEAR' | 'UNDER_ONE_YEAR_LATE';
export type PromotionStage = 'FIRST' | 'SECOND';
export type DeliveryMethod = 'PAPER' | 'ELECTRONIC';
export type Overdue = 'FIRST_NOT_SENT' | 'SECOND_NOT_SENT';

export const TRACK_LABEL: Record<PromotionTrack, string> = {
  ONE_YEAR_OR_MORE: '1년 이상',
  UNDER_ONE_YEAR: '1년 미만',
  UNDER_ONE_YEAR_LATE: '1년 미만(촉구 후 발생분)',
};
export const STAGE_LABEL: Record<PromotionStage, string> = { FIRST: '1차 촉구', SECOND: '2차 지정 통보' };
export const METHOD_LABEL: Record<DeliveryMethod, string> = { PAPER: '서면 교부', ELECTRONIC: '전자 통지' };
export const OVERDUE_LABEL: Record<Overdue, string> = { FIRST_NOT_SENT: '1차 기한 지남', SECOND_NOT_SENT: '2차 기한 지남' };

export interface PromotionNotice {
  noticeId: number; empId: number; track: PromotionTrack; useEndDate: string; stage: PromotionStage; unusedDays: string;
  deadlineFrom: string | null; deadlineTo: string; noticeText: string; deliveryMethod: DeliveryMethod;
  sentAt: string; sentBy: string; receivedAt: string | null; receiptRecordedBy: string | null;
  replyDeadline: string | null; planSubmittedAt: string | null; useDates: string[];
}

export interface PromotionTarget {
  empId: number; empNo: string; name: string; track: PromotionTrack; useEndDate: string; unusedDays: string;
  firstNoticeFrom: string; firstNoticeTo: string; secondNoticeDeadline: string;
  firstNotice: PromotionNotice | null; secondNotice: PromotionNotice | null; secondRequired: boolean; overdue: Overdue | null;
}

export interface SendInput {
  empId: number; track: PromotionTrack; useEndDate: string; stage: PromotionStage; deliveryMethod: DeliveryMethod; useDates?: string[];
}

/**
 * 지정일 출근 노무수령 거부 통지 (#291). 2차 지정 통보로 정한 날에 출근하면 서버가 출근 타각 때 남기거나(PUNCH),
 * 근태 담당이 수동으로 남긴다(MANUAL). 기록은 수정·삭제할 수 없고 사원 확인 시각만 한 번 남는다.
 */
export type RefusalChannel = 'PUNCH' | 'MANUAL';
export const CHANNEL_LABEL: Record<RefusalChannel, string> = { PUNCH: '출근 타각', MANUAL: '관리자 수동' };

export interface RefusalNotice {
  refusalId: number; empId: number; designatedDate: string; channel: RefusalChannel; notifiedAt: string;
  notifiedBy: string; noticeText: string; acknowledgedAt: string | null;
}

/** 근태 담당 화면 한 줄: 그날 지정일인 사원, 첫 출근 타각, 통지·확인. */
export interface DesignatedDayRow {
  empId: number; empNo: string; name: string; firstInAt: string | null; notice: RefusalNotice | null;
}

export interface RefusalApi {
  refusalMine(): Promise<{ notice: RefusalNotice | null }>;
  ackRefusal(refusalId: number): Promise<RefusalNotice>;
  refusalDay(date: string): Promise<DesignatedDayRow[]>;
  manualRefusal(empId: number): Promise<RefusalNotice>;
}

export interface LeavePromotionApi extends Partial<RefusalApi> {
  forEmployee(empId: number): Promise<PromotionTarget[]>;
  targets(overdueOnly: boolean): Promise<PromotionTarget[]>;
  send(input: SendInput): Promise<PromotionNotice>;
  receive(noticeId: number, receivedDate?: string): Promise<PromotionNotice>;
  submitPlan(noticeId: number, useDates: string[]): Promise<PromotionNotice>;
}

export const httpLeavePromotionApi: LeavePromotionApi & RefusalApi = {
  refusalMine: () => call('GET', '/attendance/leave-promotion-refusals/mine'),
  ackRefusal: (refusalId) => call('POST', `/attendance/leave-promotion-refusals/${refusalId}/ack`, {}),
  refusalDay: (date) => call('GET', `/attendance/leave-promotion-refusals?date=${encodeURIComponent(date)}`),
  manualRefusal: (empId) => call('POST', '/attendance/leave-promotion-refusals/manual', { empId }),
  forEmployee: (empId) => call('GET', `/attendance/annual-leave-promotions?empId=${empId}`),
  targets: (overdueOnly) => call('GET', `/attendance/annual-leave-promotions/targets?overdueOnly=${overdueOnly}`),
  send: (input) => call('POST', '/attendance/annual-leave-promotions/notices', input),
  receive: (noticeId, receivedDate) => call('POST', `/attendance/annual-leave-promotions/notices/${noticeId}/receipt`,
    receivedDate ? { receivedDate } : {}),
  submitPlan: (noticeId, useDates) => call('POST', `/attendance/annual-leave-promotions/notices/${noticeId}/plan`, { useDates }),
};

const DATE = /^\d{4}-\d{2}-\d{2}$/;

/** "2099-08-01, 2099-08-02" 같은 입력을 날짜 목록으로. 형식이 틀리거나 겹치면 오류 문구. 범위·일수 검사는 서버가 한다. */
export function parseDates(text: string): { dates: string[] } | { error: string } {
  const parts = text.split(/[\s,]+/).map((s) => s.trim()).filter(Boolean);
  if (parts.length === 0) return { error: '사용할 날짜를 하나 이상 적어 주세요' };
  const bad = parts.find((p) => !DATE.test(p) || Number.isNaN(Date.parse(`${p}T00:00:00Z`))
    || new Date(`${p}T00:00:00Z`).toISOString().slice(0, 10) !== p);
  if (bad) return { error: `날짜 형식이 아니에요: ${bad} (예: 2099-08-01)` };
  if (new Set(parts).size !== parts.length) return { error: '같은 날짜를 두 번 적었어요' };
  return { dates: [...parts].sort() };
}

/** 사원이 지금 사용 시기를 제출할 수 있는 1차 촉구인지(수신 확인 후 회신 기한까지, 미제출). */
export const canSubmitPlan = (n: PromotionNotice | null, today: string) =>
  !!n && n.stage === 'FIRST' && n.receivedAt != null && n.planSubmittedAt == null && n.replyDeadline != null && today <= n.replyDeadline;

/** 데모·테스트용 메모리 API. 기한은 고정 가짜 값이다(법정 계산은 서버가 한다). */
export function createMockLeavePromotionApi(targets: PromotionTarget[] = []): LeavePromotionApi {
  let rows = targets.map((t) => ({ ...t }));
  let seq = 1;
  const find = (id: number) => {
    for (const t of rows) {
      if (t.firstNotice?.noticeId === id) return { t, key: 'firstNotice' as const };
      if (t.secondNotice?.noticeId === id) return { t, key: 'secondNotice' as const };
    }
    throw new Error('통지가 없어요');
  };
  return {
    forEmployee: async (empId) => rows.filter((t) => t.empId === empId),
    targets: async (overdueOnly) => rows.filter((t) => !overdueOnly || t.overdue != null),
    send: async (input) => {
      const t = rows.find((r) => r.empId === input.empId && r.track === input.track && r.useEndDate === input.useEndDate);
      if (!t) throw new Error('촉진 대상 연차가 아니에요');
      const notice: PromotionNotice = {
        noticeId: seq++, empId: t.empId, track: t.track, useEndDate: t.useEndDate, stage: input.stage, unusedDays: t.unusedDays,
        deadlineFrom: input.stage === 'FIRST' ? t.firstNoticeFrom : null,
        deadlineTo: input.stage === 'FIRST' ? t.firstNoticeTo : t.secondNoticeDeadline,
        noticeText: `[${STAGE_LABEL[input.stage]}] 미사용 ${t.unusedDays}일`, deliveryMethod: input.deliveryMethod,
        sentAt: '2099-01-01T09:00:00+09:00', sentBy: 'mock', receivedAt: null, receiptRecordedBy: null,
        replyDeadline: null, planSubmittedAt: null, useDates: input.useDates ?? [],
      };
      rows = rows.map((r) => (r === t ? { ...r, overdue: null, [input.stage === 'FIRST' ? 'firstNotice' : 'secondNotice']: notice } : r));
      return notice;
    },
    receive: async (noticeId, receivedDate) => {
      const { t, key } = find(noticeId);
      const n = { ...t[key]!, receivedAt: `${receivedDate ?? '2099-01-01'}T00:00:00+09:00`, receiptRecordedBy: 'mock',
        replyDeadline: t[key]!.stage === 'FIRST' ? '2099-12-31' : null };
      rows = rows.map((r) => (r === t ? { ...r, [key]: n } : r));
      return n;
    },
    submitPlan: async (noticeId, useDates) => {
      const { t, key } = find(noticeId);
      const n = { ...t[key]!, planSubmittedAt: '2099-01-01T09:00:00+09:00', useDates };
      rows = rows.map((r) => (r === t ? { ...r, [key]: n } : r));
      return n;
    },
  };
}

/** 데모·테스트용 지정일 통지 메모리 API. rows 는 그날 지정일 사원(통지는 manualRefusal 로 생긴다). */
export function createMockRefusalApi(rows: DesignatedDayRow[] = [], mine: RefusalNotice | null = null): RefusalApi {
  let list = rows.map((r) => ({ ...r }));
  let my = mine;
  let seq = 1;
  return {
    refusalMine: async () => ({ notice: my }),
    ackRefusal: async (refusalId) => {
      if (!my || my.refusalId !== refusalId) throw new Error('통지를 찾을 수 없어요');
      my = { ...my, acknowledgedAt: my.acknowledgedAt ?? '2099-01-01T09:05:00+09:00' };
      return my;
    },
    refusalDay: async () => list,
    manualRefusal: async (empId) => {
      const r = list.find((x) => x.empId === empId);
      if (!r) throw new Error('오늘은 이 사원의 연차 사용 시기 지정일이 아니에요');
      if (r.notice) throw new Error('오늘 이미 통지했어요');
      const notice: RefusalNotice = {
        refusalId: seq++, empId, designatedDate: '2099-01-01', channel: 'MANUAL', notifiedAt: '2099-01-01T09:00:00+09:00',
        notifiedBy: 'mock', noticeText: '오늘은 연차 사용시기로 지정된 날이라 근로를 제공받지 않습니다.', acknowledgedAt: null,
      };
      list = list.map((x) => (x === r ? { ...x, notice } : x));
      return notice;
    },
  };
}

export const leavePromotionApi: LeavePromotionApi = import.meta.env.VITE_API === 'mock'
  ? { ...createMockLeavePromotionApi(), ...createMockRefusalApi() } : httpLeavePromotionApi;
