import { useCallback, useEffect, useState, type FormEvent } from 'react';
import { LuClipboardPaste, LuPlus, LuTrash2 } from 'react-icons/lu';
import {
  parseOpeningPaste,
  type AnnualCutover, type AnnualLeaveLedgerApi, type AnnualOpening, type AnnualOpeningResult,
} from '../api/annualLeaveLedger';
import { daysText } from '../api/leaveGrants';
import type { EmployeeSearchApi } from '../api/employeeSearch';
import { EmpNoInput } from '../components/EmpNoInput';
import { Badge, Card, CardHead, DateField, Modal } from '../components/ui';
import { Actions } from '../components/ui/Actions';

const errText = (e: unknown, fallback: string) => (e instanceof Error ? e.message : fallback);
const SOURCE_TEXT: Record<AnnualCutover['source'], string> = {
  SETTING: '회사가 정한 날', MODULE: '근태 사용 시작일', NONE: '정하지 않음',
};
export const CUTOVER_GUIDE = 'Glass HR을 쓰기 전 기간은 근태 기록이 없어 연차를 계산할 수 없어요. 시작일 전 몫은 도입 시점 잔여 연차로 넣고, '
  + '시작일이 걸친 해는 시작일 전 평일을 출근한 날로 봐요.';

/**
 * 휴가 부여 관리 > [연차] 탭 맨 위: 연차 자동 계산 시작일(도입일)과 도입 시점 잔여 연차.
 * 서버: AnnualLeaveLedgerController /cutover·/openings (LEAVE_GRANT_MANAGE). 시작일 규칙은 백엔드 AnnualLeaveCutover.
 * 시작일은 회사가 정하거나 근태 모듈 사용 시작일을 쓴다. 잔여 연차는 한 사람씩 넣거나 엑셀에서 붙여 넣는다.
 * 잔여 연차가 있으면 시작일을 바꿀 수 없고(서버 409), 사용·소멸이 붙기 전 행만 지울 수 있다.
 */
