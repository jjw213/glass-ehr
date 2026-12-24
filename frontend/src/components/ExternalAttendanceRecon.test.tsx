import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { createMemoryExternalAttendanceApi, httpExternalAttendanceApi, type ExternalAttendanceApi, type Recon } from '../api/externalAttendance';
import { ExternalAttendanceRecon } from './ExternalAttendanceRecon';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

/** #358 근무 집계 대조표. 사번·이름은 모두 가짜 값. */
const flush = () => act(async () => { await new Promise((r) => setTimeout(r, 0)); });
const button = (root: ParentNode, text: string) => [...root.querySelectorAll('button')].find((b) => b.textContent?.trim().includes(text));
const click = (el: Element) => act(async () => { (el as HTMLElement).click(); });

const RECON: Recon = {
  batchId: 7, comparedDays: 3,
  diffs: [
    { empId: 1, empNo: 'T0001', name: '가짜사원', date: '2026-11-03', item: 'OVERTIME', itemLabel: '연장', externalMinutes: 120, glassMinutes: 60, diffMinutes: 60, cause: 'OVERTIME_NOT_APPROVED', causeLabel: '연장 미승인' },
    { empId: 1, empNo: 'T0001', name: '가짜사원', date: '2026-11-03', item: 'NIGHT', itemLabel: '야간', externalMinutes: 30, glassMinutes: 0, diffMinutes: 30, cause: 'UNKNOWN', causeLabel: '확인 필요' },
  ],
  totals: [{ empId: 1, empNo: 'T0001', name: '가짜사원', diffDays: 1, items: [
    { item: 'OVERTIME', itemLabel: '연장', externalMinutes: 180, glassMinutes: 120, diffMinutes: 60 },
    { item: 'NIGHT', itemLabel: '야간', externalMinutes: 30, glassMinutes: 0, diffMinutes: 30 },
  ] }],
};

describe('httpExternalAttendanceApi 대조', () => {
  afterEach(() => vi.unstubAllGlobals());
  it('대조표·CSV 경로를 부른다', async () => {
    const fetchMock = vi.fn(async () => new Response(JSON.stringify(RECON), { status: 200 }));
    vi.stubGlobal('fetch', fetchMock);
    await httpExternalAttendanceApi.reconciliation(7);
    await httpExternalAttendanceApi.exportReconciliation(7);
    const calls = fetchMock.mock.calls as unknown as [string, RequestInit][];
    expect(calls.map((c) => `${c[1].method} ${c[0]}`)).toEqual([
      'GET /api/imports/external-attendance/batches/7/reconciliation',
      'GET /api/imports/external-attendance/batches/7/reconciliation/export',
    ]);
  });
});

describe('ExternalAttendanceRecon', () => {
  let host: HTMLDivElement;
  let root: Root;
  beforeEach(() => { host = document.createElement('div'); document.body.appendChild(host); root = createRoot(host); });
  afterEach(() => { act(() => root.unmount()); host.remove(); });

  const api = (): ExternalAttendanceApi => {
    const base = createMemoryExternalAttendanceApi();
    return {
      ...base,
      importApi: {
        ...base.importApi,
        batches: async () => [
          { batchId: 6, target: 'EXTERNAL_ATTENDANCE', fileName: 'old.csv', rowCount: 2, status: 'UNDONE', createdBy: 't', createdAt: '2026-11-30T09:00:00', undoneBy: 't', undoneAt: '2026-11-30T10:00:00' },
          { batchId: 7, target: 'EXTERNAL_ATTENDANCE', fileName: 'fake.csv', rowCount: 3, status: 'APPLIED', createdBy: 't', createdAt: '2026-12-01T09:00:00', undoneBy: null, undoneAt: null },
        ],
      },
      reconciliation: vi.fn(async () => RECON),
    };
  };

  it('적용 중인 묶음의 다른 칸과 원인, 사원별 합계를 보여 준다', async () => {
    const a = api();
    await act(async () => root.render(<ExternalAttendanceRecon api={a} open onClose={() => {}} />));
    await flush();
    await flush();
    expect(a.reconciliation).toHaveBeenCalledWith(7);
    const select = document.querySelector('[aria-label="가져오기 묶음"]') as HTMLSelectElement;
    expect([...select.options].map((o) => o.value)).toEqual(['7']);
    const rows = [...document.querySelectorAll('table[aria-label="다른 칸"] tbody tr')].map((tr) => tr.textContent);
    expect(rows).toEqual(['T0001가짜사원2026-11-03연장12060+60연장 미승인', 'T0001가짜사원2026-11-03야간300+30확인 필요']);
    await click(button(document, '사원별 합계')!);
    expect(document.querySelector('table[aria-label="사원별 합계"]')?.textContent).toContain('연장 +60 · 야간 +30');
    // 버튼은 오른쪽 묶음, 주요 버튼(CSV)이 맨 뒤.
    const group = document.querySelector('[aria-label="대조표 동작"]')!;
    expect([...group.querySelectorAll('button')].map((b) => b.textContent?.trim())).toEqual(['새로 고침', 'CSV 내려받기']);
    await click(button(group, '새로 고침')!);
    await flush();
    expect(a.reconciliation).toHaveBeenCalledTimes(2);
  });
});
