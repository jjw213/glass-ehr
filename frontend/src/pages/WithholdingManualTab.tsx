import { useEffect, useState, type FormEvent } from 'react';
import { LuPlus, LuRefreshCw } from 'react-icons/lu';
import { Actions, Badge, DateField, Modal, MoneyInput, MonthField, won } from '../components/ui';
import { EmployeePicker } from '../components/EmployeePicker';
import { employeeSearchApi } from '../api/employeeSearch';
import type { Site } from '../api/payPaymentData';
import {
  KIND_LABEL, MANUAL_STATUS_LABEL, toManualForm, validateManual,
  type ManualDetail, type ManualEntry, type ManualForm, type ManualKind, type ManualStatus, type WithholdingManualApi,
} from '../api/withholdingManual';

/**
 * 원천세 신고 > 수기 원장 탭 (#561). 급여 밖 일용·사업·기타소득 지급 건을 작성 → 승인 → 정정·취소한다.
 * 세액은 서버가 legal_rate 로 계산해 돌려준다. 승인본만 지급 자료·신고서 집계에 들어간다. 소득자는 지금은 사원만 고른다.
 */
const errText = (e: unknown, fallback: string) => (e instanceof Error ? e.message : fallback);
const TONE: Record<ManualStatus, 'blue' | 'green' | 'amber' | 'red'> = { DRAFT: 'blue', APPROVED: 'green', SUPERSEDED: 'amber', CANCELED: 'red' };
const ym = (m: string) => `${m.slice(0, 4)}-${m.slice(4, 6)}`;

const blank = (today: string, siteCode: string): ManualForm => ({
  siteCode, empId: null, incomeKind: 'BUSINESS', incomeDetail: '', payMonth: today.slice(0, 7), payDate: today, withholdDate: today,
  gross: '', nontax: '', workDays: '1', actualExpense: '', expenseDeemed: false, evidenceRef: '', reason: '',
});

type Editing = { mode: 'create' } | { mode: 'update'; id: number; lockNo: number } | { mode: 'correct'; id: number };

