import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { createMockCodeApi } from '../api/codes';
import { createMockEmployeeApi } from '../api/employees';
import type { HrCardApi } from '../api/hrCards';
import { EMP_SEED } from '../data/employees';
import type { ViewerRole } from '../lib/privacy';
import { EmployeeDirectory } from '../pages/PeoplePage';
import { HrCardPrintDialog } from './HrCardPrint';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const flush = () => act(async () => { for (let i = 0; i < 3; i++) await new Promise((r) => setTimeout(r, 0)); });
const byText = (sel: string, text: string) =>
  [...document.body.querySelectorAll<HTMLElement>(sel)].find((b) => b.textContent?.trim() === text);
const label = (text: string) =>
  [...document.body.querySelectorAll('label')].find((l) => l.textContent?.includes(text))?.querySelector<HTMLElement>('input, [role="switch"]') ?? null;

function fakeApi(): HrCardApi & { printOne: ReturnType<typeof vi.fn>; printMany: ReturnType<typeof vi.fn> } {
  return {
    printOne: vi.fn(async () => ({ blob: new Blob(['%PDF']), filename: 'hr-card-E001.pdf' })),
    printMany: vi.fn(async () => ({ blob: new Blob(['PK']), filename: 'hr-cards.zip' })),
  };
}

describe('인사기록카드 PDF 출력 (#295)', () => {
  let host: HTMLDivElement;
  let root: Root;
  beforeEach(() => { host = document.createElement('div'); document.body.appendChild(host); root = createRoot(host); });
  afterEach(() => { act(() => root.unmount()); host.remove(); });

  it('한 명은 마스킹 기본으로 출력하고, 원문 권한이 없으면 전체 표시를 고를 수 없다', async () => {
    const api = fakeApi();
    const save = vi.fn();
    await act(async () => {
      root.render(<HrCardPrintDialog api={api} empIds={[1]} canRevealRrn={false} open onClose={vi.fn()} toast={vi.fn()} save={save} />);
    });
    expect(label('주민등록번호 전체')).toBeNull();
    expect(label('ZIP')).toBeNull();
    await act(async () => { byText('button', 'PDF 출력')!.click(); });
    await flush();
    expect(api.printOne).toHaveBeenCalledWith(1, false);
    expect(save).toHaveBeenCalledWith(expect.objectContaining({ filename: 'hr-card-E001.pdf' }));
  });

  it('인사담당은 여러 명을 ZIP 으로, 주민등록번호 전체 표시를 골라 출력한다', async () => {
    const api = fakeApi();
    const save = vi.fn();
    await act(async () => {
      root.render(<HrCardPrintDialog api={api} empIds={[1, 2, 3]} canRevealRrn open onClose={vi.fn()} toast={vi.fn()} save={save} />);
    });
    await act(async () => { label('ZIP')!.click(); });
    await act(async () => { label('주민등록번호 전체')!.click(); });
    await act(async () => { byText('button', 'PDF 출력')!.click(); });
    await flush();
    expect(api.printMany).toHaveBeenCalledWith([1, 2, 3], 'ZIP', true);
    expect(save).toHaveBeenCalledWith(expect.objectContaining({ filename: 'hr-cards.zip' }));
  });

  it('300명을 넘으면 출력하지 않고 조건을 좁히라고 알린다', async () => {
    const api = fakeApi();
    const ids = Array.from({ length: 301 }, (_, i) => i + 1);
    await act(async () => {
      root.render(<HrCardPrintDialog api={api} empIds={ids} canRevealRrn open onClose={vi.fn()} toast={vi.fn()} />);
    });
    expect((byText('button', 'PDF 출력') as HTMLButtonElement).disabled).toBe(true);
    expect(document.body.textContent).toContain('300명까지');
  });

  it.each<[ViewerRole, boolean]>([['HR', true], ['ADMIN', true], ['PAYROLL', true], ['EMPLOYEE', false]])(
    '%s: 일괄 출력 버튼 %s, 검색 결과 사원을 대상으로 연다',
    async (role, visible) => {
      const api = fakeApi();
      await act(async () => {
        root.render(<EmployeeDirectory api={createMockEmployeeApi({ employees: EMP_SEED })} codes={createMockCodeApi()}
          viewer={{ id: 'u', role }} toast={vi.fn()} today="2026-11-12" hrCards={api} saveHrCard={vi.fn()} />);
      });
      await flush();
      const btn = byText('button', '인사기록카드 일괄 출력');
      expect(Boolean(btn)).toBe(visible);
      if (!btn) return;
      await act(async () => { btn.click(); });
      await act(async () => { byText('button', 'PDF 출력')!.click(); });
      await flush();
      const call = api.printMany.mock.calls[0] ?? api.printOne.mock.calls[0];
      expect(call).toBeDefined();
    },
  );
});
