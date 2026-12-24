import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { createMockExceptionApi } from '../api/attendanceExceptions';
import {
  createMockTypeRequestApi, DEMO_TYPE_CODES, periodOf, toTypeRequestBody, validateTypeRequest, type TypeRequestInput,
} from '../api/attendanceTypeRequests';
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

const [TRIP, FIELD] = DEMO_TYPE_CODES;
const base: TypeRequestInput = {
  empId: null, code: TRIP.code, fromDate: '2099-03-02', toDate: '2099-03-03', unit: 'DAY', half: null, start: '', end: '',
  place: ' 가짜시 ', reason: ' 가짜 고객사 방문 ', proof: null,
};

describe('근태 구분 신청 입력 검사 (#374)', () => {
  it('코드가 허용한 단위만, 장소 필수 코드는 장소, 반일은 앞·뒤, 시간은 하루만', () => {
    expect(validateTypeRequest(base, TRIP)).toBeNull();
    expect(validateTypeRequest({ ...base, unit: 'HOUR' }, TRIP)).toContain('이 단위로 신청할 수 없어요');
    expect(validateTypeRequest({ ...base, place: ' ' }, TRIP)).toBe('장소를 입력해 주세요');
    expect(validateTypeRequest({ ...base, unit: 'HALF_DAY' }, TRIP)).toBe('앞·뒤 반일 중 하나를 골라 주세요');
    expect(validateTypeRequest({ ...base, toDate: '2099-03-01' }, TRIP)).toBe('종료일은 시작일과 같거나 뒤여야 해요');
    const hour = { ...base, code: FIELD.code, unit: 'HOUR' as const, toDate: base.fromDate, start: '13:00', end: '18:00' };
    expect(validateTypeRequest(hour, FIELD)).toBeNull();
    expect(validateTypeRequest({ ...hour, toDate: '2099-03-03' }, FIELD)).toBe('시간 단위는 하루만 신청할 수 있어요');
    expect(validateTypeRequest({ ...hour, end: '' }, FIELD)).toBe('시작·끝 시각을 입력해 주세요');
    expect(validateTypeRequest({ ...base, proof: null }, { ...TRIP, proofRequired: true })).toBe('증빙 파일을 함께 내 주세요');
    expect(toTypeRequestBody(hour)).toMatchObject({ unit: 'HOUR', startMin: 780, endMin: 1080, half: null, place: '가짜시', reason: '가짜 고객사 방문' });
    expect(toTypeRequestBody({ ...base, start: '09:00', end: '10:00' })).toMatchObject({ startMin: null, endMin: null });
  });

  it('기간 글은 반일·시간을 함께 보인다', () => {
    expect(periodOf({ fromDate: '2099-03-02', toDate: '2099-03-02', unit: 'HALF_DAY', half: 'AM', startMin: null, endMin: null })).toBe('2099-03-02 앞 반일');
    expect(periodOf({ fromDate: '2099-03-02', toDate: '2099-03-02', unit: 'HOUR', half: null, startMin: 780, endMin: 1080 })).toBe('2099-03-02 13:00~18:00');
    expect(periodOf({ fromDate: '2099-03-02', toDate: '2099-03-04', unit: 'DAY', half: null, startMin: null, endMin: null })).toBe('2099-03-02 ~ 2099-03-04 종일');
  });
});

describe('근태 구분 신청 화면', () => {
  let host: HTMLDivElement;
  let root: Root;
  beforeEach(() => { host = document.createElement('div'); document.body.appendChild(host); root = createRoot(host); });
  afterEach(() => { act(() => root.unmount()); host.remove(); });

  it('출장·외근 등 탭에서 신청하면 목록에 결재 중으로 보인다', async () => {
    const api = createMockTypeRequestApi();
    const create = vi.spyOn(api, 'create');
    await act(async () => root.render(<AttendanceExceptionsWorkspace api={createMockExceptionApi()} typeApi={api} />));
    await flush();
    await act(async () => byText(host, 'button', '출장·외근 등')!.click());
    await flush();
    const form = host.querySelector<HTMLFormElement>('form[aria-label="근태 구분 신청"]')!;
    expect(fieldOf(form, '구분')!.value).toBe(TRIP.code);
    act(() => choose(fieldOf(form, '단위')!, 'HALF_DAY'));
    act(() => choose(fieldOf(form, '반일')!, 'AM'));
    act(() => type(fieldOf(form, '시작일')!, '2099-03-02'));
    act(() => type(fieldOf(form, '종료일')!, '2099-03-02'));
    act(() => type(fieldOf(form, '장소')!, '가짜시'));
    act(() => type(fieldOf(form, '사유')!, '가짜 고객사 방문'));
    await act(async () => byText(form, 'button', '신청')!.click());
    await flush();
    expect(create).toHaveBeenCalledWith(expect.objectContaining({ code: TRIP.code, unit: 'HALF_DAY', half: 'AM', empId: null }));
    const table = host.querySelector('table[aria-label="근태 구분 신청 목록"]')!;
    expect(table.textContent).toContain('출장');
    expect(table.textContent).toContain('2099-03-02 앞 반일');
    expect(table.textContent).toContain('결재 중');
  });

  it('외근(시간 단위)을 고르면 시작·끝 시각 칸이 보이고 종료일 칸은 없다', async () => {
    const api = createMockTypeRequestApi();
    await act(async () => root.render(<AttendanceExceptionsWorkspace api={createMockExceptionApi()} typeApi={api} />));
    await flush();
    await act(async () => byText(host, 'button', '출장·외근 등')!.click());
    await flush();
    const form = host.querySelector<HTMLFormElement>('form[aria-label="근태 구분 신청"]')!;
    act(() => choose(fieldOf(form, '구분')!, FIELD.code));
    act(() => choose(fieldOf(form, '단위')!, 'HOUR'));
    expect(fieldOf(form, '시작')).not.toBeNull();
    expect(fieldOf(form, '끝')).not.toBeNull();
    expect(fieldOf(form, '종료일')).toBeNull();
    expect(fieldOf(form, '날짜')).not.toBeNull();
  });
});
