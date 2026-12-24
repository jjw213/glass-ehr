import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { createMemoryExternalAttendanceApi, httpExternalAttendanceApi } from '../api/externalAttendance';
import { createMockDailySummaryApi } from '../api/dailySummaries';
import { AttendanceSummaryTab } from '../pages/AttendanceSummaryTab';
import { ExternalAttendanceMaps } from './ExternalAttendanceMaps';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

/** #356 외부 근태 매핑·가져오기 화면. 사번·이름은 모두 가짜 값. */
const flush = () => act(async () => { await new Promise((r) => setTimeout(r, 0)); });
const button = (root: ParentNode, text: string) => [...root.querySelectorAll('button')].find((b) => b.textContent?.trim().includes(text));
const click = (el: Element) => act(async () => { (el as HTMLElement).click(); });
const type = (label: string, value: string) => act(async () => {
  const el = document.querySelector(`[aria-label="${label}"]`) as HTMLInputElement | HTMLSelectElement;
  const proto = el instanceof HTMLSelectElement ? HTMLSelectElement.prototype : HTMLInputElement.prototype;
  Object.getOwnPropertyDescriptor(proto, 'value')!.set!.call(el, value);
  el.dispatchEvent(new Event(el instanceof HTMLSelectElement ? 'change' : 'input', { bubbles: true }));
});

describe('httpExternalAttendanceApi', () => {
  afterEach(() => vi.unstubAllGlobals());
  it('가져오기·매핑 경로를 부르고 법인 코드를 보내지 않는다', async () => {
    const fetchMock = vi.fn(async () => new Response(JSON.stringify([]), { status: 200 }));
    vi.stubGlobal('fetch', fetchMock);
    await httpExternalAttendanceApi.importApi.preview(new File(['a'], 'a.csv'));
    await httpExternalAttendanceApi.importApi.batches();
    await httpExternalAttendanceApi.importApi.undo(7);
    await httpExternalAttendanceApi.saveEmpMap('X-01', 'E0001');
    await httpExternalAttendanceApi.deleteEmpMap('X 01');
    await httpExternalAttendanceApi.saveCodeMap('WORK_TYPE', '출근', 'WORK');
    await httpExternalAttendanceApi.deleteCodeMap('LEAVE_TYPE', '연차');
    const calls = fetchMock.mock.calls as unknown as [string, RequestInit][];
    expect(calls.map((c) => `${c[1].method} ${c[0]}`)).toEqual([
      'POST /api/imports/external-attendance/preview',
      'GET /api/imports/external-attendance/batches',
      'POST /api/imports/external-attendance/batches/7/undo',
      'PUT /api/attendance/external-import/emp-maps',
      'DELETE /api/attendance/external-import/emp-maps?extEmpNo=X+01',
      'PUT /api/attendance/external-import/code-maps',
      `DELETE /api/attendance/external-import/code-maps?kind=LEAVE_TYPE&extValue=${encodeURIComponent('연차')}`,
    ]);
    expect(JSON.parse(String(calls[5][1].body))).toEqual({ kind: 'WORK_TYPE', extValue: '출근', targetValue: 'WORK' });
    expect(calls.every((c) => !c[0].includes('enterCd') && !String(c[1].body ?? '').includes('enterCd'))).toBe(true);
  });
});

describe('외부 근태 화면', () => {
  let host: HTMLDivElement;
  let root: Root;
  beforeEach(() => { host = document.createElement('div'); document.body.appendChild(host); root = createRoot(host); });
  afterEach(() => { act(() => root.unmount()); host.remove(); document.body.innerHTML = ''; });

  it('사원·코드 매핑을 저장·삭제하고, 없는 사번은 서버 오류를 보여 준다', async () => {
    const api = createMemoryExternalAttendanceApi({ E0001: '가짜사원A' });
    await act(async () => root.render(<ExternalAttendanceMaps api={api} open onClose={() => {}} canEdit />));
    await flush();
    await type('외부사번', 'X-01');
    await type('Glass HR 사번', 'E9999');
    await click(button(document.body, '사원 매핑 저장')!);
    expect(document.body.querySelector('[role="alert"]')?.textContent).toContain('없는 사번이에요: E9999');
    await type('Glass HR 사번', 'E0001');
    await click(button(document.body, '사원 매핑 저장')!);
    expect(document.body.querySelector('[aria-label="사원 매핑"]')?.textContent).toContain('가짜사원A');

    await click(button(document.body, '코드')!);
    await type('외부 코드', '휴일출근');
    await type('Glass HR 코드', 'HOLIDAY_WORK');
    await click(button(document.body, '코드 매핑 저장')!);
    expect(document.body.querySelector('[aria-label="코드 매핑"]')?.textContent).toContain('휴일근무');
    await click(document.body.querySelector('[aria-label="휴일출근 코드 매핑 삭제"]')!);
    expect(await api.codeMaps()).toEqual([]);
  });

  it('보기 권한만 있으면 저장 입력이 없고, 가져오기 버튼은 EMP_WRITE 만 보인다', async () => {
    const external = createMemoryExternalAttendanceApi();
    const daily = createMockDailySummaryApi({ employees: [] });
    await act(async () => root.render(<AttendanceSummaryTab api={daily} toast={() => {}} permissions={['EMP_READ_ALL']} month="2099-03" external={external} />));
    await flush();
    expect(button(host, '외부 근태 가져오기')).toBeUndefined();
    await click(button(host, '외부 근태 매핑')!);
    expect(document.body.querySelector('[aria-label="외부사번"]')).toBeNull();

    act(() => root.unmount());
    root = createRoot(host);
    await act(async () => root.render(<AttendanceSummaryTab api={daily} toast={() => {}} permissions={['EMP_READ_ALL', 'EMP_WRITE']} month="2099-03" external={external} />));
    await flush();
    await click(button(host, '외부 근태 가져오기')!);
    expect(button(document.body, '양식 내려받기')).toBeDefined();
  });
});
