import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { filenameOf, ImportRejected, type EmployeeImportApi, type ImportBatch, type ImportPreview } from '../api/employeeImport';
import { createMockCodeApi } from '../api/codes';
import { createMockEmployeeApi } from '../api/employees';
import { EMP_SEED } from '../data/employees';
import type { ViewerRole } from '../lib/privacy';
import { EmployeeDirectory } from '../pages/PeoplePage';
import { EmployeeExportButton, EmployeeImportDialog } from './EmployeeImport';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const flush = () => act(async () => { for (let i = 0; i < 3; i++) await new Promise((r) => setTimeout(r, 0)); });
const byText = (host: ParentNode, sel: string, text: string) =>
  [...host.querySelectorAll<HTMLElement>(sel)].find((b) => b.textContent?.trim() === text);

const COLS = ['사업장코드', '성명', '입사일'];
const OK: ImportPreview = {
  totalRows: 2, errorRows: 0, confirmable: true, fileErrors: [], shownColumns: COLS,
  rows: [
    { rowNo: 2, values: { 사업장코드: 'S01', 성명: '예시사원일', 입사일: '2026-03-02' }, errors: [] },
    { rowNo: 3, values: { 사업장코드: 'S01', 성명: '예시사원이', 입사일: '2026-03-02' }, errors: [] },
  ],
};
const BAD: ImportPreview = {
  totalRows: 2, errorRows: 1, confirmable: false, fileErrors: [], shownColumns: COLS,
  rows: [
    { rowNo: 2, values: { 사업장코드: 'S01', 성명: '예시사원일', 입사일: '2026-03-02' }, errors: [] },
    { rowNo: 3, values: { 사업장코드: 'S99', 성명: null, 입사일: null }, errors: ['사업장이 없어요: S99', '성명을 입력해 주세요'] },
  ],
};
const DONE = { batchId: 7, created: 2, labels: ['S01-2026-101', 'S01-2026-102'] };
const BATCH: ImportBatch = {
  batchId: 7, target: 'EMPLOYEE', fileName: 'employees.csv', rowCount: 2, status: 'APPLIED',
  createdBy: 'hr1', createdAt: '2026-12-04T09:00:00', undoneBy: null, undoneAt: null,
};

function fakeApi(over: Partial<EmployeeImportApi> = {}): EmployeeImportApi {
  return {
    template: vi.fn(async () => ({ blob: new Blob(['x']), filename: 'employee-import-template.csv' })),
    exportList: vi.fn(async () => ({ blob: new Blob(['x']), filename: 'employees.csv' })),
    preview: vi.fn(async () => OK),
    confirm: vi.fn(async () => DONE),
    batches: vi.fn(async () => []),
    undo: vi.fn(async () => ({ ...BATCH, status: 'UNDONE' as const, undoneBy: 'hr1', undoneAt: '2026-12-04T10:00:00' })),
    ...over,
  };
}

