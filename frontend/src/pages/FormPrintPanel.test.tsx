import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { FormPrintPanel } from './FormPrintPanel';
import { validateReceipt, type FormPrintApi, type Forms, type Receipt } from '../api/formPrint';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

/** 서식 출력 탭(#557). 작업자·번호는 모두 가상 값. */
const flush = () => act(async () => { await new Promise((r) => setTimeout(r, 0)); });
const button = (host: ParentNode, text: string) => [...host.querySelectorAll('button')].find((b) => b.textContent?.trim() === text);

const receipt: Receipt = { receiptId: 1, receiptNo: 'R-0001', receiptDate: '2027-01-02', note: null, createdBy: 'pay1', createdAt: '2027-01-02T11:00:00', updatedBy: null, updatedAt: null };
const forms = (over: Partial<Forms> = {}): Forms => ({
  docKind: 'SPS', docId: 1, versionNo: 2, status: 'CLOSED', officialAllowed: false,
  officialBlockReason: '월별 제출용 서식 판본을 확보하지 못했어요. 반기 서식을 바꿔 쓰지 않아요.',
  editions: [
    { code: 'INTERNAL_REVIEW', title: '내부 검토본', revision: '제출 불가', purpose: 'REVIEW', approved: true, blockReason: null },
    { code: 'SPS_MONTHLY_UNAVAILABLE', title: '근로소득 간이지급명세서(월별)', revision: '미확보', purpose: 'OFFICIAL', approved: false, blockReason: '월별 제출용 서식 판본을 확보하지 못했어요.' },
  ],
  logs: [
    { logId: 2, printId: 1, versionNo: 2, purpose: 'REVIEW', editionCode: 'INTERNAL_REVIEW', reprint: true, success: true, failReason: null, printedBy: 'pay1', printedAt: '2027-01-02T10:00:00' },
    { logId: 1, printId: null, versionNo: 2, purpose: 'OFFICIAL', editionCode: 'SPS_MONTHLY_UNAVAILABLE', reprint: false, success: false, failReason: '판본 미확보', printedBy: 'pay1', printedAt: '2027-01-02T09:00:00' },
  ],
  receipt: null,
  ...over,
});

function mkApi(f: Forms) {
  return {
    forms: vi.fn(async () => f),
    print: vi.fn(async () => ({ blob: new Blob(['x']), filename: 'simple-pay-stmt-1-v2-review.pdf' })),
    saveReceipt: vi.fn(async () => forms({ receipt })),
    deleteReceipt: vi.fn(async () => forms()),
  } satisfies FormPrintApi;
}

