import { useCallback, useEffect, useRef, useState } from 'react';
import { LuDownload, LuUpload } from 'react-icons/lu';
import { Actions, Badge, Modal, won } from './ui';
import {
  ImportRejected, saveFile, type DownloadedFile, type EmployeeImportApi, type ImportApi, type ImportBatch, type ImportConfirmed, type ImportPreview,
} from '../api/employeeImport';

const errText = (e: unknown, fallback: string) => (e instanceof Error ? e.message : fallback);

/**
 * 사원 엑셀(CSV) 일괄 등록 (#20): 양식 내려받기 → 파일 선택 → 미리보기(행별 오류) → 오류가 없을 때만 확정.
 * 확정할 때 서버가 같은 파일을 다시 검사하므로, 그 사이 바뀐 것이 있으면 다시 오류 목록을 보여 준다.
 * 최근 가져오기 묶음을 보여 주고 묶음 단위로 되돌린다(#206).
 */
/** 대상별 화면 문구. 기본은 사원 일괄 등록. 발령 이력·근로계약 가져오기(#207)도 같은 창을 쓴다. */
export interface ImportWording { title: string; unit: string; fileLabel: string; undoNote: string; selectRows?: boolean }
export const EMPLOYEE_WORDING: ImportWording = {
  title: '엑셀 일괄 등록', unit: '명', fileLabel: '일괄 등록 파일',
  undoNote: '가져온 사원을 묶음째 지워요. 가져온 뒤 계정·발령·근태 등이 생긴 사원이 있으면 되돌릴 수 없어요.',
};

