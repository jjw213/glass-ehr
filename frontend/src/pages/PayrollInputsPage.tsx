import { useCallback, useEffect, useMemo, useState, type FormEvent } from 'react';
import { LuPlus, LuRefreshCw, LuShieldAlert } from 'react-icons/lu';
import { Actions, Badge, Card, CardHead, Modal, MoneyInput, MonthField, PageHead, Segmented, ToggleLine, cx } from '../components/ui';
import { EmpFilter } from '../components/EmpFilter';
import {
  INPUT_ITEMS, REASON_MAX, SOURCE_LABEL, STAGE_LABEL, UNIT_LABEL, dashMonth, itemLabel, payrollInputApi, sourceKind, validateManual, valueText,
  type AnnualLeaveCollectResult, type CollectResult, type InputItem, type ManualForm, type PayrollInputApi, type PayrollInputRow, type PeriodView, type SourceKind,
} from '../api/payrollInputs';
import type { EmployeeSummary } from '../api/employees';
import { itemsForMonth, KIND_LABEL, payItemApi, type PayItem, type PayItemApi } from '../api/payItems';
import { employeeSearchApi as defaultEmployeeSearchApi, type EmployeeSearchApi } from '../api/employeeSearch';
import { EmployeePicker } from '../components/EmployeePicker';
import { seoulToday } from '../api/employees';
import { visibleModules } from '../api/bootstrap';
import { canManagePayrollInputs, canScreen, moduleEnabled } from '../nav';
import { useData, useStore } from '../state/store';
import { EmployeeImportDialog, type ImportWording } from '../components/EmployeeImport';

const IMPORT_WORDING: ImportWording = {
  title: '급여 입력 일괄 업로드', unit: '건', fileLabel: '급여 입력 파일',
  undoNote: '되돌리면 그 파일로 넣은 값을 취소해요(마감된 귀속월은 되돌릴 수 없어요). 근태 마감·수기 입력 값은 그대로예요.',
};

/**
 * 급여관리 > 급여 입력 원장 (#302). 서버 `/api/payroll-inputs`(#216)와 같은 PAYROLL_CLOSE 권한. 서버가 다시 막는다(403).
 * 근태 마감 자동분·수기·소급 조정·보상휴가 기한 경과분을 귀속월별로 보고, 수기 입력·취소를 한다.
 * 급여 월이 확정(CONFIRMED) 이후면 서버가 409 로 막으므로 화면도 같은 기준(locked)으로 버튼을 끈다.
 */
export function PayrollInputsPage() {
  const { me } = useData();
  const { toast } = useStore();
  // 기능 권한 PAYROLL_CLOSE 와 화면 권한(#250, payrollInputs)을 함께 본다. 서버가 둘 다 다시 막는다.
  if (!canManagePayrollInputs(me.permissions) || !canScreen(me.screens, 'payrollInputs', 'VIEW')) {
    return (
      <>
        <PageHead title="급여 입력 원장" />
        <Card i={1}>
          <CardHead title="급여 담당자만 볼 수 있어요" sub="급여 마감 권한이 있는 계정으로 관리해요" right={<LuShieldAlert className="muted" />} />
        </Card>
      </>
    );
  }
  return <PayrollInputLedger api={payrollInputApi} toast={toast} attendanceLinked={moduleEnabled('attendance', visibleModules(me))}
    canWrite={canScreen(me.screens, 'payrollInputs', 'WRITE')} canDelete={canScreen(me.screens, 'payrollInputs', 'DELETE')} payItems={payItemApi} />;
}

const errText = (e: unknown, fallback: string) => (e instanceof Error ? e.message : fallback);
const VIEWS = ['목록', '사원별 합계'] as const;
type View = typeof VIEWS[number];
const LOCK_REASON = '급여가 확정된 달이라 입력·취소할 수 없어요. 바꾸려면 급여 단계를 확정 전으로 되돌려야 해요.';
const OUTCOME_LABEL: Record<string, string> = { INSERTED: '새로 넣음', REPLACED: '값 바뀜', UNCHANGED: '그대로', CANCELLED: '취소' };
const AUTO_NOTICE: Partial<Record<SourceKind, string>> = {
  ATTENDANCE: '근태 마감에서 자동으로 들어온 값이에요. 취소해도 근태를 되돌려 다시 마감하면 다시 계산돼요.',
  COMP_LEAVE: '보상휴가 기한 경과분 반영으로 들어온 값이에요. 반영 버튼을 다시 누르면 다시 들어올 수 있어요.',
};

