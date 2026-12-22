import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import {
  createMockExceptionApi, outingMinutes, toExceptionBody, validateException, type ExceptionInput,
} from '../api/attendanceExceptions';
import { navFor } from '../nav';
import { AttendanceExceptionsWorkspace } from './AttendanceExceptionsPage';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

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

const base: ExceptionInput = {
  empId: null, workDate: '2099-03-10', code: 'LATE', kind: 'LATE', minutes: 30, outingNextDay: false, outingStart: '', outingEnd: '', reason: ' 병원 ',
};

describe('근태 예외 신청 입력 검사 (#285·#286)', () => {
  it('지각·조퇴는 1~1440분, 결근은 분 없이, 사유 필수', () => {
    expect(validateException(base)).toBeNull();
    expect(validateException({ ...base, minutes: null })).toBe('지각·조퇴 분은 1~1440 사이 정수로 입력해 주세요');
    expect(validateException({ ...base, kind: 'EARLY_LEAVE', minutes: 1441 })).not.toBeNull();
    expect(validateException({ ...base, kind: 'ABSENT', minutes: null })).toBeNull();
    expect(validateException({ ...base, reason: '  ' })).toBe('사유를 입력해 주세요');
    expect(validateException({ ...base, workDate: '' })).toBe('근무일을 입력해 주세요');
    expect(toExceptionBody({ ...base, code: 'ABSENT', kind: 'ABSENT' })).toEqual({
      empId: null, workDate: '2099-03-10', code: 'ABSENT', minutes: null, outingStartMin: null, outingEndMin: null, reason: '병원',
    });
  });

  it('외출은 시작·끝 시각이 필요하고, 끝이 시작 이하면 다음 날로 본다', () => {
    const out: ExceptionInput = { ...base, code: 'OUTING', kind: 'OUTING', minutes: 10, outingStart: '10:00', outingEnd: '11:30' };
    expect(validateException(out)).toBeNull();
    expect(validateException({ ...out, outingEnd: '' })).toBe('외출 시작·끝 시각을 입력해 주세요');
    const night = { ...out, outingNextDay: true, outingStart: '02:00', outingEnd: '03:00' };
    expect(validateException(night)).toBeNull();
    expect(toExceptionBody(night)).toMatchObject({ outingStartMin: 1560, outingEndMin: 1620 });
    expect(validateException({ ...night, outingEnd: '01:00' })).toBeTruthy();
    expect(outingMinutes('23:00', '01:00')).toEqual([1380, 1500]);
    expect(toExceptionBody(out)).toMatchObject({ minutes: null, outingStartMin: 600, outingEndMin: 690 });
  });

  it('메뉴는 모든 사원에게 보인다', () => {
    for (const role of ['EMPLOYEE', 'HR', 'ADMIN'] as const) {
      expect(navFor(role).map((n) => n.id)).toContain('attendanceExceptions');
    }
  });
});