/** canUndo = 되돌리기 버튼(화면 삭제 권한, #248). 기본은 보임. 실제 차단은 서버가 한다. */
export function EmployeeImportDialog({ api, open, onClose, onDone, onUndone, wording = EMPLOYEE_WORDING, save = saveFile, ask = (m) => window.confirm(m), canImport = true, canUndo = true }: {
  api: ImportApi; open: boolean; onClose: () => void; onDone: (r: ImportConfirmed) => void;
  onUndone?: () => void; wording?: ImportWording; save?: (f: DownloadedFile) => void; ask?: (message: string) => boolean; canImport?: boolean; canUndo?: boolean;
}) {
  const [file, setFile] = useState<File | null>(null);
  const [preview, setPreview] = useState<ImportPreview | null>(null);
  const [selected, setSelected] = useState<number[]>([]);
  const count = wording.selectRows ? selected.length : preview?.confirmable ? preview.totalRows : 0;
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);

  // 응답이 늦게 도착해도 지금 선택된 파일의 것만 반영한다. 파일을 다시 고르거나 닫으면 번호가 바뀌어 이전 응답은 버린다.
  const seq = useRef(0);

  const reset = () => { seq.current += 1; setFile(null); setSelected([]); setPreview(null); setError(null); };
  const close = () => { reset(); onClose(); };

  const run = async (f: () => Promise<void>) => {
    setBusy(true);
    setError(null);
    try { await f(); } finally { setBusy(false); }
  };

  const template = () => run(async () => {
    try { save(await api.template()); } catch (e) { setError(errText(e, '양식을 내려받지 못했어요')); }
  });

  const check = (f: File) => run(async () => {
    const my = ++seq.current;
    setSelected([]);
    setFile(f);
    setPreview(null);
    try {
      const p = await api.preview(f);
      if (my === seq.current) setPreview(p);
    } catch (e) {
      if (my === seq.current) setError(errText(e, '파일을 검사하지 못했어요'));
    }
  });

  const confirm = () => run(async () => {
    if (!file || !preview || !count) return;
    const my = seq.current;
    try {
      const r = wording.selectRows ? await api.confirm(file, selected) : await api.confirm(file);
      if (my === seq.current) reset();
      void loadBatches();
      onDone(r);
    } catch (e) {
      if (my !== seq.current) return;
      if (e instanceof ImportRejected) {
        setSelected([]);
        if (wording.selectRows) await check(file);
        else setPreview(e.preview);
      }
      setError(errText(e, '등록하지 못했어요'));
    }
  });

  // 최근 가져오기 묶음: 창을 열 때와 확정·되돌리기 뒤에 다시 읽는다.
  const [batches, setBatches] = useState<ImportBatch[] | null>(null);
  const loadBatches = useCallback(async () => {
    try { setBatches(await api.batches()); } catch { setBatches(null); setError('최근 가져오기 목록을 불러오지 못했어요'); }
  }, [api]);
  useEffect(() => { if (open) void loadBatches(); }, [open, loadBatches]);

  const undo = (b: ImportBatch) => run(async () => {
    if (!ask(`${b.batchId}번 가져오기로 등록한 ${b.rowCount}${wording.unit}을 지울까요?`)) return;
    try {
      await api.undo(b.batchId);
      onUndone?.();
    } catch (e) {
      setError(errText(e, '되돌리지 못했어요'));
    }
    await loadBatches();
  });

  const moneyColumns = ['변경 전', '변경 후', '증감', '예상 보험료 증감(근로자)'];
  const errorRows = preview?.rows.filter((r) => r.errors.length > 0) ?? [];

  return (
    <Modal open={open} onClose={close} title={wording.title}>
      {canImport && <ol className="import-steps">
        <li>
          양식을 내려받아 엑셀에서 채운 뒤 <strong>CSV</strong>로 저장해 주세요. 머리글에 *가 붙은 열은 필수예요.
          날짜는 YYYY-MM-DD, 코드는 공통코드 값을 써요.
          <Actions primary={<button type="button" className="glass pill" onClick={template} disabled={busy}><LuDownload /> 양식 내려받기</button>} />
        </li>
        <li>
          <Actions primary={<label className="glass pill">
            <LuUpload /> 파일 선택
            <input
              type="file" accept=".csv,text/csv" hidden aria-label={wording.fileLabel} disabled={busy}
              onChange={(e) => { const f = e.target.files?.[0]; e.target.value = ''; if (f) void check(f); }}
            />
          </label>}>
            {file && <span className="muted">{file.name}</span>}
          </Actions>
        </li>
      </ol>}

      {error && <p className="badge badge--red" role="alert">{error}</p>}

      {canImport && preview && (
        <section className="section-stack" aria-label="미리보기">
          {preview.fileErrors.length > 0 ? (
            <ul className="import-errors">{preview.fileErrors.map((m) => <li key={m}>{m}</li>)}</ul>
          ) : (
            <p>
              전체 {preview.totalRows}행 · 오류 {preview.errorRows}행{' '}
              {wording.selectRows ? <Badge tone="blue">정상 행 중 {count}건 선택</Badge>
                : preview.confirmable ? <Badge tone="green">등록 가능</Badge> : <Badge tone="red">오류를 고쳐 다시 올려 주세요</Badge>}
              {(preview.summary ?? []).map((s) => <span key={s}>{' '}<Badge tone="blue">{s}</Badge></span>)}
            </p>
          )}
          {wording.selectRows && preview.rows.length > 0 && (
            <div className="section-stack">
              <label><input type="checkbox" disabled={busy || preview.totalRows === preview.errorRows}
                checked={count > 0 && count === preview.totalRows - preview.errorRows}
                onChange={(e) => setSelected(e.target.checked ? preview.rows.filter(r => !r.errors.length).map(r => r.rowNo) : [])} />
                정상 행 전체 선택</label>
              {preview.shownColumns.includes('예상 보험료 증감(근로자)') && <p className="muted sm">
                예상 보험료는 해당 보험의 근로자 부담분이며 고지·정산액은 제외해요. 비교할 근거가 부족하면 — 로 표시해요.
              </p>}
            </div>
          )}
          {preview.rows.length > 0 && (
            <div className="table-wrap">
              <table className="code-table table--cards import-table">
                <thead><tr><th>행</th>{preview.shownColumns.map((c) => <th key={c}>{c}</th>)}<th>결과</th></tr></thead>
                <tbody>
                  {(!wording.selectRows && errorRows.length > 0 ? errorRows : preview.rows).map((r) => (
                    <tr key={r.rowNo}>
                      <td className="num table__main" data-label="행">
                        {wording.selectRows && <input type="checkbox" aria-label={`${r.rowNo}행 반영`}
                          disabled={busy || !!r.errors.length} checked={selected.includes(r.rowNo)}
                          onChange={() => setSelected(prev => prev.includes(r.rowNo)
                            ? prev.filter(n => n !== r.rowNo) : [...prev, r.rowNo])} />} {r.rowNo}
                      </td>
                      {preview.shownColumns.map((c) => {
                        const money = wording.selectRows && moneyColumns.includes(c);
                        const value = r.values[c];
                        return <td key={c} data-label={c} className={money ? 'num' : wording.selectRows ? 'nowrap' : undefined}>
                          {money ? value == null ? '—' : won(Number(value)) : value ?? ''}
                        </td>;
                      })}
                      <td>
                        {r.errors.length > 0 ? (
                          <ul className="import-errors">{r.errors.map((m) => <li key={m}>{m}</li>)}</ul>
                        ) : (r.warnings?.length ?? 0) > 0 ? (
                          <>
                            <Badge tone="amber">확인 필요</Badge>
                            <ul className="import-errors">{r.warnings!.map((m) => <li key={m}>{m}</li>)}</ul>
                          </>
                        ) : <Badge tone="green">정상</Badge>}
                      </td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
          )}
        </section>
      )}

      {!canImport && batches?.length === 0 && <p className="muted">최근 가져오기 내역이 없어요.</p>}
      {batches && batches.length > 0 && (
        <section className="import-history" aria-label="최근 가져오기">
          <h4>최근 가져오기</h4>
          <p className="muted">{wording.undoNote}</p>
          <div className="table-wrap">
            <table className="code-table table--cards import-table">
              <thead><tr><th>번호</th><th>파일</th><th>건수</th><th>가져온 때</th><th>상태</th></tr></thead>
              <tbody>
                {batches.map((b) => (
                  <tr key={b.batchId}>
                    <td className="num" data-label="번호">{b.batchId}</td>
                    <td className="table__main">{b.fileName ?? ''}</td>
                    <td className="num" data-label="건수">{b.rowCount}</td>
                    <td data-label="가져온 때">{b.createdAt.slice(0, 16).replace('T', ' ')} · {b.createdBy}</td>
                    <td className="btn-row code-table__actions">
                      {b.status === 'UNDONE' ? <Badge>되돌림</Badge> : canUndo && (
                        <button type="button" className="glass pill" disabled={busy} onClick={() => undo(b)}>되돌리기</button>
                      )}
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        </section>
      )}

      <div className="form__actions">
        <button type="button" className="btn btn--ghost" onClick={close}>닫기</button>
        {canImport && <button type="button" className="btn btn--primary" onClick={confirm} disabled={busy || !count}>
          {count ? `${count}${wording.unit} 등록` : '등록'}
        </button>}
      </div>
    </Modal>
  );
}

/** 사원 목록 내려받기. 서버가 권한에 맞는 범위·항목만 넣고 사원마다 다운로드 로그를 남긴다. */
export function EmployeeExportButton({ api, toast, save = saveFile }: {
  api: EmployeeImportApi; toast: (text: string) => void; save?: (f: DownloadedFile) => void;
}) {
  const [busy, setBusy] = useState(false);
  const run = async () => {
    setBusy(true);
    try { save(await api.exportList(true)); } catch (e) { toast(errText(e, '목록을 내려받지 못했어요')); } finally { setBusy(false); }
  };
  return <button className="glass pill" onClick={() => void run()} disabled={busy}><LuDownload /> 목록 내려받기</button>;
}
