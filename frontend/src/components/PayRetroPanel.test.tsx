import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { createMockEmployeeSearchApi } from '../api/employeeSearch';
import type { EmployeeSummary } from '../api/org';
import { createMockPayRetroApi, type PayRetroApi } from '../api/payRetro';
import { ApiError } from '../api/types';
import { PayRetroPanel } from './PayRetroPanel';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

/** #511 임금 인상 소급 탭. 사원·금액은 모두 가짜 값. */
const fake: EmployeeSummary = {
  empId: 7, empNo: 'F0007', name: '가짜칠', currentDeptId: 10, jobGradeCode: null, jobTitleCode: null,
  employmentTypeCode: 'REGULAR', hireDate: '2020-01-01', retireDate: null,
};
const people = createMockEmployeeSearchApi([fake], { 10: '가짜팀' });
const wait = (ms = 0) => act(async () => { await new Promise((r) => setTimeout(r, ms)); });
const button = (host: ParentNode, text: string) => [...host.querySelectorAll('button')].find((b) => b.textContent?.trim() === text);
function setValue(el: HTMLInputElement | HTMLSelectElement, value: string) {
  const proto = el instanceof HTMLSelectElement ? HTMLSelectElement.prototype : HTMLInputElement.prototype;
  Object.getOwnPropertyDescriptor(proto, 'value')!.set!.call(el, value);
  el.dispatchEvent(new Event(el instanceof HTMLSelectElement ? 'change' : 'input', { bubbles: true }));
}

describe('PayRetroPanel', () => {
  let host: HTMLDivElement;
  let root: Root;
  beforeEach(() => { host = document.createElement('div'); document.body.appendChild(host); root = createRoot(host); });
  afterEach(() => { act(() => root.unmount()); host.remove(); });

  const render = async (api: PayRetroApi, toast = vi.fn(), onApplied = vi.fn()) => {
    await act(async () => { root.render(<PayRetroPanel api={api} runId={9} canWrite toast={toast} people={people} onApplied={onApplied} />); });
    await wait();
  };
  const fillRequest = async () => {
    await act(async () => setValue(host.querySelector<HTMLInputElement>('[aria-label="인상 적용일"]')!, '2026-09-01'));
    await act(async () => setValue(host.querySelector<HTMLInputElement>('[aria-label="마지막 귀속월"]')!, '2026-10'));
    const search = host.querySelector<HTMLInputElement>('.emp-picker input[type="search"], .emp-picker input[type="text"], .emp-picker input')!;
    await act(async () => { search.focus(); setValue(search, '가짜칠'); });
    await wait(300);
    const pick = host.querySelector<HTMLInputElement>('.emp-picker__row input[type="checkbox"], .emp-picker__row input')!;
    await act(async () => { pick.click(); });
    await wait();
    await act(async () => setValue(host.querySelector<HTMLInputElement>('[aria-label="가짜칠 인상 임금"]')!, '3,300,000'));
  };

  it('소급분 항목을 지정하지 않으면 안내하고, 서로 다른 항목으로 저장한다', async () => {
    const api = createMockPayRetroApi();
    const save = vi.spyOn(api, 'saveSetting');
    await render(api);
    expect(host.textContent).toContain('설정 필요');
    await act(async () => { button(host, '소급분 항목')!.click(); });
    await act(async () => setValue(host.querySelector<HTMLSelectElement>('select[aria-label="소급분(과세)"]')!, 'RETRO_T'));
    await act(async () => setValue(host.querySelector<HTMLSelectElement>('select[aria-label="소급분(비과세)"]')!, 'RETRO_N'));
    await act(async () => { button(host, '저장')!.click(); });
    await wait();
    expect(save).toHaveBeenCalledWith({ taxableItem: 'RETRO_T', nontaxItem: 'RETRO_N' });
  });

  it('미리보기 → 근거를 적어 반영 → 이력에서 사유를 적어 취소한다', async () => {
    const api = createMockPayRetroApi();
    await api.saveSetting({ taxableItem: 'RETRO_T', nontaxItem: 'RETRO_N' });
    const apply = vi.spyOn(api, 'apply');
    const cancel = vi.spyOn(api, 'cancel');
    const onApplied = vi.fn();
    await render(api, vi.fn(), onApplied);
    await fillRequest();
    await act(async () => { button(host, '차액 미리보기')!.click(); });
    await wait();
    const table = host.querySelector('table[aria-label="소급 차액"]')!;
    expect(table.textContent).toContain('가짜칠');
    expect(table.textContent).toContain('3,000,000 → 3,100,000');
    expect(table.textContent).toContain('+4,000');

    // 근거 없이 반영하면 막는다
    await act(async () => { button(host, '이 차수에 반영')!.click(); });
    await wait();
    expect(apply).not.toHaveBeenCalled();
    expect(host.querySelector('[role="alert"]')?.textContent).toContain('반영 근거');

    await act(async () => setValue(host.querySelector<HTMLInputElement>('[aria-label="반영 근거"]')!, '가짜 임금협약'));
    await act(async () => { button(host, '이 차수에 반영')!.click(); });
    await wait();
    expect(apply).toHaveBeenCalledWith(9, {
      effectiveFrom: '2026-09-01', toMonth: '2026-10', employees: [{ empId: 7, wageType: 'MONTHLY', amount: 3_300_000 }], reason: '가짜 임금협약',
    });
    expect(onApplied).toHaveBeenCalledTimes(1);
    expect(host.textContent).toContain('반영 중');

    await act(async () => { button(host, '반영 취소')!.click(); });
    await act(async () => setValue(document.querySelector<HTMLInputElement>('[aria-label="취소 사유"]')!, '금액 정정'));
    await act(async () => { button(document, '취소하기')!.click(); });
    await wait();
    expect(cancel).toHaveBeenCalledWith(9, 1, '금액 정정');
    expect(host.textContent).toContain('취소됨');
    expect(onApplied).toHaveBeenCalledTimes(2);
  });

  it('막힘이 있으면 반영 버튼을 보이지 않고 서버 문구를 보여 준다', async () => {
    const api: PayRetroApi = {
      ...createMockPayRetroApi(),
      preview: async (runId) => ({ runId, rows: [], blockers: ['귀속연도가 다른 소급은 반영할 수 없어요'], notes: ['외부 결과 달은 수기로 처리해 주세요'],
        totalPay: 0, totalIncomeTax: 0, totalLocalTax: 0 }),
      apply: async () => { throw new ApiError(409, '막힘'); },
    };
    await render(api);
    await fillRequest();
    await act(async () => { button(host, '차액 미리보기')!.click(); });
    await wait();
    const notices = host.querySelector('[aria-label="소급 막힘과 안내"]')!;
    expect(notices.textContent).toContain('귀속연도가 다른 소급');
    expect(notices.textContent).toContain('수기 처리');
    expect(button(host, '이 차수에 반영')).toBeUndefined();
  });
});