const blankForm = (): ManualForm => ({ empId: '', itemCode: INPUT_ITEMS[0].code, retro: false, originalMonth: '', amount: '', quantity: '', reason: '' });

/** 'YYYY-MM' 의 한 달 전 */
const prevMonth = (m: string) => {
  const [y, mo] = m.split('-').map(Number);
  return mo === 1 ? `${y - 1}-12` : `${y}-${String(mo - 1).padStart(2, '0')}`;
};

function StageLine({ p, label }: { p: PeriodView | null | 'error'; label: string }) {
  if (p === null) return <p className="muted sm">{label} 단계를 불러오는 중이에요…</p>;
  if (p === 'error') return <p className="muted sm">{label} 단계를 확인할 수 없어요(권한이나 모듈 설정을 확인해 주세요)</p>;
  return (
    <p className="sm" aria-label={`${label} 단계`}>
      <span className="muted">{label} </span>
      {p.stages.map((s, i) => (
        <span key={s}>
          {i > 0 && <span className="muted"> → </span>}
          {s === p.stage ? <Badge tone={p.locked ? 'amber' : 'blue'}>{STAGE_LABEL[s] ?? s}</Badge> : <span className="muted">{STAGE_LABEL[s] ?? s}</span>}
        </span>
      ))}
    </p>
  );
}

/**
 * canWrite = 수기 입력·보상휴가 반영(화면 저장), canDelete = 취소(화면 삭제, 설계 3.4). 버튼 표시용이며 서버가 다시 막는다.
 * attendanceLinked = 고객사가 근태 모듈을 쓰는지(#287, 읽기 전용 포함 #430). 안 쓰거나 급여 월 응답이 연계 없음(근태 종료 뒤 달)이면 근태 월 단계를 부르지 않고 "근태 연계 없음"으로 보인다.
 * payItems = 급여항목 관리(#297). 귀속월 말일에 적용되는 사용 중인 지급·공제 항목을 금액 항목으로 더한다(서버가 다시 검사).
 */
