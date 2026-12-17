import { useEffect, useMemo, useState, type FormEvent } from 'react';
import { LuDownload, LuRefreshCw, LuSearch } from 'react-icons/lu';
import { Badge, Card, CardHead, DateField, Segmented } from '../components/ui';
import { minutesText } from '../api/attendanceClose';
import { saveFile } from '../api/employeeImport';
import {
  DAY_KIND_TEXT, monthRange, monthsBetween,
  type Board, type BoardQuery, type BulkResult, type BulkTarget, type DailySummaryApi, type EmpBoard,
} from '../api/dailySummaries';
import { canRecalculateWorkSummary } from '../nav';

/**
 * 근태관리 > 근태 마감 > 근무 집계 탭 (#314). 저장된 일별 집계를 기간·부서(하위 포함)·사원 검색으로 보고, 엑셀(CSV)로 내려받고,
 * 법인 재직 사원 전체나 선택한 사원들을 계산한다.
 * - 조회 결과에 저장된 집계가 없으면 '계산하기', 있으면 '다시 계산'과 마지막 계산 시각을 보여 준다.
 * - 표의 선택 체크박스는 '선택한 사원' 모드에서만 보인다.
 * - 조회·내려받기는 EMP_READ_ALL(탭 자체 권한), 다시 계산은 EMP_WRITE 만 보인다(서버가 다시 막는다).
 * - 기간이 모두 마감된 달이면 다시 계산 버튼을 끄고 이유를 보여 준다. 일부만 마감이면 서버가 그 달을 건너뛰고 알려 준다.
 */
const TARGET_LABEL: Record<BulkTarget, string> = { ALL: '전체(법인 재직 사원)', SELECTED: '선택한 사원' };
const PAGE_SIZE = 10;
const TARGETS: BulkTarget[] = ['ALL', 'SELECTED'];
const mins = (m: number | null) => (m === null ? '—' : minutesText(m));
const at = (t: string | null) => (t ? t.replace('T', ' ').slice(0, 16) : '—');
const errText = (e: unknown, fallback: string) => (e instanceof Error ? e.message : fallback);
const monthText = (m: string) => `${Number(m.slice(0, 4))}년 ${Number(m.slice(5, 7))}월`;

