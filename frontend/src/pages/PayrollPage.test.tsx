import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { AppData, Payslip } from '../api';
import type { MyPayslip, MyPayslipItem, PayslipApi } from '../api/payslips';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

/** #81 급여명세서: payslips=null이면 본인 공개분 조회, 데모 샘플이 있으면 명세를 그대로 보여 준다. 모두 가짜 값. */
let data: AppData;
vi.mock('../state/store', () => ({ useData: () => data, useStore: () => ({ toast: vi.fn() }) }));

const call = vi.hoisted(() => vi.fn());
vi.mock('../api/http', async (original) => ({ ...await original<typeof import('../api/http')>(), call }));

const { PayrollPage } = await import('./PayrollPage');

const SLIP: Payslip = {
  month: '2099년 3월', payMonth: '2099-03', payDate: '2099-03-25',
  earnings: [{ label: '기본급(예시)', amount: 1_000_000 }],
  deductions: [{ label: '공제(예시)', amount: 100_000 }],
};

const MINE: MyPayslip = {
  runId: 7, payMonth: '2099-03', runKind: 'REGULAR', runName: '정기', payDate: '2099-03-25',
  empNo: 'E001', empName: '가짜사원', deptName: null,
  trend: [{ payMonth: '2099-03', runId: 7, net: 900_000 }, { payMonth: '2099-02', runId: 6, net: 800_000 }],
  workDays: 20, workMinutes: 9600, overtimeMin: 0, nightMin: 0, holidayMin: 0,
  pays: [{ name: '기본급(예시)', amount: 1_000_000, quantity: null, basis: '월 기본급(예시) 1000000원' }],
  deducts: [{ name: '공제(예시)', amount: 100_000, quantity: null, basis: null }],
  gross: 1_000_000, deductionTotal: 100_000, net: 900_000,
};

const make =(payslips: Payslip[] | null): AppData => ({
  me: { loginId: 'emp1', empId: 1, name: '가짜사원', dept: '', role: 'EMPLOYEE', roles: [], permissions: [], enterCd: 'C001', enterName: '가짜법인', homeEnterCd: 'C001' }, companies: [],
  depts: [], dashboard: null,
  payslips, threads: [],
});

describe('PayrollPage', () => {
  let host: HTMLDivElement;
  let root: Root;
  beforeEach(() => { host = document.createElement('div'); document.body.appendChild(host); root = createRoot(host); });
  afterEach(() => { act(() => root.unmount()); host.remove(); });

  const fakeApi = (items: MyPayslipItem[]): PayslipApi => ({
    mine: vi.fn(async () => items),
    get: vi.fn(async (runId: number) => ({ ...MINE, runId })),
    pdf: vi.fn(async () => ({ blob: new Blob(['%PDF']), filename: 'payslip.pdf' })),
    status: vi.fn(), publish: vi.fn(), cancel: vi.fn(),
  });
  const flush = async () => { await act(async () => { await Promise.resolve(); await Promise.resolve(); }); };

  it('3월에 올해 정산 대상이 아니어도 전년도 공제 자료를 열고 연도 변경 시 이전 자료를 지운다', async () => {
    vi.useFakeTimers({ toFake: ['Date'] });
    try {
      vi.setSystemTime(new Date('2027-03-01T00:00:00+09:00'));
      data = make(null);
      call.mockRejectedValueOnce(new Error('정산 대상이 아니에요'))
        .mockResolvedValueOnce({ year: 2026, empName: '가짜사원', editable: true, warnings: [], dependents: [], deductions: [], evidences: [] })
        .mockRejectedValueOnce(new Error('정산 대상이 아니에요'));
      await act(async () => root.render(<PayrollPage api={fakeApi([])} />));
      await act(async () => [...host.querySelectorAll('button')].find((b) => b.textContent === '연말정산')!.click());
      const select = host.querySelector<HTMLSelectElement>('select[aria-label="귀속연도"]')!;
      expect(select.value).toBe('2027');
      expect(host.textContent).toContain('정산 대상이 아니에요');
      const choose = async (year: string) => {
        await act(async () => {
          select.value = year;
          select.dispatchEvent(new Event('change', { bubbles: true }));
        });
        expect(call).toHaveBeenLastCalledWith('GET', `/me/year-end-settlement/${year}`);
      };
      await choose('2026');
      expect(host.textContent).toContain('2026년 귀속 · 가짜사원');
      expect(host.textContent).toContain('작성할 수 있어요');
      await choose('2023');
      expect(host.textContent).not.toContain('가짜사원');
      expect(host.textContent).toContain('정산 대상이 아니에요');
    } finally {
      vi.useRealTimers();
    }
  });

  it('실데이터: 서버가 준 본인 명세서만 월 칩으로 보여 주고 항목·계산방법·공제를 보여 준다(#421)', async () => {
    data = make(null);
    const api = fakeApi([{ runId: 7, payMonth: '2099-03', runKind: 'REGULAR', runName: '정기', payDate: '2099-03-25' }]);
    act(() => root.render(<PayrollPage api={api} />));
    await flush();
    const text = host.textContent ?? '';
    expect(text).not.toContain('준비 중');
    expect(text).toContain('2099년 3월');
    expect(text).toContain('가짜사원 · E001');
    expect(text).toContain('기본급(예시)');
    expect(text).toContain('월 기본급(예시)');
    expect(text).toContain('공제(예시)');
    expect(text).toContain('900,000');
    expect(api.get).toHaveBeenCalledWith(7);
    expect(api.get).toHaveBeenCalledTimes(1);
    const feb = host.querySelector<HTMLButtonElement>('button[aria-label^="2099년 2월 실지급액"]')!;
    act(() => feb.click());
    await flush();
    expect(api.get).toHaveBeenLastCalledWith(6);
  });

  it('금액 숨기기를 누르면 금액이 가려진다', async () => {
    data = make(null);
    act(() => root.render(<PayrollPage api={fakeApi([{ runId: 7, payMonth: '2099-03', runKind: 'REGULAR', runName: '정기', payDate: '2099-03-25' }])} />));
    await flush();
    const btn = [...host.querySelectorAll('button')].find((b) => b.textContent?.includes('금액 숨기기'))!;
    act(() => btn.click());
    expect(host.textContent).not.toContain('900,000');
    expect(host.textContent).not.toContain('1000000원');
    expect(host.querySelector('.split')).toBeNull();
    expect(host.querySelector('.mini-bars')).toBeNull();
    expect(host.textContent).toContain('•••');
  });

  it('공개된 명세서가 없으면 빈 안내만 보이고 한 건 조회를 하지 않는다', async () => {
    data = make(null);
    const api = fakeApi([]);
    act(() => root.render(<PayrollPage api={api} />));
    await flush();
    expect(host.textContent).toContain('아직 발급된 급여명세서가 없어요');
    expect(api.get).not.toHaveBeenCalled();
  });

  it('데모 샘플이 있으면 지급·공제 내역을 보여 준다', () => {
    data = make([SLIP]);
    act(() => root.render(<PayrollPage />));
    const text = host.textContent ?? '';
    expect(text).toContain('기본급(예시)');
    expect(text).toContain('공제(예시)');
    expect(text).not.toContain('준비 중');
  });
});
