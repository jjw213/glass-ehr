import { useEffect, useState, type FormEvent } from 'react';
import { LuRefreshCw } from 'react-icons/lu';
import { Actions, Badge, Card, CardHead, DateField, TimeField } from '../components/ui';
import { REASON_MAX, STATUS_LABEL, STATUS_TONE } from '../api/overtime';
import { fileToBase64 } from '../api/leave';
import {
  HALF_LABEL, periodOf, RECOGNITION_LABEL, UNIT_LABEL, validateTypeRequest,
  type TypeCodeOption, type TypeRequestApi, type TypeRequestInput, type TypeRequestView, type WorkUnit,
} from '../api/attendanceTypeRequests';

/**
 * 근태 구분 신청(출장·외근·재택·교육 등, #374). 신청 폼과 신청 목록. empId 가 있으면 근태 담당자의 대리 등록.
 * 승인되면 코드 속성의 근무 인정 방식대로 근무 집계에 반영되고, 승인된 신청은 취소 결재를 올린다.
 */
export function TypeRequestWorkspace({ api, empId }: { api: TypeRequestApi; empId: number | null }) {
  const [codes, setCodes] = useState<TypeCodeOption[] | null>(null);
  const [rows, setRows] = useState<TypeRequestView[] | null>(null);
  const [listError, setListError] = useState<string | null>(null);
  const [reload, setReload] = useState(0);

  useEffect(() => {
    let alive = true;
    api.codes().then((c) => { if (alive) setCodes(c); }, () => { if (alive) setCodes([]); });
    return () => { alive = false; };
  }, [api]);

  useEffect(() => {
    let alive = true;
    (empId === null ? api.mine() : api.ofEmployee(empId)).then((l) => { if (alive) { setRows(l); setListError(null); } }, (e: unknown) => {
      if (alive) { setRows([]); setListError(errorOf(e, '신청 목록을 불러오지 못했어요')); }
    });
    return () => { alive = false; };
  }, [api, empId, reload]);

  const refresh = () => setReload((n) => n + 1);
  const codeName = (code: string) => codes?.find((c) => c.code === code)?.name ?? code;

  return (
    <>
      {codes === null ? <Card i={1}><p className="muted code-empty">불러오는 중…</p></Card>
        : codes.length === 0 ? <Card i={1}><p className="muted code-empty">신청할 수 있는 근태 구분이 없어요. 근태코드에서 결재가 필요한 근무 구분을 정해 주세요</p></Card>
        : <RequestForm api={api} codes={codes} empId={empId} onDone={refresh} />}
      <Card i={2} className="emp-list">
        <CardHead title={empId === null ? '내 근태 구분 신청' : `사원 ${empId} 근태 구분 신청`} sub="시작일 최근 순이에요. 승인된 신청은 취소 결재를 올릴 수 있어요" right={
          <Actions queryPrimary primary={<button className="glass pill" onClick={refresh} aria-label="새로 고침"><LuRefreshCw /></button>} />
        } />
        {listError && <p className="badge badge--red" role="alert">{listError}</p>}
        {rows === null ? (
          <p className="muted code-empty">불러오는 중…</p>
        ) : rows.length === 0 ? (
          <p className="muted code-empty">신청한 내역이 없어요</p>
        ) : (
          <div className="table-wrap">
            <table className="emp-table ot-table table--cards" aria-label="근태 구분 신청 목록">
              <thead><tr><th>구분</th><th>기간</th><th>장소</th><th>사유</th><th>상태</th><th></th></tr></thead>
              <tbody>
                {rows.map((r) => (
                  <tr key={r.requestId}>
                    <td className="table__main">{codeName(r.code)}</td>
                    <td data-label="기간">{periodOf(r)}</td>
                    <td data-label="장소">{r.place ?? '-'}</td>
                    <td data-label="사유">{r.reason}{r.registeredBy ? ` (대리 등록: ${r.registeredBy})` : ''}</td>
                    <td data-label="상태">
                      {r.status === 'CANCELED'
                        ? <Badge tone="neutral">취소됨</Badge>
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

const errorOf = (e: unknown, fallback: string) => (e instanceof Error ? e.message : fallback);

const emptyInput = (code: TypeCodeOption, empId: number | null): TypeRequestInput => ({
  empId, code: code.code, fromDate: '', toDate: '', unit: code.units[0] ?? 'DAY', half: null, start: '', end: '', place: '', reason: '', proof: null,
});

function RequestForm({ api, codes, empId, onDone }: { api: TypeRequestApi; codes: TypeCodeOption[]; empId: number | null; onDone: () => void }) {
  const [input, setInput] = useState<TypeRequestInput>(() => emptyInput(codes[0], empId));
  const [file, setFile] = useState<File | null>(null);
  const [fileKey, setFileKey] = useState(0);
  const [error, setError] = useState<string | null>(null);
  const [notice, setNotice] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const set = <K extends keyof TypeRequestInput>(k: K, v: TypeRequestInput[K]) => setInput((p) => ({ ...p, [k]: v }));
  const code = codes.find((c) => c.code === input.code);

  const chooseCode = (v: string) => {
    const c = codes.find((x) => x.code === v);
    if (c) setInput((p) => ({ ...p, code: c.code, unit: c.units.includes(p.unit) ? p.unit : c.units[0] ?? 'DAY' }));
  };

  const submit = async (e: FormEvent) => {
    e.preventDefault();
    setNotice(null);
    setBusy(true);
    try {
      const proof = file ? { fileName: file.name, contentBase64: await fileToBase64(file) } : null;
      const full = { ...input, toDate: input.unit === 'HOUR' ? input.fromDate : input.toDate, proof };
      const err = validateTypeRequest(full, code);
      if (err) { setError(err); return; }
      setError(null);
      await api.create(full);
      setInput(emptyInput(code ?? codes[0], empId));
      setFile(null);
      setFileKey((k) => k + 1);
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
      <CardHead title={empId === null ? '출장·외근 등 신청' : `사원 ${empId} 대리 등록`}
        sub={code?.recognition ? `${code.name}: ${RECOGNITION_LABEL[code.recognition]}${code.recordExempt ? ' · 출퇴근 기록 면제' : ''}` : '마감된 달은 신청·취소할 수 없어요'} />
      <form className="ot-form" onSubmit={submit} aria-label="근태 구분 신청">
        <label className="field">
          <span className="field__label">구분</span>
          <select className="input" value={input.code} onChange={(e) => chooseCode(e.target.value)}>
            {codes.map((c) => <option key={c.code} value={c.code}>{c.name}</option>)}
          </select>
        </label>
        <label className="field">
          <span className="field__label">단위</span>
          <select className="input" value={input.unit} onChange={(e) => set('unit', e.target.value as WorkUnit)}>
            {(code?.units ?? []).map((u) => <option key={u} value={u}>{UNIT_LABEL[u]}</option>)}
          </select>
        </label>
        <label className="field">
          <span className="field__label">{input.unit === 'HOUR' ? '날짜' : '시작일'}</span>
          <DateField value={input.fromDate} onChange={(v) => set('fromDate', v)} />
        </label>
        {input.unit !== 'HOUR' && (
          <label className="field">
            <span className="field__label">종료일</span>
            <DateField value={input.toDate} onChange={(v) => set('toDate', v)} />
          </label>
        )}
        {input.unit === 'HALF_DAY' && (
          <label className="field">
            <span className="field__label">반일</span>
            <select className="input" value={input.half ?? ''} onChange={(e) => set('half', e.target.value === '' ? null : e.target.value as 'AM' | 'PM')}>
              <option value="">고르기</option>
              <option value="AM">{HALF_LABEL.AM}</option>
              <option value="PM">{HALF_LABEL.PM}</option>
            </select>
          </label>
        )}
        {input.unit === 'HOUR' && (
          <>
            <label className="field">
              <span className="field__label">시작</span>
              <TimeField value={input.start} onChange={(v) => set('start', v)} />
            </label>
            <label className="field">
              <span className="field__label">끝</span>
              <TimeField value={input.end} onChange={(v) => set('end', v)} />
            </label>
          </>
        )}
        <label className="field">
          <span className="field__label">장소{code?.placeRequired ? '' : ' (선택)'}</span>
          <input className="input" maxLength={200} value={input.place} onChange={(e) => set('place', e.target.value)} />
        </label>
        <label className="field ot-form__wide">
          <span className="field__label">사유</span>
          <textarea className="input" rows={2} maxLength={REASON_MAX} value={input.reason} onChange={(e) => set('reason', e.target.value)} />
        </label>
        <label className="field ot-form__wide">
          <span className="field__label">증빙 파일{code?.proofRequired ? '' : ' (선택)'}</span>
          <input key={fileKey} className="input" type="file" accept=".pdf,.png,.jpg,.jpeg" onChange={(e) => setFile(e.target.files?.[0] ?? null)} />
        </label>
        <Actions className="ot-form__wide" primary={<button className="glass pill" type="submit" disabled={busy}>{busy ? '신청 중…' : '신청'}</button>} />
      </form>
      {error && <p className="badge badge--red" role="alert">{error}</p>}
      {notice && <p className="badge badge--green" role="status">{notice}</p>}
    </Card>
  );
}

function CancelButton({ api, row, onDone }: { api: TypeRequestApi; row: TypeRequestView; onDone: () => void }) {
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
    <form onSubmit={submit} aria-label="근태 구분 취소 요청">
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
