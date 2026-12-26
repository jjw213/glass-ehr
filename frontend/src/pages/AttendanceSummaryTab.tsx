import { useEffect, useMemo, useState, type FormEvent } from 'react';
import { LuDownload, LuLink, LuRefreshCw, LuScale, LuSearch, LuUpload } from 'react-icons/lu';
import { Actions, Badge, Card, CardHead, DateField, Modal, Segmented, ToggleLine } from '../components/ui';
import { EmployeeImportDialog, type ImportWording } from '../components/EmployeeImport';
import { ExternalAttendanceMaps } from '../components/ExternalAttendanceMaps';
import { ExternalAttendanceRecon } from '../components/ExternalAttendanceRecon';
import { externalAttendanceApi, type ExternalAttendanceApi } from '../api/externalAttendance';
import { minutesText } from '../api/attendanceClose';
import { saveFile } from '../api/employeeImport';
import {
  DAY_KIND_TEXT, OVERRIDE_ITEM_TEXT, monthRange, monthsBetween, overriddenCells,
  type Board, type BoardCell, type BoardQuery, type BulkResult, type BulkTarget, type DailySummaryApi, type EmpBoard, type SummaryCell, type SummaryDay,
} from '../api/dailySummaries';
import { canRecalculateWorkSummary } from '../nav';
import { useRevealScroll } from '../hooks/useRevealScroll';

const OVERRIDE_WORDING: ImportWording = {
  title: '근무 집계 수정 가져오기', unit: '칸', fileLabel: '근무 집계 수정 파일',
  undoNote: '가져온 수정은 날짜별 집계에서 칸마다 수정 취소해요.',
};
/** #356 외부 근태 가져오기. 확정하면 서버가 대상 기간 근무 집계를 다시 계산한다(마감 월 제외). */
const EXTERNAL_WORDING: ImportWording = {
  title: '외부 근태 가져오기', unit: '건', fileLabel: '외부 근태 파일',
  undoNote: '그 묶음으로 가져온 출퇴근 기록만 지우고 근무 집계를 다시 계산해요. 마감된 달이 걸린 묶음은 되돌릴 수 없어요.',
};

/**
 * 근태관리 > 근태 마감 > 근무 집계 탭 (#314). 저장된 일별 집계를 기간·부서(하위 포함)·사원 검색으로 보고, 엑셀(CSV)로 내려받고,
 * 법인 재직 사원 전체나 선택한 사원들을 계산한다.
 * - 조회 결과에 저장된 집계가 없으면 '계산하기', 있으면 '다시 계산'과 마지막 계산 시각을 보여 준다.
 * - 표의 선택 체크박스는 '선택한 사원' 모드에서만 보인다.
 * - 조회·내려받기는 EMP_READ_ALL(탭 자체 권한), 다시 계산은 EMP_WRITE 만 보인다(서버가 다시 막는다).
 * - 기간이 모두 마감된 달이면 다시 계산 버튼을 끄고 이유를 보여 준다. 일부만 마감이면 서버가 그 달을 건너뛰고 알려 준다.
 * - #315 담당자 수정: 표의 값은 유효 값(수정 값 우선)이다. 고친 칸은 색으로 표시하고, 다시 계산해 계산값이 수정 당시와
 *   달라졌으면 '계산값 변경됨'을 띄운다. 날짜별 집계에서 칸을 고치거나 수정 취소(사유 필수)하고, 엑셀로 한꺼번에 가져온다.
 *   마감된 근태 월은 고칠 수 없다(마감 후 수정 요청 흐름). 수정은 EMP_WRITE 만 보인다(서버가 다시 막는다).
 */
const TARGET_LABEL: Record<BulkTarget, string> = { ALL: '전체(법인 재직 사원)', SELECTED: '선택한 사원' };
const PAGE_SIZE = 10;
const TARGETS: BulkTarget[] = ['ALL', 'SELECTED'];
const mins = (m: number | null) => (m === null ? '—' : minutesText(m));
const at = (t: string | null) => (t ? t.replace('T', ' ').slice(0, 16) : '—');
const errText = (e: unknown, fallback: string) => (e instanceof Error ? e.message : fallback);
const monthText = (m: string) => `${Number(m.slice(0, 4))}년 ${Number(m.slice(5, 7))}월`;

