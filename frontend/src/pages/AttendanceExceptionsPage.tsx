import { useEffect, useState, type FormEvent, type ReactNode } from 'react';
import { LuRefreshCw } from 'react-icons/lu';
import { Actions, Badge, Card, CardHead, DateField, PageHead, Segmented, TimeField } from '../components/ui';
import { REASON_MAX, STATUS_LABEL, STATUS_TONE } from '../api/overtime';
import {
  DEFAULT_CODES, EXCEPTION_KIND_LABEL, EXCEPTION_STATUS_LABEL, exceptionApi, fmtMin, MINUTES_MAX, validateException,
  type CodeOption, type ExceptionApi, type ExceptionInput, type ExceptionView,
} from '../api/attendanceExceptions';
import { typeRequestApi, type TypeRequestApi } from '../api/attendanceTypeRequests';
import { useData } from '../state/store';
import { TypeRequestWorkspace } from './AttendanceTypeRequestsPanel';

/**
 * 근태 예외 신청(결근·지각·조퇴·외출, #285·#286, 모든 사원). 일정 기준(간주) 실적인 직원은 출퇴근 기록 없이 근무일정대로
 * 출근한 것으로 보므로, 예외는 여기서 신청하고 결재 승인되면 일별 실적에 반영된다. 결재는 '결재함' 화면에서 한다.
 * 구분은 회사가 정한 근태코드(처리방식 결근·지각·조퇴·외출)다. 승인된 신청은 취소 결재를 올린다.
 * 근태 담당자(EMP_WRITE)는 '대리 등록' 탭에서 같은 법인 사원 대신 신청·취소한다.
 */
export function AttendanceExceptionsPage() {
  const { me } = useData();
  return <AttendanceExceptionsWorkspace api={exceptionApi} typeApi={typeRequestApi} canProxy={me.permissions.includes('EMP_WRITE')} />;
}

/** 신청 종류: 근태 예외(#285·#286) / 근태 구분(출장·외근·재택·교육 등, #374). */
const KINDS = ['근태 예외', '출장·외근 등'] as const;
type Kind = (typeof KINDS)[number];

const errorOf = (e: unknown, fallback: string) => (e instanceof Error ? e.message : fallback);
const emptyInput = (code: CodeOption | undefined, empId: number | null): ExceptionInput => ({
  empId, workDate: '', code: code?.code ?? '', kind: code?.kind ?? 'LATE', minutes: null, outingNextDay: false, outingStart: '', outingEnd: '', reason: '',
});
const TABS = ['내 신청', '대리 등록'] as const;
type Tab = (typeof TABS)[number];

export function AttendanceExceptionsWorkspace({ api, typeApi, canProxy = false }: { api: ExceptionApi; typeApi?: TypeRequestApi; canProxy?: boolean }) {
  const [codes, setCodes] = useState<CodeOption[]>([]);
  const [tab, setTab] = useState<Tab>('내 신청');
  const [kind, setKind] = useState<Kind>('근태 예외');

  useEffect(() => {
    let alive = true;
    api.codes().then((c) => { if (alive) setCodes(c); }, () => { if (alive) setCodes(DEFAULT_CODES); });
    return () => { alive = false; };
  }, [api]);

  return (
    <>
      <PageHead title="근태 예외 신청" sub={kind === '근태 예외'
        ? '일정 기준으로 출근이 처리되는 날의 결근·지각·조퇴·외출을 신청해요. 승인되면 근무 실적에 반영돼요'
        : '출장·외근·재택·교육 등을 신청해요. 승인되면 근태 구분의 근무 인정 방식대로 근무 실적에 반영돼요'} />
      {typeApi && <Segmented options={KINDS} value={kind} onChange={setKind} label="신청 종류" />}
      {canProxy && <Segmented options={TABS} value={tab} onChange={setTab} label="신청 대상" />}
      {kind === '출장·외근 등' && typeApi ? (
        tab === '내 신청' ? <TypeRequestWorkspace api={typeApi} empId={null} />
          : <ProxyWorkspace render={(empId) => <TypeRequestWorkspace key={empId} api={typeApi} empId={empId} />} />
      ) : (
        tab === '내 신청' ? <Workspace api={api} codes={codes} empId={null} />
          : <ProxyWorkspace render={(empId) => <Workspace key={empId} api={api} codes={codes} empId={empId} />} />
      )}
    </>
  );
}

