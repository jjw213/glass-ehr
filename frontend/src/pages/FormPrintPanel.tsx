import { useEffect, useState, type FormEvent } from 'react';
import { Actions, Badge, DateField } from '../components/ui';
import { saveFile, type DownloadedFile } from '../api/employeeImport';
import { PURPOSE_LABEL, validateReceipt, type FormPrintApi, type PrintPurpose, type Forms, type ReceiptSave } from '../api/formPrint';

/**
 * 원천세 신고서·간이지급명세서 상세의 '출력' 탭 (#557, docs/withholding-design.md 3장 버전과 출력).
 * 내부 검토본(이름 가림·제출 불가)은 언제든, 공식 인쇄본은 승인된 판본 + 마감본에서만 — 필수 자료가 없으면 이유를 보이고 막는다.
 * 출력·재출력 이력(버전·용도·판본·작업자·시각·성공)과 사람이 입력하는 홈택스 접수 근거를 함께 보인다.
 */
const errText = (e: unknown, fallback: string) => (e instanceof Error ? e.message : fallback);
const seoulToday = () => new Date().toLocaleDateString('sv-SE', { timeZone: 'Asia/Seoul' });
const at = (s: string | null) => (s ? s.replace('T', ' ').slice(0, 16) : '—');

export function FormPrintPanel({ api, id, closed, canWrite, canDelete, toast, save = saveFile, today = seoulToday() }: {
  api: FormPrintApi; id: number; closed: boolean; canWrite: boolean; canDelete: boolean; toast: (text: string) => void;
  save?: (f: DownloadedFile) => void; today?: string;
}) {
  const [f, setF] = useState<Forms | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const [reload, setReload] = useState(0);
  const [rc, setRc] = useState<ReceiptSave>({ receiptNo: '', receiptDate: '', note: '' });
  const [rcError, setRcError] = useState<string | null>(null);
  useEffect(() => {
    let alive = true;
    api.forms(id).then((r) => { if (alive) { setF(r); setError(null); } }, (e) => { if (alive) setError(errText(e, '출력 정보를 불러오지 못했어요')); });
    return () => { alive = false; };
  }, [api, id, reload]);

  const print = async (purpose: PrintPurpose) => {
    setBusy(true);
    try {
      save(await api.print(id, purpose));
      toast(`${PURPOSE_LABEL[purpose]}을 내려받았어요`);
    } catch (e) {
      toast(errText(e, '출력하지 못했어요'));
    } finally {
      setBusy(false);
      setReload((n) => n + 1);
    }
  };
  const submitReceipt = async (ev: FormEvent) => {
    ev.preventDefault();
    const err = validateReceipt(rc, today);
    if (err) { setRcError(err); return; }
    setBusy(true);
    try {
      setF(await api.saveReceipt(id, rc));
      setRcError(null);
      toast('접수 근거를 저장했어요');
    } catch (e) {
      setRcError(errText(e, '접수 근거를 저장하지 못했어요'));
    } finally {
      setBusy(false);
    }
  };
  const removeReceipt = async () => {
    setBusy(true);
    try {
      setF(await api.deleteReceipt(id));
      toast('접수 근거를 지웠어요');
    } catch (e) {
      toast(errText(e, '접수 근거를 지우지 못했어요'));
    } finally {
      setBusy(false);
    }
  };

  if (error) return <p className="badge badge--red" role="alert">{error}</p>;
  if (!f) return <p className="muted">불러오는 중…</p>;
  const editionTitle = (code: string) => f.editions.find((e) => e.code === code)?.title ?? code;
  return (
    <div className="section-stack">
      <Actions primary={<button type="button" className="btn btn--primary" disabled={busy || !f.officialAllowed}
        onClick={() => void print('OFFICIAL')} title={f.officialBlockReason ?? undefined}>공식 인쇄본</button>}>
        <button type="button" className="glass pill" disabled={busy} onClick={() => void print('REVIEW')}>내부 검토본 내려받기</button>
      </Actions>
      <ul className="notice-list" aria-label="출력 판본">
        {f.editions.map((e) => (
          <li key={e.code}>
            <Badge tone={e.purpose === 'REVIEW' ? 'blue' : e.approved ? 'green' : 'red'}>{PURPOSE_LABEL[e.purpose]}</Badge> {e.title} · {e.revision}
            {e.purpose === 'OFFICIAL' && !e.approved && e.blockReason && <span className="muted sm"> — {e.blockReason}</span>}
          </li>
        ))}
        {!f.officialAllowed && f.officialBlockReason && <li><Badge tone="amber">공식본 막음</Badge> {f.officialBlockReason}</li>}
      </ul>
      <h3 className="sm">출력 이력</h3>
      {f.logs.length === 0 ? <p className="muted code-empty">출력한 적이 없어요</p> : (
        <div className="table-wrap">
          <table className="code-table table--cards" aria-label="출력 이력">
            <thead><tr><th>시각</th><th>버전</th><th>용도</th><th>판본</th><th>작업자</th><th>결과</th></tr></thead>
            <tbody>
              {f.logs.map((l) => (
                <tr key={l.logId}>
                  <td className="table__main">{at(l.printedAt)}</td>
                  <td data-label="버전">{l.versionNo}번째</td>
                  <td data-label="용도">{PURPOSE_LABEL[l.purpose]}{l.reprint && <span className="muted sm"> (재출력)</span>}</td>
                  <td data-label="판본" className="sm">{editionTitle(l.editionCode)}</td>
                  <td data-label="작업자">{l.printedBy}</td>
                  <td data-label="결과">{l.success ? <Badge tone="green">성공</Badge> : <><Badge tone="red">실패</Badge> <span className="sm">{l.failReason}</span></>}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
      <h3 className="sm">홈택스 접수 근거</h3>
      {f.receipt ? (
        <>
          <dl className="kv" aria-label="접수 근거">
            <div><dt>접수번호</dt><dd>{f.receipt.receiptNo}</dd></div>
            <div><dt>접수일</dt><dd>{f.receipt.receiptDate}</dd></div>
            {f.receipt.note && <div><dt>메모</dt><dd>{f.receipt.note}</dd></div>}
            <div><dt>입력</dt><dd>{f.receipt.updatedBy ?? f.receipt.createdBy} · {at(f.receipt.updatedAt ?? f.receipt.createdAt)}</dd></div>
          </dl>
          {canDelete && <Actions><button type="button" className="glass pill" disabled={busy} onClick={() => void removeReceipt()}>접수 근거 지우기</button></Actions>}
        </>
      ) : <p className="muted code-empty">{closed ? '아직 접수 근거가 없어요. 홈택스에 제출한 뒤 접수번호를 적어 주세요' : '마감한 뒤 접수 근거를 적을 수 있어요'}</p>}
      {closed && canWrite && (
        <form className="form" onSubmit={(e) => void submitReceipt(e)} noValidate aria-label="접수 근거 입력">
          <div className="form__row">
            <label className="field"><span className="field__label">홈택스 접수번호</span>
              <input className="input" maxLength={40} value={rc.receiptNo} onChange={(e) => setRc({ ...rc, receiptNo: e.target.value })} /></label>
            <label className="field"><span className="field__label">접수일</span>
              <DateField value={rc.receiptDate} max={today} onChange={(v) => setRc({ ...rc, receiptDate: v })} required /></label>
          </div>
          <label className="field"><span className="field__label">메모 (선택)</span>
            <input className="input" maxLength={500} value={rc.note} onChange={(e) => setRc({ ...rc, note: e.target.value })} /></label>
          {rcError && <p className="badge badge--red" role="alert">{rcError}</p>}
          <div className="form__actions">
            <button type="submit" className="btn btn--primary" disabled={busy}>{f.receipt ? '접수 근거 고치기' : '접수 근거 저장'}</button>
          </div>
        </form>
      )}
    </div>
  );
}
