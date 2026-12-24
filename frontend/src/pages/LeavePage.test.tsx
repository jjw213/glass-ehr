import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { AttendanceCode, AttendanceCodeApi } from '../api/attendanceCodes';
import { addMonths, calendarCells, createMockLeaveApi, monthRange, validateLeave, type LeaveInput } from '../api/leave';
import { navFor } from '../nav';
import type { SupportStatus } from '../api/supportLogin';
import { SupportCtx, SUPPORT_BLOCKED_REASON } from '../state/support';
import { LeaveWorkspace } from './LeavePage';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const TODAY = '2099-03-10';
const flush = () => act(async () => { for (let i = 0; i < 4; i++) await new Promise((r) => setTimeout(r, 0)); });

function type(el: HTMLInputElement | HTMLTextAreaElement, value: string) {
  const proto = el instanceof HTMLTextAreaElement ? HTMLTextAreaElement.prototype : HTMLInputElement.prototype;
  Object.getOwnPropertyDescriptor(proto, 'value')!.set!.call(el, value);
  el.dispatchEvent(new Event('input', { bubbles: true }));
}
function choose(el: HTMLSelectElement, value: string) {
  Object.getOwnPropertyDescriptor(HTMLSelectElement.prototype, 'value')!.set!.call(el, value);
  el.dispatchEvent(new Event('change', { bubbles: true }));
}
const byText = (host: ParentNode, sel: string, text: string) =>
  [...host.querySelectorAll<HTMLElement>(sel)].find((b) => b.textContent?.trim() === text);
const fieldOf = (form: ParentNode, label: string) =>
  byText(form, '.field__label', label)?.parentElement?.querySelector<HTMLInputElement & HTMLSelectElement & HTMLTextAreaElement>('input, select, textarea') ?? null;

const leaveCode = (code: string, name: string, processType: string, over: Partial<NonNullable<AttendanceCode['leave']>> = {}): AttendanceCode => ({
  groupCode: 'LEAVE_TYPE', code, name, description: null, sortOrder: 1, active: true, system: false, processType, inUse: false, usageCount: 0,
  work: null, sameNameActiveElsewhere: false,
  leave: {
    unitDay: true, unitHalfDay: false, unitHour: false, paid: true, proofRequired: false, annualLimitDays: null, genderLimit: null,
    legalBasis: null, legalValues: [], unitQuarterDay: false, displayName: null, hideReason: true, minConsecutiveDays: null,
    maxConsecutiveDays: null, ...over,
  },
});
const CODES: AttendanceCode[] = [
  leaveCode('ANNUAL', '연차', 'ANNUAL', { unitHalfDay: true }),
  leaveCode('CONDOLENCE', '경조휴가', 'COMPANY', { proofRequired: true, annualLimitDays: 5 }),
  leaveCode('MATERNITY', '출산전후휴가', 'STATUTORY', { proofRequired: true }),
  { ...leaveCode('OLD', '폐지된 휴가', 'COMPANY'), active: false },
];
const codeApi: AttendanceCodeApi = {
  list: async () => structuredClone(CODES),
  create: async () => { throw new Error('unused'); },
  update: async () => { throw new Error('unused'); },
  remove: async () => { throw new Error('unused'); },
};
const support: SupportStatus = {
  actorLoginId: 'admin1', actorName: '가짜관리자', subjectLoginId: 'emp1', subjectName: '가짜사원',
  expiresAt: '2099-03-10T10:00:00+09:00', remainingSeconds: 600,
};

