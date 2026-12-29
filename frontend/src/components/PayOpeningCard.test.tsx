import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { ImportApi } from '../api/employeeImport';
import { readySteps, type PayOpeningApi, type PayReadiness } from '../api/payOpening';
import { PayOpeningCard } from './PayOpeningCard';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

/** #422 급여 준비 순서 안내·기초 데이터 가져오기. 개수만 다루고 금액은 없다. */
const flush = () => act(async () => { for (let i = 0; i < 3; i++) await new Promise((r) => setTimeout(r, 0)); });
const EMPTY: PayReadiness = { startMonth: null, payItems: 0, empWithWage: 0, openingMonths: 0, openingWages: 0 };

function fakeImport(): ImportApi {
  return {
    template: vi.fn(async () => ({ blob: new Blob(['x']), filename: 't.csv' })),
    preview: vi.fn(),
    confirm: vi.fn(),
    batches: vi.fn(async () => []),
    undo: vi.fn(),
  };
}

describe('급여 준비 순서', () => {
  it('시작 귀속월 → 급여항목 → 사원 급여 정보 → 기초 데이터 순서로 남은 단계를 알려 준다', () => {
    const s = readySteps(EMPTY);
    expect(s.map((x) => x.title)).toEqual(['시작 귀속월', '급여항목', '사원 급여 정보', '기초 데이터']);
    expect(s.every((x) => !x.done)).toBe(true);
    expect(s[3].optional).toBe(true);
    const done = readySteps({ startMonth: '2099-07', payItems: 3, empWithWage: 2, openingMonths: 4, openingWages: 1 });
    expect(done.every((x) => x.done)).toBe(true);
    expect(done[3].note).toContain('올해 누계 4건');
  });
});

describe('PayOpeningCard', () => {
  let host: HTMLDivElement;
  let root: Root;
  beforeEach(() => { host = document.createElement('div'); document.body.appendChild(host); root = createRoot(host); });
  afterEach(() => { act(() => root.unmount()); host.remove(); });

  it('재구독 공백의 날짜와 가져오기 순서를 안내한다', async () => {
    const api = {
      readiness: async () => ({ ...EMPTY, gaps: [{ from: '2099-04-01', to: '2099-06-30' }] }),
      imports: { months: fakeImport(), wages: fakeImport() },
    };
    await act(async () => { root.render(<PayOpeningCard api={api} />); });
    expect(host.textContent).toContain('2099-04-01 ~ 2099-06-30');
    expect(host.textContent).toContain('다음 급여 확정 전에 기초 데이터');
  });

  it('필수 단계 개수를 보여 주고 가져오기 창을 대상별로 연다', async () => {
    const api: PayOpeningApi = {
      readiness: vi.fn(async () => ({ ...EMPTY, startMonth: '2099-07', payItems: 2 })),
      imports: { months: fakeImport(), wages: fakeImport() },
    };
    await act(async () => { root.render(<PayOpeningCard api={api} />); });
    await flush();
    expect(host.textContent).toContain('필수 준비 1단계가 남았어요');
    expect(host.querySelectorAll('[aria-label="급여 준비 순서"] tbody tr')).toHaveLength(4);
    const btn = (t: string) => [...host.querySelectorAll('button')].find((b) => b.textContent?.includes(t))!;
    await act(async () => { btn('최근 임금 가져오기').click(); });
    await flush();
    expect(api.imports.wages.batches).toHaveBeenCalled();
    expect(api.imports.months.batches).not.toHaveBeenCalled();
  });

  it('권한이 없으면 가져오기 버튼을 숨긴다', async () => {
    const api: PayOpeningApi = { readiness: vi.fn(async () => EMPTY), imports: { months: fakeImport(), wages: fakeImport() } };
    await act(async () => { root.render(<PayOpeningCard api={api} canWrite={false} canDelete={false} />); });
    await flush();
    expect(host.textContent).not.toContain('가져오기');
  });
});
