import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { SimplePayStmtApi, StmtDetail, StmtHeader, StmtSum, StmtUnit } from '../api/simplePayStmt';
import { StatementsTab } from './SimplePayStmtTabs';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

/** 근로소득 간이지급명세서 화면(#556). 제출자·사원·금액은 모두 가상 값. */
const flush = () => act(async () => { await new Promise((r) => setTimeout(r, 0)); });
const button = (host: ParentNode, text: string) => [...host.querySelectorAll('button')].find((b) => b.textContent?.trim().endsWith(text));

const sum: StmtSum = { count: 2, empCount: 2, deemedCount: 1, gross: 5_000_000, nontax: 200_000, taxable: 4_800_000 };
const header = (p: Partial<StmtHeader> = {}): StmtHeader => ({
  stmtId: 1, submitterBizNo: '0000000002', incomeKind: 'EARNED', periodFrom: '202612', periodTo: '202612', versionNo: 1, parentId: null,
  status: 'DRAFT', reason: null, diffNote: null, lockNo: 0, createdBy: 'tester', createdAt: '2026-12-31T10:00', verifiedBy: null,
  verifiedAt: null, closedBy: null, closedAt: null, ...p,
});
const detail = (p: Partial<StmtDetail> = {}, h: Partial<StmtHeader> = {}): StmtDetail => ({
  stmt: header(h), submitterName: '가상 제출자', deadline: '2027-01-31',
  earners: [
    { empId: 20, empNo: 'E001', empName: '가상일', idStatus: 'OK', count: 1, deemedCount: 1, gross: 3_000_000, nontax: 100_000, taxable: 2_900_000 },
    { empId: 21, empNo: 'E002', empName: '가상이', idStatus: 'MISSING', count: 1, deemedCount: 0, gross: 2_000_000, nontax: 100_000, taxable: 1_900_000 },
  ],
  total: sum, sources: [], gaps: [], linked: [], parentDiffs: [], liveDiffs: [], acks: [], checks: [], closable: false, latest: true,
  changedAfterClose: false, ...p,
});
const unit = (latest: StmtHeader | null, p: Partial<StmtUnit> = {}): StmtUnit => ({
  submitterBizNo: '0000000002', submitterName: '가상 제출자', periodFrom: '202612', periodTo: '202612', deadline: '2027-01-31',
  liveCount: 2, liveGross: 5_000_000, latest, versions: latest ? 1 : 0, changedAfterClose: false, ...p,
});

function mockApi(d: StmtDetail, u: StmtUnit[] = [unit(d.stmt)]): SimplePayStmtApi {
  return {
    units: vi.fn(async () => u),
    detail: vi.fn(async () => d),
    history: vi.fn(async () => [d.stmt]),
    create: vi.fn(async () => detail({}, { stmtId: 2, versionNo: 2, parentId: 1, reason: '소득자 추가' })),
    refresh: vi.fn(async () => d),
    addAck: vi.fn(async () => d),
    deleteAck: vi.fn(async () => d),
    verify: vi.fn(async () => detail({ closable: true }, { status: 'VERIFIED', lockNo: 1 })),
    close: vi.fn(async () => detail({}, { status: 'CLOSED', lockNo: 2 })),
  };
}

