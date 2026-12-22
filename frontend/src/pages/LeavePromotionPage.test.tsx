import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import {
  canSubmitPlan, createMockLeavePromotionApi, createMockRefusalApi, parseDates, type PromotionNotice, type PromotionTarget, type RefusalNotice,
} from '../api/leavePromotion';
import { LeavePromoRefusalNotice } from '../components/LeavePromoRefusalNotice';
import { navFor } from '../nav';
import { LeavePromotionWorkspace } from './LeavePromotionPage';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const TODAY = '2099-07-11';
const flush = () => act(async () => { for (let i = 0; i < 4; i++) await new Promise((r) => setTimeout(r, 0)); });

// 가짜 사원·날짜. 기한 값은 서버가 계산한 것으로 가정한 고정 값(법정 정답 아님).
const target = (over: Partial<PromotionTarget> = {}): PromotionTarget => ({
  empId: 5, empNo: 'E0005', name: '가짜사원', track: 'ONE_YEAR_OR_MORE', useEndDate: '2099-12-31', unusedDays: '12',
  firstNoticeFrom: '2099-07-01', firstNoticeTo: '2099-07-10', secondNoticeDeadline: '2099-10-31',
  firstNotice: null, secondNotice: null, secondRequired: false, overdue: 'FIRST_NOT_SENT', ...over,
});
const notice = (over: Partial<PromotionNotice> = {}): PromotionNotice => ({
  noticeId: 7, empId: 5, track: 'ONE_YEAR_OR_MORE', useEndDate: '2099-12-31', stage: 'FIRST', unusedDays: '12',
  deadlineFrom: '2099-07-01', deadlineTo: '2099-07-10', noticeText: '[연차 유급휴가 사용 촉진 1차 통지]', deliveryMethod: 'ELECTRONIC',
  sentAt: '2099-07-02T09:00:00+09:00', sentBy: 'hr1', receivedAt: null, receiptRecordedBy: null, replyDeadline: null,
  planSubmittedAt: null, useDates: [], ...over,
});

describe('parseDates', () => {
  it('쉼표·공백으로 나눈 날짜를 정렬해 돌려준다', () => {
    expect(parseDates('2099-08-02, 2099-08-01')).toEqual({ dates: ['2099-08-01', '2099-08-02'] });
  });
  it('형식 오류·없는 날짜·중복·빈 입력을 막는다', () => {
    expect(parseDates('2099-8-1')).toHaveProperty('error');
    expect(parseDates('2099-02-30')).toHaveProperty('error');
    expect(parseDates('2099-08-01 2099-08-01')).toHaveProperty('error');
    expect(parseDates('  ')).toHaveProperty('error');
  });
});

describe('canSubmitPlan', () => {
  it('수신 확인한 1차 촉구에 회신 기한까지만 제출할 수 있다', () => {
    const received = notice({ receivedAt: '2099-07-03T09:00:00+09:00', replyDeadline: '2099-07-13' });
    expect(canSubmitPlan(received, '2099-07-13')).toBe(true);
    expect(canSubmitPlan(received, '2099-07-14')).toBe(false);
    expect(canSubmitPlan(notice(), '2099-07-05')).toBe(false);
    expect(canSubmitPlan({ ...received, stage: 'SECOND' }, '2099-07-05')).toBe(false);
    expect(canSubmitPlan({ ...received, planSubmittedAt: '2099-07-04T00:00:00+09:00' }, '2099-07-05')).toBe(false);
  });
});

describe('연차 사용 촉진 메뉴', () => {
  it('근태 모듈 사용자 모두에게 보인다', () => {
    expect(navFor('EMPLOYEE', []).some((n) => n.id === 'leavePromotion')).toBe(true);
  });
});