describe('EmployeeImportDialog (엑셀 일괄 등록)', () => {
  let host: HTMLDivElement;
  let root: Root;
  beforeEach(() => { host = document.createElement('div'); document.body.appendChild(host); root = createRoot(host); });
  afterEach(() => { act(() => root.unmount()); host.remove(); });

  async function mount(api: EmployeeImportApi) {
    const onDone = vi.fn();
    const save = vi.fn();
    await act(async () => {
      root.render(<EmployeeImportDialog api={api} open onClose={() => {}} onDone={onDone} save={save} />);
    });
    return { onDone, save };
  }

  async function pick() {
    const input = host.querySelector<HTMLInputElement>('input[type="file"]')!;
    const file = new File(['사업장코드*\r\n'], 'employees.csv', { type: 'text/csv' });
    Object.defineProperty(input, 'files', { value: [file], configurable: true });
    await act(async () => { input.dispatchEvent(new Event('change', { bubbles: true })); });
    await flush();
    return file;
  }

  const confirmButton = () => [...host.querySelectorAll<HTMLButtonElement>('.form__actions button')].at(-1)!;

  it.each(['day', 'night'])('390px %s 보수월액은 오류 행을 제외하고 선택한 원본 행 번호만 전송한다', async (theme) => {
    host.className = 'theme ' + theme;
    host.style.width = '390px';
    const api = fakeApi({ preview: async () => ({ ...BAD, shownColumns: ['변경 전', '증감'],
      rows: [{ ...BAD.rows[0], values: { '변경 전': '2000000', 증감: '-100000' } }, BAD.rows[1]] }) });
    await act(async () => root.render(<EmployeeImportDialog api={api} open onClose={vi.fn()} onDone={vi.fn()}
      wording={{ title: '보수월액', unit: '건', fileLabel: '파일', undoNote: '', selectRows: true }} />));
    const file = await pick();
    expect(host.querySelector('.table-wrap .table--cards td.num[data-label="변경 전"]')?.textContent).toContain('2,000,000원');
    expect(host.textContent).toContain('-100,000원');
    expect(host.querySelector<HTMLInputElement>('[aria-label="3행 반영"]')!.disabled).toBe(true);
    expect(confirmButton().disabled).toBe(true);
    await act(async () => host.querySelector<HTMLInputElement>('[aria-label="2행 반영"]')!.click());
    expect(confirmButton().textContent).toContain('1건 등록');
    await act(async () => confirmButton().click());
    expect(api.confirm).toHaveBeenCalledWith(file, [2]);
  });

  it('양식을 내려받는다', async () => {
    const api = fakeApi();
    const { save } = await mount(api);
    await act(async () => { byText(host, 'button', '양식 내려받기')!.click(); });
    await flush();
    expect(api.template).toHaveBeenCalled();
    expect(save).toHaveBeenCalledWith(expect.objectContaining({ filename: 'employee-import-template.csv' }));
  });

  it('오류 행만 행 번호와 함께 보이고 확정 버튼은 잠긴다', async () => {
    const api = fakeApi({ preview: vi.fn(async () => BAD) });
    await mount(api);
    expect(confirmButton().disabled).toBe(true);
    await pick();
    expect(host.textContent).toContain('전체 2행 · 오류 1행');
    const rows = [...host.querySelectorAll('tbody tr')];
    expect(rows).toHaveLength(1);
    expect(rows[0].textContent).toContain('3');
    expect(rows[0].textContent).toContain('사업장이 없어요: S99');
    expect(rows[0].textContent).toContain('성명을 입력해 주세요');
    expect(confirmButton().disabled).toBe(true);
    expect(api.confirm).not.toHaveBeenCalled();
  });

  it('경고가 있는 행은 정상 대신 경고 내용을 보여 준다', async () => {
    const warned: ImportPreview = {
      ...OK,
      rows: [{ ...OK.rows[0], warnings: ['연차 잔여일수가 부족해요(1일 모자라요)'] }, OK.rows[1]],
    };
    const api = fakeApi({ preview: vi.fn(async () => warned) });
    await mount(api);
    await pick();
    const rows = [...host.querySelectorAll('tbody tr')];
    expect(rows[0].textContent).toContain('확인 필요');
    expect(rows[0].textContent).toContain('연차 잔여일수가 부족해요');
    expect(rows[0].textContent).not.toContain('정상');
    expect(rows[1].textContent).toContain('정상');
    expect(confirmButton().disabled).toBe(false);
  });

  it('오류가 없으면 같은 파일로 확정한다', async () => {
    const api = fakeApi();
    const { onDone } = await mount(api);
    const file = await pick();
    expect(host.querySelectorAll('tbody tr')).toHaveLength(2);
    expect(confirmButton().disabled).toBe(false);
    expect(confirmButton().textContent).toBe('2명 등록');
    await act(async () => { confirmButton().click(); });
    await flush();
    expect(api.confirm).toHaveBeenCalledWith(file);
    expect(onDone).toHaveBeenCalledWith(DONE);
    expect(api.batches).toHaveBeenCalledTimes(2);
  });

  it('서버 요약(신규 사원 N명 생성)을 미리보기에 따로 보인다 (#447)', async () => {
    await mount(fakeApi({ preview: vi.fn(async () => ({ ...OK, summary: ['신규 사원 1명 생성'] })) }));
    await pick();
    const summary = [...host.querySelectorAll('section[aria-label="미리보기"] .badge--blue')].map((b) => b.textContent);
    expect(summary).toEqual(['신규 사원 1명 생성']);
  });

  it('미리보기 표는 서버가 정한 열만 보인다', async () => {
    await mount(fakeApi());
    await pick();
    expect([...host.querySelectorAll('section[aria-label="미리보기"] thead th')].map((t) => t.textContent))
      .toEqual(['행', '사업장코드', '성명', '입사일', '결과']);
    expect(host.querySelector('section[aria-label="미리보기"] tbody tr')!.textContent).toContain('예시사원일');
  });

  it('최근 가져오기를 묶음째 되돌린다(확인을 거친다)', async () => {
    let list: ImportBatch[] = [BATCH];
    const api = fakeApi({
      batches: vi.fn(async () => list),
      undo: vi.fn(async () => { list = [{ ...BATCH, status: 'UNDONE' as const, undoneBy: 'hr1', undoneAt: '2026-12-04T10:00:00' }]; return list[0]; }),
    });
    const onUndone = vi.fn();
    const ask = vi.fn().mockReturnValueOnce(false).mockReturnValue(true);
    await act(async () => {
      root.render(<EmployeeImportDialog api={api} open onClose={() => {}} onDone={vi.fn()} onUndone={onUndone} ask={ask} />);
    });
    await flush();
    const section = () => host.querySelector('section[aria-label="최근 가져오기"]')!;
    expect(section().textContent).toContain('employees.csv');
    await act(async () => { byText(section(), 'button', '되돌리기')!.click(); });
    await flush();
    expect(api.undo).not.toHaveBeenCalled();
    await act(async () => { byText(section(), 'button', '되돌리기')!.click(); });
    await flush();
    expect(api.undo).toHaveBeenCalledWith(7);
    expect(onUndone).toHaveBeenCalled();
    expect(byText(section(), 'button', '되돌리기')).toBeUndefined();
    expect(section().textContent).toContain('되돌림');
  });

  it('되돌릴 수 없으면 서버 이유를 보인다', async () => {
    const api = fakeApi({
      batches: vi.fn(async () => [BATCH]),
      undo: vi.fn(async () => { throw new Error('2행(S01-2026-101): 가져온 뒤 이 사원의 계정·발령·근태·결재 등 다른 데이터가 생겨 되돌릴 수 없어요 (아무것도 되돌리지 않았어요)'); }),
    });
    const onUndone = vi.fn();
    await act(async () => {
      root.render(<EmployeeImportDialog api={api} open onClose={() => {}} onDone={vi.fn()} onUndone={onUndone} ask={() => true} />);
    });
    await flush();
    await act(async () => { byText(host, 'button', '되돌리기')!.click(); });
    await flush();
    expect(onUndone).not.toHaveBeenCalled();
    expect(host.querySelector('[role="alert"]')!.textContent).toContain('아무것도 되돌리지 않았어요');
  });

  it('확정 때 서버가 다시 막으면 새 오류 목록을 보인다', async () => {
    const api = fakeApi({ confirm: vi.fn(async () => { throw new ImportRejected('오류가 있는 행이 있어 등록하지 않았어요', BAD); }) });
    const { onDone } = await mount(api);
    await pick();
    await act(async () => { confirmButton().click(); });
    await flush();
    expect(onDone).not.toHaveBeenCalled();
    expect(host.querySelector('[role="alert"]')!.textContent).toBe('오류가 있는 행이 있어 등록하지 않았어요');
    expect(host.textContent).toContain('사업장이 없어요: S99');
    expect(confirmButton().disabled).toBe(true);
  });

  it('검사 중에는 다른 파일을 고를 수 없고, 닫은 뒤 늦게 온 미리보기는 버린다', async () => {
    let resolve: (p: ImportPreview) => void = () => {};
    const api = fakeApi({ preview: vi.fn(() => new Promise<ImportPreview>((r) => { resolve = r; })) });
    await mount(api);
    await pick();
    expect(host.querySelector<HTMLInputElement>('input[type="file"]')!.disabled).toBe(true);
    await act(async () => { byText(host, '.form__actions button', '닫기')!.click(); });
    await act(async () => { resolve(OK); });
    await flush();
    expect(host.querySelector('section[aria-label="미리보기"]')).toBeNull();
    expect(confirmButton().disabled).toBe(true);
    expect(host.querySelector<HTMLInputElement>('input[type="file"]')!.disabled).toBe(false);
  });

  it('파일 오류(머리글 등)를 보인다', async () => {
    const api = fakeApi({ preview: vi.fn(async () => ({ totalRows: 0, errorRows: 0, confirmable: false, fileErrors: ['필수 열이 없어요: 성명'], shownColumns: COLS, rows: [] })) });
    await mount(api);
    await pick();
    expect(host.textContent).toContain('필수 열이 없어요: 성명');
    expect(confirmButton().disabled).toBe(true);
  });
});

