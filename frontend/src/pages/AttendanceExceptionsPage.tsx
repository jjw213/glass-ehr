import { useEffect, useState, type FormEvent } from 'react';
import { LuRefreshCw } from 'react-icons/lu';
import { Badge, Card, CardHead, DateField, PageHead } from '../components/ui';
import { REASON_MAX, STATUS_LABEL, STATUS_TONE } from '../api/overtime';
import {
  EXCEPTION_KIND_LABEL, exceptionApi, MINUTES_MAX, validateException,
  type ExceptionApi, type ExceptionInput, type ExceptionKind, type ExceptionView,
} from '../api/attendanceExceptions';

/**
 * 근태 예외 신청(결근·지각·조퇴, #285, 모든 사원). 일정 기준(간주) 실적인 직원은 출퇴근 기록 없이 근무일정대로 출근한 것으로
 * 보므로, 결근·지각·조퇴는 여기서 신청하고 결재 승인되면 일별 실적에 반영된다. 결재는 '결재함' 화면에서 한다.
 */
export function AttendanceExceptionsPage() {
  return <AttendanceExceptionsWorkspace api={exceptionApi} />;
}

const errorOf = (e: unknown, fallback: string) => (e instanceof Error ? e.message : fallback);
const EMPTY: ExceptionInput = { workDate: '', kind: 'LATE', minutes: null, reason: '' };

export function AttendanceExceptionsWorkspace({ api }: { api: ExceptionApi }) {
  const [rows, setRows] = useState<ExceptionView[] | null>(null);
  const [listError, setListError] = useState<string | null>(null);
  const [reload, setReload] = useState(0);

  useEffect(() => {
    let alive = true;
    api.mine().then((l) => { if (alive) { setRows(l); setListError(null); } }, (e: unknown) => {
      if (alive) { setRows([]); setListError(errorOf(e, '신청 목록을 불러오지 못했어요')); }
    });
    return () => { alive = false; };
  }, [api, reload]);

  return (
    <>
      <PageHead title="근태 예외 신청" sub="일정 기준으로 출근이 처리되는 날의 결근·지각·조퇴를 신청해요. 승인되면 근무 실적에 반영돼요" />
      <RequestForm api={api} onDone={() => setReload((n) => n + 1)} />
      <Card i={2} className="emp-list">
        <CardHead title="내 신청" sub="근무일 최근 순이에요" right={
          <button className="glass pill" onClick={() => setReload((n) => n + 1)} aria-label="새로 고침"><LuRefreshCw /></button>
        } />
        {listError && <p className="badge badge--red" role="alert">{listError}</p>}
        {rows === null ? (
          <p className="muted code-empty">불러오는 중…</p>
        ) : rows.length === 0 ? (
          <p className="muted code-empty">신청한 내역이 없어요</p>
        ) : (
          <div className="table-wrap">
          <table className="emp-table ot-table table--cards" aria-label="내 근태 예외 신청">
            <thead><tr><th>구분</th><th>근무일</th><th>분</th><th>사유</th><th>상태</th></tr></thead>
            <tbody>
              {rows.map((r) => (
                <tr key={r.requestId}>
                  <td className="table__main">{EXCEPTION_KIND_LABEL[r.kind]}</td>
                  <td data-label="근무일">{r.workDate}</td>
                  <td className="num" data-label="분">{r.minutes === null ? '-' : `${r.minutes}분`}</td>
                  <td data-label="사유">{r.reason}</td>
                  <td data-label="상태"><Badge tone={STATUS_TONE[r.status]}>{STATUS_LABEL[r.status]}</Badge></td>
                </tr>
              ))}
            </tbody>
          </table>
          </div>
        )}
      </Card>
    </>
  );
}

function RequestForm({ api, onDone }: { api: ExceptionApi; onDone: () => void }) {
  const [input, setInput] = useState<ExceptionInput>(EMPTY);
  const [error, setError] = useState<string | null>(null);
  const [notice, setNotice] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const set = <K extends keyof ExceptionInput>(k: K, v: ExceptionInput[K]) => setInput((p) => ({ ...p, [k]: v }));

  const submit = async (e: FormEvent) => {
    e.preventDefault();
    setNotice(null);
    const err = validateException(input);
    if (err) { setError(err); return; }
    setBusy(true);
    setError(null);
    try {
      await api.create(input);
      setInput(EMPTY);
      setNotice('신청했어요. 결재가 끝나면 상태가 바뀌어요');
      onDone();
    } catch (ex) {
      setError(errorOf(ex, '신청하지 못했어요'));
    } finally {
      setBusy(false);
    }
  };

  return (
    <Card i={1}>
      <CardHead title="새 신청" sub="출퇴근 기록으로 실적을 만드는 날은 근태 정정으로 처리해요" />
      <form className="ot-form" onSubmit={submit} aria-label="근태 예외 신청">
        <label className="field">
          <span className="field__label">구분</span>
          <select className="input" value={input.kind} onChange={(e) => set('kind', e.target.value as ExceptionKind)}>
            {(Object.keys(EXCEPTION_KIND_LABEL) as ExceptionKind[]).map((k) => <option key={k} value={k}>{EXCEPTION_KIND_LABEL[k]}</option>)}
          </select>
        </label>
        <label className="field">
          <span className="field__label">근무일</span>
          <DateField value={input.workDate} onChange={(v) => set('workDate', v)} />
        </label>
        {input.kind !== 'ABSENT' && (
          <label className="field">
            <span className="field__label">{input.kind === 'LATE' ? '늦은 시간(분)' : '일찍 나간 시간(분)'}</span>
            <input className="input" type="number" min={1} max={MINUTES_MAX} step={1} value={input.minutes ?? ''}
              onChange={(e) => set('minutes', e.target.value === '' ? null : Number(e.target.value))} />
          </label>
        )}
        <label className="field ot-form__wide">
          <span className="field__label">사유</span>
          <textarea className="input" rows={2} maxLength={REASON_MAX} value={input.reason} onChange={(e) => set('reason', e.target.value)} />
        </label>
        <div className="ot-form__foot ot-form__wide">
          <span />
          <button className="glass pill" type="submit" disabled={busy}>{busy ? '신청 중…' : '신청'}</button>
        </div>
      </form>
      {error && <p className="badge badge--red" role="alert">{error}</p>}
      {notice && <p className="badge badge--green" role="status">{notice}</p>}
    </Card>
  );
}
