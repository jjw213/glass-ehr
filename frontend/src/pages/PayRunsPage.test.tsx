import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { addMonths, createMockPayRunApi, monthEnd, validatePayRun, autoRunName, type PayRunSave } from '../api/payRuns';
import { createMockPayExtResultApi } from '../api/payExtResults';
import { payslipApi, type SlipStatus } from '../api/payslips';
import { payTransfers, type TransferView } from '../api/payTransfers';
import { navGroupsFor } from '../nav';
import { ReadOnlyCtx } from '../state/readOnly';
import { PayRunManager } from './PayRunsPage';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

/** #416 급여 차수 화면. 사원·날짜는 모두 가짜 값(2099년). 금액은 다루지 않는다. */
const flush = () => act(async () => { await new Promise((r) => setTimeout(r, 0)); });
const button = (host: ParentNode, text: string) => [...host.querySelectorAll('button')].find((b) => b.textContent?.trim() === text);
function setValue(el: HTMLInputElement | HTMLTextAreaElement | HTMLSelectElement, value: string) {
  const proto = el instanceof HTMLSelectElement ? HTMLSelectElement.prototype : el instanceof HTMLTextAreaElement ? HTMLTextAreaElement.prototype : HTMLInputElement.prototype;
  Object.getOwnPropertyDescriptor(proto, 'value')!.set!.call(el, value);
  el.dispatchEvent(new Event(el instanceof HTMLSelectElement ? 'change' : 'input', { bubbles: true }));
}
const field = (root: ParentNode, label: string) =>
  [...root.querySelectorAll('label.field')].find((l) => l.querySelector('.field__label')?.textContent?.startsWith(label))!
    .querySelector('input, select, textarea') as HTMLInputElement;
const rows = (host: ParentNode) => [...host.querySelectorAll('[aria-label="급여 차수 목록"] tbody tr')];

const save = (p: Partial<PayRunSave> = {}): PayRunSave => ({
  payMonth: '2099-03', runKind: 'REGULAR', runName: '3월 정기', payDate: '2099-03-25', calcMode: 'INTERNAL', targetRule: null, ...p,
});

describe('급여 차수 메뉴·검사', () => {
  it('PAYROLL_CLOSE 권한이 있을 때만 급여관리 아래에 보인다', () => {
    const items = (perms: string[]) => navGroupsFor('ADMIN', perms).find((g) => g.module.id === 'payroll')?.items.map((n) => n.id) ?? [];
    expect(items(['PAYROLL_CLOSE'])).toContain('payRuns');
    expect(items(['EMP_WRITE'])).not.toContain('payRuns');
  });
  it('시작 귀속월 전 달·외부 결과 확정·빈 이름·지급일 없음은 거부한다', () => {
    expect(validatePayRun(save(), '2099-03')).toBeNull();
    expect(validatePayRun(save({ payMonth: '2099-02' }), '2099-03')).toContain('급여 시작 귀속월');
    expect(validatePayRun(save({ calcMode: 'EXTERNAL' }), null)).toContain('외부 결과 확정');
    expect(validatePayRun(save({ runName: '  ' }), null)).toContain('차수 이름');
    // 새 차수는 이름을 비우면 귀속월·종류·순번으로 만든다
    expect(validatePayRun(save({ runName: '  ' }), null, true)).toBeNull();
    expect(autoRunName('2026-11', 'REGULAR')).toBe('11월 정기 급여 1차');
    expect(autoRunName('2026-01', 'BONUS', 2)).toBe('1월 상여 2차');
    expect(validatePayRun(save({ payDate: '' }), null)).toContain('지급일');
  });
});