describe('휴가 신청 입력·달력 계산', () => {
  const base: LeaveInput = { leaveTypeCode: 'ANNUAL', unit: 'DAY', startDate: '2099-03-12', endDate: '2099-03-13', reason: '' };

  it('종류·기간·반차 하루·사유 길이를 검사한다', () => {
    expect(validateLeave({ ...base, leaveTypeCode: '' })).toBe('휴가 종류를 골라 주세요');
    expect(validateLeave({ ...base, endDate: '' })).toBe('기간을 입력해 주세요');
    expect(validateLeave({ ...base, endDate: '2099-03-11' })).toBe('종료일이 시작일보다 빠를 수 없어요');
    expect(validateLeave({ ...base, unit: 'HALF_AM' })).toBe('반차는 하루만 신청할 수 있어요');
    expect(validateLeave({ ...base, reason: 'x'.repeat(501) })).toBe('사유는 500자까지 쓸 수 있어요');
    expect(validateLeave(base)).toBeNull();
  });

  it('출산전후휴가·배우자 출산휴가는 출산 정보를 요구한다 (#36)', () => {
    const birth = { dueDate: null, birthDate: null, multipleBirth: false, premature: false, prenatalSplitReason: null };
    const mat = { ...base, leaveTypeCode: 'MATERNITY' };
    expect(validateLeave({ ...mat, birth })).toBe('출산예정일을 입력해 주세요');
    expect(validateLeave({ ...mat, birth: { ...birth, dueDate: '2099-05-01', premature: true } })).toBe('미숙아 출산은 실제 출산일을 입력해 주세요');
    expect(validateLeave({ ...mat, birth: { ...birth, dueDate: '2099-05-01' } })).toBeNull();
    const spouse = { ...base, leaveTypeCode: 'SPOUSE_MATERNITY' };
    expect(validateLeave({ ...spouse, birth: null })).toBe('배우자의 출산일이나 출산예정일을 입력해 주세요');
    expect(validateLeave({ ...spouse, birth: { ...birth, birthDate: '2099-03-01' } })).toBeNull();
  });

  it('달 범위·이동·달력 칸은 윤년과 연말을 맞게 센다', () => {
    expect(monthRange('2096-02')).toEqual({ from: '2096-02-01', to: '2096-02-29' });
    expect(monthRange('2099-02').to).toBe('2099-02-28');
    expect(addMonths('2099-12', 1)).toBe('2100-01');
    expect(addMonths('2099-01', -1)).toBe('2098-12');
    const cells = calendarCells('2099-03'); // 2099-03-01 은 일요일
    expect(cells[0]).toBe('2099-03-01');
    expect(cells.filter(Boolean)).toHaveLength(31);
    expect(calendarCells('2099-04')[3]).toBe('2099-04-01'); // 수요일 → 앞 빈칸 3개
  });

  it('휴가 신청 메뉴는 모든 사원에게 보인다', () => {
    for (const role of ['EMPLOYEE', 'HR', 'ADMIN'] as const) expect(navFor(role).map((n) => n.id)).toContain('leaves');
  });
});

