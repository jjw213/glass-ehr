import { useEffect, useState } from 'react';
import { Actions, Modal, Segmented } from './ui';
import {
  EXT_CODE_KIND_TEXT, WORK_TYPE_TARGET_TEXT, type ExtCodeKind, type ExtCodeMap, type ExtEmpMap, type ExternalAttendanceApi,
} from '../api/externalAttendance';

const errText = (e: unknown, fallback: string) => (e instanceof Error ? e.message : fallback);
const at = (t: string) => t.replace('T', ' ').slice(0, 16);
type MapTab = '사원' | '코드';
const TABS: readonly MapTab[] = ['사원', '코드'];
const KINDS: ExtCodeKind[] = ['WORK_TYPE', 'LEAVE_TYPE', 'ATTENDANCE_TYPE'];

/**
 * 외부 근태 매핑 관리 (#356). 외부 사번 → Glass HR 사번, 외부 근무구분·휴가종류·근태구분 → Glass HR 코드(법인별).
 * 근무구분은 정해진 값(출근·휴일근무 등)에서 고르고, 휴가종류·근태구분은 Glass HR 근태코드(LEAVE_TYPE·ATTENDANCE_TYPE)의 코드를 쓴다.
 * 없는 사번·코드는 서버가 거부한다. canEdit 이 없으면 보기만 한다(서버가 다시 막는다).
 */
