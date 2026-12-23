import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { checkImageFile, createMockEnterImageApi, httpEnterImageApi } from '../api/enterImages';
import { EnterImageCard } from './EnterImageCard';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const flush = () => act(async () => { await new Promise((r) => setTimeout(r, 0)); });
const png = (size = 10) => new File([new Uint8Array(size)], 'logo.png', { type: 'image/png' });

describe('checkImageFile', () => {
  it('PNG·JPG 만, 빈 파일·상한 초과는 거부', () => {
    expect(checkImageFile(png(), '로고', 100)).toBeNull();
    expect(checkImageFile(new File(['x'], 'a.jpg', { type: 'image/jpeg' }), '로고', 100)).toBeNull();
    expect(checkImageFile(new File(['<svg/>'], 'a.svg', { type: 'image/svg+xml' }), '로고', 100)).toContain('PNG·JPG');
    expect(checkImageFile(new File(['x'], 'a.gif', { type: 'image/gif' }), '직인', 100)).toContain('PNG·JPG');
    expect(checkImageFile(png(0), '로고', 100)).toContain('빈 파일');
    expect(checkImageFile(png(101), '직인', 100)).toContain('직인 이미지는');
  });
});

describe('httpEnterImageApi', () => {
  afterEach(() => vi.unstubAllGlobals());
  it('법인 코드를 보내지 않고 종류만 경로에 넣는다(올리기는 파일 하나, 지우기는 DELETE)', async () => {
    const fetchMock = vi.fn(async () => new Response(JSON.stringify({}), { status: 200 }));
    vi.stubGlobal('fetch', fetchMock);
    await httpEnterImageApi.upload('SEAL', png());
    const [url, init] = fetchMock.mock.calls[0] as unknown as [string, RequestInit];
    expect(url).toBe('/api/enter-images/SEAL');
    expect(init.method).toBe('POST');
    expect([...(init.body as FormData).keys()]).toEqual(['file']);

    fetchMock.mockResolvedValueOnce(new Response(null, { status: 204 }));
    await httpEnterImageApi.remove('LOGO');
    const [url2, init2] = fetchMock.mock.calls[1] as unknown as [string, RequestInit];
    expect(url2).toBe('/api/enter-images/LOGO');
    expect(init2.method).toBe('DELETE');
  });
});

describe('EnterImageCard', () => {
  let host: HTMLDivElement;
  let root: Root;
  beforeEach(() => { host = document.createElement('div'); document.body.appendChild(host); root = createRoot(host); });
  afterEach(() => { act(() => root.unmount()); host.remove(); });

  async function mount(maxBytes = 1000) {
    const api = createMockEnterImageApi(maxBytes);
    const spy = vi.spyOn(api, 'upload');
    const toast = vi.fn();
    await act(async () => { root.render(<EnterImageCard api={api} toast={toast} />); });
    await flush();
    await flush();
    return { api, spy, toast };
  }
  const section = (label: string) => host.querySelector<HTMLElement>(`[aria-label="${label} 이미지"]`)!;
  const buttons = (label: string) => [...section(label).querySelectorAll<HTMLButtonElement>('.actions button')];
  async function choose(label: string, file: File) {
    const input = section(label).querySelector<HTMLInputElement>('input[type=file]')!;
    Object.defineProperty(input, 'files', { value: [file], configurable: true });
    await act(async () => { input.dispatchEvent(new Event('change', { bubbles: true })); });
    await flush();
    await flush();
  }

  it('로고를 올리고 바꾸고 지우면 버튼과 기록이 바뀐다(버튼은 오른쪽 묶음, 주요 버튼이 맨 뒤)', async () => {
    const { toast } = await mount();
    expect(section('로고').textContent).toContain('등록된 이미지가 없어요');
    expect(buttons('로고').map((b) => b.textContent)).toEqual(['올리기']);

    await choose('로고', png());
    expect(toast).toHaveBeenCalledWith('로고 이미지를 올렸어요');
    expect(buttons('로고').map((b) => b.textContent)).toEqual(['지우기', '바꾸기']);

    await choose('로고', png(20));
    expect(toast).toHaveBeenCalledWith('로고 이미지를 바꿨어요');

    await act(async () => { buttons('로고')[0].click(); });
    const modal = document.querySelector<HTMLElement>('.modal')!;
    expect(modal.textContent).toContain('지운 기록은 남아요');
    await act(async () => { [...modal.querySelectorAll('button')].find((b) => b.textContent === '지우기')!.click(); });
    await flush();
    await flush();
    expect(toast).toHaveBeenCalledWith('로고 이미지를 지웠어요');
    expect(buttons('로고').map((b) => b.textContent)).toEqual(['올리기']);

    const rows = [...host.querySelectorAll('[aria-label="회사 이미지 기록"] tbody tr')].map((r) => r.textContent);
    expect(rows).toHaveLength(3);
    expect(rows[0]).toContain('지우기');
    expect(rows[1]).toContain('바꾸기');
    expect(rows[2]).toContain('올리기');
  });

  it('SVG·상한 초과 파일은 보내지 않고 알려 준다', async () => {
    const { spy, toast } = await mount(100);
    await choose('직인', new File(['<svg/>'], 'seal.svg', { type: 'image/svg+xml' }));
    expect(toast).toHaveBeenCalledWith('직인 이미지는 PNG·JPG 파일만 올릴 수 있어요');
    await choose('직인', png(101));
    expect(toast).toHaveBeenCalledWith('직인 이미지는 1KB 이하만 올릴 수 있어요');
    expect(spy).not.toHaveBeenCalled();
    expect(host.querySelector('[aria-label="회사 이미지 기록"]')).toBeNull();
  });
});
