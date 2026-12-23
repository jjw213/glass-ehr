import { useRef, useState, type FormEvent } from 'react';
import { LuDownload, LuSearch, LuUpload } from 'react-icons/lu';
import type { AttendanceCode } from '../api/attendanceCodes';
import { saveFile, type DownloadedFile } from '../api/employeeImport';
import {
  daysText, grantImportTemplate, splitImportError, type GrantBalance, type GrantImportResult, type LeaveGrantApi, type LedgerSummaryRow,
} from '../api/leaveGrants';
import { Actions, Badge, Modal } from '../components/ui';

const errText = (e: unknown, fallback: string) => (e instanceof Error ? e.message : fallback);
const decimalOnly = (s: string) => s.replace(/[^0-9.]/g, '');
/** 0.5일 단위인지(서버 LeaveGrantService 도 다시 검사). 휴가 일수라 금액이 아니고, 2배 해서 정수인지만 본다. */
const isHalfDays = (d: number) => Number.isFinite(d) && Number.isInteger(d * 2);

export type GrantEmp = Pick<LedgerSummaryRow, 'empId' | 'empNo' | 'empName'>;

/**
 * 수동 부여 입력(#345). 서버: POST /api/attendance/leave-ledger/grants(LEAVE_GRANT_MANAGE). emp 가 있으면(원장 상세에서 열기) 직원을 고정한다.
 * 직원 검색은 같은 권한의 직원별 요약 API(재직·휴직)를 쓴다. 저장 실패 시 서버 문구를 그대로 보여 준다.
 */
export function GrantForm({ api, choices, emp, today, onDone, onCancel }: {
  api: LeaveGrantApi; choices: AttendanceCode[]; emp: GrantEmp | null; today: string; onDone: (text: string) => void; onCancel: () => void;
}) {
  const [picked, setPicked] = useState<GrantEmp | null>(emp);
  const [q, setQ] = useState('');
  const [found, setFound] = useState<GrantEmp[] | null>(null);
  const [leaveTypeCode, setLeaveTypeCode] = useState(choices[0]?.code ?? '');
  const [days, setDays] = useState('');
  const [validFrom, setValidFrom] = useState(today);
  const [validTo, setValidTo] = useState('');
  const [memo, setMemo] = useState('');
  const [error, setError] = useState<string | null>(null);
  const [saving, setSaving] = useState(false);

  const searchSeq = useRef(0);
  const search = async () => {
    const seq = ++searchSeq.current;
    setPicked(null);
    setFound(null);
    setError(null);
    try {
      const p = await api.ledgerSummary({ q: q.trim(), status: 'EMPLOYED', page: 0, size: 20 });
      if (seq !== searchSeq.current) return;
      setFound(p.rows);
      if (p.rows.length === 1) setPicked(p.rows[0]);
    } catch (e) {
      if (seq === searchSeq.current) setError(errText(e, '직원을 찾지 못했어요'));
    }
  };

  const submit = async (e: FormEvent) => {
    e.preventDefault();
    const n = Number(days);
    const err = !picked ? '직원을 골라 주세요'
      : !leaveTypeCode ? '휴가 종류를 골라 주세요'
        : !days.trim() || !(n > 0) || !isHalfDays(n) ? '일수는 0.5일 단위 양수로 넣어 주세요'
          : !validFrom || !validTo ? '시작일과 종료일을 넣어 주세요'
            : validTo < validFrom ? '종료일은 시작일과 같거나 뒤여야 해요' : null;
    if (err || !picked) { setError(err); return; }
    setSaving(true);
    setError(null);
    try {
      await api.grant({ empId: picked.empId, leaveTypeCode, days: n, validFrom, validTo, memo: memo.trim() || null });
      onDone(`${picked.empName}님에게 ${choices.find((c) => c.code === leaveTypeCode)?.name ?? leaveTypeCode} ${n}일을 부여했어요`);
    } catch (e2) {
      setError(errText(e2, '부여하지 못했어요'));
    } finally {
      setSaving(false);
    }
  };

  return (
    <form className="form" onSubmit={submit} noValidate aria-label="휴가 부여">
      <div className="field">
        <span className="field__label">직원</span>
        {emp ? <p className="table__main">{emp.empName}({emp.empNo})</p> : (
          <>
            <div className="btn-row">
              <input className="input" aria-label="부여할 직원 검색" placeholder="이름·사번" value={q} onChange={(e) => setQ(e.target.value)}
                onKeyDown={(e) => { if (e.key === 'Enter') { e.preventDefault(); void search(); } }} />
              <Actions><button type="button" className="btn btn--ghost" onClick={() => void search()}><LuSearch /> 찾기</button></Actions>
            </div>
            {found !== null && (found.length === 0 ? <span className="muted sm">찾은 직원이 없어요</span> : (
              <select className="input" aria-label="부여할 직원" value={picked?.empId ?? ''}
                onChange={(e) => setPicked(found.find((r) => r.empId === Number(e.target.value)) ?? null)}>
                <option value="">골라 주세요</option>
                {found.map((r) => <option key={r.empId} value={r.empId}>{r.empName}({r.empNo})</option>)}
              </select>
            ))}
          </>
        )}
      </div>
      <div className="form__row">
        <label className="field">
          <span className="field__label">휴가 종류</span>
          <select className="input" aria-label="부여할 휴가 종류" value={leaveTypeCode} onChange={(e) => setLeaveTypeCode(e.target.value)}>
            <option value="">골라 주세요</option>
            {choices.map((c) => <option key={c.code} value={c.code}>{c.name}</option>)}
          </select>
        </label>
        <label className="field">
          <span className="field__label">일수 (0.5일 단위)</span>
          <input className="input" inputMode="decimal" aria-label="부여 일수" value={days} onChange={(e) => setDays(decimalOnly(e.target.value))} />
        </label>
      </div>
      <div className="form__row">
        <label className="field">
          <span className="field__label">시작일 (YYYY-MM-DD)</span>
          <input className="input" type="date" aria-label="시작일" value={validFrom} onChange={(e) => setValidFrom(e.target.value)} />
        </label>
        <label className="field">
          <span className="field__label">종료일 (YYYY-MM-DD)</span>
          <input className="input" type="date" aria-label="종료일" value={validTo} onChange={(e) => setValidTo(e.target.value)} />
        </label>
      </div>
      <label className="field">
        <span className="field__label">메모</span>
        <input className="input" aria-label="메모" maxLength={200} value={memo} onChange={(e) => setMemo(e.target.value)} />
      </label>
      {error && <p className="badge badge--red" role="alert">{error}</p>}
      <div className="form__actions">
        <button type="button" className="btn btn--ghost" onClick={onCancel}>취소</button>
        <button type="submit" className="btn btn--primary" disabled={saving}>{saving ? '부여 중…' : '부여'}</button>
      </div>
    </form>
  );
}