export function AttendanceSummaryTab({ api, toast, permissions, month, external = externalAttendanceApi }: {
  api: DailySummaryApi; toast: (text: string) => void; permissions: readonly string[]; month: string;
  /** #356 외부 근태 가져오기·매핑. 가져오기·매핑 저장은 EMP_WRITE, 매핑 보기는 탭 권한(EMP_READ_ALL). */
  external?: ExternalAttendanceApi;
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
  // '날짜 보기'로 아래에 날짜별 목록이 열리면 그쪽으로 화면을 옮긴다
  const daysRef = useRevealScroll(open);
  const [selected, setSelected] = useState<Set<number>>(new Set());
  const [target, setTarget] = useState<BulkTarget>('ALL');
  const [running, setRunning] = useState(false);
  const [result, setResult] = useState<BulkResult | null>(null);
  const [exporting, setExporting] = useState(false);
  const [overriddenOnly, setOverriddenOnly] = useState(false);
  const [importOpen, setImportOpen] = useState(false);
  const [externalOpen, setExternalOpen] = useState(false);
  const [mapsOpen, setMapsOpen] = useState(false);
  const [reconOpen, setReconOpen] = useState(false);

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
  const allEmployees = board?.employees ?? [];
  const employees = overriddenOnly ? allEmployees.filter((e) => e.days.some((d) => d.overridden)) : allEmployees;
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
          right={(
            <Actions label="근무 집계 동작">
              <button type="button" className="btn btn--ghost" onClick={() => setMapsOpen(true)}><LuLink /> 외부 근태 매핑</button>
              {canRecalc && <button type="button" className="btn btn--ghost" onClick={() => setReconOpen(true)}><LuScale /> 외부 근태 대조</button>}
              {canRecalc && <button type="button" className="btn btn--ghost" onClick={() => setExternalOpen(true)}><LuUpload /> 외부 근태 가져오기</button>}
              {canRecalc && <button type="button" className="btn btn--ghost" onClick={() => setImportOpen(true)}><LuUpload /> 수정 엑셀 가져오기</button>}
              <button type="button" className="btn btn--ghost" onClick={() => void exportFile()} disabled={!!rangeError || exporting}><LuDownload /> 엑셀 내려받기</button>
            </Actions>
          )}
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
            <ToggleLine checked={includeSub} onChange={setIncludeSub} label="하위 부서 포함" />
            <ToggleLine checked={overriddenOnly} onChange={(v) => { setOverriddenOnly(v); setOpen(null); }} label="수정된 것만" />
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
                      <td data-label="이름" className="table__main">
                        {e.name}
                        {e.days.some((d) => d.overridden) && <> <Badge tone="blue">수정됨</Badge></>}
                        {e.days.some((d) => d.calcChanged) && <> <Badge tone="amber">계산값 변경됨</Badge></>}
                      </td>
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

      {open !== null && visibleEmployees.some((e) => e.empId === open) && (
        <div ref={daysRef} className="reveal-anchor">
          <DaysCard emp={visibleEmployees.find((e) => e.empId === open)!} overriddenOnly={overriddenOnly} canEdit={canRecalc}
            lockedMonths={locked} api={api} toast={toast} onChanged={() => setReload((n) => n + 1)} />
        </div>
      )}
      {canRecalc && (
        <EmployeeImportDialog api={api.overrideImport} open={importOpen} wording={OVERRIDE_WORDING} canUndo={false}
          onClose={() => setImportOpen(false)}
          onDone={(r) => { toast(`근무 집계 수정 ${r.created}칸을 가져왔어요`); setReload((n) => n + 1); }} />
      )}
      {canRecalc && (
        <EmployeeImportDialog api={external.importApi} open={externalOpen} wording={EXTERNAL_WORDING}
          onClose={() => setExternalOpen(false)} onUndone={() => setReload((n) => n + 1)}
          onDone={(r) => { toast(`외부 근태 ${r.created}건을 가져오고 근무 집계를 다시 계산했어요`); setReload((n) => n + 1); }} />
      )}
      <ExternalAttendanceMaps api={external} open={mapsOpen} onClose={() => setMapsOpen(false)} canEdit={canRecalc} />
      {canRecalc && <ExternalAttendanceRecon api={external} open={reconOpen} onClose={() => setReconOpen(false)} />}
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

const SOURCE_TEXT: Record<string, string> = { MANUAL: '수기', EXCEL: '엑셀' };
const cellNote = (c: SummaryCell) =>
  `${OVERRIDE_ITEM_TEXT[c.item]}: 계산값 ${minutesText(c.calcMinutes)} → 수정 값 ${mins(c.valueMinutes)} · 사유 ${c.reason ?? '—'} · `
  + `${c.by ?? '—'} ${at(c.at)}(${SOURCE_TEXT[c.source ?? ''] ?? '—'})${c.calcChanged ? ' · 계산값 변경됨' : ''}`;

/** 표의 한 칸. 고친 칸이면 색을 입히고, 계산값·수정 값·사유·수정자를 title 과 화면 읽기 문구로 보여 준다. */
function ValueCell({ day, cell, label, value }: { day: SummaryDay; cell: BoardCell; label: string; value: number | null }) {
  const cells = overriddenCells(day, cell);
  if (cells.length === 0) return <td data-label={label} className="num">{mins(value)}</td>;
  const note = cells.map(cellNote).join('\n');
  const changed = cells.some((c) => c.calcChanged);
  return (
    <td data-label={label} className={`num summary-cell--overridden${changed ? ' summary-cell--changed' : ''}`} title={note}>
      {mins(value)}<span className="sr-only"> (수정됨. {note})</span>
    </td>
  );
}

function DaysCard({ emp, overriddenOnly, canEdit, lockedMonths, api, toast, onChanged }: {
  emp: EmpBoard; overriddenOnly: boolean; canEdit: boolean; lockedMonths: string[]; api: DailySummaryApi; toast: (text: string) => void; onChanged: () => void;
}) {
  const [editing, setEditing] = useState<string | null>(null);
  const days = overriddenOnly ? emp.days.filter((d) => d.overridden) : emp.days;
  const editDay = emp.days.find((d) => d.date === editing) ?? null;
  return (
    <Card i={5}>
      <CardHead title={`${emp.name} (${emp.empNo}) 날짜별 집계`} sub={emp.days.length ? `${days.length}일` : '저장된 집계가 없어요. 다시 계산해 보세요'} />
      {days.length > 0 && <p className="sm muted" role="note">색칠된 칸은 담당자가 고친 값이에요(계산값보다 우선). 테두리 칸은 고친 뒤 계산값이 바뀌었어요.</p>}
      {days.length > 0 && (
        <div className="table-wrap">
          <table className="code-table table--cards" aria-label={`${emp.name} 날짜별 집계`}>
            <thead>
              <tr>
                <th>날짜</th><th>구분</th><th className="num">소정</th><th className="num">실근로</th><th className="num">연장</th><th className="num">야간</th><th className="num">휴일</th><th>계산 시각</th>
                {canEdit && <th />}
              </tr>
            </thead>
            <tbody>
              {days.map((d) => (
                <tr key={d.date}>
                  <td data-label="날짜" className="table__main">
                    {d.date}
                    {d.overridden && <> <Badge tone="blue">수정됨</Badge></>}
                    {d.calcChanged && <> <Badge tone="amber">계산값 변경됨</Badge></>}
                  </td>
                  <td data-label="구분">{DAY_KIND_TEXT[d.dayKind] ?? d.dayKind}{d.leaveKind ? ` · ${d.leaveKind}` : ''}</td>
                  <td data-label="소정" className="num">{mins(d.contractMinutes)}</td>
                  <ValueCell day={d} cell="worked" label="실근로" value={d.workedMinutes} />
                  <ValueCell day={d} cell="overtime" label="연장" value={d.overtimeMinutes} />
                  <ValueCell day={d} cell="night" label="야간" value={d.nightMinutes} />
                  <ValueCell day={d} cell="holiday" label="휴일" value={d.holidayMinutes} />
                  <td data-label="계산 시각">{at(d.calculatedAt)}</td>
                  {canEdit && (
                    <td>
                      <button type="button" className="btn btn--ghost" aria-label={`${d.date} 고치기`} onClick={() => setEditing(d.date)}>고치기</button>
                    </td>
                  )}
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
      {canEdit && editDay && (
        <OverrideModal emp={emp} day={editDay} locked={lockedMonths.includes(editDay.date.slice(0, 7))} api={api} toast={toast}
          onClose={() => setEditing(null)} onChanged={onChanged} />
      )}
    </Card>
  );
}

/** 한 날의 항목별 계산값·수정 값을 보고, 수정 값을 저장하거나 수정 취소(계산값으로 되돌림)한다. 사유는 둘 다 필수. */
function OverrideModal({ emp, day, locked, api, toast, onClose, onChanged }: {
  emp: EmpBoard; day: SummaryDay; locked: boolean; api: DailySummaryApi; toast: (text: string) => void; onClose: () => void; onChanged: () => void;
}) {
  const cells = day.items ?? [];
  const [item, setItem] = useState(cells[0]?.item ?? 'WORKED');
  const cur = cells.find((c) => c.item === item) ?? null;
  const [minutes, setMinutes] = useState('');
  const [reason, setReason] = useState('');
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const value = Number(minutes);
  const invalid = minutes.trim() === '' || !Number.isInteger(value) || value < 0 ? '값(분)을 0 이상의 정수로 써 주세요'
    : !reason.trim() ? '사유를 써 주세요' : null;

  const run = async (f: () => Promise<SummaryCell>, done: string) => {
    setBusy(true); setError(null);
    try { await f(); toast(done); setMinutes(''); setReason(''); onChanged(); } catch (e) { setError(errText(e, '저장하지 못했어요')); } finally { setBusy(false); }
  };
  const save = () => { if (!invalid) void run(() => api.setOverride({ empId: emp.empId, date: day.date, item, minutes: value, reason: reason.trim() }), '수정 값을 저장했어요'); };
  const cancel = () => { if (reason.trim()) void run(() => api.cancelOverride({ empId: emp.empId, date: day.date, item, reason: reason.trim() }), '계산값으로 되돌렸어요'); };

  return (
    <Modal open onClose={onClose} title={`${emp.name} ${day.date} 근무 집계 고치기`}>
      <ul className="summary-override-list sm" aria-label="항목별 값">
        {cells.map((c) => (
          <li key={c.item}>
            <strong>{OVERRIDE_ITEM_TEXT[c.item]}</strong> 계산값 {minutesText(c.calcMinutes)}
            {c.valueMinutes !== null && <> · <Badge tone="blue">수정 값 {minutesText(c.valueMinutes)}</Badge> {c.reason} · {c.by ?? '—'} {at(c.at)}</>}
            {c.calcChanged && <> <Badge tone="amber">계산값 변경됨</Badge></>}
          </li>
        ))}
      </ul>
      {locked ? (
        <p className="badge badge--amber summary-override-form" role="note">{monthText(day.date.slice(0, 7))} 근태가 마감돼 고칠 수 없어요. 마감 후 수정 요청을 내 주세요.</p>
      ) : (
        <div className="form summary-override-form">
          <label className="field">
            <span className="field__label">항목</span>
            <select className="input" aria-label="항목" value={item} onChange={(e) => setItem(e.target.value as SummaryCell['item'])}>
              {cells.map((c) => <option key={c.item} value={c.item}>{OVERRIDE_ITEM_TEXT[c.item]}</option>)}
            </select>
          </label>
          <label className="field">
            <span className="field__label">값(분)</span>
            <input className="input" aria-label="값(분)" inputMode="numeric" value={minutes} onChange={(e) => setMinutes(e.target.value)} placeholder={cur ? String(cur.valueMinutes ?? cur.calcMinutes) : ''} />
          </label>
          <label className="field">
            <span className="field__label">사유</span>
            <input className="input" aria-label="사유" value={reason} maxLength={500} onChange={(e) => setReason(e.target.value)} />
          </label>
          {error && <p className="badge badge--red" role="alert">{error}</p>}
          <Actions label="근무 집계 고치기 동작" finalClose
            primary={<button type="button" className="btn btn--primary" disabled={!!invalid || busy} onClick={save}>수정 저장</button>}>
            {cur?.valueMinutes != null && <button type="button" className="btn btn--ghost" disabled={!reason.trim() || busy} onClick={cancel}>수정 취소</button>}
          </Actions>
          {invalid && <p className="sm muted" role="note">{invalid}</p>}
        </div>
      )}
    </Modal>
  );
}