describe('StatementsTab', () => {
  let host: HTMLDivElement;
  let root: Root;
  beforeEach(() => { host = document.createElement('div'); document.body.appendChild(host); root = createRoot(host); });
  afterEach(() => { act(() => root.unmount()); host.remove(); });

  it('명세서가 없는 제출자는 작성하고, 소득자별 명세는 주민번호 없이 식별정보 상태만 보이며 검증 → 마감에 잠금 번호를 보낸다', async () => {
    const api = mockApi(detail(), [unit(null)]);
    act(() => root.render(<StatementsTab api={api} toast={() => {}} canWrite canDelete today="2026-12-31" />));
    await flush();
    expect(api.units).toHaveBeenCalledWith('2026-12');
    expect(host.querySelector('table[aria-label="제출자·기간 목록"]')?.textContent).toContain('5,000,000');
    act(() => button(host, '작성')!.click());
    await flush();
    act(() => button(host, '만들기')!.click());
    await flush();
    expect(api.create).toHaveBeenCalledWith(expect.objectContaining({ submitterBizNo: '0000000002', period: '2026-12', reason: '' }));
    const earners = host.querySelector('table[aria-label="소득자별 명세"]')!;
    expect(earners.textContent).toContain('없음');
    expect(earners.textContent).toContain('의제 1');
    expect(earners.textContent).not.toMatch(/\d{6}-\d/);
    act(() => button(host, '검증')!.click());
    await flush();
    expect(api.verify).toHaveBeenCalledWith(2, 0);
    act(() => button(host, '마감')!.click());
    await flush();
    expect(api.close).toHaveBeenCalledWith(2, 1);
    expect(button(host, '다시 읽기')).toBeUndefined();
  });

  it('원천세 차이는 사유와 금액을 보이고, 미해결 차이에 확인 사유를 남긴다', async () => {
    const d = detail({
      checks: [{ level: 'REVIEW', code: 'WHT_GAP', message: '원천세와 다른 지급 건 1건', runId: null, empId: null }],
      gaps: [{
        kind: 'AMOUNT', reason: '원천세 신고서 지급액과 달라요', runId: 10, empId: 21, empNo: 'E002', empName: '가상이', stmtMonth: '202612',
        whtPeriod: '202612', whtReportId: 5, stmtGross: 2_000_000, whtGross: 1_800_000, amount: 200_000, blocking: true, ackReason: null,
      }],
      linked: [{ runId: 9, empId: 20, empNo: 'E001', empName: '가상일', payMonth: '202611', paidDate: '2027-01-10', stmtMonth: '202612', gross: 3_000_000 }],
    });
    const api = mockApi(d);
    act(() => root.render(<StatementsTab api={api} toast={() => {}} canWrite canDelete today="2026-12-31" />));
    await flush();
    act(() => button(host, '열기')!.click());
    await flush();
    expect(host.querySelector('ul[aria-label="검증 결과"]')?.textContent).toContain('원천세와 다른');
    act(() => button(host, '오류·차이')!.click());
    const gaps = host.querySelector('table[aria-label="원천세 차이"]')!;
    expect(gaps.textContent).toContain('금액 차이');
    expect(gaps.textContent).toContain('+200,000');
    expect(gaps.textContent).toContain('원천세 신고서 지급액과 달라요');
    expect(host.querySelector('ul[aria-label="지급 의제 연결"]')?.textContent).toContain('2027-01-10');
    act(() => button(gaps, '확인 사유')!.click());
    await flush();
    const form = document.querySelector('form[aria-label="확인 사유"]') as HTMLFormElement;
    act(() => form.querySelector('button[type="submit"]')!.dispatchEvent(new MouseEvent('click', { bubbles: true })));
    await flush();
    expect(api.addAck).not.toHaveBeenCalled();
    expect(form.textContent).toContain('확인 사유를 입력해 주세요');
  });

  it('마감 후 원본이 바뀌면 알리고, 사유를 적어 재생성하며 이력에 이전 본이 남는다', async () => {
    const closed = detail({ changedAfterClose: true }, { status: 'CLOSED', closedBy: 'tester' });
    const api = mockApi(closed, [unit(closed.stmt, { changedAfterClose: true })]);
    const toast = vi.fn();
    act(() => root.render(<StatementsTab api={api} toast={toast} canWrite canDelete today="2027-01-05" />));
    await flush();
    expect(host.querySelector('ul[aria-label="재생성이 필요한 명세서"]')?.textContent).toContain('가상 제출자');
    act(() => button(host, '열기')!.click());
    await flush();
    expect(host.querySelector('ul[aria-label="마감 후 변경"]')).not.toBeNull();
    act(() => button(host, '재생성')!.click());
    await flush();
    act(() => button(document.body, '만들기')!.click());
    await flush();
    expect(api.create).not.toHaveBeenCalled();
    expect(document.body.textContent).toContain('재생성 사유를 입력해 주세요');
    const input = document.querySelector('form[aria-label="명세서 작성"] input') as HTMLInputElement;
    const setter = Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value')!.set!;
    act(() => { setter.call(input, '소득자 추가'); input.dispatchEvent(new Event('input', { bubbles: true })); });
    vi.mocked(api.detail).mockResolvedValueOnce(detail({}, { stmtId: 2, versionNo: 2, parentId: 1, reason: '소득자 추가' }));
    vi.mocked(api.history).mockResolvedValueOnce([header({ status: 'CLOSED' }), header({ stmtId: 2, versionNo: 2, parentId: 1, reason: '소득자 추가' })]);
    act(() => button(document.body, '만들기')!.click());
    await flush();
    expect(api.create).toHaveBeenCalledWith(expect.objectContaining({ period: '2026-12', reason: '소득자 추가' }));
    expect(toast).toHaveBeenCalledWith('명세서를 재생성했어요(2번째 버전)');
    act(() => button(host, '이력')!.click());
    await flush();
    const hist = host.querySelector('table[aria-label="재생성 이력"]')!;
    expect(hist.textContent).toContain('1번째');
    expect(hist.textContent).toContain('2번째 (지금 보는 본)');
    expect(hist.textContent).toContain('소득자 추가');
  });
});