/**
 * 발생분 조정(#345). 서버: POST /api/attendance/leave-ledger/grants/{grantId}/adjust. 더하기·빼기를 고르고 일수와 사유(필수)를 넣는다.
 * 남은 일수보다 많이 빼거나 소멸된 발생분이면 서버가 409 로 막고, 그 문구를 그대로 보여 준다.
 */
export function AdjustForm({ api, grant, codeName, onDone, onCancel }: {
  api: LeaveGrantApi; grant: GrantBalance; codeName: string; onDone: (text: string) => void; onCancel: () => void;
}) {
  const [sign, setSign] = useState<1 | -1>(1);
  const [days, setDays] = useState('');
  const [memo, setMemo] = useState('');
  const [error, setError] = useState<string | null>(null);
  const [saving, setSaving] = useState(false);

  const submit = async (e: FormEvent) => {
    e.preventDefault();
    const n = Number(days);
    const err = !days.trim() || !(n > 0) || !isHalfDays(n) ? '조정 일수를 0.5일 단위로 넣어 주세요' : !memo.trim() ? '조정 사유를 넣어 주세요' : null;
    if (err) { setError(err); return; }
    setSaving(true);
    setError(null);
    try {
      await api.adjust(grant.grantId, { days: sign * n, memo: memo.trim() });
      onDone(`${codeName} 발생분을 ${n}일 ${sign > 0 ? '더했어요' : '뺐어요'}`);
    } catch (e2) {
      setError(errText(e2, '조정하지 못했어요'));
    } finally {
      setSaving(false);
    }
  };

  return (
    <form className="form" onSubmit={submit} noValidate aria-label="발생분 조정">
      <p className="muted">{codeName} · {grant.validFrom ?? ''} ~ {grant.validTo ?? ''} · 부여 {daysText(grant.granted)} · 잔여 {daysText(grant.remaining)}</p>
      <div className="form__row">
        <label className="field">
          <span className="field__label">더하기·빼기</span>
          <select className="input" aria-label="조정 방향" value={sign} onChange={(e) => setSign(Number(e.target.value) as 1 | -1)}>
            <option value={1}>더하기</option>
            <option value={-1}>빼기</option>
          </select>
        </label>
        <label className="field">
          <span className="field__label">일수 (0.5일 단위)</span>
          <input className="input" inputMode="decimal" aria-label="조정 일수" value={days} onChange={(e) => setDays(decimalOnly(e.target.value))} />
        </label>
      </div>
      <label className="field">
        <span className="field__label">사유 (필수)</span>
        <input className="input" aria-label="조정 사유" maxLength={200} value={memo} onChange={(e) => setMemo(e.target.value)} />
      </label>
      {error && <p className="badge badge--red" role="alert">{error}</p>}
      <div className="form__actions">
        <button type="button" className="btn btn--ghost" onClick={onCancel}>취소</button>
        <button type="submit" className="btn btn--primary" disabled={saving}>{saving ? '조정 중…' : '조정'}</button>
      </div>
    </form>
  );
}

