import { useCallback, useEffect, useRef, useState } from 'react';
import { LuRefreshCw, LuRotateCw } from 'react-icons/lu';
import {
  ANNUAL_ENTRY_LABEL, accrualKindText, LEAVE_BASIS_LABEL, SYNC_FILTERS, syncReasons, syncStatusBadge,
  type AnnualLeaveLedgerApi, type AnnualLedgerView, type LeaveBasis, type SyncFilter, type SyncResult, type SyncResultPage,
} from '../api/annualLeaveLedger';
import { daysText } from '../api/leaveGrants';
import { Badge, Card, CardHead, Modal } from '../components/ui';
import { Actions } from '../components/ui/Actions';
import { AnnualLeaveCutoverCard } from './AnnualLeaveCutoverCard';

const PAGE_SIZE = 50;
const errText = (e: unknown, fallback: string) => (e instanceof Error ? e.message : fallback);
export const ANNUAL_GUIDE = '연차는 근로기준법 제60조로 계산한 값이라 여기서 일수를 고칠 수 없어요. 더 주려면 회사 휴가로 부여해 주세요';

/** 원장 행에 쓰인 연차 산정 기준(입사일/회계연도)을 시간순으로 모은다. 기준을 바꾼 적이 있으면 "A → B". */
export function basisText(entries: { leaveBasis: LeaveBasis }[]): string {
  const seen: LeaveBasis[] = [];
  for (const e of entries) if (seen[seen.length - 1] !== e.leaveBasis) seen.push(e.leaveBasis);
  return seen.length === 0 ? '원장 기록이 없어 아직 몰라요' : seen.map((b) => LEAVE_BASIS_LABEL[b] ?? b).join(' → ');
}

function SyncBadge({ r }: { r: Pick<SyncResult, 'status' | 'conflictCount'> }) {
  const b = syncStatusBadge(r);
  return <Badge tone={b.tone}>{b.text}</Badge>;
}

/**
 * 휴가 부여 관리 > [연차] 탭(#347). 서버: AnnualLeaveLedgerController(#346, LEAVE_GRANT_MANAGE, 세션 법인만).
 * 목록은 기본으로 보류·불일치·실패만 보여 주고(서버 ISSUES), 전체를 봐도 처리할 것이 먼저 온다.
 * 행을 누르면 연차 원장 상세(발생분별 발생·사용·소멸·잔여, 원장 행 시간순, 산정 기준)를 열고,
 * canWrite 면 오른쪽 [다시 반영]으로 한 사원만 다시 반영해 결과를 바로 보여 준다. 연차 일수는 고치지 않는다.
 */