describe('LeavePromotionWorkspace', () => {
  let host: HTMLDivElement;
  let root: Root;
  beforeEach(() => {
    host = document.createElement('div');
    document.body.appendChild(host);
    root = createRoot(host);
  });
  afterEach(() => {
    act(() => root.unmount());
    host.remove();
    vi.restoreAllMocks();
  });

  const click = (label: string) => {
    const b = [...host.querySelectorAll('button')].find((x) => x.textContent === label);
    if (!b) throw new Error(`버튼 없음: ${label}`);
    act(() => b.click());
  };

  it('인사담당은 기한 지난 미통지자를 보고 1차 촉구를 보낸다', async () => {
    const api = createMockLeavePromotionApi([target()]);
    const send = vi.spyOn(api, 'send');
    await act(async () => root.render(<LeavePromotionWorkspace api={api} empId={null} today={TODAY} canRead canWrite />));
    await flush();
    expect(host.textContent).toContain('1차 기한 지남');
    expect(host.textContent).toContain('가짜사원');
    click('1차 촉구');
    await flush();
    expect(send).toHaveBeenCalledWith({ empId: 5, track: 'ONE_YEAR_OR_MORE', useEndDate: '2099-12-31', stage: 'FIRST', deliveryMethod: 'ELECTRONIC' });
    expect(host.textContent).toContain('기한이 지난 미통지자가 없어요');
  });

  it('조회 권한이 없으면 대상 목록을 그리지 않는다', async () => {
    const api = createMockLeavePromotionApi([target()]);
    const targets = vi.spyOn(api, 'targets');
    await act(async () => root.render(<LeavePromotionWorkspace api={api} empId={5} today={TODAY} canRead={false} canWrite={false} />));
    await flush();
    expect(targets).not.toHaveBeenCalled();
    expect(host.textContent).not.toContain('촉진 대상 · 미통지자');
  });

  it('인사담당은 사원이 제출한 사용 시기를 상세 조회한다', async () => {
    const submitted = notice({ planSubmittedAt: '2099-07-05T09:00:00+09:00' });
    const api = createMockLeavePromotionApi([target({ overdue: null, firstNotice: submitted })]);
    const forEmployee = vi.spyOn(api, 'forEmployee').mockResolvedValue([
      target({ overdue: null, firstNotice: { ...submitted, useDates: ['2099-08-01', '2099-08-02'] } }),
    ]);
    await act(async () => root.render(<LeavePromotionWorkspace api={api} empId={null} today={TODAY} canRead canWrite />));
    await flush();

    click('전체 대상');
    await flush();
    click('날짜 보기');
    await flush();

    expect(forEmployee).toHaveBeenCalledWith(5);
    expect(host.textContent).toContain('사용 시기 2099-08-01, 2099-08-02');
  });

  it('사원은 전자 통지를 수신 확인하고 사용 시기를 제출한다', async () => {
    const api = createMockLeavePromotionApi([target({ overdue: null, firstNotice: notice() })]);
    const submit = vi.spyOn(api, 'submitPlan');
    await act(async () => root.render(<LeavePromotionWorkspace api={api} empId={5} today={TODAY} canRead={false} canWrite={false} />));
    await flush();
    click('수신 확인');
    await flush();
    const input = host.querySelector<HTMLInputElement>('input[aria-label="사용 시기"]')!;
    expect(input).not.toBeNull();
    await act(async () => {
      const setter = Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value')!.set!;
      setter.call(input, '2099-08-02, 2099-08-01');
      input.dispatchEvent(new Event('input', { bubbles: true }));
    });
    click('사용 시기 제출');
    await flush();
    expect(submit).toHaveBeenCalledWith(7, ['2099-08-01', '2099-08-02']);
    expect(host.textContent).toContain('제출한 사용 시기: 2099-08-01, 2099-08-02');
  });

  it('근태 담당은 지정일 출근자를 보고 통지 없는 사원에게 수동 통지한다 (#291)', async () => {
    const refusal = createMockRefusalApi([
      { empId: 5, empNo: 'E0005', name: '가짜사원', firstInAt: '2099-07-11T08:50:00+09:00', notice: null },
    ]);
    const manual = vi.spyOn(refusal, 'manualRefusal');
    const api = { ...createMockLeavePromotionApi([]), ...refusal };
    await act(async () => root.render(<LeavePromotionWorkspace api={api} empId={null} today={TODAY} canRead canWrite />));
    await flush();
    expect(host.textContent).toContain('통지 없음');
    click('수동 통지');
    await flush();
    expect(manual).toHaveBeenCalledWith(5);
    expect(host.textContent).toContain('관리자 수동');
    expect(host.textContent).toContain('확인 전');
    expect([...host.querySelectorAll('button')].some((b) => b.textContent === '수동 통지')).toBe(false);
  });

  it('쓰기 권한이 없으면 지정일 현황만 보고 수동 통지는 못 한다 (#291)', async () => {
    const api = { ...createMockLeavePromotionApi([]), ...createMockRefusalApi([
      { empId: 5, empNo: 'E0005', name: '가짜사원', firstInAt: null, notice: null },
    ]) };
    await act(async () => root.render(<LeavePromotionWorkspace api={api} empId={null} today={TODAY} canRead canWrite={false} />));
    await flush();
    expect(host.textContent).toContain('가짜사원');
    expect([...host.querySelectorAll('button')].some((b) => b.textContent === '수동 통지')).toBe(false);
  });
});

describe('LeavePromoRefusalNotice', () => {
  let host: HTMLDivElement;
  let root: Root;
  beforeEach(() => {
    host = document.createElement('div');
    document.body.appendChild(host);
    root = createRoot(host);
  });
  afterEach(() => {
    act(() => root.unmount());
    host.remove();
  });

  const mine: RefusalNotice = {
    refusalId: 3, empId: 5, designatedDate: TODAY, channel: 'PUNCH', notifiedAt: '2099-07-11T08:50:00+09:00', notifiedBy: 'system',
    noticeText: '오늘은 연차 사용시기로 지정된 날이라 근로를 제공받지 않습니다. 업무를 중단하고 퇴근해 주세요', acknowledgedAt: null,
  };

  it('지정일 통지 문구를 띄우고 사원이 확인하면 확인 시각을 보여 준다 (#291)', async () => {
    const api = createMockRefusalApi([], mine);
    const ack = vi.spyOn(api, 'ackRefusal');
    await act(async () => root.render(<LeavePromoRefusalNotice api={api} />));
    await flush();
    expect(host.textContent).toContain('업무를 중단하고 퇴근해 주세요');
    const b = [...host.querySelectorAll('button')].find((x) => x.textContent === '확인했어요')!;
    await act(async () => b.click());
    await flush();
    expect(ack).toHaveBeenCalledWith(3);
    expect(host.textContent).toContain('확인했어요');
    expect(host.querySelector('button')).toBeNull();
  });

  it('지정일 통지가 없으면 아무것도 그리지 않는다 (#291)', async () => {
    await act(async () => root.render(<LeavePromoRefusalNotice api={createMockRefusalApi([], null)} />));
    await flush();
    expect(host.textContent).toBe('');
  });
});