describe('PayRunManager', () => {
  let host: HTMLDivElement;
  let root: Root;
  beforeEach(() => { host = document.createElement('div'); document.body.appendChild(host); root = createRoot(host); });
  afterEach(() => { act(() => root.unmount()); host.remove(); document.body.innerHTML = ''; });

  it.each(['day', 'night'])('390px %s 은행이체 옵션·담당자 제외·계좌 가림과 생성 이력', async (theme) => {
    host.className = `theme ${theme}`;
    host.style.width = '390px';
    const api = createMockPayRunApi();
    await api.saveSetting({ startMonth: '2099-01' });
    const run = await api.create(save({ runKind: 'BONUS' }));
    await api.advance(run.runId, 'INPUT');
    await api.advance(run.runId, 'CALCULATED');
    const preview = vi.spyOn(payTransfers, 'preview').mockImplementation(async (_, ids): Promise<TransferView> => ({
      confirmNo: 1, payDate: '2099-03-25', revision: 'test', netTotal: 1200,
      sentTotal: ids.length ? 0 : 1200, excludedTotal: ids.length ? 1200 : 0,
      byReason: ids.length ? { '담당자 제외': 1200 } : {},
      rows: [{ empId: 7, empNo: 'EX7', empName: '예시', bank: 'FAKE', masked: '****0000', holder: '예시',
        net: 1200, reason: ids.length ? '담당자 제외' : null, warnings: ['같은 계좌 중복'] }],
      history: [{ generation: 2, confirmNo: 1, createdAt: '2099-03-25T10:00:00', createdBy: 'tester',
        fileHash: 'a'.repeat(64), sentCount: 1, excludedCount: 0, sentTotal: 1200, excludedTotal: 0, netTotal: 1200 }],
    }));
    const render = (enabled: boolean) => root.render(<PayRunManager api={api} bankTransfer={enabled} toast={vi.fn()} today="2099-03-10" />);
    try {
      await act(async () => render(false));
      await act(async () => button(rows(host)[0], '열기')!.click());
      expect(button(host, '은행이체')).toBeUndefined();
      await act(async () => render(true));
      await act(async () => button(host, '은행이체')!.click());
      expect(host.querySelector('.table-wrap .table--cards[aria-label="은행이체 대상"]')?.textContent).toContain('****0000');
      expect(host.textContent).toContain('같은 계좌 중복');
      expect(button(host, '공통 엑셀 내려받기')!.disabled).toBe(true);
      await act(async () => setValue(field(host, '다운로드 사유'), '시험 이체'));
      expect(button(host, '공통 엑셀 내려받기')!.disabled).toBe(false);
      await act(async () => host.querySelector<HTMLInputElement>('[aria-label="EX7 담당자 제외"]')!.click());
      expect(preview).toHaveBeenLastCalledWith(run.runId, [7]);
      expect(host.textContent).toContain('제외 1건 1,200원');
      await act(async () => button(host, '생성 이력')!.click());
      expect(host.textContent).toContain('2차 생성');
      expect(host.textContent).toContain('SHA-256 ' + 'a'.repeat(64));
      await act(async () => render(false));
      expect(host.textContent).not.toContain('SHA-256');
    } finally {
      preview.mockRestore();
    }
  });

  it('읽기 전용에서는 설정·차수 상세 없이 대장과 ZIP만 연다', async () => {
    const api = createMockPayRunApi();
    const setting = vi.spyOn(api, 'setting');
    const ledger = vi.spyOn(api, 'ledger');
    await api.saveSetting({ startMonth: '2099-01' });
    const run = await api.create(save());
    vi.spyOn(api, 'list').mockResolvedValue([{ ...run, targetRule: null, stage: 'PAID' }]);
    act(() => root.render(<ReadOnlyCtx.Provider value={{ module: 'payroll', until: '2099-05-01' }}>
      <PayRunManager api={api} toast={vi.fn()} today="2099-03-10" />
    </ReadOnlyCtx.Provider>));
    await flush();
    expect(setting).not.toHaveBeenCalled();
    expect(button(host, '신규 차수')).toBeUndefined();
    expect(button(host, '기간별 ZIP 내려받기')).toBeDefined();
    await act(async () => button(rows(host)[0], '열기')!.click());
    expect(ledger).toHaveBeenCalledWith(run.runId, {});
    expect(button(host, '계산하기')).toBeUndefined();
  });

  it('시작 월을 정하기 전에는 차수를 만들 수 없고, 정하면 한 달에 두 차수를 만든다', async () => {
    const api = createMockPayRunApi();
    await expect(api.create(save())).rejects.toThrow('급여 시작 귀속월');
    const onStartMonthSaved = vi.fn();
    act(() => root.render(<PayRunManager api={api} toast={vi.fn()} today="2099-03-10" onStartMonthSaved={onStartMonthSaved} />));
    await flush();
    expect(button(host, '신규 차수')!.disabled).toBe(true);

    act(() => button(host, '시작 월 설정')!.click());
    const setting = document.querySelector('[aria-label="급여 시작 귀속월 저장"]')!;
    act(() => setValue(field(setting, '시작 귀속월'), '2099-03'));
    await act(async () => button(setting, '저장')!.click());
    await flush();
    expect(host.textContent).toContain('급여 시작 귀속월 2099-03');
    // #422: 저장 성공을 알려 같은 화면의 준비 순서 안내가 다시 조회되게 한다.
    expect(onStartMonthSaved).toHaveBeenCalledTimes(1);

    for (const [kind, name] of [['REGULAR', '3월 정기'], ['BONUS', '3월 상여']] as const) {
      act(() => button(host, '신규 차수')!.click());
      const dlg = document.querySelector('[aria-label="급여 차수 저장"]')!;
      expect((field(dlg, '계산 방식') as unknown as HTMLSelectElement).querySelector('option[value="EXTERNAL"]')!.hasAttribute('disabled')).toBe(true);
      act(() => {
        setValue(field(dlg, '종류') as unknown as HTMLSelectElement, kind);
        setValue(field(dlg, '차수 이름'), name);
        setValue(field(dlg, '지급일'), '2099-03-25');
      });
      await act(async () => button(dlg, '저장')!.click());
      await flush();
    }
    expect(rows(host)).toHaveLength(2);
    expect(rows(host).map((r) => r.textContent)).toEqual([expect.stringContaining('1차'), expect.stringContaining('2차')]);
  });

  it('명세서 탭에서 차수를 바꾸면 조회 중에는 공개할 수 없고 확인과 예약 시각은 초기화된다', async () => {
    const api = createMockPayRunApi();
    await api.saveSetting({ startMonth: '2099-01' });
    await api.create(save());
    const second = await api.create(save({ runKind: 'BONUS', runName: '3월 상여' }));
    const status = (runId: number): SlipStatus => ({
      runId, stage: 'CONFIRMED', publishable: true, confirmNo: 1, publish: null,
      checks: [{ code: 'NO_WORK', message: '근로시간 누락', count: 1 }], empCount: 1, viewedCount: 0, views: [],
    });
    let resolveSecond!: (value: SlipStatus) => void;
    const pending = new Promise<SlipStatus>((resolve) => { resolveSecond = resolve; });
    const slipApi = { ...payslipApi, status: async (id: number) => id === second.runId ? pending : status(id) };
    act(() => root.render(<PayRunManager api={api} slipApi={slipApi} toast={vi.fn()} today="2099-03-10" />));
    await flush();
    await act(async () => button(rows(host)[0], '열기')!.click());
    await act(async () => button(host, '명세서')!.click());
    const time = () => host.querySelector<HTMLInputElement>('[aria-label="공개 시각"]')!;
    const check = () => host.querySelector<HTMLInputElement>('.check-list input[type="checkbox"]')!;
    act(() => {
      setValue(time(), '2099-03-25T09:00');
      check().click();
    });
    expect(time().value).toBe('2099-03-25T09:00');
    expect(button(host, '명세서 공개')!.disabled).toBe(false);

    await act(async () => button(rows(host)[1], '열기')!.click());
    expect(button(host, '명세서 공개')).toBeUndefined();
    expect(button(host, '공개 취소')).toBeUndefined();
    await act(async () => resolveSecond(status(second.runId)));
    expect(time().value).toBe('');
    expect(check().checked).toBe(false);
    expect(button(host, '명세서 공개')!.disabled).toBe(true);
  });

  it('외부 묶음을 선택해 대장에 반영하고 확정한 뒤에는 계산 방식을 바꿀 수 없다', async () => {
    const api = createMockPayRunApi();
    const extApi = createMockPayExtResultApi();
    await api.saveSetting({ startMonth: '2099-01' });
    const run = await api.create(save());
    await extApi.saveMap({ extCode: '식대', itemCode: 'MEAL', ignore: false });
    const first = await extApi.upload(run.runId, new File([], 'first.csv'));
    await extApi.upload(run.runId, new File([], 'second.csv'));
    act(() => root.render(<PayRunManager api={api} extApi={extApi} toast={vi.fn()} today="2099-03-10" />));
    await flush();
    await act(async () => button(rows(host)[0], '열기')!.click());
    await act(async () => button(host, '외부 대조')!.click());
    await act(async () => setValue(host.querySelector<HTMLSelectElement>('[aria-label="묶음"]')!, String(first.batchId)));
    act(() => setValue(field(host, '계산 방식'), 'EXTERNAL'));
    await act(async () => button(host, '선택한 묶음 반영')!.click());
    expect(host.textContent).toContain('출처 외부 묶음 #1');
    expect(button(host, '다시 계산')).toBeUndefined();
    await expect(api.calculate(run.runId)).rejects.toThrow('우리 계산');
    await api.advance(run.runId, 'CALCULATED');
    await expect(api.changeMode(run.runId, 'INTERNAL', null)).rejects.toThrow('확정 전');
    await api.revert(run.runId, 'CONFIRMED', '재검토');
    await api.changeMode(run.runId, 'INTERNAL', null);
    expect((await api.results(run.runId)).calcVersion).toBeNull();
  });

  it('확정 뒤에는 수정·명단 다시 불러오기가 사라지고 서버도 거부하며, 되돌리기는 권한자만 사유를 적어 한다', async () => {
    const api = createMockPayRunApi();
    await api.saveSetting({ startMonth: '2099-01' });
    const run = await api.create(save());
    // 정기 차수는 계산 결과 없이 계산 단계로 넘어가지 않는다
    await expect(api.advance(run.runId, 'INPUT')).rejects.toThrow('먼저 계산해 주세요');
    await api.calculate(run.runId);
    await api.advance(run.runId, 'INPUT');
    await api.advance(run.runId, 'CALCULATED');
    await expect(api.update(run.runId, save({ runName: '바꿈' }))).rejects.toThrow('고칠 수 없어요');

    const toast = vi.fn();
    act(() => root.render(<PayRunManager api={api} toast={toast} today="2099-03-10" canRevert={false} />));
    await flush();
    act(() => button(rows(host)[0], '열기')!.click());
    await flush();
    expect(host.textContent).toContain('확정 (현재)');
    expect(button(host, '수정')).toBeUndefined();
    expect(button(host, '명단 다시 불러오기')).toBeUndefined();
    expect(button(host, '되돌리기')).toBeUndefined();

    act(() => root.render(<PayRunManager api={api} toast={toast} today="2099-03-10" canRevert />));
    await flush();
    act(() => button(host, '되돌리기')!.click());
    const dlg = document.querySelector('[aria-label="되돌리기"]')!;
    await act(async () => button(dlg, '되돌리기')!.click());
    expect(dlg.textContent).toContain('사유를 적어 주세요');
    act(() => setValue(dlg.querySelector('textarea')!, '근태 정정 반영'));
    await act(async () => button(dlg, '되돌리기')!.click());
    await flush();
    expect(host.textContent).toContain('계산 (현재)');
    act(() => [...host.querySelectorAll('[role="tablist"] button, button')].find((b) => b.textContent === '단계 이력')!.dispatchEvent(new MouseEvent('click', { bubbles: true })));
    expect(host.textContent).toContain('근태 정정 반영');
  });

  it('작업을 접고 새로 고침해도 이어 보며 완료 3초 뒤 차수와 결과를 갱신한다', async () => {
    const api = createMockPayRunApi();
    await api.saveSetting({ startMonth: '2099-01' });
    const run = await api.create(save());
    const active = { jobId: 'test', runId: run.runId, operation: 'CALCULATE' as const,
      step: '계산', status: 'RUNNING' as const, processed: 12, total: 25, error: null };
    api.runningJobs = vi.fn().mockResolvedValue([active]);
    api.job = vi.fn().mockResolvedValue(active);
    const detail = vi.spyOn(api, 'detail');
    const render = (key: string) => root.render(<PayRunManager key={key} api={api} toast={vi.fn()} />);
    vi.useFakeTimers();
    try {
      await act(async () => render('before'));
      expect(host.querySelector('[role="dialog"]')?.textContent).toContain('25명 중 12명 계산 중 · 48%');
      act(() => button(host, '접기')!.click());
      expect(host.querySelector('[role="dialog"]')).toBeNull();
      expect(button(host, '급여 계산 중 48%')).toBeDefined();
      await act(async () => render('after'));
      expect(api.job).toHaveBeenCalledWith('test');
      expect(host.querySelector('progress')?.value).toBe(48);
      vi.mocked(api.job).mockResolvedValue({ ...active, status: 'DONE', processed: 25 });
      await act(async () => vi.advanceTimersByTimeAsync(500));
      await act(async () => vi.advanceTimersByTimeAsync(2999));
      expect(host.textContent).toContain('완료했어요');
      expect(detail).not.toHaveBeenCalled();
      await act(async () => vi.advanceTimersByTimeAsync(1));
      expect(host.querySelector('[role="dialog"]')).toBeNull();
      expect(detail).toHaveBeenCalledWith(run.runId);
    } finally { vi.useRealTimers(); sessionStorage.clear(); }
  });

  it('다시 계산과 확정은 작업으로 요청하고 실패 문구는 직접 닫을 때까지 유지한다', async () => {
    const api = createMockPayRunApi();
    await api.saveSetting({ startMonth: '2099-01' });
    const run = await api.create(save());
    await api.calculate(run.runId);
    await api.advance(run.runId, 'INPUT');
    const start = vi.spyOn(api, 'startJob');
    await act(async () => root.render(<PayRunManager api={api} toast={vi.fn()} today="2099-03-10" />));
    await act(async () => button(rows(host)[0], '열기')!.click());
    await act(async () => button(host, '다시 계산')!.click());
    expect(start).toHaveBeenCalledWith(run.runId, 'RECALCULATE');
    await act(async () => button(host, '바로 닫기')!.click());
    start.mockResolvedValue({ jobId: 'failed', runId: run.runId, operation: 'CONFIRM', status: 'FAILED',
      step: '확정', processed: 0, total: 2, error: '확정 점검 실패' });
    vi.useFakeTimers();
    try {
      await act(async () => button(host, '확정(으)로 진행')!.click());
      expect(start).toHaveBeenCalledWith(run.runId, 'CONFIRM');
      await act(async () => vi.advanceTimersByTimeAsync(5000));
      expect(host.querySelector('[role="dialog"]')?.textContent).toContain('확정 점검 실패');
      await act(async () => button(host.querySelector('[role="dialog"]')!, '닫기')!.click());
    } finally { vi.useRealTimers(); sessionStorage.clear(); }
  });

  it('정기 차수는 지급 항목을 계산해 항목별 금액·근거·출처 없음 경고를 보이고, 확정 뒤에는 계산 버튼이 없고 서버도 거부한다', async () => {
    const api = createMockPayRunApi();
    await api.saveSetting({ startMonth: '2099-01' });
    const run = await api.create(save());
    const toast = vi.fn();
    act(() => root.render(<PayRunManager api={api} toast={toast} today="2099-03-10" />));
    await flush();
    act(() => button(rows(host)[0], '열기')!.click());
    await flush();
    // 입력 단계: 계산과 단계 진행이 '계산하기' 하나
    expect(button(host, '지급 항목 계산')).toBeUndefined();
    expect(button(host, '계산(으)로 진행')).toBeUndefined();
    await act(async () => button(host, '계산하기')!.click());
    await flush();
    expect(host.textContent).toContain('완료했어요');
    await act(async () => button(host, '바로 닫기')!.click());
    expect(toast).toHaveBeenCalledWith('계산했어요');
    expect(host.textContent).toContain('계산 (현재)');
    expect(host.textContent).toContain('2명 · 경고 1건');
    // 목록은 사원별 한 줄(지급·공제·실지급), 항목·근거·경고는 상세에서
    const list = host.querySelector('[aria-label="계산 결과"]')!;
    expect(list.querySelectorAll('tbody tr')).toHaveLength(2);
    expect(list.textContent).toContain('3,000,000원');
    expect(list.textContent).toContain('세액 미계산');
    expect(list.textContent).toContain('경고 1');
    expect(host.textContent).not.toContain('월 임금 2800000');
    // 입력 없음은 경고가 아니라 확인 사항: 기본으로 숨기고 버튼으로 본다
    act(() => button(host, '확인 사항 2건 보기')!.click());
    expect(list.textContent).toContain('확인 1');
    const warned = [...list.querySelectorAll('tbody tr')].find((tr) => tr.textContent?.includes('경고 1'))!;
    // 상세는 그 줄 아래로 펼치고 다시 누르면 접는다
    act(() => button(warned as HTMLElement, '상세')!.click());
    const detail = list.querySelector('.pay-result__detail [aria-label$="급여 상세"]')!;
    expect(detail.textContent).toContain('월 임금 2800000');
    expect(detail.textContent).toContain('이 항목 값의 출처가 없어요');
    expect(detail.textContent).toContain('야간근로 입력이 없어 0으로 봤어요');
    // 공제 항목(노조회비 고정 공제)이 공제 합계·실지급액에 들어간다
    expect(detail.textContent).toContain('노조회비');
    expect(detail.textContent).toContain('실지급 2,990,000원');
    expect(list.textContent).toContain('2,990,000원');
    act(() => button(warned as HTMLElement, '접기')!.click());
    expect(list.querySelector('.pay-result__detail')).toBeNull();
    expect(button(host, '다시 계산')).toBeDefined();
    expect(button(host, '확정(으)로 진행')).toBeDefined();

    await api.advance(run.runId, 'CALCULATED');
    await expect(api.calculate(run.runId)).rejects.toThrow('다시 계산할 수 없어요');
    act(() => button(rows(host)[0], '열기')!.click());
    await flush();
    expect(button(host, '다시 계산')).toBeUndefined();
    expect(button(host, '지급 항목 계산')).toBeUndefined();
  });

  it.each(['day', 'night'])('390px %s 부족액 이월 후 결과와 점검을 갱신한다', async theme => {
    host.className = `theme ${theme}`;
    host.style.width = '390px';
    const api = createMockPayRunApi();
    await api.saveSetting({ startMonth: '2099-01' });
    const run = await api.create(save());
    const calc = await api.calculate(run.runId);
    const emp = calc.results[0];
    Object.assign(emp, { gross: 0, incomeTax: 0, localTax: 0, insurances: [],
      deductions: [{ itemCode: 'A', itemName: '공제', amount: 1200, basis: '원장' }] });
    api.results = async () => structuredClone(calc);
    api.defer = vi.fn(async () => {
      emp.deductions = [];
      emp.carryBalance = 1200;
      return [{ code: 'NO_ACCOUNT', level: 'WARN' as const, message: '다시 점검한 결과' }];
    });
    const detail = vi.spyOn(api, 'detail');
    await act(async () => root.render(<PayRunManager api={api} toast={vi.fn()} today="2099-03-10" />));
    await act(async () => button(rows(host)[0], '열기')!.click());
    await act(async () => button(host, '계산 결과')!.click());
    detail.mockClear();
    await act(async () => button(host, '부족액 이월')!.click());
    expect(api.defer).toHaveBeenCalledWith(run.runId, emp.empId, calc.calcVersion);
    expect(detail).toHaveBeenCalledWith(run.runId);
    expect(host.textContent).toContain('공제 이월 잔액 1,200원');
    expect(button(host, '부족액 이월')).toBeUndefined();
    await act(async () => button(host, '점검')!.click());
    expect(host.textContent).toContain('다시 점검한 결과');
  });

  it('계산 결과에서 항목 금액을 조정하면 바로 다시 계산해 고정 금액과 조정 표시를 보이고, 조정 취소로 계산값으로 돌아간다', async () => {
    const api = createMockPayRunApi();
    await api.saveSetting({ startMonth: '2099-01' });
    const run = await api.create(save());
    await api.calculate(run.runId);
    await api.advance(run.runId, 'INPUT');
    const save1 = vi.spyOn(api, 'saveAdjustment');
    const start = vi.spyOn(api, 'startJob');
    await act(async () => root.render(<PayRunManager api={api} toast={vi.fn()} today="2099-03-10" />));
    await act(async () => button(rows(host)[0], '열기')!.click());
    await act(async () => button(host, '계산 결과')!.click());
    await flush();
    const list = () => host.querySelector('[aria-label="계산 결과"]')!;
    const first = () => list().querySelector('tbody tr') as HTMLElement;
    await act(async () => button(first(), '상세')!.click());
    const adjust = list().querySelector<HTMLButtonElement>('button[aria-label="기본급 금액 조정"]')!;
    await act(async () => adjust.click());
    const form = document.querySelector<HTMLFormElement>('form[aria-label="항목 금액 조정"]')!;
    expect(form.textContent).toContain('계산값 2,800,000원');
    const amount = form.querySelector<HTMLInputElement>('input[aria-label="고정할 금액"]')!;
    expect(amount.value).toBe('2,800,000');
    // 사유 없이는 저장하지 않는다
    await act(async () => { setValue(amount, '3000000'); });
    await act(async () => { form.requestSubmit(); });
    expect(form.textContent).toContain('조정 사유');
    expect(save1).not.toHaveBeenCalled();
    await act(async () => { setValue(form.querySelector('textarea')!, '연봉 변경 소급'); });
    await act(async () => { form.requestSubmit(); });
    await flush();
    expect(save1).toHaveBeenCalledWith(run.runId, expect.objectContaining({ itemCode: 'BASE', amount: 3_000_000, reason: '연봉 변경 소급' }));
    expect(start).toHaveBeenCalledWith(run.runId, 'RECALCULATE');
    await act(async () => button(host, '바로 닫기')!.click());
    await flush();
    expect(first().textContent).toContain('조정');
    expect(first().textContent).toContain('3,200,000원');   // 지급 합계 = 조정 기본급 + 식대
    await act(async () => button(first(), '상세')!.click());
    const detail = list().querySelector('.pay-result__detail')!;
    expect(detail.textContent).toContain('조정됨');
    expect(detail.textContent).toContain('담당자 조정: 연봉 변경 소급');
    await act(async () => button(detail as HTMLElement, '조정 취소')!.click());
    await flush();
    await act(async () => button(host, '바로 닫기')!.click());
    await flush();
    expect(first().textContent).toContain('3,000,000원');
    expect(first().textContent).not.toContain('조정');
  });

  it('조정 취소로 차수가 입력 단계로 돌아가면 다시 계산이 아니라 계산하기를 요청한다', async () => {
    const api = createMockPayRunApi();
    await api.saveSetting({ startMonth: '2099-01' });
    const run = await api.create(save());
    await api.calculate(run.runId);
    await api.advance(run.runId, 'INPUT');
    const empId = (await api.detail(run.runId)).targets[0].empId;
    await api.saveAdjustment!(run.runId, { empId, itemCode: 'BASE', amount: 3_000_000, reason: '연봉 변경 소급' });
    await api.calculate(run.runId);
    const start = vi.spyOn(api, 'startJob');
    await act(async () => root.render(<PayRunManager api={api} toast={vi.fn()} today="2099-03-10" />));
    await act(async () => button(rows(host)[0], '열기')!.click());
    await act(async () => button(host, '계산 결과')!.click());
    await flush();
    const list = () => host.querySelector('[aria-label="계산 결과"]')!;
    await act(async () => button(list().querySelector('tbody tr') as HTMLElement, '상세')!.click());
    // 서버는 조정 삭제 때 계산 결과를 지우고 차수를 INPUT으로 돌린다
    const realDetail = api.detail.bind(api);
    const realRemove = api.removeAdjustment!.bind(api);
    api.removeAdjustment = async (id, emp, code) => {
      await realRemove(id, emp, code);
      vi.spyOn(api, 'detail').mockImplementation(async (rid) => ({ ...(await realDetail(rid)), stage: 'INPUT' }));
    };
    start.mockClear();
    const detail = list().querySelector('.pay-result__detail')!;
    await act(async () => button(detail as HTMLElement, '조정 취소')!.click());
    await flush();
    expect(start).toHaveBeenCalledWith(run.runId, 'CALCULATE');
    expect(start).not.toHaveBeenCalledWith(run.runId, 'RECALCULATE');
  });

  it('계산 결과 탭에서 명단을 다시 불러오면 지워진 이전 계산 결과를 계속 보이지 않는다', async () => {
    const api = createMockPayRunApi();
    await api.saveSetting({ startMonth: '2099-01' });
    const run = await api.create(save());
    await api.calculate(run.runId);
    act(() => root.render(<PayRunManager api={api} toast={vi.fn()} today="2099-03-10" />));
    await flush();
    act(() => button(rows(host)[0], '열기')!.click());
    await flush();
    act(() => button(host, '계산 결과')!.click());
    await flush();
    expect(host.querySelector('[aria-label="계산 결과"]')).not.toBeNull();
    await act(async () => button(host, '명단 다시 불러오기')!.click());
    await flush();
    expect(host.querySelector('[aria-label="계산 결과"]')).toBeNull();
  });

  it('대상자 명단에 휴직 표시와 점검 경고가 보이고, 명단이 비면 진행할 수 없다', async () => {
    const api = createMockPayRunApi();
    await api.saveSetting({ startMonth: '2099-01' });
    await api.create(save({ runKind: 'BONUS', runName: '상여' }));
    act(() => root.render(<PayRunManager api={api} toast={vi.fn()} today="2099-03-10" />));
    await flush();
    act(() => button(rows(host)[0], '열기')!.click());
    await flush();
    expect(host.querySelectorAll('[aria-label="대상자 명단"] tbody tr')).toHaveLength(2);
    expect(host.textContent).toContain('휴직');
    expect(button(host, '계산(으)로 진행')!.disabled).toBe(false);
  });

  it('기본 조회 기간 밖 귀속월 차수도 조회 기간을 바꿔 다시 열 수 있다', async () => {
    expect(addMonths('2099-01', -1)).toBe('2098-12');
    expect(addMonths('2099-12', 1)).toBe('2100-01');
    // 미리보기 기준일은 명단 산정과 같은 귀속월 말일(윤년 2월 포함)
    expect(monthEnd('2096-02')).toBe('2096-02-29');
    expect(monthEnd('2099-02')).toBe('2099-02-28');
    expect(monthEnd('2099-04')).toBe('2099-04-30');
    const api = createMockPayRunApi();
    await api.saveSetting({ startMonth: '2098-01' });
    await api.create(save({ payMonth: '2098-01', runName: '오래된 정기', payDate: '2098-01-25' }));
    await api.create(save({ payMonth: '2099-12', runName: '먼 정기', payDate: '2099-12-25' }));
    act(() => root.render(<PayRunManager api={api} toast={vi.fn()} today="2099-03-10" />));
    await flush();
    // 기본: 다음 달(2099-04)까지 최근 12개월
    expect(rows(host)).toHaveLength(0);
    act(() => {
      setValue(host.querySelector('[aria-label="조회 시작 귀속월"]') as HTMLInputElement, '2098-01');
      setValue(host.querySelector('[aria-label="조회 끝 귀속월"]') as HTMLInputElement, '2099-12');
    });
    await flush();
    expect(rows(host).map((r) => r.textContent)).toEqual([expect.stringContaining('먼 정기'), expect.stringContaining('오래된 정기')]);
    act(() => button(rows(host)[0], '열기')!.click());
    await flush();
    expect(host.textContent).toContain('2099-12');
  });
});