export function AnnualLeaveTab({ api, toast, canWrite = true }: {
  api: AnnualLeaveLedgerApi; toast: (text: string) => void; canWrite?: boolean;
}) {
  const [filter, setFilter] = useState<SyncFilter>('ISSUES');
  const [page, setPage] = useState(0);
  const [reload, setReload] = useState(0);
  const [data, setData] = useState<SyncResultPage | null>(null);
  const [selected, setSelected] = useState<SyncResult | null>(null);
  const [ledger, setLedger] = useState<AnnualLedgerView | null>(null);
  const [ledgerError, setLedgerError] = useState<string | null>(null);
  const [ledgerReload, setLedgerReload] = useState(0);
  const [syncingEmp, setSyncingEmp] = useState<number | null>(null);
  const [justSynced, setJustSynced] = useState(false);

  const fail = useCallback((e: unknown) => toast(errText(e, '알 수 없는 오류가 발생했어요')), [toast]);
  useEffect(() => {
    let alive = true;
    setData(null);
    api.syncResults({ status: filter, page, size: PAGE_SIZE }).then((p) => { if (alive) setData(p); }, fail);
    return () => { alive = false; };
  }, [api, filter, page, reload, fail]);
  const empId = selected?.empId ?? null;
  useEffect(() => {
    if (empId === null) return undefined;
    let alive = true;
    setLedger(null);
    setLedgerError(null);
    api.ledger(empId).then((l) => { if (alive) setLedger(l); }, (e) => { if (alive) setLedgerError(errText(e, '연차 원장을 불러오지 못했어요')); });
    return () => { alive = false; };
  }, [api, empId, ledgerReload]);

  const pages = data ? Math.max(1, Math.ceil(data.total / data.size)) : 1;
  /** 지금 열려 있는 상세의 사원. 다시 반영 응답이 늦게 와도 그사이 닫거나 다른 사원을 열었으면 상세를 덮어쓰지 않는다. */
  const openEmp = useRef<number | null>(null);
  const open = (r: SyncResult) => { openEmp.current = r.empId; setJustSynced(false); setSelected(r); };
  const close = useCallback(() => { openEmp.current = null; setSelected(null); setJustSynced(false); }, []);
  const resync = async () => {
    if (!selected) return;
    const target = selected.empId;
    setSyncingEmp(target);
    try {
      const r = await api.sync(target);
      toast(`${r.empName} 연차를 다시 반영했어요: ${syncStatusBadge(r).text}`);
      setReload((n) => n + 1);
      if (openEmp.current === target) {
        setSelected(r);
        setJustSynced(true);
        setLedgerReload((n) => n + 1);
      }
    } catch (e) {
      fail(e);
    } finally {
      setSyncingEmp((cur) => (cur === target ? null : cur));
    }
  };
  const syncing = syncingEmp !== null && syncingEmp === selected?.empId;
  /** 서버는 발생일·행 순으로 주므로 화면에서 원장 날짜 순으로 다시 늘어놓는다. */
  const entries = ledger ? [...ledger.entries].sort((a, b) => a.entryDate.localeCompare(b.entryDate) || a.entryId - b.entryId) : [];
  /** 상세에 보여 줄 마지막 결과: 방금 다시 반영했으면 그 응답, 아니면 원장 조회의 lastSync. */
  const last = justSynced ? selected : ledger?.lastSync ?? selected;

  return (
    <>
      <AnnualLeaveCutoverCard api={api} toast={toast} canWrite={canWrite} onChanged={() => setReload((n) => n + 1)} />
      <Card i={2}>
        <CardHead
          title="연차 반영 결과"
          sub="매일 배치가 근로기준법 제60조로 계산해 연차 원장에 반영한 결과예요. 보류·불일치·실패를 먼저 보여 줘요"
          right={(
            <Actions label="연차 반영 결과 동작">
              <button className="glass pill" onClick={() => setReload((n) => n + 1)} aria-label="새로 고침"><LuRefreshCw /> 새로 고침</button>
            </Actions>
          )}
        />
        <p className="muted sm" role="note">{ANNUAL_GUIDE}</p>
        <div className="toolbar btn-row" style={{ flexWrap: 'wrap', marginTop: 12 }}>
          <select className="input" aria-label="반영 상태" value={filter} onChange={(e) => { setFilter(e.target.value as SyncFilter); setPage(0); }}>
            {SYNC_FILTERS.map((f) => <option key={f.value} value={f.value}>{f.label}</option>)}
          </select>
        </div>
        {data === null ? (
          <p className="muted code-empty">불러오는 중…</p>
        ) : data.rows.length === 0 ? (
          <p className="muted code-empty">{filter === 'ISSUES' ? '확인이 필요한 직원이 없어요' : '조건에 맞는 직원이 없어요'}</p>
        ) : (
          <div className="table-wrap">
            <table className="code-table table--cards" aria-label="연차 반영 결과">
              <thead><tr><th>사번</th><th>이름</th><th>상태</th><th>사유</th><th>실행일</th></tr></thead>
              <tbody>
                {data.rows.map((r) => (
                  <tr key={r.empId} tabIndex={0} style={{ cursor: 'pointer' }} aria-label={`${r.empName} 연차 원장 보기`}
                    onClick={() => open(r)} onKeyDown={(e) => { if (e.key === 'Enter') open(r); }}>
                    <td data-label="사번" className="num">{r.empNo}</td>
                    <td className="table__main">{r.empName}</td>
                    <td data-label="상태"><SyncBadge r={r} /></td>
                    <td data-label="사유">{syncReasons(r).map((s, i) => <div key={i} className="sm">{s}</div>)}</td>
                    <td data-label="실행일" className="num">{r.runDate}</td>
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

      <Modal open={selected !== null} onClose={close} title={selected ? `${selected.empName}(${selected.empNo}) 연차 원장` : '연차 원장'}>
        {selected !== null && (
          <div className="form-stack">
            {canWrite && (
              <Actions label="연차 원장 동작" primary={(
                <button className="btn btn--primary" disabled={syncing} onClick={() => { void resync(); }}>
                  <LuRotateCw /> {syncing ? '반영 중…' : '다시 반영'}
                </button>
              )} />
            )}
            {last && (
              <section aria-label="마지막 반영 결과">
                <h4>{justSynced ? '방금 다시 반영한 결과' : '마지막 반영 결과'}</h4>
                <p><SyncBadge r={last} /> <span className="muted sm">{last.runDate} · {last.updatedBy}</span></p>
                {syncReasons(last).length > 0 && (
                  <ul className="sm">{syncReasons(last).map((s, i) => <li key={i}>{s}</li>)}</ul>
                )}
              </section>
            )}
            <p className="muted sm">{ANNUAL_GUIDE}</p>
            {ledgerError ? <p className="badge badge--red" role="alert">{ledgerError}</p> : ledger === null ? <p className="muted">불러오는 중…</p> : (
              <>
                <p aria-label="연차 산정 기준"><b>연차 산정 기준</b> {basisText(entries)}</p>
                <h4>발생분별 잔여</h4>
                {ledger.accruals.length === 0 ? <p className="muted">발생분이 없어요</p> : (
                  <div className="table-wrap">
                    <table className="code-table table--cards" aria-label="연차 발생분별 잔여">
                      <thead><tr><th>발생일</th><th>종류</th><th>사용 기한</th><th>발생</th><th>사용</th><th>소멸</th><th>잔여</th></tr></thead>
                      <tbody>
                        {ledger.accruals.map((a) => (
                          <tr key={a.entryId}>
                            <td className="table__main num">{a.grantDate}</td>
                            <td data-label="종류">{accrualKindText(a.accrualKind)}{a.expiredOut && <> <Badge tone="amber">소멸</Badge></>}</td>
                            <td data-label="사용 기한" className="num">{a.lastUsableDate ?? ''}</td>
                            <td data-label="발생" className="num">{daysText(a.accrued)}</td>
                            <td data-label="사용" className="num">{daysText(a.used)}</td>
                            <td data-label="소멸" className="num">{daysText(a.expired)}</td>
                            <td data-label="잔여" className="num">{daysText(a.remaining)}</td>
                          </tr>
                        ))}
                      </tbody>
                    </table>
                  </div>
                )}
                <h4>원장 기록(시간순)</h4>
                {entries.length === 0 ? <p className="muted">원장 기록이 없어요</p> : (
                  <div className="table-wrap">
                    <table className="code-table table--cards" aria-label="연차 원장 기록">
                      <thead><tr><th>날짜</th><th>구분</th><th>발생분</th><th>일수</th><th>근거</th><th>메모</th></tr></thead>
                      <tbody>
                        {entries.map((e) => (
                          <tr key={e.entryId}>
                            <td className="table__main num">{e.entryDate}</td>
                            <td data-label="구분"><Badge tone={e.entryType === 'ACCRUAL' ? 'green' : 'amber'}>{ANNUAL_ENTRY_LABEL[e.entryType] ?? e.entryType}</Badge></td>
                            <td data-label="발생분">{e.accrualKind ? `${e.grantDate} ${accrualKindText(e.accrualKind)}` : ''}</td>
                            <td data-label="일수" className="num">{daysText(e.days)}</td>
                            <td data-label="근거">{e.legalBasis}</td>
                            <td data-label="메모">{e.inputNote ?? ''}</td>
                          </tr>
                        ))}
                      </tbody>
                    </table>
                  </div>
                )}
              </>
            )}
          </div>
        )}
      </Modal>
    </>
  );
}
