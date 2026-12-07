import { act, useState } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { DateField, MonthField, TimeField, normalizeDate, normalizeMonth, normalizeTime } from './DateFields';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

function type(el: HTMLInputElement, value: string) {
  Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value')!.set!.call(el, value);
  el.dispatchEvent(new Event('input', { bubbles: true }));
}
const key = (el: Element | null, k: string) => el!.dispatchEvent(new KeyboardEvent('keydown', { key: k, bubbles: true, cancelable: true }));
const active = () => document.activeElement as HTMLElement;
const dialog = () => document.querySelector<HTMLElement>('[role="dialog"]');
const input = (host: HTMLElement) => host.querySelector<HTMLInputElement>('input')!;
const openBtn = (host: HTMLElement) => host.querySelector<HTMLButtonElement>('.picker__btn')!;

type Kind = 'date' | 'time' | 'month';
function Harness({ kind, initial, onChange, ...rest }: { kind: Kind; initial: string; onChange: (v: string) => void; min?: string; max?: string; step?: number; required?: boolean; disabled?: boolean }) {
  const [v, setV] = useState(initial);
  const change = (next: string) => { setV(next); onChange(next); };
  return (
    <label className="field">
      <span className="field__label">기준일</span>
      {kind === 'date' && <DateField value={v} onChange={change} {...rest} />}
      {kind === 'time' && <TimeField value={v} onChange={change} {...rest} />}
      {kind === 'month' && <MonthField value={v} onChange={change} {...rest} />}
      <output>{v}</output>
    </label>
  );
}

describe('값 형식 정규화', () => {
  it('날짜는 YYYY-MM-DD·YYYYMMDD 를 받고 없는 날짜는 거부한다', () => {
    expect(normalizeDate('2026-12-07')).toBe('2026-12-07');
    expect(normalizeDate('20240229')).toBe('2024-02-29');
    expect(normalizeDate('2025-02-29')).toBeNull();
    expect(normalizeDate('2026-13-01')).toBeNull();
    expect(normalizeDate('2026-12-0')).toBeNull();
  });
  it('시간·월', () => {
    expect(normalizeTime('9:05')).toBe('09:05');
    expect(normalizeTime('2400')).toBeNull();
    expect(normalizeMonth('202612')).toBe('2026-12');
    expect(normalizeMonth('2026-00')).toBeNull();
  });
});

