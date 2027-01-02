import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { JournalHead, JournalView, PayJournalApi } from '../api/payJournals';
import { PayJournalPanel } from './PayJournalPanel';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

/** #515 급여 차수 › 전표: 미매핑이면 생성 막음, 생성된 전표가 있으면 사유를 받아 재생성. */
const flush = () => act(async () => { for (let i = 0; i < 3; i++) await new Promise((r) => setTimeout(r, 0)); });

const HEAD: JournalHead = {
  runId: 7, generation: 1, confirmNo: 2, status: 'GENERATED', journalDate: '2026-07-10', accountingUnit: null, vendorCode: null,
  debitTotal: 5_000_000, creditTotal: 5_000_000, lineCount: 2, reason: null, createdBy: 'pay', createdAt: '2026-07-11T09:00:00',
  cancelledBy: null, cancelledAt: null, cancelReason: null,
};

function view(patch: Partial<JournalView> = {}): JournalView {
  return {
    confirmNo: 2, payDate: '2026-07-10', setting: { accountingUnit: 'AU01', vendorCode: null },
    draft: { debitTotal: 5_000_000, creditTotal: 5_000_000, issues: [], lines: [
      { lineNo: 1, side: 'D', accountCode: '801', accountName: '급여', unitType: 'ENTER', unitCode: null, unitName: null,
        kind: 'PAY', itemCode: 'BASE', itemName: '기본급', amount: 5_000_000 },
      { lineNo: 2, side: 'C', accountCode: '253', accountName: '미지급금', unitType: 'ENTER', unitCode: null, unitName: null,
        kind: 'NET', itemCode: 'NET', itemName: '실지급액', amount: 5_000_000 },
    ] },
    history: [], activeLines: [], activeStale: false, ...patch,
  };
}

function fakeApi(v: JournalView): PayJournalApi {
  return {
    overview: vi.fn(), create: vi.fn(), update: vi.fn(), remove: vi.fn(), saveSetting: vi.fn(),
    view: vi.fn(async () => v),
    generate: vi.fn(async () => HEAD),
    cancel: vi.fn(async () => HEAD),
    export: vi.fn(async () => ({ blob: new Blob(['x']), filename: 'j.xlsx' })),
  };
}

const button = (root: HTMLElement, text: string) =>
  [...root.querySelectorAll('button')].find((b) => b.textContent?.trim() === text) as HTMLButtonElement | undefined;

describe('PayJournalPanel', () => {
  let host: HTMLDivElement;
  let root: Root;
  beforeEach(() => { host = document.createElement('div'); document.body.appendChild(host); root = createRoot(host); });
  afterEach(() => { act(() => root.unmount()); host.remove(); document.body.innerHTML = ''; });

  it('검증 통과면 차대 합계를 쉼표로 보여 주고 생성한다', async () => {
    const api = fakeApi(view());
    await act(async () => root.render(<PayJournalPanel api={api} runId={7} canWrite toast={vi.fn()} />));
    await flush();
    expect(host.textContent).toContain('검증 통과');
    expect(host.textContent).toContain('차변 5,000,000원 · 대변 5,000,000원');
    await act(async () => button(host, '전표 생성')!.click());
    await flush();
    expect(api.generate).toHaveBeenCalledWith(7, null);
  });

  it('미매핑 항목이 있으면 생성 버튼을 막는다', async () => {
    const v = view();
    const api = fakeApi({ ...v, draft: { ...v.draft, issues: [{ code: 'UNMAPPED', message: '[공제] SYS.INCOME_TAX 소득세' }] } });
    await act(async () => root.render(<PayJournalPanel api={api} runId={7} canWrite toast={vi.fn()} />));
    await flush();
    expect(host.textContent).toContain('미매핑');
    expect(button(host, '전표 생성')!.disabled).toBe(true);
  });

  it('생성된 전표가 있으면 사유를 받아 재생성한다', async () => {
    const api = fakeApi(view({ history: [HEAD], activeLines: view().draft.lines }));
    await act(async () => root.render(<PayJournalPanel api={api} runId={7} canWrite toast={vi.fn()} />));
    await flush();
    await act(async () => button(host, '재생성')!.click());
    await flush();
    const input = document.querySelector('input[aria-label="전표 사유"]') as HTMLInputElement;
    await act(async () => {
      const setter = Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value')!.set!;
      setter.call(input, '계정 변경');
      input.dispatchEvent(new Event('input', { bubbles: true }));
    });
    const submit = [...document.querySelectorAll('.form__actions button')].find((b) => b.textContent === '재생성') as HTMLButtonElement;
    await act(async () => submit.click());
    await flush();
    expect(api.generate).toHaveBeenCalledWith(7, '계정 변경');
  });
});