export function PayrollInputLedger({
  api, toast, initialMonth, canWrite = true, canDelete = true, attendanceLinked = true, employeeSearchApi = defaultEmployeeSearchApi, payItems,
}: {
  api: PayrollInputApi; toast: (text: string) => void; initialMonth?: string; canWrite?: boolean; canDelete?: boolean; attendanceLinked?: boolean;
  employeeSearchApi?: EmployeeSearchApi; payItems?: PayItemApi;
}) {
  const [month, setMonth] = useState(initialMonth ?? seoulToday().slice(0, 7));
  const [showCancelled, setShowCancelled] = useState(false);
  const [rows, setRows] = useState<PayrollInputRow[] | null>(null);
  const [loadError, setLoadError] = useState<string | null>(null);
  const [payroll, setPayroll] = useState<PeriodView | null | 'error'>(null);
  const [attendance, setAttendance] = useState<PeriodView | null | 'error'>(null);
  // 근태를 쓰는(읽기 전용 포함) 고객사라도 근태 종료 뒤 달은 서버가 연계 없음으로 답한다(#430).
  const linked = attendanceLinked && !(payroll !== null && payroll !== 'error' && payroll.attendanceLinked === false);
  const [emps, setEmps] = useState<EmployeeSummary[]>([]);
  const [reload, setReload] = useState(0);
  const [view, setView] = useState<View>('목록');
  const [fEmp, setFEmp] = useState('');
  const [fItem, setFItem] = useState('');
  const [fSource, setFSource] = useState('');
  const [form, setForm] = useState<ManualForm | null>(null);
  const [formError, setFormError] = useState<string | null>(null);
  const [cancelling, setCancelling] = useState<PayrollInputRow | null>(null);
  const [cancelReason, setCancelReason] = useState('');
  const [cancelError, setCancelError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const [collected, setCollected] = useState<{ title: string; r: CollectResult | AnnualLeaveCollectResult } | null>(null);
  const [masterItems, setMasterItems] = useState<PayItem[]>([]);
  const [importing, setImporting] = useState(false);

  useEffect(() => {
    let alive = true;
    payItems?.list().then((r) => { if (alive) setMasterItems(r); }, () => { if (alive) setMasterItems([]); });
    return () => { alive = false; };
  }, [payItems]);

  /** 시스템 수량 항목 + 귀속월에 쓰는 급여항목(금액). 지난 행의 이름은 기간과 무관하게 마스터 이름으로 보인다. */
  const items = useMemo<InputItem[]>(() => [
    ...INPUT_ITEMS,
    ...itemsForMonth(masterItems, month).map((i) => ({ code: i.itemCode, label: `${i.itemName}(${KIND_LABEL[i.itemKind]})`, unit: null })),
  ], [masterItems, month]);
  const label = useCallback((code: string) =>
    items.find((i) => i.code === code)?.label ?? masterItems.find((i) => i.itemCode === code)?.itemName ?? itemLabel(code), [items, masterItems]);

  useEffect(() => {
    let alive = true;
    api.employees().then((e) => { if (alive) setEmps(e); }, () => { if (alive) setEmps([]); });
    return () => { alive = false; };
  }, [api]);

  useEffect(() => {
    let alive = true;
    setLoadError(null);
    api.list(month, showCancelled).then((r) => { if (alive) setRows(r); }, (e) => { if (alive) { setRows([]); setLoadError(errText(e, '원장을 불러오지 못했어요')); } });
    return () => { alive = false; };
  }, [api, month, showCancelled, reload]);

  useEffect(() => {
    let alive = true;
    setPayroll(null); setAttendance(null);
    api.period('PAYROLL_MONTH', month).then((p) => { if (alive) setPayroll(p); }, () => { if (alive) setPayroll('error'); });
    if (attendanceLinked) api.period('ATTENDANCE_MONTH', month).then((p) => { if (alive) setAttendance(p); }, () => { if (alive) setAttendance('error'); });
    return () => { alive = false; };
  }, [api, month, reload, attendanceLinked]);

  const empName = useCallback((id: number) => {
    const e = emps.find((x) => x.empId === id);
    return e ? `${e.name}(${e.empNo})` : `사원 ${id}`;
  }, [emps]);

  const locked = payroll !== null && payroll !== 'error' && payroll.locked;

  const filtered = useMemo(() => (rows ?? []).filter((r) =>
    (!fEmp || String(r.empId) === fEmp) && (!fItem || r.itemCode === fItem) && (!fSource || sourceKind(r) === fSource)), [rows, fEmp, fItem, fSource]);

  const empOptions = useMemo(() => [...new Set((rows ?? []).map((r) => r.empId))].sort((a, b) => a - b), [rows]);
  const empFilterItems = useMemo(() => empOptions.map((id) => {
    const e = emps.find((x) => x.empId === id);
    return { empId: id, empNo: e?.empNo ?? String(id), name: e?.name ?? empName(id) };
  }), [empOptions, emps, empName]);

  /** 사원별·항목별 합계(유효 행만). 항목 단위가 같은 값끼리 더한다. */
  const totals = useMemo(() => {
    const m = new Map<number, Map<string, { amount: number | null; quantity: number | null; unit: string | null }>>();
    for (const r of filtered) {
      if (r.status !== 'ACTIVE') continue;
      const byItem = m.get(r.empId) ?? new Map();
      const t = byItem.get(r.itemCode) ?? { amount: r.amount == null ? null : 0, quantity: r.quantity == null ? null : 0, unit: r.unit };
      if (r.amount != null) t.amount = (t.amount ?? 0) + r.amount;
      // 분수 일수(#426)는 표시용 합계만 소수로 더한다(급여 계산은 서버가 분수로 정확히 한다).
      if (r.quantity != null) t.quantity = (t.quantity ?? 0) + r.quantity / (r.quantityDen && r.quantityDen > 1 ? r.quantityDen : 1);
      byItem.set(r.itemCode, t);
      m.set(r.empId, byItem);
    }
    return [...m.entries()].sort((a, b) => a[0] - b[0]);
  }, [filtered]);

  const fail = (e: unknown, fallback: string) => {
    toast(errText(e, fallback));
    setReload((n) => n + 1);
  };

  const openForm = () => { setForm(blankForm()); setFormError(null); };

  const changeMonth = (nextMonth: string) => {
    if (!nextMonth || nextMonth === month) return;
    setRows(null);
    setLoadError(null);
    setCancelling(null);
    setCancelReason('');
    setCancelError(null);
    setCollected(null);
    setMonth(nextMonth);
  };

  const submitManual = async (e: FormEvent) => {
    e.preventDefault();
    if (!form) return;
    const req = validateManual(form, month, items);
    if (typeof req === 'string') { setFormError(req); return; }
    setBusy(true);
    try {
      await api.manual(req);
      setForm(null);
      toast('원장에 넣었어요');
      setReload((n) => n + 1);
    } catch (err) {
      setFormError(errText(err, '넣지 못했어요'));
    } finally { setBusy(false); }
  };

  const openCancel = (r: PayrollInputRow) => { setCancelling(r); setCancelReason(''); setCancelError(null); };

  const submitCancel = async (e: FormEvent) => {
    e.preventDefault();
    if (!cancelling) return;
    const reason = cancelReason.trim();
    if (!reason) { setCancelError('취소 사유를 적어 주세요'); return; }
    if (reason.length > REASON_MAX) { setCancelError(`사유는 ${REASON_MAX}자까지 적을 수 있어요`); return; }
    setBusy(true);
    try {
      await api.cancel(cancelling.inputId, reason);
      setCancelling(null);
      toast('취소했어요');
      setReload((n) => n + 1);
    } catch (err) {
      setCancelError(errText(err, '취소하지 못했어요'));
    } finally { setBusy(false); }
  };

  const collect = async () => {
    setBusy(true);
    try {
      const r = await api.collectCompLeave(month);
      setCollected({ title: '보상휴가 기한 경과분 반영', r });
      setReload((n) => n + 1);
    } catch (err) {
      fail(err, '보상휴가 기한 경과분을 반영하지 못했어요');
    } finally { setBusy(false); }
  };

  /** #426: 소멸 연차(근로기준법 제61조 촉진 완료분 제외)·퇴직 잔여 연차 일수를 원장에 넣는다. 금액은 급여 계산이 낸다. */
  const collectAnnual = async () => {
    setBusy(true);
    try {
      const r = await api.collectAnnualLeave(month);
      setCollected({ title: '연차 미사용 일수 반영', r });
      setReload((n) => n + 1);
    } catch (err) {
      fail(err, '연차 미사용 일수를 반영하지 못했어요');
    } finally { setBusy(false); }
  };

  const collectText = ({ title, r }: { title: string; r: CollectResult | AnnualLeaveCollectResult }) => {
    const parts = Object.entries(OUTCOME_LABEL).filter(([k]) => (r.outcomes[k] ?? 0) > 0).map(([k, l]) => `${l} ${r.outcomes[k]}건`);
    if (r.skippedPosted > 0) parts.push(`다른 달에 이미 반영 ${r.skippedPosted}건`);
    if ('promotionExempt' in r && r.promotionExempt > 0) parts.push(`사용 촉진 완료로 제외 ${r.promotionExempt}건(근로기준법 제61조)`);
    return `${title}(기준일 ${r.asOf}): ${parts.length ? parts.join(' · ') : '반영할 건이 없어요'}`;
  };

  const set = (patch: Partial<ManualForm>) => setForm((f) => (f ? { ...f, ...patch } : f));
  const formItem = form ? items.find((i) => i.code === form.itemCode) : undefined;

  return (
    <>
      <PageHead
        title="급여 입력 원장"
        sub="근태 마감 자동분·수기 입력·소급 조정을 귀속월별로 확인해요"
        right={<label className="field"><span className="field__label">귀속월</span><MonthField value={month} onChange={changeMonth} aria-label="귀속월" /></label>}
      />

      <Card i={1}>
        <CardHead
          title={`${month} 처리 단계`}
          right={
            <Actions primary={canWrite && <button type="button" className="btn btn--primary" disabled={locked || busy} onClick={openForm}><LuPlus /> 수기 입력</button>}>
              <button type="button" className="glass pill" onClick={() => setReload((n) => n + 1)} aria-label="새로고침"><LuRefreshCw /></button>
              {canWrite && <button type="button" className="glass pill" disabled={locked || busy} onClick={() => void collect()}>보상휴가 기한 경과분 반영</button>}
              {canWrite && <button type="button" className="glass pill" disabled={locked || busy} onClick={() => void collectAnnual()}>연차 미사용 일수 반영</button>}
              {canWrite && api.imports && <button type="button" className="glass pill" disabled={busy} onClick={() => setImporting(true)}>파일로 올리기</button>}
            </Actions>
          }
        />
        <StageLine p={payroll} label="급여" />
        {linked
          ? <StageLine p={attendance} label="근태" />
          : <p className="sm" role="note"><Badge>근태 연계 없음</Badge> <span className="muted">{attendanceLinked
            ? '근태 사용이 끝난 뒤의 달이라 엑셀·수기 입력분으로 급여를 계산해요'
            : '근태 모듈을 쓰지 않아 수기 입력분으로 급여를 계산해요'}</span></p>}
        {linked && attendance !== null && attendance !== 'error' && (
          <p className="sm">{attendance.stage === 'CLOSED'
            ? <Badge tone="green">근태 마감됨</Badge>
            : <><Badge tone="amber">근태 마감 전</Badge> <span className="muted">근태를 마감하면 연장·야간·휴일근로 분이 자동으로 들어와요</span></>}</p>
        )}
        {locked && <p className="badge badge--amber" role="note">{LOCK_REASON}</p>}
        {collected && <p className="sm" role="status">{collectText(collected)}</p>}
      </Card>

      <Card i={2}>
        <CardHead title="원장" sub={rows ? `${filtered.length}건` : '불러오는 중…'} right={<Segmented small options={VIEWS} value={view} onChange={setView} />} />
        <div className="toolbar btn-row" role="group" aria-label="필터">
          <EmpFilter emps={empFilterItems} value={fEmp ? Number(fEmp) : undefined} onChange={(id) => setFEmp(id == null ? '' : String(id))} />
          <select className="input" aria-label="항목 필터" value={fItem} onChange={(e) => setFItem(e.target.value)}>
            <option value="">항목 전체</option>
            {items.map((i) => <option key={i.code} value={i.code}>{i.label}</option>)}
          </select>
          <select className="input" aria-label="출처 필터" value={fSource} onChange={(e) => setFSource(e.target.value)}>
            <option value="">출처 전체</option>
            {(Object.keys(SOURCE_LABEL) as SourceKind[]).map((k) => <option key={k} value={k}>{SOURCE_LABEL[k]}</option>)}
          </select>
          {view === '목록' && (
            <ToggleLine checked={showCancelled} onChange={setShowCancelled} label="취소 건 보기" />
          )}
        </div>
        {loadError && <p className="badge badge--red" role="alert">{loadError}</p>}

        {view === '목록' ? (
          filtered.length === 0 ? <p className="muted code-empty">{rows ? '이 달 원장에 들어온 값이 없어요' : '불러오는 중이에요…'}</p> : (
            <div className="table-wrap">
              <table className="code-table table--cards" aria-label="원장 목록">
                <thead><tr><th>사원</th><th>항목</th><th>값</th><th>출처</th><th>근거</th><th>상태</th><th /></tr></thead>
                <tbody>
                  {filtered.map((r) => {
                    const kind = sourceKind(r);
                    return (
                      <tr key={r.inputId} className={cx(r.status === 'CANCELLED' && 'off')}>
                        <td className="table__main">{empName(r.empId)}</td>
                        <td data-label="항목">{label(r.itemCode)}</td>
                        <td data-label="값" className="num">{valueText(r)}</td>
                        <td data-label="출처">{SOURCE_LABEL[kind]}{kind === 'RETRO' && <span className="muted sm"> ({dashMonth(r.sourceRef)}분)</span>}</td>
                        <td data-label="근거">{r.reason ?? '—'}</td>
                        <td data-label="상태">
                          {r.status === 'ACTIVE' ? <Badge tone="green">유효</Badge> : <Badge>취소</Badge>}
                          {r.status === 'CANCELLED' && r.cancelReason && <span className="muted sm"> {r.cancelReason}</span>}
                        </td>
                        <td className="btn-row code-table__actions">
                          {r.status === 'ACTIVE' && canDelete && (
                            <button type="button" className="glass pill" disabled={locked || busy} title={locked ? LOCK_REASON : undefined} onClick={() => openCancel(r)}>취소</button>
                          )}
                        </td>
                      </tr>
                    );
                  })}
                </tbody>
              </table>
            </div>
          )
        ) : (
          totals.length === 0 ? <p className="muted code-empty">합계를 낼 유효한 값이 없어요</p> : (
            <div className="table-wrap">
              <table className="code-table table--cards" aria-label="사원별 합계">
                <thead><tr><th>사원</th><th>항목</th><th>합계</th></tr></thead>
                <tbody>
                  {totals.flatMap(([empId, byItem]) => [...byItem.entries()].map(([code, t]) => (
                    <tr key={`${empId}-${code}`}>
                      <td className="table__main">{empName(empId)}</td>
                      <td data-label="항목">{label(code)}</td>
                      <td data-label="합계" className="num">{valueText(t)}</td>
                    </tr>
                  )))}
                </tbody>
              </table>
            </div>
          )
        )}
      </Card>

      <Modal open={form !== null} onClose={() => setForm(null)} title="수기 입력">
        {form && (
          <form className="form" onSubmit={(e) => void submitManual(e)} noValidate aria-label="수기 입력">
            {/* #393: 사원이 많아도 이름·사번·부서로 서버에서 찾아 한 명을 고른다. */}
            <fieldset className="field">
              <legend className="field__label">사원</legend>
              <EmployeePicker label="사원" multiple={false} includeRetired api={employeeSearchApi}
                value={form.empId ? [Number(form.empId)] : []} onChange={(ids) => set({ empId: ids.length ? String(ids[0]) : '' })} />
            </fieldset>
            <label className="field">
              <span className="field__label">항목</span>
              <select className="input" value={form.itemCode} onChange={(e) => set({ itemCode: e.target.value })}>
                {items.map((i) => <option key={i.code} value={i.code}>{i.label}</option>)}
              </select>
            </label>
            <ToggleLine checked={form.retro} onChange={(v) => set({ retro: v, originalMonth: v ? prevMonth(month) : '' })} label="앞 달 소급 조정" />
            {form.retro && (
              <label className="field">
                <span className="field__label">원래 월</span>
                <MonthField value={form.originalMonth} max={prevMonth(month)} onChange={(v) => set({ originalMonth: v })} aria-label="원래 월" />
              </label>
            )}
            <div className="form__row">
              <label className="field">
                <span className="field__label">금액(원)</span>
                <MoneyInput allowNegative value={form.amount} onChange={(v) => set({ amount: v })} />
              </label>
              <label className="field">
                <span className="field__label">수량{formItem?.unit ? `(${UNIT_LABEL[formItem.unit] ?? formItem.unit})` : ''}</span>
                <input className="input" inputMode={formItem?.unit === 'DAY' ? 'decimal' : 'numeric'} value={form.quantity} onChange={(e) => set({ quantity: e.target.value })} />
              </label>
            </div>
            {formItem?.unit === 'DAY' && <p className="muted sm">일수는 1.5 같은 소수나 11/6 같은 분수로도 넣을 수 있어요(근태를 쓰지 않으면 연차 미사용 일수를 여기서 넣어요).</p>}
            <p className="muted sm">금액과 수량 중 항목에 맞는 하나만 입력해요. 같은 사원·항목·월의 수기 값이 있으면 새 값으로 바뀌어요.{form.retro ? ' 소급 조정은 음수(차감)도 넣을 수 있어요.' : ''}</p>
            <label className="field">
              <span className="field__label">근거</span>
              <textarea className="input" rows={3} maxLength={REASON_MAX} value={form.reason} onChange={(e) => set({ reason: e.target.value })} />
            </label>
            {formError && <p className="badge badge--red" role="alert">{formError}</p>}
            <div className="form__actions">
              <button type="button" className="btn btn--ghost" onClick={() => setForm(null)}>닫기</button>
              <button type="submit" className="btn btn--primary" disabled={busy}>넣기</button>
            </div>
          </form>
        )}
      </Modal>

      <Modal open={cancelling !== null} onClose={() => setCancelling(null)} title="원장 값 취소">
        {cancelling && (
          <form className="form" onSubmit={(e) => void submitCancel(e)} noValidate aria-label="원장 값 취소">
            <p className="sm">{empName(cancelling.empId)} · {label(cancelling.itemCode)} {valueText(cancelling)} ({SOURCE_LABEL[sourceKind(cancelling)]})을 취소할까요?</p>
            {AUTO_NOTICE[sourceKind(cancelling)] && <p className="muted sm" role="note">{AUTO_NOTICE[sourceKind(cancelling)]}</p>}
            <label className="field">
              <span className="field__label">취소 사유</span>
              <textarea className="input" rows={3} maxLength={REASON_MAX} value={cancelReason} onChange={(e) => setCancelReason(e.target.value)} />
            </label>
            {cancelError && <p className="badge badge--red" role="alert">{cancelError}</p>}
            <div className="form__actions">
              <button type="button" className="btn btn--ghost" onClick={() => setCancelling(null)}>닫기</button>
              <button type="submit" className="btn btn--primary" disabled={busy}>취소하기</button>
            </div>
          </form>
        )}
      </Modal>
      {importing && api.imports && (
        <EmployeeImportDialog api={api.imports} wording={IMPORT_WORDING} open canImport={canWrite} canUndo={canDelete}
          onClose={() => setImporting(false)} onUndone={() => setReload((n) => n + 1)}
          onDone={(r) => { toast(`${r.created}건을 올렸어요`); setImporting(false); setReload((n) => n + 1); }} />
      )}
    </>
  );
}