describe('DateField', () => {
  let host: HTMLDivElement; let root: Root;
  beforeEach(() => { host = document.createElement('div'); document.body.appendChild(host); root = createRoot(host); });
  afterEach(() => { vi.useRealTimers(); act(() => root.unmount()); host.remove(); });

  it('레이블과 연결되고, 달력에서 날짜를 고르면 YYYY-MM-DD 로 바꾸고 닫는다', async () => {
    const onChange = vi.fn();
    await act(async () => root.render(<Harness kind="date" initial="2026-12-07" onChange={onChange} />));
    expect(input(host).closest('label')?.textContent).toContain('기준일');
    expect(input(host).value).toBe('2026-12-07');
    await act(async () => { openBtn(host).click(); });
    expect(dialog()?.getAttribute('aria-label')).toBe('날짜 선택');
    const day15 = [...document.querySelectorAll<HTMLButtonElement>('.rdp-day_button')].find((b) => b.textContent === '15')!;
    await act(async () => { day15.click(); });
    expect(onChange).toHaveBeenLastCalledWith('2026-12-15');
    expect(dialog()).toBeNull();
    expect(active()).toBe(openBtn(host));
  });

  it('키보드: 화살표로 옮기고 Enter(버튼 누름)로 고르며 Esc 로 닫는다 — 월 경계를 넘는다', async () => {
    const onChange = vi.fn();
    await act(async () => root.render(<Harness kind="date" initial="2026-01-31" onChange={onChange} />));
    await act(async () => { openBtn(host).click(); });
    expect(active().getAttribute('aria-label')).toContain('1월 31일');
    await act(async () => { key(active(), 'ArrowRight'); });
    expect(active().getAttribute('aria-label')).toContain('2월 1일');
    await act(async () => { active().click(); }); // 브라우저에서 Enter 는 초점 버튼을 누른다
    expect(onChange).toHaveBeenLastCalledWith('2026-02-01');

    await act(async () => { openBtn(host).click(); });
    await act(async () => { key(active(), 'Escape'); });
    expect(dialog()).toBeNull();
    expect(active()).toBe(openBtn(host));
    expect(onChange).toHaveBeenCalledTimes(1);
  });

  it('min·max 밖의 날짜는 고를 수 없고 직접 입력도 받지 않는다', async () => {
    const onChange = vi.fn();
    await act(async () => root.render(<Harness kind="date" initial="2026-12-10" min="2026-12-05" max="2026-12-20" onChange={onChange} />));
    await act(async () => { openBtn(host).click(); });
    const btn = (d: string) => [...document.querySelectorAll<HTMLButtonElement>('.rdp-day_button')].find((b) => b.textContent === d)!;
    expect(btn('4').disabled).toBe(true);
    expect(btn('21').disabled).toBe(true);
    expect(btn('5').disabled).toBe(false);
    await act(async () => { key(active(), 'Escape'); });
    await act(async () => { type(input(host), '2026-12-01'); });
    expect(onChange).not.toHaveBeenCalled();
    expect(input(host).getAttribute('aria-invalid')).toBe('true');
    await act(async () => { input(host).dispatchEvent(new FocusEvent('focusout', { bubbles: true })); });
    expect(input(host).value).toBe('2026-12-01');
    expect(input(host).checkValidity()).toBe(false);
    await act(async () => { type(input(host), '20261220'); });
    expect(onChange).toHaveBeenLastCalledWith('2026-12-20');
    expect(input(host).checkValidity()).toBe(true);
  });

  it('서울 기준 오늘을 표시하고 오늘 버튼으로 선택한다', async () => {
    vi.useFakeTimers();
    vi.setSystemTime(new Date('2026-12-07T15:30:00Z'));
    const onChange = vi.fn();
    await act(async () => root.render(<Harness kind="date" initial="" onChange={onChange} />));
    await act(async () => { openBtn(host).click(); });
    expect(dialog()?.querySelector('[data-today="true"]')?.textContent).toBe('8');
    const today = [...dialog()!.querySelectorAll('button')].find((button) => button.textContent === '오늘')!;
    await act(async () => { today.click(); });
    expect(onChange).toHaveBeenLastCalledWith('2026-12-08');
    vi.useRealTimers();
  });

  it('빈 값: 입력이 비어 있고, 지우면 빈 문자열, 지우기 버튼도 빈 값', async () => {
    const onChange = vi.fn();
    await act(async () => root.render(<Harness kind="date" initial="" onChange={onChange} />));
    expect(input(host).value).toBe('');
    expect(input(host).placeholder).toBe('YYYY-MM-DD');
    await act(async () => { type(input(host), '2026-03-01'); });
    expect(onChange).toHaveBeenLastCalledWith('2026-03-01');
    await act(async () => { type(input(host), ''); });
    expect(onChange).toHaveBeenLastCalledWith('');
    await act(async () => { type(input(host), '2026-03-01'); });
    await act(async () => { openBtn(host).click(); });
    const clear = [...dialog()!.querySelectorAll('button')].find((b) => b.textContent === '지우기')!;
    await act(async () => { clear.click(); });
    expect(onChange).toHaveBeenLastCalledWith('');
  });

  it('disabled 면 입력과 달력 버튼이 모두 막힌다', async () => {
    await act(async () => root.render(<Harness kind="date" initial="2026-12-07" disabled onChange={vi.fn()} />));
    expect(input(host).disabled).toBe(true);
    expect(openBtn(host).disabled).toBe(true);
  });
});

