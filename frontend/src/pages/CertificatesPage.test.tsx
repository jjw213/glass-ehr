import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { createMockDocumentApi, httpDocumentApi, validatePurpose, type DocIssue, type DocumentApi } from '../api/documents';
import { navFor } from '../nav';
import { Certificates } from './CertificatesPage';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const flush = () => act(async () => { await new Promise((r) => setTimeout(r, 0)); });

function setValue<T extends HTMLInputElement | HTMLSelectElement>(el: T, value: string, event: 'input' | 'change') {
  const proto = el instanceof HTMLSelectElement ? HTMLSelectElement.prototype : HTMLInputElement.prototype;
  Object.getOwnPropertyDescriptor(proto, 'value')!.set!.call(el, value);
  el.dispatchEvent(new Event(event, { bubbles: true }));
}

const issue = (p: Partial<DocIssue>): DocIssue => ({
  issueId: 7, docNo: 'DOC-20261216-ABCD2345', templateId: 1, versionId: 1, kind: 'EMPLOYMENT_CERT', kindLabel: '재직증명서',
  empId: 1, empNo: 'S01-2024-001', empName: '예시사원', purpose: '금융기관 제출', sha256: '0'.repeat(64),
  issuedBy: 'emp1', issuedAt: '2026-12-16T09:00:00', ...p,
});

function fakeApi(list: DocIssue[] = []) {
  const file = { blob: new Blob(['%PDF']), filename: '재직증명서.pdf' };
  return {
    selfIssue: vi.fn(async (kind: string, purpose: string) => issue({ kind, purpose, kindLabel: kind === 'CAREER_CERT' ? '경력증명서' : '재직증명서' })),
    myIssues: vi.fn(async () => list),
    myPdf: vi.fn(async () => file),
    issuePdf: vi.fn(async () => file),
    file,
  } satisfies DocumentApi & { file: unknown };
}

describe('증명서 발급 메뉴', () => {
  it('모든 사원에게 보인다', () => {
    expect(navFor('EMPLOYEE').map((n) => n.id)).toContain('certificates');
    expect(navFor('HR').map((n) => n.id)).toContain('certificates');
  });
});

describe('증명서 발급 API', () => {
  it('셀프 발급은 사원 ID 없이 종류·용도만 보낸다', async () => {
    const fetchMock = vi.fn(async () => new Response(JSON.stringify(issue({})), { status: 201 }));
    vi.stubGlobal('fetch', fetchMock);
    try {
      await httpDocumentApi.selfIssue('CAREER_CERT', '회사 제출');
      const [url, init] = fetchMock.mock.calls[0] as unknown as [string, RequestInit];
      expect(url).toBe('/api/document-issues/mine');
      expect(init.method).toBe('POST');
      expect(JSON.parse(init.body as string)).toEqual({ kind: 'CAREER_CERT', purpose: '회사 제출' });
    } finally {
      vi.unstubAllGlobals();
    }
  });

  it('용도는 비울 수 없고 200자까지다', () => {
    expect(validatePurpose('  ')).toBe('용도를 골라 주세요');
    expect(validatePurpose('가'.repeat(201))).toBe('용도는 200자까지예요');
    expect(validatePurpose('은행 제출')).toBeNull();
  });

  it('데모 API 는 발급 기록에 문서 번호를 남긴다', async () => {
    const api = createMockDocumentApi();
    const i = await api.selfIssue('EMPLOYMENT_CERT', '관공서 제출');
    expect(i.docNo).toMatch(/^DOC-/);
    expect((await api.myIssues()).map((x) => x.docNo)).toEqual([i.docNo]);
  });
});

describe('증명서 발급 화면', () => {
  let host: HTMLDivElement;
  let root: Root;
  beforeEach(() => { host = document.createElement('div'); document.body.appendChild(host); root = createRoot(host); });
  afterEach(() => { act(() => root.unmount()); host.remove(); });

  it('용도를 골라 발급하면 문서 번호를 보여 주고 PDF 를 내려받는다', async () => {
    const api = fakeApi();
    const saveFile = vi.fn();
    act(() => root.render(<Certificates api={api} saveFile={saveFile} />));
    await flush();
    const form = host.querySelector('form[aria-label="증명서 발급"]') as HTMLFormElement;
    const [kind, purpose] = form.querySelectorAll('select');
    act(() => setValue(kind, 'CAREER_CERT', 'change'));
    act(() => setValue(purpose, '관공서 제출', 'change'));
    act(() => form.dispatchEvent(new Event('submit', { bubbles: true, cancelable: true })));
    await flush();
    expect(api.selfIssue).toHaveBeenCalledWith('CAREER_CERT', '관공서 제출');
    expect(host.querySelector('[role="status"]')?.textContent).toContain('문서 번호 DOC-20261216-ABCD2345');
    expect(api.myPdf).toHaveBeenCalledWith(7);
    expect(saveFile).toHaveBeenCalledWith(api.file);
    expect(api.myIssues).toHaveBeenCalledTimes(2);
  });

  it('직접 입력을 고르고 비워 두면 발급하지 않는다', async () => {
    const api = fakeApi();
    act(() => root.render(<Certificates api={api} saveFile={vi.fn()} />));
    await flush();
    const form = host.querySelector('form[aria-label="증명서 발급"]') as HTMLFormElement;
    act(() => setValue(form.querySelectorAll('select')[1], '직접 입력', 'change'));
    act(() => form.dispatchEvent(new Event('submit', { bubbles: true, cancelable: true })));
    await flush();
    expect(api.selfIssue).not.toHaveBeenCalled();
    expect(host.querySelector('[role="alert"]')?.textContent).toBe('용도를 골라 주세요');

    act(() => setValue(form.querySelector('input') as HTMLInputElement, '어린이집 제출', 'input'));
    act(() => form.dispatchEvent(new Event('submit', { bubbles: true, cancelable: true })));
    await flush();
    expect(api.selfIssue).toHaveBeenCalledWith('EMPLOYMENT_CERT', '어린이집 제출');
  });

  it('서버 거절(퇴직자 재직증명서) 문구를 그대로 보여 준다', async () => {
    const api = fakeApi();
    api.selfIssue.mockRejectedValue(new Error('퇴직한 사원은 재직증명서를 발급할 수 없어요. 경력증명서를 골라 주세요'));
    act(() => root.render(<Certificates api={api} saveFile={vi.fn()} />));
    await flush();
    const form = host.querySelector('form[aria-label="증명서 발급"]') as HTMLFormElement;
    act(() => form.dispatchEvent(new Event('submit', { bubbles: true, cancelable: true })));
    await flush();
    expect(host.querySelector('[role="alert"]')?.textContent).toContain('경력증명서를 골라 주세요');
  });

  it('내 발급 기록에서 문서 번호별로 다시 내려받는다', async () => {
    const api = fakeApi([issue({ issueId: 3, docNo: 'DOC-20261201-ZZZZ2222', purpose: null })]);
    const saveFile = vi.fn();
    act(() => root.render(<Certificates api={api} saveFile={saveFile} />));
    await flush();
    expect(host.textContent).toContain('DOC-20261201-ZZZZ2222');
    act(() => (host.querySelector('button[aria-label="DOC-20261201-ZZZZ2222 내려받기"]') as HTMLButtonElement).click());
    await flush();
    expect(api.myPdf).toHaveBeenCalledWith(3);
    expect(saveFile).toHaveBeenCalled();
  });
});
