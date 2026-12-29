import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { PaySlipPanel } from './PaySlipPanel';
import type { PayslipApi, SlipStatus } from '../api/payslips';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

/** #421 급여 차수 '명세서' 탭: 공개·예약·취소, 기재사항 점검 확인, 열람 현황. 모두 가짜 값. */
const BASE: SlipStatus = {
  runId: 5, stage: 'CONFIRMED', publishable: true, confirmNo: 1, publish: null, checks: [], empCount: 2, viewedCount: 1,
  views: [
    { empId: 1, empNo: 'E001', empName: '가짜일', deptName: '가짜부서', firstViewedAt: '2099-03-26T09:00:00', lastViewedAt: '2099-03-26T10:00:00', viewCount: 2 },
    { empId: 2, empNo: 'E002', empName: '가짜이', deptName: null, firstViewedAt: null, lastViewedAt: null, viewCount: 0 },
  ],
};
const LIVE: SlipStatus = {
  ...BASE,
  publish: { confirmNo: 1, publishAt: '2099-03-25T09:00:00', publishedBy: 'pay1', publishedAt: '2099-03-25T08:00:00', canceledBy: null, canceledAt: null, active: true, current: true, visible: true },
};

const fake = (status: SlipStatus): PayslipApi => ({
  mine: vi.fn(), get: vi.fn(), pdf: vi.fn(),
  status: vi.fn(async () => status),
  publish: vi.fn(async () => LIVE),
  cancel: vi.fn(async () => BASE),
});
const flush = async () => { await act(async () => { await Promise.resolve(); await Promise.resolve(); }); };
const button = (host: HTMLElement, label: string) => [...host.querySelectorAll('button')].find((b) => b.textContent?.includes(label));

describe('PaySlipPanel', () => {
  let host: HTMLDivElement;
  let root: Root;
  beforeEach(() => { host = document.createElement('div'); document.body.appendChild(host); root = createRoot(host); });
  afterEach(() => { act(() => root.unmount()); host.remove(); });

  it('공개 전이면 공개 버튼과 열람 현황(미열람 표시)을 보여 주고, 누르면 지금 공개한다', async () => {
    const api = fake(BASE);
    const toast = vi.fn();
    act(() => root.render(<PaySlipPanel api={api} runId={5} canWrite toast={toast} />));
    await flush();
    expect(host.textContent).toContain('공개 전');
    expect(host.textContent).toContain('열람 1/2명');
    expect(host.textContent).toContain('미열람');
    await act(async () => { button(host, '명세서 공개')!.click(); });
    await flush();
    expect(api.publish).toHaveBeenCalledWith(5, null, false);
    expect(toast).toHaveBeenCalledWith('명세서를 공개했어요');
    expect(host.textContent).toContain('공개 중');
    expect(button(host, '공개 취소')).toBeTruthy();
  });

  it('기재사항이 빠졌으면 확인을 체크해야 공개할 수 있다', async () => {
    const api = fake({ ...BASE, checks: [{ code: 'NO_WORK', message: '근로일수·근로시간이 없어요', count: 2 }] });
    act(() => root.render(<PaySlipPanel api={api} runId={5} canWrite toast={vi.fn()} />));
    await flush();
    expect(host.textContent).toContain('근로일수·근로시간이 없어요 · 2명');
    expect(button(host, '명세서 공개')!.disabled).toBe(true);
    const box = host.querySelector<HTMLInputElement>('input[type="checkbox"]')!;
    act(() => box.click());
    expect(button(host, '명세서 공개')!.disabled).toBe(false);
    await act(async () => { button(host, '명세서 공개')!.click(); });
    expect(api.publish).toHaveBeenCalledWith(5, null, true);
  });

  it('공개 중이면 공개 취소, 확정 전 차수는 공개할 수 없다는 안내, 쓰기 권한이 없으면 버튼이 없다', async () => {
    const api = fake(LIVE);
    act(() => root.render(<PaySlipPanel api={api} runId={5} canWrite toast={vi.fn()} />));
    await flush();
    await act(async () => { button(host, '공개 취소')!.click(); });
    expect(api.cancel).toHaveBeenCalledWith(5);

    act(() => root.render(<PaySlipPanel key="2" api={fake({ ...BASE, stage: 'CALCULATED', publishable: false })} runId={6} canWrite={false} toast={vi.fn()} />));
    await flush();
    expect(host.textContent).toContain('급여대장을 확정한 차수만');
    expect(button(host, '명세서 공개')).toBeUndefined();
  });
});