describe('근태 예외 신청 화면', () => {
  let host: HTMLDivElement;
  let root: Root;
  beforeEach(() => { host = document.createElement('div'); document.body.appendChild(host); root = createRoot(host); });
  afterEach(() => { act(() => root.unmount()); host.remove(); });

  it('결근을 고르면 분 입력이 사라지고, 신청하면 내 신청에 결재 중으로 보인다', async () => {
    const api = createMockExceptionApi();
    const create = vi.spyOn(api, 'create');
    await act(async () => root.render(<AttendanceExceptionsWorkspace api={api} />));
    await flush();
    expect(host.textContent).toContain('신청한 내역이 없어요');
    const form = host.querySelector('form')!;
    act(() => choose(fieldOf(form, '구분')!, 'ABSENT'));
    expect(fieldOf(form, '늦은 시간(분)')).toBeNull();
    act(() => type(fieldOf(form, '근무일')!, '2099-03-10'));
    act(() => type(fieldOf(form, '사유')!, '개인 사정'));
    await act(async () => byText(form, 'button', '신청')!.click());
    await flush();
    expect(create).toHaveBeenCalledWith(expect.objectContaining({ workDate: '2099-03-10', code: 'ABSENT', kind: 'ABSENT', reason: '개인 사정', empId: null }));
    expect(host.querySelector('tbody')!.textContent).toContain('결근');
    expect(host.querySelector('tbody')!.textContent).toContain('결재 중');
  });

  it('회사가 정한 코드 이름으로 고르고, 외출은 시각 칸이 보인다', async () => {
    const api = createMockExceptionApi();
    vi.spyOn(api, 'codes').mockResolvedValue([
      { code: 'HOSP', name: '병원 외출', kind: 'OUTING' }, { code: 'LATE', name: '지각', kind: 'LATE' },
    ]);
    await act(async () => root.render(<AttendanceExceptionsWorkspace api={api} />));
    await flush();
    const form = host.querySelector('form')!;
    expect(fieldOf(form, '구분')!.value).toBe('HOSP');
    expect(byText(form, 'option', '병원 외출')).toBeTruthy();
    expect(fieldOf(form, '외출 시작')).not.toBeNull();
    expect(fieldOf(form, '늦은 시간(분)')).toBeNull();
    act(() => choose(fieldOf(form, '구분')!, 'LATE'));
    expect(fieldOf(form, '외출 시작')).toBeNull();
    expect(fieldOf(form, '늦은 시간(분)')).not.toBeNull();
  });

  it('승인된 신청은 취소 사유를 적어 취소 결재를 올린다', async () => {
    const api = createMockExceptionApi();
    vi.spyOn(api, 'mine').mockResolvedValue([{
      requestId: 9, empId: 1, workDate: '2099-03-10', code: 'LATE', kind: 'LATE', minutes: 30, outingStartMin: null, outingEndMin: null,
      reason: '교통', status: 'APPROVED', requestedAt: '2099-03-10T08:00:00', decidedAt: '2099-03-10T09:00:00', approvalId: 3,
      registeredBy: null, cancelStatus: null,
    }]);
    const cancel = vi.spyOn(api, 'cancel').mockResolvedValue();
    await act(async () => root.render(<AttendanceExceptionsWorkspace api={api} />));
    await flush();
    await act(async () => byText(host, 'button', '취소 요청')!.click());
    const form = host.querySelector<HTMLFormElement>('form[aria-label="취소 요청"]')!;
    act(() => type(fieldOf(form, '취소 사유')!, '정상 출근함'));
    await act(async () => byText(form, 'button', '취소 결재 올리기')!.click());
    await flush();
    expect(cancel).toHaveBeenCalledWith(9, '정상 출근함');
  });

  it('근태 담당자만 대리 등록 탭이 보이고, 대상 사원 ID로 신청한다', async () => {
    const api = createMockExceptionApi();
    const create = vi.spyOn(api, 'create');
    await act(async () => root.render(<AttendanceExceptionsWorkspace api={api} />));
    await flush();
    expect(byText(host, 'button', '대리 등록')).toBeUndefined();
    await act(async () => root.render(<AttendanceExceptionsWorkspace api={api} canProxy />));
    await flush();
    await act(async () => byText(host, 'button', '대리 등록')!.click());
    const pick = host.querySelector<HTMLFormElement>('form[aria-label="대상 사원"]')!;
    act(() => type(fieldOf(pick, '사원 ID')!, '7'));
    await act(async () => byText(pick, 'button', '불러오기')!.click());
    await flush();
    const form = host.querySelector<HTMLFormElement>('form[aria-label="근태 예외 신청"]')!;
    act(() => choose(fieldOf(form, '구분')!, 'ABSENT'));
    act(() => type(fieldOf(form, '근무일')!, '2099-03-10'));
    act(() => type(fieldOf(form, '사유')!, '무단'));
    await act(async () => byText(form, 'button', '신청')!.click());
    await flush();
    expect(create).toHaveBeenCalledWith(expect.objectContaining({ empId: 7, code: 'ABSENT' }));
    expect(host.querySelector('tbody')!.textContent).toContain('대리 등록');
  });

  it('서버 오류 메시지를 그대로 보여 준다', async () => {
    const api = createMockExceptionApi();
    vi.spyOn(api, 'create').mockRejectedValue(new Error('2099-03-10은 출퇴근 기록으로 실적을 만드는 날이라 예외 신청 대신 출퇴근 기록·근태 정정으로 처리해요'));
    await act(async () => root.render(<AttendanceExceptionsWorkspace api={api} />));
    await flush();
    const form = host.querySelector('form')!;
    act(() => choose(fieldOf(form, '구분')!, 'LATE'));
    act(() => type(fieldOf(form, '근무일')!, '2099-03-10'));
    act(() => type(fieldOf(form, '늦은 시간(분)')!, '20'));
    act(() => type(fieldOf(form, '사유')!, '교통'));
    await act(async () => byText(form, 'button', '신청')!.click());
    await flush();
    expect(host.querySelector('[role="alert"]')!.textContent).toContain('근태 정정');
  });
});
