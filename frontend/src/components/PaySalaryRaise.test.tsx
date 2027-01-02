import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { createMockPaySalaryRaiseApi, httpPaySalaryRaiseApi, validateSim, type PaySalaryRaiseApi, type SimRequest } from '../api/paySalaryRaise';
import { PaySalaryRaise } from './PaySalaryRaise';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

/** #514 인상 시뮬레이션. 사원·금액은 모두 가짜 값(2099년). */
const flush = () => act(async () => { await new Promise((r) => setTimeout(r, 0)); });
const button = (host: ParentNode, text: string) => [...host.querySelectorAll('button')].find((b) => b.textContent?.trim() === text)!;
function setValue(el: HTMLInputElement, value: string) {
  Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value')!.set!.call(el, value);
  el.dispatchEvent(new Event('input', { bubbles: true }));
}
const field = (root: ParentNode, label: string) =>
  [...root.querySelectorAll('label.field')].find((l) => l.querySelector('.field__label')?.textContent?.startsWith(label))!
    .querySelector('input, select') as HTMLInputElement;
const cells = (host: HTMLElement, label: string) =>
  [...host.querySelectorAll(`[aria-label="${label}"] tbody tr`)].map((r) => [...r.querySelectorAll('td')].map((td) => td.textContent?.trim()));

describe('인상 시뮬레이션 검사', () => {
  const base: SimRequest = { effectiveFrom: '2099-03-01', targets: [], mode: 'RATE', value: 5, unit: 1, rounding: 'DOWN', reason: null, expectedAfterTotal: null, previewToken: null };
  it('서버와 같은 형식 검사', () => {
    expect(validateSim(base)).toBeNull();
    expect(validateSim({ ...base, value: 3.123 })).toContain('소수 둘째');
    expect(validateSim({ ...base, mode: 'AMOUNT', value: 1.5 })).toContain('원 단위');
    expect(validateSim({ ...base, effectiveFrom: '' })).toContain('적용 시작일');
  });
  it('서버 경로', async () => {
    const fetchMock = vi.fn(async () => new Response('{}', { status: 200, headers: { 'Content-Type': 'application/json' } }));
    vi.stubGlobal('fetch', fetchMock);
    await httpPaySalaryRaiseApi.composition(7);
    await httpPaySalaryRaiseApi.simulate(base);
    const urls = fetchMock.mock.calls.map((c) => String((c as unknown[])[0]));
    expect(urls[0]).toMatch(/\/api\/pay-salary-raise\/7\/composition$/);
    expect(urls[1]).toMatch(/\/api\/pay-salary-raise\/simulate$/);
    vi.unstubAllGlobals();
  });
});

describe('인상 시뮬레이션 화면', () => {
  let host: HTMLDivElement;
  let root: Root;
  let api: PaySalaryRaiseApi;
  const toast = vi.fn();

  beforeEach(() => {
    host = document.createElement('div');
    document.body.appendChild(host);
    root = createRoot(host);
    api = createMockPaySalaryRaiseApi();
  });
  afterEach(() => { act(() => root.unmount()); host.remove(); toast.mockReset(); });

  it('미리보기 합계를 보여 주고, 승인하면 미리본 합계로 반영한다', async () => {
    const simulate = vi.spyOn(api, 'simulate');
    const apply = vi.spyOn(api, 'apply');
    await act(async () => { root.render(<PaySalaryRaise api={api} today="2099-03-01" toast={toast} canWrite tabs="인상" />); });
    expect(button(host, '승인·반영').disabled).toBe(true);
    await act(async () => { setValue(field(host, '인상률'), '5'); });
    await act(async () => { button(host, '미리보기').click(); });
    await flush();

    // 가상 사원 1: 연봉 36,000,000 → 37,800,000(+고정 수당 200,000×12), 가상 사원 2: 월 3,000,000 → 3,150,000
    expect(cells(host, '사원별 인상').map((r) => r[3])).toEqual(['+1,800,000원', '+1,800,000원']);
    expect(cells(host, '인상 합계')[0]).toEqual(['임금(기본 + 고정 수당)', '74,400,000원', '78,000,000원', '+3,600,000원']);
    expect(api.apply).not.toHaveBeenCalled();

    await act(async () => { button(host, '승인·반영').click(); });
    await flush();
    expect(apply).toHaveBeenCalledWith(expect.objectContaining({ mode: 'RATE', value: 5, expectedAfterTotal: 78_000_000 }));
    const preview = await simulate.mock.results[0].value;
    expect(preview.previewToken).toBeTruthy();
    expect(apply.mock.calls[0][0].previewToken).toBe(preview.previewToken);
    expect(toast).toHaveBeenCalledWith('2명의 임금 이력에 반영했어요');
  });

  it('금액 방식에서 마이너스 기호 뒤에 숫자를 이어 입력하면 감액을 정수로 요청한다', async () => {
    const simulate = vi.spyOn(api, 'simulate');
    await act(async () => { root.render(<PaySalaryRaise api={api} today="2099-03-01" toast={toast} canWrite tabs="인상" />); });
    await act(async () => { button(host, '금액(원)').click(); });
    const amount = field(host, '인상 금액');
    await act(async () => { setValue(amount, '-'); });
    expect(amount.value).toBe('-');
    for (const digit of '50000') {
      await act(async () => { setValue(amount, amount.value + digit); });
    }
    expect(amount.value).toBe('-50,000');
    await act(async () => { button(host, '미리보기').click(); });
    expect(simulate).toHaveBeenCalledWith(expect.objectContaining({ mode: 'AMOUNT', value: -50_000 }));
  });

  it('형식이 틀리면 서버에 보내지 않는다', async () => {
    const simulate = vi.spyOn(api, 'simulate');
    await act(async () => { root.render(<PaySalaryRaise api={api} today="2099-03-01" toast={toast} canWrite tabs="인상" />); });
    await act(async () => { setValue(field(host, '인상률'), '3.123'); });
    await act(async () => { button(host, '미리보기').click(); });
    expect(simulate).not.toHaveBeenCalled();
    expect(host.querySelector('[role="alert"]')?.textContent).toContain('소수 둘째');
  });
});