describe('FormPrintPanel (#557)', () => {
  let host: HTMLDivElement;
  let root: Root;
  beforeEach(() => { host = document.createElement('div'); document.body.appendChild(host); root = createRoot(host); });
  afterEach(() => { act(() => root.unmount()); host.remove(); });
  const show = async (api: FormPrintApi, p: { closed?: boolean; canWrite?: boolean; canDelete?: boolean; toast?: (text: string) => void; save?: () => void } = {}) => {
    act(() => root.render(<FormPrintPanel api={api} id={1} closed={p.closed ?? true} canWrite={p.canWrite ?? true}
      canDelete={p.canDelete ?? true} toast={p.toast ?? (() => {})} save={p.save} today="2027-01-02" />));
    await flush();
  };

  it('미확보 판본은 공식 인쇄본 버튼을 막고 이유와 출력 이력(재출력·실패)을 보인다', async () => {
    await show(mkApi(forms()));
    expect(button(host, '공식 인쇄본')?.disabled).toBe(true);
    expect(host.textContent).toContain('반기 서식을 바꿔 쓰지 않아요');
    const log = host.querySelector('table[aria-label="출력 이력"]')!;
    expect(log.textContent).toContain('(재출력)');
    expect(log.textContent).toContain('실패');
    expect(log.textContent).toContain('판본 미확보');
    expect(log.textContent).toContain('2027-01-02 10:00');
  });

  it('공식본은 성공 시 파일을 저장하고 실패 시 오류를 알리며 매번 이력을 다시 읽는다', async () => {
    const api = mkApi(forms({ docKind: 'WHT', officialAllowed: true, officialBlockReason: null }));
    const save = vi.fn();
    const toast = vi.fn();
    const file = { blob: new Blob(['x']), filename: 'withholding-report-1-v2-official.pdf' };
    api.print.mockResolvedValueOnce(file).mockRejectedValueOnce(new Error('기본사항 누락'));
    await show(api, { save, toast });
    await act(async () => { button(host, '공식 인쇄본')!.click(); });
    expect(api.print).toHaveBeenCalledWith(1, 'OFFICIAL');
    expect(save).toHaveBeenCalledWith(file);
    expect(toast).toHaveBeenCalledWith('공식 인쇄본을 내려받았어요');
    expect(api.forms).toHaveBeenCalledTimes(2);
    await act(async () => { button(host, '공식 인쇄본')!.click(); });
    expect(save).toHaveBeenCalledTimes(1);
    expect(toast).toHaveBeenCalledWith('기본사항 누락');
    expect(api.forms).toHaveBeenCalledTimes(3);
  });

  it('내부 검토본을 내려받으면 파일을 저장하고 이력을 다시 읽는다', async () => {
    const api = mkApi(forms());
    const save = vi.fn();
    await show(api, { closed: false, save });
    await act(async () => { button(host, '내부 검토본 내려받기')!.click(); });
    await flush();
    expect(api.print).toHaveBeenCalledWith(1, 'REVIEW');
    expect(save).toHaveBeenCalledWith(expect.objectContaining({ filename: 'simple-pay-stmt-1-v2-review.pdf' }));
    expect(api.forms).toHaveBeenCalledTimes(2);
  });

  it('작성 중인 본에는 접수 근거 입력칸이 없다', async () => {
    await show(mkApi(forms({ status: 'DRAFT' })), { closed: false });
    expect(host.textContent).toContain('마감한 뒤 접수 근거를 적을 수 있어요');
    expect(host.querySelector('form[aria-label="접수 근거 입력"]')).toBeNull();
  });

  it('마감본에서 빈 접수 근거는 저장하지 않는다', async () => {
    const api = mkApi(forms());
    await show(api);
    await act(async () => { button(host, '접수 근거 저장')!.click(); });
    expect(host.querySelector('[role="alert"]')?.textContent).toContain('접수번호와 접수일');
    expect(api.saveReceipt).not.toHaveBeenCalled();
  });

  it('권한이 없으면 접수 근거를 보기만 하고 입력·삭제할 수 없다', async () => {
    await show(mkApi(forms({ receipt })), { canWrite: false, canDelete: false });
    expect(host.textContent).toContain('R-0001');
    expect(host.querySelector('form[aria-label="접수 근거 입력"]')).toBeNull();
    expect(button(host, '접수 근거 지우기')).toBeUndefined();
  });

  it('접수 근거를 지우면 서버 응답으로 바꾼다', async () => {
    const api = mkApi(forms({ receipt }));
    await show(api);
    await act(async () => { button(host, '접수 근거 지우기')!.click(); });
    await flush();
    expect(api.deleteReceipt).toHaveBeenCalledWith(1);
    expect(host.textContent).not.toContain('R-0001');
  });
});

describe('validateReceipt', () => {
  it('빈 값·공백·미래 날짜를 막는다', () => {
    expect(validateReceipt({ receiptNo: '', receiptDate: '2027-01-02', note: '' }, '2027-01-02')).toMatch('접수번호');
    expect(validateReceipt({ receiptNo: 'R 1', receiptDate: '2027-01-02', note: '' }, '2027-01-02')).toMatch('공백');
    expect(validateReceipt({ receiptNo: 'R1', receiptDate: '2027-01-03', note: '' }, '2027-01-02')).toMatch('오늘 이후');
    expect(validateReceipt({ receiptNo: ' R1 ', receiptDate: '2027-01-02', note: '' }, '2027-01-02')).toBeNull();
  });
});
