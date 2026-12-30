import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { REPORT_TYPES, type ReportItem, type ReportsApi } from '../api/insuranceReports';
import { InsuranceReports } from './InsuranceReports';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;
const rows = (Object.keys(REPORT_TYPES) as (keyof typeof REPORT_TYPES)[]).map((kind, i): ReportItem => ({
  key: { kind, empId: i + 1, sourceId: 1, insurance: i ? 'HEALTH' : 'EMPLOYMENT' },
  empName: '가상사원', empNo: `예시${i}`, site: i ? 'S01' : 'S02', siteName: null,
  occurred: '2026-12-01', qualification: null, missing: '보험 자격 이력', status: 'MISSING',
  amount: kind === 'WAGE' ? 3000000 : null, unit: kind === 'WAGE' ? 'MONTHLY' : null,
  reportDate: null, receipt: null, deadline: null,
}));
const change = async (select: HTMLSelectElement, value: string) => {
  await act(async () => { select.value = value; select.dispatchEvent(new Event('change', { bubbles: true })); });
};

describe('통합 신고', () => {
  let host: HTMLDivElement;
  let root: Root;
  let api: ReportsApi;
  const button = (text: string) => [...document.querySelectorAll('button')].find((b) => b.textContent === text)!;
  beforeEach(() => {
    api = { list: async () => rows, save: vi.fn(), export: vi.fn().mockRejectedValue(new Error('테스트')) };
    host = document.createElement('div');
    document.body.appendChild(host);
    root = createRoot(host);
  });
  afterEach(() => {
    act(() => root.unmount());
    host.remove();
    vi.unstubAllGlobals();
  });
  it.each(['day', 'night'])('390px %s 카드 표와 읽기 전용 권한', async (theme) => {
    vi.stubGlobal('innerWidth', 390);
    host.className = theme === 'night' ? 'theme night' : 'theme';
    host.style.width = '390px';
    await act(async () => root.render(<InsuranceReports api={api} today="2026-12-30" canWrite={false} toast={vi.fn()} />));
    expect(host.querySelectorAll('.table-wrap .table--cards tbody tr')).toHaveLength(rows.length);
    expect(host.textContent).toContain('3,000,000원');
    expect(host.textContent).toContain('보험 자격 이력');
    expect(button('결과 기록')).toBeUndefined();
  });
  it('필수 항목과 판정을 표시하고 담당자가 확인한 조건을 저장한다', async () => {
    const item = { ...rows[0], target: '의무', required: '사업장관리번호·성명·주민등록번호',
      choices: { NORMAL: '적용 근로자', EARLY: '조기 신고 요구' } };
    api.list = async () => [item];
    await act(async () => root.render(<InsuranceReports api={api} today="2026-12-30" canWrite toast={vi.fn()} />));
    expect(host.textContent).toContain('의무');
    expect(host.querySelector('details')?.textContent).toContain(item.required);
    await act(async () => button('결과 기록').click());
    await change(document.querySelectorAll<HTMLSelectElement>('[role="dialog"] select')[1], 'EARLY');
    await act(async () => button('저장').click());
    expect(api.save).toHaveBeenCalledWith(expect.objectContaining({ key: item.key, reportCase: 'EARLY' }));
  });
  it('필터를 파일에 반영하고 선택한 후보의 상태만 저장한다', async () => {
    await act(async () => root.render(<InsuranceReports api={api} today="2026-12-30" canWrite toast={vi.fn()} />));
    const selects = host.querySelectorAll('select');
    await change(selects[0], 'HEALTH');
    await change(selects[1], 'S01');
    await change(selects[2], 'RETURN');
    expect(host.querySelectorAll('tbody tr')).toHaveLength(1);
    await act(async () => button('내부 확인용 내려받기').click());
    expect(api.export).toHaveBeenCalledWith(new URLSearchParams('insurance=HEALTH&site=S01&type=RETURN'));
    await act(async () => button('결과 기록').click());
    const status = document.querySelector<HTMLSelectElement>('[role="dialog"] select')!;
    await change(status, 'DONE');
    expect(button('저장').disabled).toBe(true);
    await change(status, 'EXCLUDED');
    await act(async () => button('저장').click());
    expect(api.save).toHaveBeenCalledWith({ key: rows.find((r) => r.key.kind === 'RETURN')!.key,
      status: 'EXCLUDED', reportDate: null, receipt: null });
  });
});