export function ManualLedgerTab({ api, sites, toast, canWrite, canDelete, today }: {
  api: WithholdingManualApi; sites: () => Promise<Site[]>; toast: (text: string) => void; canWrite: boolean; canDelete: boolean; today: string;
}) {
  const [from, setFrom] = useState(today.slice(0, 7));
  const [to, setTo] = useState(today.slice(0, 7));
  const [rows, setRows] = useState<ManualEntry[] | null>(null);
  const [siteList, setSiteList] = useState<Site[]>([]);
  const [error, setError] = useState<string | null>(null);
  const [reload, setReload] = useState(0);
  const [open, setOpen] = useState<ManualDetail | null>(null);
  const [editing, setEditing] = useState<{ e: Editing; f: ManualForm } | null>(null);
  const [canceling, setCanceling] = useState<{ entry: ManualEntry; reason: string } | null>(null);
  const [formError, setFormError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  useEffect(() => {
    let alive = true;
    setError(null);
    setRows(null);
    Promise.all([api.list(from, to), sites()]).then(([r, s]) => { if (alive) { setRows(r); setSiteList(s); } },
      (e) => { if (alive) setError(errText(e, '수기 원장을 불러오지 못했어요')); });
    return () => { alive = false; };
  }, [api, sites, from, to, reload]);
  const siteName = (code: string) => siteList.find((s) => s.siteCode === code)?.siteName ?? code;
  const set = (p: Partial<ManualForm>) => setEditing((x) => (x ? { ...x, f: { ...x.f, ...p } } : x));
  const run = async (fn: () => Promise<ManualDetail>, done: string) => {
    setBusy(true);
    try {
      const d = await fn();
      toast(done);
      setOpen(d);
      setReload((n) => n + 1);
      return true;
    } catch (e) {
      toast(errText(e, '처리하지 못했어요'));
      return false;
    } finally {
      setBusy(false);
    }
  };
  const openDetail = async (id: number) => {
    try { setOpen(await api.detail(id)); } catch (e) { toast(errText(e, '지급 건을 불러오지 못했어요')); }
  };
  const submit = async (ev: FormEvent) => {
    ev.preventDefault();
    if (!editing) return;
    const err = validateManual(editing.f, editing.e.mode === 'correct');
    if (err) { setFormError(err); return; }
    setBusy(true);
    try {
      const x = editing.e;
      const d = x.mode === 'create' ? await api.create(editing.f)
        : x.mode === 'update' ? await api.update(x.id, x.lockNo, editing.f) : await api.correct(x.id, editing.f);
      toast(x.mode === 'correct' ? '정정본을 만들었어요. 승인하면 반영돼요' : '지급 건을 저장했어요. 승인해야 신고에 들어가요');
      setEditing(null);
      setOpen(d);
      setReload((n) => n + 1);
    } catch (e) {
      setFormError(errText(e, '저장하지 못했어요'));
    } finally {
      setBusy(false);
    }
  };
  const confirmCancel = async () => {
    if (!canceling) return;
    if (!canceling.reason.trim()) { setFormError('취소 사유를 입력해 주세요.'); return; }
    if (await run(() => api.cancel(canceling.entry.entryId, canceling.entry.lockNo, canceling.reason.trim()), '지급 건을 취소했어요')) setCanceling(null);
  };
  const entry = open?.entry;
  const f = editing?.f;
  return (
    <div className="section-stack">
      <p className="muted sm" role="note">
        급여대장 밖에서 지급한 일용근로·사업·기타소득을 증빙과 함께 적어요. 소득세·지방소득세는 지급일의 법정 기준값으로 계산하고, 승인한 건만
        지급 자료와 원천세 신고서 집계에 들어가요. 같은 증빙으로 다른 건을 등록할 수 없어요. 승인한 건은 정정본을 만들어 다시 승인하거나 사유를 적어 취소해요.
      </p>
      <div className="form__row">
        <label className="field"><span className="field__label">시작 월(지급일)</span>
          <MonthField value={from} onChange={(v) => v && setFrom(v)} aria-label="시작 월" /></label>
        <label className="field"><span className="field__label">끝 월(지급일)</span>
          <MonthField value={to} min={from} onChange={(v) => v && setTo(v)} aria-label="끝 월" /></label>
      </div>
      <Actions primary={canWrite && (
        <button type="button" className="btn btn--primary" disabled={siteList.length === 0}
          onClick={() => { setFormError(null); setEditing({ e: { mode: 'create' }, f: blank(today, siteList[0]?.siteCode ?? '') }); }}><LuPlus /> 지급 건 등록</button>
      )}>
        <button type="button" className="glass pill" onClick={() => setReload((n) => n + 1)} aria-label="새로고침"><LuRefreshCw /></button>
      </Actions>
      {error && <p className="badge badge--red" role="alert">{error}</p>}
      {!rows && !error && <p className="muted">불러오는 중…</p>}
      {rows && (rows.length === 0 ? <p className="muted code-empty">기간 안에 등록한 수기 지급 건이 없어요</p> : (
        <div className="table-wrap">
          <table className="code-table table--scroll" aria-label="수기 지급 건">
            <thead><tr><th>건 번호</th><th>상태</th><th>사번</th><th>이름</th><th>소득 구분</th><th>사업장</th><th>귀속월</th><th>지급일</th>
              <th>지급액</th><th>비과세</th><th>소득세</th><th>지방소득세</th><th>증빙</th><th /></tr></thead>
            <tbody>
              {rows.map((r) => (
                <tr key={r.entryId}>
                  <td>{r.entryNo}-{r.revNo}</td>
                  <td><Badge tone={TONE[r.status]}>{MANUAL_STATUS_LABEL[r.status]}</Badge></td>
                  <td>{r.empNo}</td><td className="table__main">{r.empName}</td>
                  <td>{KIND_LABEL[r.incomeKind]}{r.incomeDetail && <span className="muted sm"> {r.incomeDetail}</span>}</td>
                  <td>{siteName(r.siteCode)}</td><td>{ym(r.payMonth)}</td><td>{r.payDate}</td>
                  <td className="num">{won(r.gross)}</td><td className="num">{won(r.nontax)}</td>
                  <td className="num">{won(r.incomeTax)}</td><td className="num">{won(r.localTax)}</td>
                  <td>{r.evidenceRef}</td>
                  <td className="btn-row code-table__actions">
                    <button type="button" className="glass pill" onClick={() => void openDetail(r.entryId)}>열기</button>
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      ))}
      <Modal open={entry != null} onClose={() => setOpen(null)} title={entry ? `수기 지급 건 ${entry.entryNo}-${entry.revNo}` : ''}>
        {entry && open && (
          <div className="form">
            <ul className="notice-list" aria-label="지급 건 요약">
              <li><Badge tone={TONE[entry.status]}>{MANUAL_STATUS_LABEL[entry.status]}</Badge> {entry.empName} ({entry.empNo}) · {KIND_LABEL[entry.incomeKind]} · {siteName(entry.siteCode)}</li>
              <li>지급 {won(entry.gross)} · 비과세 {won(entry.nontax)}
                {entry.incomeKind === 'OTHER' && ` · 필요경비 ${won(entry.necessaryExpense)}${entry.expenseDeemed ? '(의제 적용)' : ''}`}
                {entry.incomeKind === 'DAILY' && ` · 근로 ${entry.workDays ?? 0}일`}</li>
              <li>소득세 {won(entry.incomeTax)} · 지방소득세 {won(entry.localTax)} · 지급일 {entry.payDate} · 징수일 {entry.withholdDate}</li>
              {entry.reason && <li>정정 사유: {entry.reason}</li>}
              {entry.cancelReason && <li><Badge tone="red">취소</Badge> {entry.cancelReason}</li>}
            </ul>
            <div className="table-wrap">
              <table className="code-table table--scroll" aria-label="개정 이력">
                <thead><tr><th>개정</th><th>상태</th><th>지급액</th><th>소득세</th><th>작성</th><th>승인</th><th>취소</th></tr></thead>
                <tbody>
                  {open.history.map((h) => (
                    <tr key={h.entryId}>
                      <td>{h.revNo}</td><td><Badge tone={TONE[h.status]}>{MANUAL_STATUS_LABEL[h.status]}</Badge></td>
                      <td className="num">{won(h.gross)}</td><td className="num">{won(h.incomeTax)}</td>
                      <td>{h.createdBy}</td><td>{h.approvedBy ?? '—'}</td><td>{h.canceledBy ?? '—'}</td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
            {canWrite && (
              <Actions primary={entry.status === 'DRAFT' && (
                <button type="button" className="btn btn--primary" disabled={busy}
                  onClick={() => void run(() => api.approve(entry.entryId, entry.lockNo), '승인했어요. 원천세 집계에 들어가요')}>승인</button>
              )}>
                {canDelete && (entry.status === 'DRAFT' || entry.status === 'APPROVED') && (
                  <button type="button" className="glass pill" disabled={busy} onClick={() => { setFormError(null); setCanceling({ entry, reason: '' }); }}>취소</button>
                )}
                {entry.status === 'DRAFT' && (
                  <button type="button" className="glass pill" disabled={busy}
                    onClick={() => { setFormError(null); setEditing({ e: { mode: 'update', id: entry.entryId, lockNo: entry.lockNo }, f: toManualForm(entry) }); }}>수정</button>
                )}
                {entry.status === 'APPROVED' && (
                  <button type="button" className="glass pill" disabled={busy}
                    onClick={() => { setFormError(null); setEditing({ e: { mode: 'correct', id: entry.entryId }, f: toManualForm(entry) }); }}>정정</button>
                )}
              </Actions>
            )}
          </div>
        )}
      </Modal>
      <Modal open={editing !== null} onClose={() => setEditing(null)}
        title={editing?.e.mode === 'correct' ? '지급 건 정정' : editing?.e.mode === 'update' ? '지급 건 수정' : '수기 지급 건 등록'}>
        {editing && f && (
          <form className="form" onSubmit={(e) => void submit(e)} noValidate aria-label="수기 지급 건">
            <div className="form__row">
              <label className="field"><span className="field__label">소득 구분</span>
                <select className="input" value={f.incomeKind} onChange={(e) => set({ incomeKind: e.target.value as ManualKind })} aria-label="소득 구분">
                  {(Object.keys(KIND_LABEL) as ManualKind[]).map((k) => <option key={k} value={k}>{KIND_LABEL[k]}</option>)}
                </select></label>
              <label className="field"><span className="field__label">세부 구분 (선택)</span>
                <input className="input" maxLength={100} value={f.incomeDetail} onChange={(e) => set({ incomeDetail: e.target.value })} /></label>
            </div>
            <label className="field"><span className="field__label">사업장</span>
              <select className="input" value={f.siteCode} onChange={(e) => set({ siteCode: e.target.value })} aria-label="사업장">
                {siteList.map((s) => <option key={s.siteCode} value={s.siteCode}>{s.siteName} ({s.siteCode})</option>)}
              </select></label>
            <EmployeePicker multiple={false} label="소득자(사원)" includeRetired api={employeeSearchApi}
              value={f.empId ? [f.empId] : []} onChange={(ids) => set({ empId: ids[0] ?? null })} />
            <div className="form__row">
              <label className="field"><span className="field__label">귀속월</span>
                <MonthField value={f.payMonth} onChange={(v) => set({ payMonth: v ?? '' })} aria-label="귀속월" /></label>
              <label className="field"><span className="field__label">지급일</span>
                <DateField required value={f.payDate} onChange={(v) => set({ payDate: v })} /></label>
              <label className="field"><span className="field__label">징수일</span>
                <DateField required value={f.withholdDate} onChange={(v) => set({ withholdDate: v })} /></label>
            </div>
            <div className="form__row">
              <label className="field"><span className="field__label">지급액(원)</span>
                <MoneyInput value={f.gross} onChange={(v) => set({ gross: v })} aria-label="지급액" /></label>
              <label className="field"><span className="field__label">비과세액(원)</span>
                <MoneyInput value={f.nontax} onChange={(v) => set({ nontax: v })} aria-label="비과세액" /></label>
              {f.incomeKind === 'DAILY' && <label className="field"><span className="field__label">근로일수</span>
                <input className="input num" inputMode="numeric" maxLength={2} value={f.workDays}
                  onChange={(e) => set({ workDays: e.target.value.replace(/\D/g, '') })} aria-label="근로일수" /></label>}
            </div>
            {f.incomeKind === 'OTHER' && (
              <>
                <label className="field"><span className="field__label">실제 필요경비(원)</span>
                  <MoneyInput value={f.actualExpense} onChange={(v) => set({ actualExpense: v })} aria-label="실제 필요경비" /></label>
                <div className="check-row" role="group" aria-label="필요경비 의제">
                  <label className="check"><input type="checkbox" checked={f.expenseDeemed} onChange={(e) => set({ expenseDeemed: e.target.checked })} /> 필요경비 의제 대상(소득세법 시행령 제87조)</label>
                </div>
              </>
            )}
            <label className="field"><span className="field__label">증빙 참조 (전표·계약·영수증 번호)</span>
              <input className="input" maxLength={100} value={f.evidenceRef} onChange={(e) => set({ evidenceRef: e.target.value })} /></label>
            {editing.e.mode === 'correct' && <label className="field"><span className="field__label">정정 사유</span>
              <input className="input" maxLength={500} value={f.reason} onChange={(e) => set({ reason: e.target.value })} /></label>}
            <p className="muted sm">세액은 저장할 때 지급일 기준 법정 기준값으로 계산돼요.</p>
            {formError && <p className="badge badge--red" role="alert">{formError}</p>}
            <div className="form__actions">
              <button type="submit" className="btn btn--primary" disabled={busy}>저장</button>
            </div>
          </form>
        )}
      </Modal>
      <Modal open={canceling !== null} onClose={() => setCanceling(null)} title="지급 건 취소">
        {canceling && (
          <div className="form">
            <p className="sm">{canceling.entry.empName}의 {KIND_LABEL[canceling.entry.incomeKind]} 지급 건({won(canceling.entry.gross)})을 취소할까요? 승인본을 취소하면 원천세 집계에서 빠져요.</p>
            <label className="field"><span className="field__label">취소 사유</span>
              <input className="input" maxLength={500} value={canceling.reason} onChange={(e) => setCanceling({ ...canceling, reason: e.target.value })} /></label>
            {formError && <p className="badge badge--red" role="alert">{formError}</p>}
            <div className="form__actions">
              <button type="button" className="btn btn--primary" disabled={busy} onClick={() => void confirmCancel()}>취소하기</button>
            </div>
          </div>
        )}
      </Modal>
    </div>
  );
}
