import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { httpContractDeliveryApi, type ContractBrief, type ContractDelivery, type ContractDeliveryApi } from '../api/contractDeliveries';
import { CertificateTabs } from '../pages/CertificatesPage';
import { ContractDeliverySection, PendingDeliveriesButton } from './ContractDeliveryAdmin';
import { ContractDeliveryNotice } from './ContractDeliveryNotice';
import type { DocumentApi } from '../api/documents';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const flush = () => act(async () => { await new Promise((r) => setTimeout(r, 0)); });

const delivery = (p: Partial<ContractDelivery> = {}): ContractDelivery => ({
  deliveryId: 100, contractId: 10, empId: 1, empNo: 'S01-2026-001', empName: '예시사원', contractDate: '2026-03-01',
  startDate: '2026-03-01', endDate: null, issueId: 500, docSha256: 'a'.repeat(64), status: 'PENDING',
  deliveredAt: '2026-03-02T09:00:00', deliveredBy: 'hr1', remindCount: 0, lastNotifiedAt: '2026-03-02T09:00:00',
  firstViewedAt: null, confirmMethod: null, confirmedAt: null, confirmIp: null, confirmDevice: null,
  writtenDeliveredDate: null, ...p,
});

function fakeApi(mine: ContractDelivery[] = [], contracts: ContractBrief[] = []) {
  const file = { blob: new Blob(['%PDF']), filename: '근로계약서.pdf' };
  return {
    contracts: vi.fn(async () => contracts),
    mine: vi.fn(async () => mine),
    myPdf: vi.fn(async () => file),
    confirm: vi.fn(async () => delivery({ status: 'CONFIRMED', confirmedAt: '2026-03-03T10:00:00', writtenDeliveredDate: '2026-03-03' })),
    deliver: vi.fn(async () => delivery()),
    ofEmployee: vi.fn(async () => [] as ContractDelivery[]),
    pending: vi.fn(async () => [delivery()]),
    integrity: vi.fn(async () => ({ deliveryId: 100, docSha256: 'a', currentSha256: 'a', confirmSha256: null, matches: true })),
    file,
  } satisfies ContractDeliveryApi & { file: unknown };
}

const docApi: DocumentApi = {
  selfIssue: vi.fn(), myIssues: vi.fn(async () => []), myPdf: vi.fn(), issuePdf: vi.fn(),
};

let host: HTMLDivElement;
let root: Root;
beforeEach(() => { host = document.createElement('div'); document.body.appendChild(host); root = createRoot(host); });
afterEach(() => { act(() => root.unmount()); host.remove(); document.body.innerHTML = ''; });

const button = (text: string) => [...document.querySelectorAll('button')].find((b) => b.textContent?.includes(text));

describe('근로계약서 전자 교부 API 경로', () => {
  it('본인 API 는 세션 사원 기준 /me 경로다', async () => {
    const fetchMock = vi.fn(async () => new Response('[]', { status: 200, headers: { 'Content-Type': 'application/json' } }));
    vi.stubGlobal('fetch', fetchMock);
    await httpContractDeliveryApi.mine();
    expect(String((fetchMock.mock.calls[0] as unknown[])[0])).toContain('/me/contract-deliveries');
    vi.unstubAllGlobals();
  });
});

describe('내 근로계약서', () => {
  it('확인할 계약서가 있으면 탭을 열고, 열기·확인을 부른다', async () => {
    const api = fakeApi([delivery()]);
    const saveFile = vi.fn();
    act(() => root.render(<CertificateTabs api={docApi} contractApi={api} saveFile={saveFile} />));
    await flush();
    expect(host.textContent).toContain('확인할 근로계약서 1건');
    expect(host.textContent).toContain('확인 대기');

    act(() => button('열기')!.click());
    await flush();
    expect(api.myPdf).toHaveBeenCalledWith(100);
    expect(saveFile).toHaveBeenCalledWith(api.file);

    act(() => button('내용을 확인했습니다')!.click());
    await flush();
    expect(api.confirm).toHaveBeenCalledWith(100);
    expect(host.textContent).toContain('교부일 2026-03-03');
  });

  it('확인할 계약서가 없으면 증명서 발급 탭 그대로다', async () => {
    act(() => root.render(<CertificateTabs api={docApi} contractApi={fakeApi([delivery({ status: 'CONFIRMED', confirmedAt: '2026-03-03T10:00:00' })])} saveFile={vi.fn()} />));
    await flush();
    expect(host.textContent).toContain('새 발급');
    expect(button('내용을 확인했습니다')).toBeUndefined();
  });
});

describe('홈 근로계약서 알림', () => {
  it('확인 대기만 세고, 없으면 숨긴다', async () => {
    const onOpen = vi.fn();
    act(() => root.render(<ContractDeliveryNotice api={fakeApi([delivery(), delivery({ deliveryId: 101, status: 'CONFIRMED' })])} onOpen={onOpen} />));
    await flush();
    expect(host.textContent).toContain('1건');
    act(() => button('근로계약서 확인하기')!.click());
    expect(onOpen).toHaveBeenCalled();

    act(() => root.render(<ContractDeliveryNotice api={fakeApi([])} onOpen={onOpen} key="empty" />));
    await flush();
    expect(host.textContent).toBe('');
  });
});

describe('인사기록카드 근로계약서 교부', () => {
  const contract: ContractBrief = { contractId: 10, contractDate: '2026-03-01', startDate: '2026-03-01', endDate: null, writtenDeliveredDate: null };

  it('교부일 없는 계약만 전자 교부 버튼이 있고 누르면 교부한다', async () => {
    const api = fakeApi([], [contract, { ...contract, contractId: 11, writtenDeliveredDate: '2026-03-02' }]);
    act(() => root.render(<ContractDeliverySection empId={1} canWrite api={api} />));
    await flush();
    expect(document.querySelectorAll('button').length).toBe(1);
    act(() => button('전자 교부')!.click());
    await flush();
    expect(api.deliver).toHaveBeenCalledWith(10);
    expect(host.textContent).toContain('직원이 확인하면 교부일이 기록돼요');
  });

  it('쓰기 권한이 없으면 버튼이 없다', async () => {
    act(() => root.render(<ContractDeliverySection empId={1} canWrite={false} api={fakeApi([], [contract])} />));
    await flush();
    expect(button('전자 교부')).toBeUndefined();
  });

  it('미확인자 목록을 연다', async () => {
    const api = fakeApi();
    act(() => root.render(<PendingDeliveriesButton api={api} />));
    act(() => button('근로계약서 미확인')!.click());
    await flush();
    expect(api.pending).toHaveBeenCalled();
    expect(document.body.textContent).toContain('예시사원');
    expect(document.body.textContent).toContain('안 열어 봄');
  });
});
