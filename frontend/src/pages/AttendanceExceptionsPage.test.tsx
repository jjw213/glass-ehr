import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import {
  createMockExceptionApi, toExceptionBody, validateException, type ExceptionInput,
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

const base: ExceptionInput = { workDate: '2099-03-10', kind: 'LATE', minutes: 30, reason: ' 병원 ' };

describe('근태 예외 신청 입력 검사 (#285)', () => {
  it('지각·조퇴는 1~1440분, 결근은 분 없이, 사유 필수', () => {
    expect(validateException(base)).toBeNull();
    expect(validateException({ ...base, minutes: null })).toBe('지각·조퇴 분은 1~1440 사이 정수로 입력해 주세요');
    expect(validateException({ ...base, kind: 'EARLY_LEAVE', minutes: 1441 })).not.toBeNull();
    expect(validateException({ ...base, kind: 'ABSENT', minutes: null })).toBeNull();
    expect(validateException({ ...base, reason: '  ' })).toBe('사유를 입력해 주세요');
    expect(validateException({ ...base, workDate: '' })).toBe('근무일을 입력해 주세요');
    expect(toExceptionBody({ ...base, kind: 'ABSENT' })).toEqual({ workDate: '2099-03-10', kind: 'ABSENT', minutes: null, reason: '병원' });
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
    expect(create).toHaveBeenCalledWith({ workDate: '2099-03-10', kind: 'ABSENT', minutes: null, reason: '개인 사정' });
    expect(host.querySelector('tbody')!.textContent).toContain('결근');
    expect(host.querySelector('tbody')!.textContent).toContain('결재 중');
  });

  it('서버 오류 메시지를 그대로 보여 준다', async () => {
    const api = createMockExceptionApi();
    vi.spyOn(api, 'create').mockRejectedValue(new Error('2099-03-10은 출퇴근 기록으로 실적을 만드는 날이라 예외 신청 대신 출퇴근 기록·근태 정정으로 처리해요'));
    await act(async () => root.render(<AttendanceExceptionsWorkspace api={api} />));
    await flush();
    const form = host.querySelector('form')!;
    act(() => type(fieldOf(form, '근무일')!, '2099-03-10'));
    act(() => type(fieldOf(form, '늦은 시간(분)')!, '20'));
    act(() => type(fieldOf(form, '사유')!, '교통'));
    await act(async () => byText(form, 'button', '신청')!.click());
    await flush();
    expect(host.querySelector('[role="alert"]')!.textContent).toContain('근태 정정');
  });
});
