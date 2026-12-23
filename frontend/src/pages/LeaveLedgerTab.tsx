import { useCallback, useEffect, useMemo, useState } from 'react';
import { LuFileUp, LuPlus, LuRefreshCw, LuSearch, LuSlidersHorizontal } from 'react-icons/lu';
import type { AttendanceCode, AttendanceCodeApi } from '../api/attendanceCodes';
import {
  daysText, EMP_STATUS_FILTERS, entrySourceLabel, type EmpStatusFilter, type LeaveGrantApi, type LedgerSummaryPage,
  type GrantBalance, type LedgerSummaryRow, type LedgerView,
} from '../api/leaveGrants';
import { AdjustForm, GrantForm, GrantImportDialog, type GrantEmp } from './LeaveGrantDialogs';
import { orgApi as defaultOrgApi, type OrgApi } from '../api/org';
import { flatten, seoulToday, type FlatDept } from '../lib/orgTree';
import { Badge, Card, CardHead, Modal } from '../components/ui';
import { Actions } from '../components/ui/Actions';

const PAGE_SIZE = 50;
const errText = (e: unknown, fallback: string) => (e instanceof Error ? e.message : fallback);
const STATUS_LABEL: Record<string, string> = { ACTIVE: '재직', ON_LEAVE: '휴직', RETIRED: '퇴직' };

/**
 * 휴가 부여 관리 > [직원별 부여·잔여] 탭(#344). 서버: GET /api/attendance/leave-ledger/summary(LEAVE_GRANT_MANAGE, 세션 법인만).
 * 잔여는 소멸분을 뺀 남은 일수이고, 결재 중 신청은 잔여에서 빼지 않고 따로 보여 준다(원장 상세와 같은 기준).
 * 행을 누르면 GET /api/attendance/leave-ledger?empId= 원장 상세(발생분별 잔여·원장 행 시간순)를 연다.
 * canWrite(leaveGrants 화면 저장 권한)면 수동 부여·발생분 조정·CSV 일괄 부여(#345)를 쓸 수 있고, 저장 뒤 목록·상세를 다시 읽는다.
 */