export function AnnualLeaveCutoverCard({ api, toast, canWrite = true, onChanged, empSearch }: {
  api: AnnualLeaveLedgerApi; toast: (text: string) => void; canWrite?: boolean; onChanged?: () => void;
  /** 사번 자동 완성 검색(테스트용으로 바꿔 끼운다). */
  empSearch?: EmployeeSearchApi;
}) {
  const [cut, setCut] = useState<AnnualCutover | null>(null);
  const [date, setDate] = useState('');
  const [list, setList] = useState<AnnualOpening[] | null>(null);
  const [reload, setReload] = useState(0);
  const [busy, setBusy] = useState(false);
  const [form, setForm] = useState({ empNo: '', days: '', lastUsableDate: '', note: '' });
  const [formError, setFormError] = useState<string | null>(null);
  const [pasteOpen, setPasteOpen] = useState(false);
  const [paste, setPaste] = useState('');
  const [pasteResult, setPasteResult] = useState<AnnualOpeningResult[] | null>(null);
  const [pasteErrors, setPasteErrors] = useState<string[]>([]);
  const [deleting, setDeleting] = useState<AnnualOpening | null>(null);

  const fail = useCallback((e: unknown) => toast(errText(e, '알 수 없는 오류가 발생했어요')), [toast]);
  useEffect(() => {
    let alive = true;
    Promise.all([api.cutover(), api.openings()]).then(([c, o]) => {
      if (!alive) return;
      setCut(c);
      setDate(c.settingDate ?? c.cutoverDate ?? '');
      setList(o);
    }, fail);
    return () => { alive = false; };
  }, [api, reload, fail]);

  const changed = () => { setReload((n) => n + 1); onChanged?.(); };
  const saveCut = async (next: string | null) => {
    setBusy(true);
    try {
      const c = await api.saveCutover(next);
      toast(c.cutoverDate ? `연차 자동 계산 시작일을 ${c.cutoverDate}로 정했어요. 다음 반영부터 적용돼요` : '연차 자동 계산 시작일을 지웠어요');
      changed();
    } catch (e) { fail(e); } finally { setBusy(false); }
  };
  const addOne = async (e: FormEvent) => {
    e.preventDefault();
    if (!form.empNo.trim() || !form.days.trim()) { setFormError('사번과 잔여 일수를 넣어 주세요'); return; }
    setBusy(true);
    setFormError(null);
    try {
      const o = await api.addOpening({ empNo: form.empNo.trim(), days: form.days.trim(), lastUsableDate: form.lastUsableDate || null, note: form.note || null });
      toast(`${o.empName} 도입 시점 잔여 연차 ${daysText(o.days)}일을 넣었어요`);
      setForm({ empNo: '', days: '', lastUsableDate: '', note: '' });
      changed();
    } catch (err) { setFormError(errText(err, '넣지 못했어요')); } finally { setBusy(false); }
  };
  const addPasted = async () => {
    const { rows, errors } = parseOpeningPaste(paste);
    setPasteErrors(errors);
    if (rows.length === 0) { if (errors.length === 0) setPasteErrors(['붙여 넣은 줄이 없어요']); return; }
    setBusy(true);
    try {
      const r = await api.addOpenings(rows);
      setPasteResult(r);
      const ok = r.filter((x) => x.ok).length;
      toast(`잔여 연차 ${ok}명을 넣었어요${ok < r.length ? ` · 실패 ${r.length - ok}명` : ''}`);
      if (ok > 0) changed();
    } catch (e) { fail(e); } finally { setBusy(false); }
  };
  const remove = async () => {
    if (!deleting) return;
    setBusy(true);
    try {
      await api.deleteOpening(deleting.empId);
      toast(`${deleting.empName} 잔여 연차를 지웠어요`);
      setDeleting(null);
      changed();
    } catch (e) { fail(e); } finally { setBusy(false); }
  };
  const closePaste = () => { setPasteOpen(false); setPaste(''); setPasteResult(null); setPasteErrors([]); };
  const locked = (list?.length ?? 0) > 0;

  return (
    <Card i={1}>
      <CardHead title="도입 전 연차" sub={CUTOVER_GUIDE} />
      {cut === null ? <p className="muted">불러오는 중…</p> : (
        <div className="form-stack">
          <p aria-label="연차 자동 계산 시작일">
            <b>연차 자동 계산 시작일</b> {cut.cutoverDate ?? '없음'}{' '}
            <Badge tone={cut.source === 'NONE' ? 'amber' : 'neutral'}>{SOURCE_TEXT[cut.source]}</Badge>
          </p>
          {cut.source === 'NONE' && <p className="badge badge--amber" role="note">시작일이 없으면 입사일부터 계산해서, Glass HR 도입 전에 입사한 직원은 연차가 만들어지지 않아요</p>}
          {canWrite && (
            <div className="form form--filters" role="group" aria-label="시작일 정하기">
              <label className="field">
                <span className="field__label">시작일{cut.moduleStartDate ? ` (근태 사용 시작 ${cut.moduleStartDate})` : ''}</span>
                <DateField value={date} onChange={setDate} aria-label="연차 자동 계산 시작일" disabled={locked} required />
              </label>
              <Actions label="시작일 동작" primary={(
                <button type="button" className="btn btn--primary" disabled={busy || locked || !date || date === cut.settingDate}
                  onClick={() => { void saveCut(date); }}>시작일 저장</button>
              )}>
                {cut.source === 'SETTING' && cut.moduleStartDate && (
                  <button type="button" className="btn btn--ghost" disabled={busy || locked} onClick={() => { void saveCut(null); }}>근태 시작일로 되돌리기</button>
                )}
              </Actions>
            </div>
          )}
          {locked && <p className="muted sm">도입 시점 잔여 연차가 있어서 시작일을 바꿀 수 없어요. 바꾸려면 잔여 연차를 먼저 지워 주세요.</p>}

          <h4>도입 시점 잔여 연차{list ? ` (${list.length}명)` : ''}</h4>
          <p className="muted sm">이전 시스템·장부에 있던 시작일 전날 기준 남은 연차를 그대로 옮겨요. 사용 기한을 비우면 시작일부터 1년이에요.</p>
          {canWrite && cut.cutoverDate && (
            <form className="form form--filters" onSubmit={(e) => { void addOne(e); }} noValidate aria-label="잔여 연차 넣기">
              <label className="field"><span className="field__label">사번</span>
                <EmpNoInput value={form.empNo} api={empSearch} onChange={(v) => setForm((f) => ({ ...f, empNo: v }))} /></label>
              <label className="field"><span className="field__label">잔여 일수</span>
                <input className="input" inputMode="decimal" placeholder="예: 7.5" value={form.days} onChange={(e) => setForm({ ...form, days: e.target.value })} /></label>
              <label className="field"><span className="field__label">사용 기한 (선택)</span>
                <DateField value={form.lastUsableDate} min={cut.cutoverDate} onChange={(v) => setForm({ ...form, lastUsableDate: v })} aria-label="사용 기한" /></label>
              <label className="field"><span className="field__label">메모 (선택)</span>
                <input className="input" maxLength={500} value={form.note} onChange={(e) => setForm({ ...form, note: e.target.value })} /></label>
              <Actions label="잔여 연차 넣기 동작" primary={<button type="submit" className="btn btn--primary" disabled={busy}><LuPlus /> 넣기</button>}>
                <button type="button" className="btn btn--ghost" onClick={() => setPasteOpen(true)}><LuClipboardPaste /> 엑셀에서 붙여 넣기</button>
              </Actions>
            </form>
          )}
          {formError && <p className="badge badge--red" role="alert">{formError}</p>}
          {list === null ? <p className="muted">불러오는 중…</p> : list.length === 0 ? <p className="muted">넣은 잔여 연차가 없어요</p> : (
            <div className="table-wrap">
              <table className="code-table table--cards" aria-label="도입 시점 잔여 연차">
                <thead><tr><th>사번</th><th>이름</th><th>잔여</th><th>사용 기한</th><th>메모</th>{canWrite && <th />}</tr></thead>
                <tbody>
                  {list.map((o) => (
                    <tr key={o.empId}>
                      <td data-label="사번" className="num">{o.empNo}</td>
                      <td className="table__main">{o.empName}</td>
                      <td data-label="잔여" className="num">{daysText(o.days)}</td>
                      <td data-label="사용 기한" className="num">{o.lastUsableDate}</td>
                      <td data-label="메모">{o.note ?? ''}</td>
                      {canWrite && (
                        <td className="code-table__actions btn-row">
                          {o.deletable
                            ? <button type="button" className="btn btn--ghost icon-only" aria-label={`${o.empName} 잔여 연차 지우기`} onClick={() => setDeleting(o)}><LuTrash2 /></button>
                            : <span className="muted sm">사용 기록 있음</span>}
                        </td>
                      )}
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
          )}
          <p className="muted sm">넣거나 시작일을 바꾼 내용은 다음 연차 반영(매일 새벽)부터 적용돼요. 바로 보려면 아래 목록에서 직원을 눌러 [다시 반영]을 눌러 주세요.</p>
        </div>
      )}

      <Modal open={pasteOpen} onClose={closePaste} title="잔여 연차 붙여 넣기">
        <div className="form">
          <p className="muted sm">엑셀에서 사번 · 잔여 일수 · 사용 기한(선택, YYYY-MM-DD) · 메모(선택) 순서의 칸을 복사해 붙여 넣어 주세요. 첫 줄이 머리글이면 건너뛰어요.</p>
          <label className="field"><span className="field__label">붙여 넣을 내용</span>
            <textarea className="input" rows={8} value={paste} placeholder={'S01-2018-001\t7.5\t2026-12-31\nS01-2018-002\t12'}
              onChange={(e) => { setPaste(e.target.value); setPasteResult(null); setPasteErrors([]); }} /></label>
          {pasteErrors.length > 0 && <ul className="badge badge--red" role="alert">{pasteErrors.map((m) => <li key={m}>{m}</li>)}</ul>}
          {pasteResult && (
            <ul className="notice-list sm" aria-label="붙여 넣기 결과">
              {pasteResult.map((r, i) => (
                <li key={i}><Badge tone={r.ok ? 'green' : 'red'}>{r.ok ? '넣음' : '실패'}</Badge> {r.empNo ?? r.empId}{r.message ? ` — ${r.message}` : ''}</li>
              ))}
            </ul>
          )}
          <div className="form__actions">
            <button type="button" className="btn btn--ghost" onClick={closePaste}>닫기</button>
            <button type="button" className="btn btn--primary" disabled={busy || !paste.trim()} onClick={() => { void addPasted(); }}>넣기</button>
          </div>
        </div>
      </Modal>

      <Modal open={deleting !== null} onClose={() => setDeleting(null)} title="잔여 연차 지우기">
        {deleting && (
          <div className="form">
            <p className="sm">{deleting.empName}({deleting.empNo})의 도입 시점 잔여 연차 {daysText(deleting.days)}일을 지울까요? 아직 사용·소멸이 없어서 지울 수 있어요.</p>
            <div className="form__actions">
              <button type="button" className="btn btn--ghost" onClick={() => setDeleting(null)}>닫기</button>
              <button type="button" className="btn btn--primary" disabled={busy} onClick={() => { void remove(); }}>지우기</button>
            </div>
          </div>
        )}
      </Modal>
    </Card>
  );
}