describe('휴가 신청 화면', () => {
  let host: HTMLDivElement;
  let root: Root;
  beforeEach(() => { host = document.createElement('div'); document.body.appendChild(host); root = createRoot(host); });
  afterEach(() => { act(() => root.unmount()); host.remove(); });

  async function render(api = createMockLeaveApi()) {
    await act(async () => { root.render(<LeaveWorkspace api={api} codeApi={codeApi} empId={1} today={TODAY} />); });
    await flush();
    return api;
  }
  const form = () => host.querySelector<HTMLFormElement>('form')!;

  it('지원 전환 중에는 새 Spring 휴가 신청 경로에서도 신청을 막고 이유를 보여 준다', async () => {
    const api = createMockLeaveApi();
    const create = vi.spyOn(api, 'create');
    await act(async () => {
      root.render(
        <SupportCtx.Provider value={support}>
          <LeaveWorkspace api={api} codeApi={codeApi} empId={1} today={TODAY} />
        </SupportCtx.Provider>,
      );
    });
    await flush();

    const submit = byText(form(), 'button', '신청') as HTMLButtonElement;
    expect(submit.disabled).toBe(true);
    expect(submit.title).toBe(SUPPORT_BLOCKED_REASON);
    expect(host.querySelector('[role="note"]')?.textContent).toBe(SUPPORT_BLOCKED_REASON);
    await act(async () => { form().requestSubmit(); });
    expect(create).not.toHaveBeenCalled();
  });

  it('사용 중이고 신청 가능한 휴가 종류(법정 모성보호·가족돌봄 휴가 포함, #36)만 고를 수 있고, 반차는 설정된 종류에만 나온다', async () => {
    await render();
    const typeSel = fieldOf(form(), '휴가 종류')!;
    expect([...typeSel.options].map((o) => o.textContent)).toEqual(['선택', '연차', '경조휴가', '출산전후휴가']);
    await act(async () => { choose(typeSel, 'ANNUAL'); });
    expect([...fieldOf(form(), '단위')!.options].map((o) => o.value)).toEqual(['DAY', 'HALF_AM', 'HALF_PM']);
    await act(async () => { choose(fieldOf(form(), '휴가 종류')!, 'CONDOLENCE'); });
    expect([...fieldOf(form(), '단위')!.options].map((o) => o.value)).toEqual(['DAY']);
    expect(form().textContent).toContain('회사 약정휴가 · 유급 · 연 5일 한도 · 증빙 필요');
    expect(fieldOf(form(), '증빙 파일')).not.toBeNull();
  });

  it('증빙이 필요한 휴가는 파일 없이 보내지 않는다', async () => {
    const api = await render();
    const create = vi.spyOn(api, 'create');
    await act(async () => {
      choose(fieldOf(form(), '휴가 종류')!, 'CONDOLENCE');
      type(fieldOf(form(), '시작일')!, '2099-03-12');
      type(fieldOf(form(), '종료일')!, '2099-03-13');
    });
    await act(async () => { form().requestSubmit(); });
    expect(create).not.toHaveBeenCalled();
    expect(host.querySelector('[role="alert"]')?.textContent).toBe('이 휴가는 증빙 파일을 첨부해야 해요');
  });

  it('증빙이 필요 없는 휴가로 바꾸면 이전에 첨부한 파일을 보내지 않는다', async () => {
    const api = await render();
    const create = vi.spyOn(api, 'create');
    await act(async () => { choose(fieldOf(form(), '휴가 종류')!, 'CONDOLENCE'); });
    const proofInput = fieldOf(form(), '증빙 파일')!;
    const proof = new File(['proof'], '경조증빙.pdf', { type: 'application/pdf' });
    Object.defineProperty(proofInput, 'files', { value: [proof], configurable: true });
    await act(async () => { proofInput.dispatchEvent(new Event('change', { bubbles: true })); });
    await act(async () => {
      choose(fieldOf(form(), '휴가 종류')!, 'ANNUAL');
      type(fieldOf(form(), '시작일')!, '2099-03-12');
      type(fieldOf(form(), '종료일')!, '2099-03-12');
    });

    await act(async () => { form().requestSubmit(); });
    await flush();

    expect(fieldOf(form(), '증빙 파일')).toBeNull();
    expect(create).toHaveBeenCalledWith(expect.objectContaining({ leaveTypeCode: 'ANNUAL', proof: null }));
  });

  it('출산전후휴가는 출산 정보를 입력받아 함께 보내고, 다른 휴가는 출산 정보를 보내지 않는다 (#36)', async () => {
    const api = await render();
    const create = vi.spyOn(api, 'create');
    await act(async () => { choose(fieldOf(form(), '휴가 종류')!, 'MATERNITY'); });
    expect(fieldOf(form(), '출산예정일')).not.toBeNull();
    expect(fieldOf(form(), '출산 전 분할 사유')).not.toBeNull();
    await act(async () => {
      type(fieldOf(form(), '시작일')!, '2099-03-12');
      type(fieldOf(form(), '종료일')!, '2099-03-13');
    });
    const proofInput = fieldOf(form(), '증빙 파일')!;
    Object.defineProperty(proofInput, 'files', { value: [new File(['p'], '진단서.pdf', { type: 'application/pdf' })], configurable: true });
    await act(async () => { proofInput.dispatchEvent(new Event('change', { bubbles: true })); });
    await act(async () => { form().requestSubmit(); });
    expect(create).not.toHaveBeenCalled();
    expect(host.querySelector('[role="alert"]')?.textContent).toBe('출산예정일을 입력해 주세요');

    await act(async () => { type(fieldOf(form(), '출산예정일')!, '2099-05-01'); });
    await act(async () => { form().requestSubmit(); });
    await flush();
    expect(create).toHaveBeenCalledWith(expect.objectContaining({
      leaveTypeCode: 'MATERNITY',
      birth: { dueDate: '2099-05-01', birthDate: null, multipleBirth: false, premature: false, prenatalSplitReason: null },
    }));

    create.mockClear();
    await act(async () => { choose(fieldOf(form(), '휴가 종류')!, 'ANNUAL'); });
    expect(fieldOf(form(), '출산예정일')).toBeNull();
    await act(async () => {
      type(fieldOf(form(), '시작일')!, '2099-03-16');
      type(fieldOf(form(), '종료일')!, '2099-03-16');
    });
    await act(async () => { form().requestSubmit(); });
    await flush();
    expect(create).toHaveBeenCalledWith(expect.objectContaining({ leaveTypeCode: 'ANNUAL', birth: null }));
  });

  it('반차는 날짜 하나로 신청하고, 내 목록·캘린더·팀 현황에 결재 중으로 보인다', async () => {
    const api = await render();
    const create = vi.spyOn(api, 'create');
    expect(host.textContent).toContain('이 달에 신청한 휴가가 없어요');
    await act(async () => { choose(fieldOf(form(), '휴가 종류')!, 'ANNUAL'); });
    await act(async () => { choose(fieldOf(form(), '단위')!, 'HALF_PM'); });
    expect(fieldOf(form(), '종료일')).toBeNull();
    await act(async () => { type(fieldOf(form(), '날짜')!, '2099-03-12'); });
    await act(async () => { form().requestSubmit(); });
    await flush();
    expect(create).toHaveBeenCalledWith(expect.objectContaining({ leaveTypeCode: 'ANNUAL', unit: 'HALF_PM', startDate: '2099-03-12', endDate: '2099-03-12' }));
    expect(host.querySelector('[role="status"]')?.textContent).toContain('0.5일 신청했어요');
    const mine = host.querySelector('table[aria-label="내 휴가 신청"] tbody tr')!;
    expect(mine.textContent).toContain('오후 반차');
    expect(mine.textContent).toContain('결재 중');
    expect(host.querySelector('[aria-label="내 휴가 캘린더"] [data-date="2099-03-12"]')?.textContent).toContain('오후 반차');
    expect(host.querySelector('table[aria-label="팀 휴가 목록"]')?.textContent).toContain('데모 사원');
  });

  it('반려된 신청은 캘린더에서 빠지고 반려 사유(시기변경 기록)가 보인다', async () => {
    const api = createMockLeaveApi();
    vi.spyOn(api, 'list').mockResolvedValue([{
      requestId: 9, empId: 1, leaveTypeCode: 'ANNUAL', leaveTypeName: '연차', processType: 'ANNUAL', paid: true, unit: 'DAY',
      startDate: '2099-03-16', endDate: '2099-03-16', daysNum: 1, daysDen: 1, days: '1', reason: null, status: 'REJECTED',
      rejectReason: '결산 마감 주간이라 3월 23일로 변경 요청', hasProof: false, proofFileName: null, requestedAt: '2099-03-09T10:00:00',
      decidedAt: '2099-03-09T11:00:00', approvalId: 3, leaveDays: [{ date: '2099-03-16', leaveKind: 'FULL_DAY', leaveMinutes: 480, days: '1' }],
    }]);
    await render(api);
    expect(host.textContent).toContain('반려 사유: 결산 마감 주간이라 3월 23일로 변경 요청');
    expect(host.querySelector('[aria-label="내 휴가 캘린더"] [data-date="2099-03-16"]')?.textContent).toBe('16');
  });

  it('잔여 연차와 종류별 한도를 보여 주고, 서버 오류(잔여 초과 등)는 그대로 보인다', async () => {
    const api = createMockLeaveApi();
    vi.spyOn(api, 'balance').mockResolvedValue({
      empId: 1, asOf: TODAY, annualRemainingToday: '11.5', types: [
        { leaveTypeCode: 'CONDOLENCE', leaveTypeName: '경조휴가', processType: 'COMPANY', year: 2099, used: '1', limit: '5', remaining: '4' },
      ],
      grants: [{ accrualKind: 'ANNUAL', grantDate: '2099-01-01', lastUsableDate: '2099-12-31', accrued: '15', used: '3', pending: '0.5', remaining: '11.5', usableToday: true }],
    });
    vi.spyOn(api, 'create').mockRejectedValueOnce(new Error('잔여 연차(11.5일)보다 많이 신청할 수 없어요'));
    await render(api);
    expect(host.querySelector('[aria-label="오늘 쓸 수 있는 연차"]')?.textContent).toBe('연차 11.5일');
    expect(host.querySelector('table[aria-label="휴가 종류별 사용"]')?.textContent).toContain('경조휴가2099154');
    await act(async () => {
      choose(fieldOf(form(), '휴가 종류')!, 'ANNUAL');
      type(fieldOf(form(), '시작일')!, '2099-03-12');
      type(fieldOf(form(), '종료일')!, '2099-03-31');
    });
    await act(async () => { form().requestSubmit(); });
    await flush();
    expect(host.querySelector('[role="alert"]')?.textContent).toBe('잔여 연차(11.5일)보다 많이 신청할 수 없어요');
  });

  it('잔여 연차 조회가 실패하면 오류를 보여 준다', async () => {
    const api = createMockLeaveApi();
    vi.spyOn(api, 'balance').mockRejectedValueOnce(new Error('잔여 연차 조회 권한이 없어요'));
    await render(api);
    expect(host.querySelector('[role="alert"]')?.textContent).toBe('잔여 연차 조회 권한이 없어요');
  });

  it('팀 현황 권한이 없으면 메시지만 보인다', async () => {
    const api = createMockLeaveApi();
    vi.spyOn(api, 'team').mockRejectedValue(new Error('부서를 정해 주세요'));
    await render(api);
    expect(host.textContent).toContain('부서를 정해 주세요');
  });
});