export function AttendanceSummaryTab({ api, toast, permissions, month }: {
  api: DailySummaryApi; toast: (text: string) => void; permissions: readonly string[]; month: string;
}) {
  const canRecalc = canRecalculateWorkSummary(permissions);
  const [from, setFrom] = useState(() => monthRange(month).from);
  const [to, setTo] = useState(() => monthRange(month).to);
  const [deptId, setDeptId] = useState<number | null>(null);
  const [includeSub, setIncludeSub] = useState(true);
  const [search, setSearch] = useState('');
  const [q, setQ] = useState('');
  const [board, setBoard] = useState<Board | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [reload, setReload] = useState(0);
  const [pagination, setPagination] = useState<{ query: BoardQuery; page: number } | null>(null);
  const [open, setOpen] = useState<number | null>(null);
  const [selected, setSelected] = useState<Set<number>>(new Set());
  const [target, setTarget] = useState<BulkTarget>('ALL');
  const [running, setRunning] = useState(false);
  const [result, setResult] = useState<BulkResult | null>(null);
  const [exporting, setExporting] = useState(false);

  // 귀속월을 바꾸면 기간을 그 달로 되돌린다.
  useEffect(() => { const r = monthRange(month); setFrom(r.from); setTo(r.to); setResult(null); }, [month]);

  const rangeError = !from || !to ? '기간을 골라 주세요' : to < from ? '끝 날짜가 시작 날짜보다 앞이에요' : null;
  const query: BoardQuery = useMemo(() => ({ from, to, deptId, includeSub, q }), [from, to, deptId, includeSub, q]);

  useEffect(() => {
    if (rangeError) return;
    let alive = true;
    setError(null);
    api.board(query).then((b) => { if (alive) { setBoard(b); setSelected((s) => new Set([...s].filter((id) => b.employees.some((e) => e.empId === id)))); } },
      (e: unknown) => { if (alive) { setBoard(null); setError(errText(e, '근무 집계를 불러오지 못했어요')); } });
    return () => { alive = false; };
  }, [api, query, rangeError, reload]);

  const months = rangeError ? [] : monthsBetween(from, to);
  const locked = board?.lockedMonths ?? [];
  const allLocked = months.length > 0 && months.every((m) => locked.includes(m));
  const blockReason = rangeError
    ?? (allLocked ? `${locked.map(monthText).join('·')} 근태가 마감돼 계산할 수 없어요. 월 마감 탭에서 되돌린 뒤 계산해요.` : null)
    ?? (target === 'SELECTED' && selected.size === 0 ? '표에서 계산할 사원을 선택해 주세요' : null);
  const employees = board?.employees ?? [];
  // 조회 결과 안에서 가장 최근 계산 시각. 없으면 이 기간은 아직 계산한 적이 없다.
  const lastCalculatedAt = employees.reduce<string | null>(
    (latest, e) => e.days.reduce((l, d) => (d.calculatedAt && (!l || d.calculatedAt > l) ? d.calculatedAt : l), latest), null);
  const verb = lastCalculatedAt ? '다시 계산' : '계산하기';
  const picking = canRecalc && target === 'SELECTED';
  const pageCount = Math.max(1, Math.ceil(employees.length / PAGE_SIZE));
  const page = Math.min(pagination?.query === query ? pagination.page : 1, pageCount);
  const pageStart = (page - 1) * PAGE_SIZE;
  const visibleEmployees = employees.slice(pageStart, pageStart + PAGE_SIZE);
  const changePage = (nextPage: number) => {
    setPagination({ query, page: nextPage });
    setOpen(null);
  };

  const toggle = (id: number) => setSelected((s) => { const n = new Set(s); if (n.has(id)) n.delete(id); else n.add(id); return n; });
  const toggleAll = () => setSelected((s) => (s.size === employees.length ? new Set() : new Set(employees.map((e) => e.empId))));

  const submitSearch = (e: FormEvent) => { e.preventDefault(); setQ(search); };

  const recalc = async () => {
    if (blockReason || running) return;
    setRunning(true); setResult(null);
    try {
      const r = await api.recalculateBulk({ target, empIds: target === 'SELECTED' ? [...selected] : [], from, to });
      setResult(r);
      toast(`계산했어요: 처리 ${r.processed}명 · 실패 ${r.failed}명 · 건너뜀 ${r.skipped}명`);
      setReload((n) => n + 1);
    } catch (e) {
      toast(errText(e, '계산하지 못했어요'));
    } finally {
      setRunning(false);
    }
  };

  const exportFile = async () => {
    if (rangeError || exporting) return;
    setExporting(true);
    try { saveFile(await api.exportBoard(query)); } catch (e) { toast(errText(e, '내려받지 못했어요')); } finally { setExporting(false); }
  };

  return (
    <>
      <Card i={2}>
        <CardHead
          title="근무 집계"
          sub="저장된 일별 집계를 사원별로 봐요"
          right={<button type="button" className="btn btn--ghost" onClick={() => void exportFile()} disabled={!!rangeError || exporting}><LuDownload /> 엑셀 내려받기</button>}
        />
        <form className="form" onSubmit={submitSearch} aria-label="근무 집계 조건">
          <div className="form__row">
            <label className="field"><span className="field__label">시작일</span><DateField value={from} onChange={setFrom} max={to || undefined} /></label>
            <label className="field"><span className="field__label">끝일</span><DateField value={to} onChange={setTo} min={from || undefined} /></label>
          </div>
          <div className="form__row">
            <label className="field">
              <span className="field__label">부서</span>
              <select className="input" aria-label="부서" value={deptId ?? ''} onChange={(e) => setDeptId(e.target.value ? Number(e.target.value) : null)}>
                <option value="">전체 부서</option>
                {(board?.depts ?? []).map((d) => <option key={d.deptId} value={d.deptId}>{d.name}</option>)}
              </select>
            </label>
            <label className="field">
              <span className="field__label">사원 검색</span>
              <span className="attendance-employee-search">
                <LuSearch aria-hidden="true" />
                <input className="input" type="search" value={search} onChange={(e) => setSearch(e.target.value)} placeholder="사번·이름" />
              </span>
            </label>
          </div>
          <div className="btn-row">
            <label className="check"><input type="checkbox" checked={includeSub} onChange={(e) => setIncludeSub(e.target.checked)} /> 하위 부서 포함</label>
            <button type="submit" className="btn btn--primary">찾기</button>
          </div>
        </form>
        {rangeError && <p className="badge badge--red" role="alert">{rangeError}</p>}
        {error && <p className="badge badge--red" role="alert">{error}</p>}
        {locked.length > 0 && <p className="sm muted" role="note">마감된 달: {locked.map(monthText).join(', ')}</p>}
      </Card>

      {canRecalc && (
        <Card i={3}>
          <CardHead title="집계 계산" sub="출퇴근·휴가·근무유형이 바뀐 뒤 집계를 새로 계산해요" />
          <div className="form attendance-recalculate">
            <Segmented options={TARGETS.map((t) => TARGET_LABEL[t])} value={TARGET_LABEL[target]} onChange={(l) => setTarget(TARGETS.find((t) => TARGET_LABEL[t] === l)!)} small />
            <p className="sm">
              {target === 'ALL' ? `${from} ~ ${to}에 재직한 법인 사원 모두` : `선택한 사원 ${selected.size}명`}을 계산해요.
              {!allLocked && locked.length > 0 && <> 마감된 {locked.map(monthText).join('·')}은 건너뛰어요.</>}
            </p>
            <p className="sm muted">{lastCalculatedAt ? `마지막 계산: ${at(lastCalculatedAt)}` : '이 기간은 아직 계산한 적이 없어요'}</p>
            <button type="button" className="btn btn--primary" onClick={() => void recalc()} disabled={!!blockReason || running}>
              <LuRefreshCw /> {running ? '계산하는 중…' : target === 'SELECTED' ? `선택한 ${selected.size}명 ${verb === '계산하기' ? '계산' : verb}` : verb}
            </button>
            {blockReason && <p className="muted sm" role="note">{blockReason}</p>}
            {result && <BulkResultView r={result} />}
          </div>
        </Card>
      )}

      <Card i={4}>
        <CardHead title="사원별 합계" sub={board ? `${employees.length}명 · ${from} ~ ${to}` : '불러오는 중…'} />
        {board && employees.length === 0 && <p className="muted sm">조건에 맞는 사원이 없어요</p>}
        {employees.length > 0 && (
          <>
            <div className="table-wrap">
              <table className="code-table table--cards" aria-label="사원별 근무 합계">
                <thead>
                  <tr>
                    {picking && <th><input type="checkbox" aria-label="모두 선택" title="검색 결과의 사원 전체 선택" checked={selected.size === employees.length} onChange={toggleAll} /></th>}
                    <th>사번</th><th>이름</th><th>부서</th><th className="num">일수</th><th className="num">소정</th><th className="num">실근로</th>
                    <th className="num">연장</th><th className="num">야간</th><th className="num">휴일</th><th />
                  </tr>
                </thead>
                <tbody>
                  {visibleEmployees.map((e) => (
                    <tr key={e.empId}>
                      {picking && <td data-label="선택"><input type="checkbox" aria-label={`${e.name} 선택`} checked={selected.has(e.empId)} onChange={() => toggle(e.empId)} /></td>}
                      <td data-label="사번">{e.empNo}</td>
                      <td data-label="이름" className="table__main">{e.name}</td>
                      <td data-label="부서">{e.deptName ?? '—'}</td>
                      <td data-label="일수" className="num">{e.totals.days}</td>
                      <td data-label="소정" className="num">{mins(e.totals.contractMinutes)}</td>
                      <td data-label="실근로" className="num">{mins(e.totals.workedMinutes)}</td>
                      <td data-label="연장" className="num">{mins(e.totals.overtimeMinutes)}</td>
                      <td data-label="야간" className="num">{mins(e.totals.nightMinutes)}</td>
                      <td data-label="휴일" className="num">{mins(e.totals.holidayMinutes)}</td>
                      <td><button type="button" className="btn btn--ghost" onClick={() => setOpen(open === e.empId ? null : e.empId)}>{open === e.empId ? '날짜 닫기' : '날짜 보기'}</button></td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
            {pageCount > 1 && (
              <nav className="attendance-summary-pagination" aria-label="사원별 합계 페이지">
                <span className="sm muted" aria-live="polite">{pageStart + 1}–{pageStart + visibleEmployees.length}명 / 총 {employees.length}명</span>
                <div className="btn-row">
                  <button type="button" className="btn btn--ghost" disabled={page === 1} onClick={() => changePage(page - 1)}>이전</button>
                  <button type="button" className="btn btn--ghost" disabled={page === pageCount} onClick={() => changePage(page + 1)}>다음</button>
                </div>
              </nav>
            )}
          </>
        )}
      </Card>

      {open !== null && visibleEmployees.some((e) => e.empId === open) && <DaysCard emp={visibleEmployees.find((e) => e.empId === open)!} />}
    </>
  );
}

function BulkResultView({ r }: { r: BulkResult }) {
  return (
    <div role="status" aria-label="계산 결과">
      <p className="sm">
        대상 {r.targets}명 · <Badge tone="green">처리 {r.processed}명</Badge> <Badge tone={r.failed ? 'red' : 'neutral'}>실패 {r.failed}명</Badge>{' '}
        <Badge tone={r.skipped ? 'amber' : 'neutral'}>건너뜀 {r.skipped}명</Badge>
      </p>
      {r.skippedMonths.length > 0 && <p className="sm muted">마감돼 건너뛴 달: {r.skippedMonths.map(monthText).join(', ')}</p>}
      {r.failures.length > 0 && (
        <ul className="sm" aria-label="실패한 사원">{r.failures.map((f) => <li key={f.empId}>{f.empNo} {f.name}: {f.reason}</li>)}</ul>
      )}
      {r.failed > r.failures.length && <p className="sm muted">실패 {r.failed - r.failures.length}명 더 있어요</p>}
      {r.skips.length > 0 && (
        <ul className="sm muted" aria-label="건너뛴 사원">{r.skips.map((f) => <li key={f.empId}>{f.empNo} {f.name}: {f.reason}</li>)}</ul>
      )}
    </div>
  );
}

function DaysCard({ emp }: { emp: EmpBoard }) {
  return (
    <Card i={5}>
      <CardHead title={`${emp.name} (${emp.empNo}) 날짜별 집계`} sub={emp.days.length ? `${emp.days.length}일` : '저장된 집계가 없어요. 다시 계산해 보세요'} />
      {emp.days.length > 0 && (
        <div className="table-wrap">
          <table className="code-table table--cards" aria-label={`${emp.name} 날짜별 집계`}>
            <thead>
              <tr><th>날짜</th><th>구분</th><th className="num">소정</th><th className="num">실근로</th><th className="num">연장</th><th className="num">야간</th><th className="num">휴일</th><th>계산 시각</th></tr>
            </thead>
            <tbody>
              {emp.days.map((d) => (
                <tr key={d.date}>
                  <td data-label="날짜" className="table__main">{d.date}</td>
                  <td data-label="구분">{DAY_KIND_TEXT[d.dayKind] ?? d.dayKind}{d.leaveKind ? ` · ${d.leaveKind}` : ''}</td>
                  <td data-label="소정" className="num">{mins(d.contractMinutes)}</td>
                  <td data-label="실근로" className="num">{mins(d.workedMinutes)}</td>
                  <td data-label="연장" className="num">{mins(d.overtimeMinutes)}</td>
                  <td data-label="야간" className="num">{mins(d.nightMinutes)}</td>
                  <td data-label="휴일" className="num">{mins(d.holidayMinutes)}</td>
                  <td data-label="계산 시각">{at(d.calculatedAt)}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
    </Card>
  );
}