function ProxyWorkspace({ render }: { render: (empId: number) => ReactNode }) {
  const [text, setText] = useState('');
  const [empId, setEmpId] = useState<number | null>(null);
  const [error, setError] = useState<string | null>(null);
  const pick = (e: FormEvent) => {
    e.preventDefault();
    const n = Number(text);
    if (!Number.isInteger(n) || n <= 0) { setError('사원 ID를 숫자로 입력해 주세요'); return; }
    setError(null);
    setEmpId(n);
  };
  return (
    <>
      <Card i={1}>
        <CardHead title="대상 사원" sub="같은 법인 사원만 대신 신청할 수 있어요. 결재는 그 사원의 결재선으로 올라가요" />
        <form className="ot-form" onSubmit={pick} aria-label="대상 사원">
          <label className="field">
            <span className="field__label">사원 ID</span>
            <input className="input" inputMode="numeric" value={text} onChange={(e) => setText(e.target.value)} />
          </label>
          <Actions className="ot-form__wide" queryPrimary primary={<button className="glass pill" type="submit">불러오기</button>} />
        </form>
        {error && <p className="badge badge--red" role="alert">{error}</p>}
      </Card>
      {empId !== null && render(empId)}
    </>
  );
}

/** 신청 폼과 신청 목록. empId 가 있으면 근태 담당자의 대리 등록. */
function Workspace({ api, codes, empId }: { api: ExceptionApi; codes: CodeOption[]; empId: number | null }) {
  const [rows, setRows] = useState<ExceptionView[] | null>(null);
  const [listError, setListError] = useState<string | null>(null);
  const [reload, setReload] = useState(0);

  useEffect(() => {
    let alive = true;
    (empId === null ? api.mine() : api.ofEmployee(empId)).then((l) => { if (alive) { setRows(l); setListError(null); } }, (e: unknown) => {
      if (alive) { setRows([]); setListError(errorOf(e, '신청 목록을 불러오지 못했어요')); }
    });
    return () => { alive = false; };
  }, [api, empId, reload]);

  const refresh = () => setReload((n) => n + 1);
  const codeName = (r: ExceptionView) => codes.find((c) => c.code === r.code)?.name ?? EXCEPTION_KIND_LABEL[r.kind];

  return (
    <>
      <RequestForm api={api} codes={codes} empId={empId} onDone={refresh} />
      <Card i={2} className="emp-list">
        <CardHead title={empId === null ? '내 신청' : `사원 ${empId} 신청`} sub="근무일 최근 순이에요. 승인된 신청은 취소 결재를 올릴 수 있어요" right={
          <Actions queryPrimary primary={<button className="glass pill" onClick={refresh} aria-label="새로 고침"><LuRefreshCw /></button>} />
        } />
        {listError && <p className="badge badge--red" role="alert">{listError}</p>}
        {rows === null ? (
          <p className="muted code-empty">불러오는 중…</p>
        ) : rows.length === 0 ? (
          <p className="muted code-empty">신청한 내역이 없어요</p>
        ) : (
          <div className="table-wrap">
          <table className="emp-table ot-table table--cards" aria-label="근태 예외 신청 목록">
            <thead><tr><th>구분</th><th>근무일</th><th>시간</th><th>사유</th><th>상태</th><th></th></tr></thead>
            <tbody>
              {rows.map((r) => (
                <tr key={r.requestId}>
                  <td className="table__main">{codeName(r)}</td>
                  <td data-label="근무일">{r.workDate}</td>
                  <td className="num" data-label="시간">{timeOf(r)}</td>
                  <td data-label="사유">{r.reason}{r.registeredBy ? ` (대리 등록: ${r.registeredBy})` : ''}</td>
                  <td data-label="상태">
                    {r.status === 'CANCELED'
                      ? <Badge tone="neutral">{EXCEPTION_STATUS_LABEL.CANCELED}</Badge>
                      : <Badge tone={STATUS_TONE[r.status]}>{STATUS_LABEL[r.status]}</Badge>}
                    {r.status === 'APPROVED' && r.cancelStatus && r.cancelStatus !== 'APPROVED' && (
                      <> <Badge tone={STATUS_TONE[r.cancelStatus]}>취소 {STATUS_LABEL[r.cancelStatus]}</Badge></>
                    )}
                  </td>
                  <td className="btn-row">
                    {r.status === 'APPROVED' && r.cancelStatus !== 'IN_PROGRESS' && <CancelButton api={api} row={r} onDone={refresh} />}
                  </td>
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

const timeOf = (r: ExceptionView) => {
  if (r.minutes !== null) return `${r.minutes}분`;
  if (r.outingStartMin !== null && r.outingEndMin !== null) return `${fmtMin(r.outingStartMin)} ~ ${fmtMin(r.outingEndMin)}`;
  return '-';
};

function CancelButton({ api, row, onDone }: { api: ExceptionApi; row: ExceptionView; onDone: () => void }) {
  const [open, setOpen] = useState(false);
  const [reason, setReason] = useState('');
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  if (!open) return <button className="glass pill" type="button" onClick={() => setOpen(true)}>취소 요청</button>;
  const submit = async (e: FormEvent) => {
    e.preventDefault();
    if (!reason.trim()) { setError('취소 사유를 입력해 주세요'); return; }
    setBusy(true);
    setError(null);
    try {
      await api.cancel(row.requestId, reason);
      setOpen(false);
      onDone();
    } catch (ex) {
      setError(errorOf(ex, '취소를 요청하지 못했어요'));
    } finally {
      setBusy(false);
    }
  };
  return (
    <form onSubmit={submit} aria-label="취소 요청">
      <label className="field">
        <span className="field__label">취소 사유</span>
        <input className="input" maxLength={REASON_MAX} value={reason} onChange={(e) => setReason(e.target.value)} />
      </label>
      <Actions primary={<button className="glass pill" type="submit" disabled={busy}>{busy ? '요청 중…' : '취소 결재 올리기'}</button>}>
        <button className="btn btn--ghost" type="button" onClick={() => setOpen(false)}>닫기</button>
      </Actions>
      {error && <p className="badge badge--red" role="alert">{error}</p>}
    </form>
  );
}

function RequestForm({ api, codes, empId, onDone }: { api: ExceptionApi; codes: CodeOption[]; empId: number | null; onDone: () => void }) {
  const [input, setInput] = useState<ExceptionInput>(() => emptyInput(codes[0], empId));
  const [error, setError] = useState<string | null>(null);
  const [notice, setNotice] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const set = <K extends keyof ExceptionInput>(k: K, v: ExceptionInput[K]) => setInput((p) => ({ ...p, [k]: v }));

  // 코드 목록이 늦게 오면 첫 코드를 고른다.
  useEffect(() => {
    if (!input.code && codes.length > 0) setInput((p) => ({ ...p, code: codes[0].code, kind: codes[0].kind }));
  }, [codes, input.code]);

  const chooseCode = (code: string) => {
    const c = codes.find((x) => x.code === code);
    if (c) setInput((p) => ({ ...p, code: c.code, kind: c.kind }));
  };

  const submit = async (e: FormEvent) => {
    e.preventDefault();
    setNotice(null);
    const err = validateException(input);
    if (err) { setError(err); return; }
    setBusy(true);
    setError(null);
    try {
      await api.create(input);
      setInput(emptyInput(codes.find((c) => c.code === input.code), empId));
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
      <CardHead title={empId === null ? '새 신청' : `사원 ${empId} 대리 등록`} sub="출퇴근 기록으로 실적을 만드는 날은 근태 정정으로 처리해요. 마감된 달은 근태 담당자에게 정정을 요청해 주세요" />
      <form className="ot-form" onSubmit={submit} aria-label="근태 예외 신청">
        <label className="field">
          <span className="field__label">구분</span>
          <select className="input" value={input.code} onChange={(e) => chooseCode(e.target.value)}>
            {codes.map((c) => <option key={c.code} value={c.code}>{c.name}</option>)}
          </select>
        </label>
        <label className="field">
          <span className="field__label">근무일</span>
          <DateField value={input.workDate} onChange={(v) => set('workDate', v)} />
        </label>
        {(input.kind === 'LATE' || input.kind === 'EARLY_LEAVE') && (
          <label className="field">
            <span className="field__label">{input.kind === 'LATE' ? '늦은 시간(분)' : '일찍 나간 시간(분)'}</span>
            <input className="input" type="number" min={1} max={MINUTES_MAX} step={1} value={input.minutes ?? ''}
              onChange={(e) => set('minutes', e.target.value === '' ? null : Number(e.target.value))} />
          </label>
        )}
        {input.kind === 'OUTING' && (
          <>
            <label className="field">
              <span className="field__label">외출 시작일</span>
              <select className="input" value={input.outingNextDay ? 'next' : 'same'}
                onChange={(e) => set('outingNextDay', e.target.value === 'next')}>
                <option value="same">근무일 당일</option>
                <option value="next">근무일 다음 날</option>
              </select>
            </label>
            <label className="field">
              <span className="field__label">외출 시작</span>
              <TimeField value={input.outingStart} onChange={(v) => set('outingStart', v)} />
            </label>
            <label className="field">
              <span className="field__label">외출 끝</span>
              <TimeField value={input.outingEnd} onChange={(v) => set('outingEnd', v)} />
            </label>
          </>
        )}
        <label className="field ot-form__wide">
          <span className="field__label">사유</span>
          <textarea className="input" rows={2} maxLength={REASON_MAX} value={input.reason} onChange={(e) => set('reason', e.target.value)} />
        </label>
        <Actions className="ot-form__wide" primary={<button className="glass pill" type="submit" disabled={busy}>{busy ? '신청 중…' : '신청'}</button>} />
      </form>
      {error && <p className="badge badge--red" role="alert">{error}</p>}
      {notice && <p className="badge badge--green" role="status">{notice}</p>}
    </Card>
  );
}