export function ExternalAttendanceMaps({ api, open, onClose, canEdit }: {
  api: ExternalAttendanceApi; open: boolean; onClose: () => void; canEdit: boolean;
}) {
  const [tab, setTab] = useState<MapTab>('사원');
  const [emps, setEmps] = useState<ExtEmpMap[]>([]);
  const [codes, setCodes] = useState<ExtCodeMap[]>([]);
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const [extEmpNo, setExtEmpNo] = useState('');
  const [empNo, setEmpNo] = useState('');
  const [kind, setKind] = useState<ExtCodeKind>('WORK_TYPE');
  const [extValue, setExtValue] = useState('');
  const [targetValue, setTargetValue] = useState('WORK');

  useEffect(() => {
    if (!open) return;
    let live = true;
    setError(null);
    Promise.all([api.empMaps(), api.codeMaps()])
      .then(([e, c]) => { if (live) { setEmps(e); setCodes(c); } })
      .catch((e: unknown) => { if (live) setError(errText(e, '매핑을 불러오지 못했어요')); });
    return () => { live = false; };
  }, [api, open]);

  const run = async (f: () => Promise<void>) => {
    setBusy(true);
    setError(null);
    try { await f(); } catch (e) { setError(errText(e, '저장하지 못했어요')); } finally { setBusy(false); }
  };
  const saveEmp = () => run(async () => { setEmps(await api.saveEmpMap(extEmpNo.trim(), empNo.trim())); setExtEmpNo(''); setEmpNo(''); });
  const saveCode = () => run(async () => { setCodes(await api.saveCodeMap(kind, extValue.trim(), targetValue.trim())); setExtValue(''); });
  const pickKind = (k: ExtCodeKind) => { setKind(k); setTargetValue(k === 'WORK_TYPE' ? 'WORK' : ''); };
  const targetText = (m: ExtCodeMap) => (m.kind === 'WORK_TYPE' ? WORK_TYPE_TARGET_TEXT[m.targetValue] ?? m.targetValue : m.targetValue);

  return (
    <Modal open={open} onClose={onClose} title="외부 근태 매핑">
      <div className="ext-att-maps">
      <p className="muted sm">외부 근태시스템의 사번·코드를 Glass HR 값으로 바꿔 가져와요. 사번 매핑이 없으면 같은 사번으로 찾아요.</p>
      <Segmented options={TABS} value={tab} onChange={setTab} small label="매핑 종류" />
      {error && <p className="badge badge--red" role="alert">{error}</p>}
      {tab === '사원' ? (
        <>
          {canEdit && (
            <div className="form">
              <div className="form__row">
                <label className="field"><span className="field__label">외부사번</span>
                  <input className="input" aria-label="외부사번" maxLength={50} value={extEmpNo} onChange={(e) => setExtEmpNo(e.target.value)} /></label>
                <label className="field"><span className="field__label">Glass HR 사번</span>
                  <input className="input" aria-label="Glass HR 사번" value={empNo} onChange={(e) => setEmpNo(e.target.value)} /></label>
              </div>
              <Actions label="사원 매핑 동작"
                primary={<button type="button" className="btn btn--primary" disabled={busy || !extEmpNo.trim() || !empNo.trim()} onClick={() => void saveEmp()}>사원 매핑 저장</button>} />
            </div>
          )}
          {emps.length === 0 ? <p className="muted sm">등록한 사원 매핑이 없어요</p> : (
            <div className="table-wrap">
              <table className="code-table table--cards" aria-label="사원 매핑">
                <thead><tr><th>외부사번</th><th>사번</th><th>이름</th><th>바꾼 때</th>{canEdit && <th />}</tr></thead>
                <tbody>
                  {emps.map((m) => (
                    <tr key={m.extEmpNo}>
                      <td data-label="외부사번" className="table__main">{m.extEmpNo}</td>
                      <td data-label="사번">{m.empNo}</td>
                      <td data-label="이름">{m.name}</td>
                      <td data-label="바꾼 때">{at(m.updatedAt)}</td>
                      {canEdit && <td><Actions><button type="button" className="btn btn--ghost" disabled={busy} aria-label={`${m.extEmpNo} 사원 매핑 삭제`}
                        onClick={() => void run(async () => setEmps(await api.deleteEmpMap(m.extEmpNo)))}>삭제</button></Actions></td>}
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
          )}
        </>
      ) : (
        <>
          {canEdit && (
            <div className="form">
              <div className="form__row">
                <label className="field"><span className="field__label">종류</span>
                  <select className="input" aria-label="매핑 코드 종류" value={kind} onChange={(e) => pickKind(e.target.value as ExtCodeKind)}>
                    {KINDS.map((k) => <option key={k} value={k}>{EXT_CODE_KIND_TEXT[k]}</option>)}
                  </select></label>
                <label className="field"><span className="field__label">외부 코드</span>
                  <input className="input" aria-label="외부 코드" maxLength={50} value={extValue} onChange={(e) => setExtValue(e.target.value)} /></label>
                <label className="field"><span className="field__label">Glass HR 코드</span>
                  {kind === 'WORK_TYPE' ? (
                    <select className="input" aria-label="Glass HR 코드" value={targetValue} onChange={(e) => setTargetValue(e.target.value)}>
                      {Object.entries(WORK_TYPE_TARGET_TEXT).map(([v, t]) => <option key={v} value={v}>{t}</option>)}
                    </select>
                  ) : (
                    <input className="input" aria-label="Glass HR 코드" placeholder="근태코드의 코드" value={targetValue} onChange={(e) => setTargetValue(e.target.value)} />
                  )}</label>
              </div>
              <Actions label="코드 매핑 동작"
                primary={<button type="button" className="btn btn--primary" disabled={busy || !extValue.trim() || !targetValue.trim()} onClick={() => void saveCode()}>코드 매핑 저장</button>} />
            </div>
          )}
          {codes.length === 0 ? <p className="muted sm">등록한 코드 매핑이 없어요</p> : (
            <div className="table-wrap">
              <table className="code-table table--cards" aria-label="코드 매핑">
                <thead><tr><th>종류</th><th>외부 코드</th><th>Glass HR 코드</th><th>바꾼 때</th>{canEdit && <th />}</tr></thead>
                <tbody>
                  {codes.map((m) => (
                    <tr key={`${m.kind}:${m.extValue}`}>
                      <td data-label="종류">{EXT_CODE_KIND_TEXT[m.kind]}</td>
                      <td data-label="외부 코드" className="table__main">{m.extValue}</td>
                      <td data-label="Glass HR 코드">{targetText(m)}</td>
                      <td data-label="바꾼 때">{at(m.updatedAt)}</td>
                      {canEdit && <td><Actions><button type="button" className="btn btn--ghost" disabled={busy} aria-label={`${m.extValue} 코드 매핑 삭제`}
                        onClick={() => void run(async () => setCodes(await api.deleteCodeMap(m.kind, m.extValue)))}>삭제</button></Actions></td>}
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
          )}
        </>
      )}
      </div>
    </Modal>
  );
}