describe('TimeField', () => {
  let host: HTMLDivElement; let root: Root;
  beforeEach(() => { host = document.createElement('div'); document.body.appendChild(host); root = createRoot(host); });
  afterEach(() => { act(() => root.unmount()); host.remove(); });

  it('분 step 에 맞는 분만 목록에 나오고 직접 입력도 step 에 맞아야 받는다', async () => {
    const onChange = vi.fn();
    await act(async () => root.render(<Harness kind="time" initial="09:00" step={15} onChange={onChange} />));
    await act(async () => { openBtn(host).click(); });
    const minutes = [...document.querySelectorAll('[role="listbox"][aria-label="분"] [role="option"]')].map((o) => o.textContent);
    expect(minutes).toEqual(['00분', '15분', '30분', '45분']);
    await act(async () => { key(active(), 'Escape'); });
    await act(async () => { type(input(host), '09:10'); });
    expect(onChange).not.toHaveBeenCalled();
    await act(async () => { type(input(host), '0945'); });
    expect(onChange).toHaveBeenLastCalledWith('09:45');
  });

  it('키보드로 시·분을 고르고 min·max 밖은 막힌다', async () => {
    const onChange = vi.fn();
    await act(async () => root.render(<Harness kind="time" initial="" step={30} min="09:00" max="18:00" onChange={onChange} />));
    await act(async () => { openBtn(host).click(); });
    expect(active().textContent).toBe('09시');
    expect(document.querySelector('[role="option"][data-v="08"]')?.getAttribute('aria-disabled')).toBe('true');
    await act(async () => { key(active(), 'ArrowDown'); });
    expect(active().textContent).toBe('10시');
    await act(async () => { key(active(), 'Enter'); });
    await act(async () => { await new Promise((r) => setTimeout(r, 0)); });
    expect(onChange).toHaveBeenLastCalledWith('10:00');
    expect(active().textContent).toBe('00분');
    await act(async () => { key(active(), 'ArrowDown'); });
    await act(async () => { key(active(), 'Enter'); });
    expect(onChange).toHaveBeenLastCalledWith('10:30');
    expect(dialog()).toBeNull();
  });
});

describe('MonthField', () => {
  let host: HTMLDivElement; let root: Root;
  beforeEach(() => { host = document.createElement('div'); document.body.appendChild(host); root = createRoot(host); });
  afterEach(() => { vi.useRealTimers(); act(() => root.unmount()); host.remove(); });

  it('서울 기준 현재 월을 표시하고 빈 값의 초기 위치로 사용한다', async () => {
    vi.useFakeTimers();
    vi.setSystemTime(new Date('2026-12-31T15:30:00Z'));
    await act(async () => root.render(<Harness kind="month" initial="" onChange={vi.fn()} />));
    await act(async () => { openBtn(host).click(); });
    expect(dialog()?.textContent).toContain('2027년');
    expect(active().textContent).toBe('1월');
    expect(active().getAttribute('aria-current')).toBe('date');
    expect(active().classList.contains('today')).toBe(true);
  });

  it('화살표로 해를 넘겨 다음 해 1월을 고른다', async () => {
    const onChange = vi.fn();
    await act(async () => root.render(<Harness kind="month" initial="2026-12" onChange={onChange} />));
    await act(async () => { openBtn(host).click(); });
    expect(active().textContent).toBe('12월');
    await act(async () => { key(active(), 'ArrowRight'); });
    expect(dialog()?.textContent).toContain('2027년');
    expect(active().textContent).toBe('1월');
    await act(async () => { active().click(); });
    expect(onChange).toHaveBeenLastCalledWith('2027-01');
  });

  it('min·max 밖의 달은 막힌다', async () => {
    await act(async () => root.render(<Harness kind="month" initial="2026-06" min="2026-03" max="2026-09" onChange={vi.fn()} />));
    await act(async () => { openBtn(host).click(); });
    const m = (t: string) => [...document.querySelectorAll<HTMLButtonElement>('.month-pick__m')].find((b) => b.textContent === t)!;
    expect(m('2월').disabled).toBe(true);
    expect(m('3월').disabled).toBe(false);
    expect(m('10월').disabled).toBe(true);
  });
});
