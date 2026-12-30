import { act } from 'react';
import { createRoot } from 'react-dom/client';
import { expect, it, vi } from 'vitest';
import { call } from '../api/http';
import { SeveranceLink } from './Severance';

vi.mock(import('../api/http'), async original => ({ ...await original(), call: vi.fn() }));
(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

it('금액 링크를 열 때만 조회하고 제외 기간 확인 후에만 계산한다', async () => {
  const host = document.createElement('div');
  document.body.append(host);
  const root = createRoot(host);
  const exclusion = { from: '2026-01-01', to: '2026-01-02', reason: 'MATERNITY' };
  vi.mocked(call).mockResolvedValueOnce({
    settings: { plan: 'DB', incomeTax: null }, lastDay: '2026-02-28', hireDate: '2021-01-01',
    weeklyMinutes: 2400, proposal: { exclusions: [], wages: [], bonusCandidates: [], issues: [] }, attendance: [exclusion],
  }).mockResolvedValueOnce({ period: { days: 0, eligible: false }, amount: null, wage: null });
  try {
    act(() => root.render(<SeveranceLink empId={7} canWrite={false} />));
    expect(call).not.toHaveBeenCalled();
    await act(async () => host.querySelector('button')!.click());
    expect(call).toHaveBeenCalledWith('GET', '/pay-emp-info/7/severance');
    const button = (label: string) => [...document.querySelectorAll('button')].find(b => b.textContent === label)!;
    expect(button('퇴직급여 계산').disabled).toBe(true);
    expect(button('급여 정보 저장')).toBeUndefined();
    act(() => document.querySelector<HTMLInputElement>('input[type=checkbox]')!.click());
    await act(async () => button('퇴직급여 계산').click());
    expect(call).toHaveBeenLastCalledWith('POST', '/pay-emp-info/7/severance/calculate',
      expect.objectContaining({ confirmed: true, exclusions: [exclusion], plan: 'DB' }));
    act(() => button('삭제').click());
    expect(button('퇴직급여 계산').disabled).toBe(true);
    expect(document.body.textContent).not.toContain('지급 대상 아님');
  } finally {
    act(() => root.unmount());
    host.remove();
  }
});
