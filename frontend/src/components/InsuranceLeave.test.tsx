import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { blankLeave, createMockInsuranceLeaveApi, validateLeave } from '../api/insuranceLeave';
import { InsuranceLeaveReportTab, InsuranceLeaveSection } from './InsuranceLeave';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

/** 4대보험 휴직 처리(#493). 예시 사원은 가상 인물. */
const flush = () => act(async () => { await new Promise((r) => setTimeout(r, 0)); });
const button = (host: ParentNode, text: string) => [...host.querySelectorAll('button')].find((b) => b.textContent?.trim() === text);

describe('휴직 처리 입력 검사', () => {
  it('보험·기간·경감 대상을 검사한다', () => {
    expect(validateLeave(blankLeave('2026-10-01'))).toBeNull();
    expect(validateLeave({ ...blankLeave(''), insurance: 'HEALTH' })).toContain('시작일');
    expect(validateLeave({ ...blankLeave('2026-10-01'), endDate: '2026-09-30' })).toContain('종료일');
    expect(validateLeave({ ...blankLeave('2026-10-01'), insurance: 'EMPLOYMENT', reduction: true })).toContain('건강보험');
    expect(validateLeave({ ...blankLeave('2026-10-01'), insurance: 'HEALTH', reduction: true })).toBeNull();
    const request = { ...blankLeave('2026-10-01'), insurance: 'HEALTH' as const, endDate: '2026-11-30' };
    expect(validateLeave({ ...request, installmentRequestDate: '2026-11-30' })).toContain('분납 신청일');
    expect(validateLeave({ ...request, installmentRequestDate: '2026-12-01' })).toBeNull();
  });
});