export function LeaveLedgerTab({ api, codeApi, toast, orgApi = defaultOrgApi, today = seoulToday(), canWrite = true }: {
  api: LeaveGrantApi; codeApi: Pick<AttendanceCodeApi, 'list'>; toast: (text: string) => void; orgApi?: Pick<OrgApi, 'tree'>; today?: string;
  canWrite?: boolean;
}) {
  const [codes, setCodes] = useState<AttendanceCode[]>([]);
  const [depts, setDepts] = useState<FlatDept[]>([]);
  const [leaveTypeCode, setLeaveTypeCode] = useState('');
  const [deptId, setDeptId] = useState('');
  const [status, setStatus] = useState<EmpStatusFilter>('EMPLOYED');
  const [qInput, setQInput] = useState('');
  const [q, setQ] = useState('');
  const [page, setPage] = useState(0);
  const [reload, setReload] = useState(0);
  const [data, setData] = useState<LedgerSummaryPage | null>(null);
  const [selected, setSelected] = useState<LedgerSummaryRow | null>(null);
  const [ledger, setLedger] = useState<LedgerView | null>(null);
  const [ledgerError, setLedgerError] = useState<string | null>(null);
  const [ledgerReload, setLedgerReload] = useState(0);
  /** 열린 입력 창. 원장 상세가 열려 있으면 상세 창 안에서 바꿔 보여 준다(창 두 개를 겹치지 않는다). */
  const [form, setForm] = useState<{ kind: 'grant'; emp: GrantEmp | null } | { kind: 'adjust'; grant: GrantBalance } | null>(null);
  const [importOpen, setImportOpen] = useState(false);

  const fail = useCallback((e: unknown) => toast(errText(e, '알 수 없는 오류가 발생했어요')), [toast]);
  useEffect(() => {
    let alive = true;
    codeApi.list('LEAVE_TYPE').then((c) => { if (alive) setCodes(c); }, fail);
    orgApi.tree(today).then((t) => { if (alive) setDepts(flatten(t.roots)); }, fail);
    return () => { alive = false; };
  }, [codeApi, orgApi, today, fail]);
  useEffect(() => {
    let alive = true;
    setData(null);
    api.ledgerSummary({ leaveTypeCode: leaveTypeCode || undefined, deptId: deptId ? Number(deptId) : null, status, q, page, size: PAGE_SIZE })
      .then((p) => { if (alive) setData(p); }, fail);
    return () => { alive = false; };
  }, [api, leaveTypeCode, deptId, status, q, page, reload, fail]);
  useEffect(() => {
    if (!selected) return undefined;
    let alive = true;
    setLedger(null);
    setLedgerError(null);
    api.ledger(selected.empId).then((l) => { if (alive) setLedger(l); }, (e) => { if (alive) setLedgerError(errText(e, '원장을 불러오지 못했어요')); });
    return () => { alive = false; };
  }, [api, selected, ledgerReload]);

  /** 원장으로 관리하는 휴가 종류: 회사 약정휴가·무급휴가(서버 RULE_PROCESS_TYPES). */
  const choices = useMemo(() => codes.filter((c) => c.processType === 'COMPANY' || c.processType === 'UNPAID'), [codes]);
  const codeName = (code: string) => codes.find((c) => c.code === code)?.name ?? code;
  const pages = data ? Math.max(1, Math.ceil(data.total / data.size)) : 1;
  const filter = <T,>(set: (v: T) => void) => (v: T) => { set(v); setPage(0); };
  const grantChoices = useMemo(() => choices.filter((c) => c.active), [choices]);
  const close = useCallback(() => { setSelected(null); setForm(null); }, []);
  const closeForm = useCallback(() => setForm(null), []);
  const saved = (text: string) => {
    toast(text);
    setForm(null);
    setReload((n) => n + 1);
    setLedgerReload((n) => n + 1);
  };
  const formBody = form?.kind === 'grant'
    ? <GrantForm api={api} choices={grantChoices} emp={form.emp} today={today} onDone={saved} onCancel={closeForm} />
    : form?.kind === 'adjust'
      ? <AdjustForm api={api} grant={form.grant} codeName={codeName(form.grant.leaveTypeCode)} onDone={saved} onCancel={closeForm} />
      : null;

  return (
    <>
      <Card i={1}>
        <CardHead
          title="직원별 부여·잔여"
          sub="잔여는 소멸분을 뺀 일수예요. 결재 중인 신청은 잔여에서 빼지 않고 따로 보여 줘요"
          right={(
            <Actions label="직원별 부여·잔여 동작" primary={canWrite && (
              <button className="btn btn--primary" onClick={() => setForm({ kind: 'grant', emp: null })}><LuPlus /> 부여</button>
            )}>
              <button className="glass pill" onClick={() => setReload((n) => n + 1)} aria-label="새로 고침"><LuRefreshCw /> 새로 고침</button>
              {canWrite && <button className="glass pill" onClick={() => setImportOpen(true)}><LuFileUp /> CSV 일괄 부여</button>}
            </Actions>
          )}
        />
        <div className="toolbar btn-row" style={{ flexWrap: 'wrap' }}>
          <select className="input" aria-label="휴가 종류" value={leaveTypeCode} onChange={(e) => filter(setLeaveTypeCode)(e.target.value)}>
            <option value="">모든 휴가 종류</option>
            {choices.map((c) => <option key={c.code} value={c.code}>{c.name}</option>)}
          </select>
          <select className="input" aria-label="부서" value={deptId} onChange={(e) => filter(setDeptId)(e.target.value)}>
            <option value="">모든 부서</option>
            {depts.map((d) => <option key={d.node.deptId} value={d.node.deptId}>{d.path}</option>)}
          </select>
          <select className="input" aria-label="재직 상태" value={status} onChange={(e) => filter(setStatus)(e.target.value as EmpStatusFilter)}>
            {EMP_STATUS_FILTERS.map((s) => <option key={s.value} value={s.value}>{s.label}</option>)}
          </select>
          <form className="btn-row" role="search" onSubmit={(e) => { e.preventDefault(); filter(setQ)(qInput.trim()); }}>
            <input className="input" aria-label="이름·사번 검색" placeholder="이름·사번" value={qInput} onChange={(e) => setQInput(e.target.value)} />
            <button className="btn btn--ghost" type="submit" aria-label="검색"><LuSearch /> 검색</button>
          </form>
        </div>
        {data === null ? (
          <p className="muted code-empty">불러오는 중…</p>
        ) : data.rows.length === 0 ? (
          <p className="muted code-empty">조건에 맞는 직원이 없어요</p>
        ) : (
          <div className="table-wrap">
            <table className="code-table table--cards">
              <thead>
                <tr><th>사번</th><th>이름</th><th>부서</th><th>휴가 종류별 부여 · 사용 · 잔여</th></tr>
              </thead>
              <tbody>
                {data.rows.map((r) => (
                  <tr key={r.empId} tabIndex={0} style={{ cursor: 'pointer' }} aria-label={`${r.empName} 원장 보기`}
                    onClick={() => setSelected(r)} onKeyDown={(e) => { if (e.key === 'Enter') setSelected(r); }}>
                    <td data-label="사번" className="num">{r.empNo}</td>
                    <td className="table__main">{r.empName}{r.empStatus !== 'ACTIVE' && <span className="muted sm"> · {STATUS_LABEL[r.empStatus] ?? r.empStatus}</span>}</td>
                    <td data-label="부서">{r.deptName ?? '-'}</td>
                    <td data-label="휴가">
                      {r.leaves.length === 0 ? <span className="muted">부여 없음</span> : r.leaves.map((l) => (
                        <div key={l.leaveTypeCode}>
                          <b>{codeName(l.leaveTypeCode)}</b> 부여 {daysText(l.granted)} · 사용 {daysText(l.used)} · 잔여 {daysText(l.remaining)}
                          {l.pending !== '0' && <> <Badge tone="amber">결재 중 {daysText(l.pending)}</Badge></>}
                        </div>
                      ))}
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        )}
        {data !== null && (
          <div className="btn-row actions">
            <span className="muted sm" aria-label="직원 합계">총 {data.total}명 · {data.page + 1}/{pages}쪽</span>
            <button className="btn btn--ghost" aria-label="이전 쪽" disabled={page === 0} onClick={() => setPage((p) => p - 1)}>이전</button>
            <button className="btn btn--ghost" aria-label="다음 쪽" disabled={page + 1 >= pages} onClick={() => setPage((p) => p + 1)}>다음</button>
          </div>
        )}
      </Card>

      <Modal open={selected === null && form !== null} onClose={closeForm} title="휴가 부여">
        {selected === null && formBody}
      </Modal>

      <Modal open={selected !== null} onClose={close}
        title={(form?.kind === 'grant' ? '휴가 부여 · ' : form?.kind === 'adjust' ? '발생분 조정 · ' : '')
          + (selected ? `${selected.empName}(${selected.empNo}) 휴가 원장` : '휴가 원장')}>
        {selected !== null && formBody ? formBody : ledgerError ? <p className="badge badge--red" role="alert">{ledgerError}</p> : ledger === null ? <p className="muted">불러오는 중…</p> : (
          <div className="form-stack">
            {canWrite && selected && (
              <Actions label="원장 동작" primary={(
                <button className="btn btn--primary" onClick={() => setForm({ kind: 'grant', emp: selected })}><LuPlus /> 부여</button>
              )} />
            )}
            <h4>발생분별 잔여</h4>
            {ledger.grants.length === 0 ? <p className="muted">발생분이 없어요</p> : (
              <div className="table-wrap">
                <table className="code-table table--cards" aria-label="발생분별 잔여">
                  <thead><tr><th>휴가 종류</th><th>사용 기간</th><th>부여</th><th>사용</th><th>잔여</th><th>상태</th>{canWrite && <th />}</tr></thead>
                  <tbody>
                    {ledger.grants.map((g) => (
                      <tr key={g.grantId}>
                        <td className="table__main">{codeName(g.leaveTypeCode)}</td>
                        <td data-label="사용 기간" className="num">{g.validFrom ?? ''} ~ {g.validTo ?? ''}</td>
                        <td data-label="부여" className="num">{daysText(g.granted)}</td>
                        <td data-label="사용" className="num">{daysText(g.used)}</td>
                        <td data-label="잔여" className="num">{daysText(g.remaining)}</td>
                        <td data-label="상태">{g.expired ? <Badge tone="amber">소멸</Badge> : <Badge tone="green">사용 가능</Badge>}</td>
                        {canWrite && (
                          <td className="code-table__actions btn-row">
                            {!g.expired && (
                              <button className="btn btn--ghost" aria-label={`${codeName(g.leaveTypeCode)} ${g.validFrom ?? ''} 발생분 조정`}
                                onClick={() => setForm({ kind: 'adjust', grant: g })}><LuSlidersHorizontal /> 조정</button>
                            )}
                          </td>
                        )}
                      </tr>
                    ))}
                  </tbody>
                </table>
              </div>
            )}
            <h4>원장 기록(시간순)</h4>
            {ledger.entries.length === 0 ? <p className="muted">원장 기록이 없어요</p> : (
              <div className="table-wrap">
                <table className="code-table table--cards" aria-label="원장 기록">
                  <thead><tr><th>날짜</th><th>휴가 종류</th><th>출처</th><th>일수</th><th>메모</th></tr></thead>
                  <tbody>
                    {ledger.entries.map((e) => (
                      <tr key={e.entryId}>
                        <td className="table__main num">{e.entryDate}</td>
                        <td data-label="휴가 종류">{codeName(e.leaveTypeCode)}</td>
                        <td data-label="출처"><Badge tone={e.entryType === 'GRANT' ? 'green' : 'amber'}>{entrySourceLabel(e)}</Badge></td>
                        <td data-label="일수" className="num">{daysText(e.days)}</td>
                        <td data-label="메모">{e.memo ?? ''}</td>
                      </tr>
                    ))}
                  </tbody>
                </table>
              </div>
            )}
          </div>
        )}
      </Modal>

      <GrantImportDialog api={api} open={importOpen} onClose={() => setImportOpen(false)}
        onDone={(r) => { toast(`휴가 ${r.granted}건을 일괄 부여했어요`); setReload((n) => n + 1); }} />
    </>
  );
}