/**
 * CSV 일괄 부여(#345). EmployeeImport 와 같은 순서(양식 내려받기 → 파일 선택)지만 서버가 미리보기 없이 한 번에 넣는다
 * (POST /api/attendance/leave-ledger/grants/import). 한 행이라도 틀리면 하나도 넣지 않고, 그 문구를 줄별 오류로 나눠 보여 준다.
 */
export function GrantImportDialog({ api, open, onClose, onDone, save = saveFile }: {
  api: LeaveGrantApi; open: boolean; onClose: () => void; onDone: (r: GrantImportResult) => void; save?: (f: DownloadedFile) => void;
}) {
  const [file, setFile] = useState<File | null>(null);
  const [busy, setBusy] = useState(false);
  const [result, setResult] = useState<GrantImportResult | null>(null);
  const [error, setError] = useState<{ summary: string; rows: string[] } | null>(null);
  const seq = useRef(0);

  const close = () => { seq.current += 1; setFile(null); setResult(null); setError(null); onClose(); };
  const pick = (f: File) => { seq.current += 1; setFile(f); setResult(null); setError(null); };
  const submit = async () => {
    if (!file) return;
    const my = ++seq.current;
    setBusy(true);
    setError(null);
    try {
      const r = await api.importGrants(file);
      if (my !== seq.current) return;
      setResult(r);
      setFile(null);
      onDone(r);
    } catch (e) {
      if (my === seq.current) setError(splitImportError(errText(e, '올리지 못했어요')));
    } finally {
      setBusy(false);
    }
  };

  return (
    <Modal open={open} onClose={close} title="CSV 일괄 부여">
      <ol className="import-steps">
        <li>
          양식을 내려받아 엑셀에서 채운 뒤 <strong>CSV</strong>로 저장해 주세요. 열은 사번·휴가코드·일수·시작일·종료일·메모 순서이고
          메모 말고는 모두 필수예요. 날짜는 YYYY-MM-DD, 일수는 0.5일 단위예요. 첫 칸이 #인 줄은 등록되지 않아요.
          <Actions primary={(
            <button type="button" className="glass pill" disabled={busy}
              onClick={() => save({ blob: grantImportTemplate(), filename: 'leave-grant-import-template.csv' })}><LuDownload /> 양식 내려받기</button>
          )} />
        </li>
        <li>
          <label className="glass pill">
            <LuUpload /> 파일 선택
            <input type="file" accept=".csv,text/csv" hidden aria-label="일괄 부여 파일" disabled={busy}
              onChange={(e) => { const f = e.target.files?.[0]; e.target.value = ''; if (f) pick(f); }} />
          </label>
          {file && <span className="muted"> {file.name}</span>}
        </li>
      </ol>
      {result && <p role="status"><Badge tone="green">부여 {result.granted}건</Badge> 모두 넣었어요</p>}
      {error && (
        <section aria-label="일괄 부여 오류">
          <p className="badge badge--red" role="alert">{error.summary}</p>
          {error.rows.length > 0 && <ul className="import-errors">{error.rows.map((m) => <li key={m}>{m}</li>)}</ul>}
        </section>
      )}
      <div className="form__actions">
        <button type="button" className="glass pill" onClick={close}>닫기</button>
        <button type="button" className="btn btn--primary" onClick={() => void submit()} disabled={busy || !file}>{busy ? '올리는 중…' : '올려서 부여'}</button>
      </div>
    </Modal>
  );
}
