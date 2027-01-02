import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { JournalOverview, PayJournalApi } from '../api/payJournals';
import { PayJournalRuleTab } from './PayJournalRuleTab';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

/** 전표 기준 탭(2027-01-03): 구분 전체(기본) 기준, 회사 부담분 포함·빼기 설정. */
const flush = () => act(async () => { for (let i = 0; i < 3; i++) await new Promise((r) => setTimeout(r, 0)); });

const OVERVIEW: JournalOverview = {
  rules: [{ ruleId: 1, kind: 'PAY', itemCode: '*', debitAccount: '801', debitName: '급여', creditAccount: null, creditName: null,
    unit: 'ENTER', effectiveFrom: '2026-01-01', effectiveTo: null }],
  candidates: [{ kind: 'PAY', itemCode: 'BASE_PAY', itemName: '기본급' }, { kind: 'NET', itemCode: 'NET', itemName: '실지급액' }],
  setting: { accountingUnit: null, vendorCode: null, employerMode: 'INCLUDE' },
};

function fakeApi(): PayJournalApi {
  let setting = OVERVIEW.setting;
  return {
    overview: vi.fn(async () => ({ ...OVERVIEW, setting })),
    create: vi.fn(async (req) => ({ ruleId: 2, ...req })),
    update: vi.fn(), remove: vi.fn(),
    saveSetting: vi.fn(async (req) => { setting = req; return req; }),
    view: vi.fn(), generate: vi.fn(), cancel: vi.fn(), export: vi.fn(),
  };
}

const button = (text: string) =>
  [...document.querySelectorAll('button')].find((b) => b.textContent?.trim() === text) as HTMLButtonElement | undefined;
const select = (label: string) => document.querySelector(`select[aria-label="${label}"]`) as HTMLSelectElement;
const change = (el: HTMLSelectElement | HTMLInputElement, value: string) => {
  const proto = el instanceof HTMLSelectElement ? HTMLSelectElement.prototype : HTMLInputElement.prototype;
  Object.getOwnPropertyDescriptor(proto, 'value')!.set!.call(el, value);
  el.dispatchEvent(new Event(el instanceof HTMLSelectElement ? 'change' : 'input', { bubbles: true }));
};

describe('PayJournalRuleTab', () => {
  let host: HTMLDivElement;
  let root: Root;
  beforeEach(() => { host = document.createElement('div'); document.body.appendChild(host); root = createRoot(host); });
  afterEach(() => { act(() => root.unmount()); host.remove(); document.body.innerHTML = ''; });

  it('구분 전체(기본) 기준을 목록에 보여 주고 새 기준은 전체(기본)로 시작한다', async () => {
    const api = fakeApi();
    await act(async () => root.render(<PayJournalRuleTab api={api} toast={vi.fn()} canWrite canDelete reload={0} />));
    await flush();
    expect(host.textContent).toContain('지급 전체(기본)');

    await act(async () => button('기준 추가')!.click());
    expect(select('전표 급여항목').value).toBe('*');
    await act(async () => change(select('항목 구분'), 'DEDUCT'));
    expect(select('전표 급여항목').value).toBe('*');
    await act(async () => change(document.querySelector('input[aria-label="대변 계정과목"]') as HTMLInputElement, '254'));
    await act(async () => button('저장')!.click());
    await flush();
    expect(api.create).toHaveBeenCalledWith(expect.objectContaining({ kind: 'DEDUCT', itemCode: '*', creditAccount: '254' }));
  });

  it('회사 부담분을 빼면 설정에 EXCLUDE 로 저장하고 기준 구분에서 회사 부담을 숨긴다', async () => {
    const api = fakeApi();
    await act(async () => root.render(<PayJournalRuleTab api={api} toast={vi.fn()} canWrite canDelete reload={0} />));
    await flush();
    await act(async () => change(select('회사 부담분'), 'EXCLUDE'));
    await act(async () => button('설정 저장')!.click());
    await flush();
    expect(api.saveSetting).toHaveBeenCalledWith({ accountingUnit: null, vendorCode: null, employerMode: 'EXCLUDE' });

    await act(async () => button('기준 추가')!.click());
    expect([...select('항목 구분').options].map((o) => o.value)).toEqual(['PAY', 'DEDUCT', 'NET']);
  });
});