describe('목록 내려받기·일괄 등록 버튼 권한', () => {
  let host: HTMLDivElement;
  let root: Root;
  beforeEach(() => { host = document.createElement('div'); document.body.appendChild(host); root = createRoot(host); });
  afterEach(() => { act(() => root.unmount()); host.remove(); });

  async function mount(role: ViewerRole) {
    const importApi = fakeApi();
    await act(async () => {
      root.render(<EmployeeDirectory api={createMockEmployeeApi({ employees: EMP_SEED })} codes={createMockCodeApi()}
        viewer={{ id: 'u', role }} toast={vi.fn()} today="2026-11-12" importApi={importApi} />);
    });
    await flush();
    return importApi;
  }

  it.each<[ViewerRole, boolean, boolean]>([
    ['HR', true, true], ['ADMIN', true, true], ['PAYROLL', true, false], ['EMPLOYEE', false, false],
  ])('%s: 내려받기 %s, 일괄 등록 %s', async (role, canExport, canImport) => {
    await mount(role);
    expect(Boolean(byText(host, 'button', '목록 내려받기'))).toBe(canExport);
    expect(Boolean(byText(host, 'button', '엑셀 일괄 등록'))).toBe(canImport);
  });

  it('내려받기 버튼은 서버 내려받기를 호출해 저장한다', async () => {
    const api = fakeApi();
    const save = vi.fn();
    await act(async () => { root.render(<EmployeeExportButton api={api} toast={vi.fn()} save={save} />); });
    await act(async () => { byText(host, 'button', '목록 내려받기')!.click(); });
    await flush();
    expect(api.exportList).toHaveBeenCalledWith(true);
    expect(save).toHaveBeenCalledWith(expect.objectContaining({ filename: 'employees.csv' }));
  });

  it('Content-Disposition 파일 이름', () => {
    expect(filenameOf('attachment; filename="employees.csv"', 'x.csv')).toBe('employees.csv');
    expect(filenameOf(null, 'x.csv')).toBe('x.csv');
  });
});