describe('휴직 처리 화면', () => {
  let host: HTMLDivElement;
  let root: Root;
  beforeEach(() => { host = document.createElement('div'); document.body.appendChild(host); root = createRoot(host); });
  afterEach(() => { act(() => root.unmount()); host.remove(); });

  it('사원 보험 탭: 발령에서 생성 표시와 처리 이름, 권한이 없으면 버튼을 숨긴다', async () => {
    const api = createMockInsuranceLeaveApi();
    await act(async () => { root.render(<InsuranceLeaveSection api={api} empId={1} today="2026-12-28" toast={vi.fn()} canWrite={false} canDelete={false} />); });
    await flush();
    expect(host.textContent).toContain('국민연금 납부예외');
    expect(host.textContent).toContain('건강보험 납입고지 유예');
    expect(host.textContent).toContain('발령에서 생성');
    expect(host.textContent).toContain('경감 대상');
    expect(button(host, '휴직 처리 등록')).toBeUndefined();
    expect(button(host, '수정')).toBeUndefined();
  });

  it.each([false, true])('사원 보험 탭에서 제안의 경감 대상 변경 여부(%s)에 따라 적용과 수정을 구분한다', async (changed) => {
    const api = createMockInsuranceLeaveApi();
    const health = (await api.byEmp(1)).find((r) => r.insurance === 'HEALTH')!;
    vi.spyOn(api, 'byEmp').mockResolvedValueOnce([{ ...health, status: 'PROPOSED' }]);
    const accept = vi.spyOn(api, 'accept').mockResolvedValue(health);
    const update = vi.spyOn(api, 'update');
    await act(async () => { root.render(<InsuranceLeaveSection api={api} empId={1} today="2026-12-28" toast={vi.fn()} canWrite canDelete={false} />); });
    await act(async () => { button(host, '확인·적용')!.click(); });
    if (changed) await act(async () => { document.querySelector<HTMLInputElement>('form input[type="checkbox"]')!.click(); });
    await act(async () => { button(document.body, '저장')!.click(); });
    if (changed) {
      expect(update).toHaveBeenCalledWith(health.leaveId, expect.objectContaining({ reduction: !health.reduction }));
      expect(accept).not.toHaveBeenCalled();
    } else {
      expect(accept).toHaveBeenCalledWith(health.leaveId);
      expect(update).not.toHaveBeenCalled();
    }
  });

  it.each([false, true])('삭제 권한(%s)에 따라 되돌리기를 제한하고 성공하면 목록과 선택을 갱신한다', async (canDelete) => {
    const api = createMockInsuranceLeaveApi();
    const items = await api.list(true);
    const batch = {
      batchId: 7, target: 'PAY_INSURANCE_LEAVE', fileName: 'leaves.csv', rowCount: 1, status: 'APPLIED' as const,
      createdBy: 'hr1', createdAt: '2026-12-04T09:00:00', undoneBy: null, undoneAt: null,
    };
    api.imports.batches = async () => [batch];
    api.imports.undo = async () => {
      api.list = async () => items.slice(1);
      return { ...batch, status: 'UNDONE' };
    };
    await act(async () => { root.render(<InsuranceLeaveReportTab api={api} today="2026-12-28" toast={vi.fn()} canWrite canDelete={canDelete} />); });
    const table = 'table[aria-label="신고할 휴직 처리"]';
    await act(async () => { host.querySelector<HTMLInputElement>(table + ' thead input')!.click(); });
    await act(async () => { button(host, '엑셀 가져오기')!.click(); });
    const undo = button(document.body, '되돌리기');
    expect(Boolean(undo)).toBe(canDelete);
    if (!canDelete) return;
    const confirm = vi.spyOn(window, 'confirm').mockReturnValue(true);
    try {
      await act(async () => { undo!.click(); });
      expect(host.querySelectorAll(table + ' tbody tr')).toHaveLength(items.length - 1);
      expect(host.querySelector(table + ' input:checked')).toBeNull();
    } finally {
      confirm.mockRestore();
    }
  });

  it('휴직 신고 탭: 고른 행에 신고일을 넣으면 목록에서 빠지고 제안은 적용할 수 있다', async () => {
    const api = createMockInsuranceLeaveApi();
    const [{ leave: first }] = await api.list(true);
    const proposed = await api.create(2, { ...blankLeave('2026-11-01'), insurance: 'EMPLOYMENT' });
    const toast = vi.fn();
    await act(async () => { root.render(<InsuranceLeaveReportTab api={api} today="2026-12-28" toast={toast} canWrite canDelete={false} />); });
    await flush();
    expect(host.querySelectorAll('tbody tr')).toHaveLength(5);
    const box = host.querySelector(`input[aria-label="김예시 국민연금 납부예외 고르기"]`) as HTMLInputElement;
    await act(async () => { box.click(); });
    await act(async () => { button(host, '고른 1건 신고일 넣기')!.click(); });
    await flush();
    expect(toast).toHaveBeenCalledWith('1건에 신고일을 넣었어요');
    expect(host.querySelectorAll('tbody tr')).toHaveLength(4);
    expect((await api.byEmp(1)).find((r) => r.leaveId === first.leaveId)?.reportDate).toBe('2026-12-28');
    expect(proposed.status).toBe('ACTIVE');
    expect(button(host, '제안 적용')).toBeUndefined();
  });

  it('휴직 신고 탭: 제안 행은 제안 적용 버튼으로 적용한다', async () => {
    const api = createMockInsuranceLeaveApi([{
      leaveId: 9, empId: 3, empNo: '2015003', empName: '박예시', insurance: 'HEALTH', leaveKind: null, startDate: '2026-10-01',
      endDate: null, plannedEndDate: null, reportDate: null, reduction: false, status: 'PROPOSED', memo: null, sourceApptId: 5,
      endedByApptId: null, edited: false,
    }]);
    await act(async () => { root.render(<InsuranceLeaveReportTab api={api} today="2026-12-28" toast={vi.fn()} canWrite canDelete={false} />); });
    await flush();
    expect(host.textContent).toContain('제안(확인 전)');
    await act(async () => { button(host, '제안 적용')!.click(); });
    await flush();
    expect((await api.list(false))[0].leave.status).toBe('ACTIVE');
    expect(host.textContent).not.toContain('제안(확인 전)');
  });

  it('휴직 신고 탭: 서버가 준 신고 기한과 기한 지남을 보여 준다', async () => {
    const base = createMockInsuranceLeaveApi();
    const items = await base.list(true);
    const api = {
      ...base,
      list: async () => items.map((i, n) => (n === 0
        ? { ...i, reportDeadline: '2026-10-15', overdue: true } : { ...i, reportDeadline: null, overdue: false })),
    };
    await act(async () => { root.render(<InsuranceLeaveReportTab api={api} today="2026-12-28" toast={vi.fn()} canWrite canDelete={false} />); });
    await flush();
    const rows = host.querySelectorAll('tbody tr');
    expect(rows[0].textContent).toContain('2026-10-15');
    expect(rows[0].textContent).toContain('기한 지남');
    expect(rows[1].textContent).toContain('법령 데이터 없음');
    expect(rows[1].textContent).not.toContain('기한 지남');
  });
});
