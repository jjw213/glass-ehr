import { useEffect, useState, type FormEvent } from 'react';
import { LuPlus, LuRefreshCw, LuShieldAlert } from 'react-icons/lu';
import { Actions, Badge, Card, CardHead, DateField, Modal, MoneyInput, MonthField, PageHead, Segmented, ToggleLine } from '../components/ui';
import { ProgressDialog } from '../components/ui/ProgressDialog';
import { ApiError } from '../api/types';
import { TargetRuleEditor } from '../components/TargetRuleEditor';
import { PayOpeningCard } from '../components/PayOpeningCard';
import { PayLedgerPanel } from '../components/PayLedgerPanel';
import { PayResultList, type AdjustTarget } from '../components/PayResultList';
import { PayTransferPanel } from '../components/PayTransferPanel';
import { PayJournalPanel } from '../components/PayJournalPanel';
import { payJournalApi } from '../api/payJournals';
import { PaySlipPanel } from '../components/PaySlipPanel';
import { PayExtReconPanel } from '../components/PayExtReconPanel';
import { payExtResultApi, type PayExtResultApi } from '../api/payExtResults';
import { PayRetroPanel } from '../components/PayRetroPanel';
import { payRetroApi, type PayRetroApi } from '../api/payRetro';
import { downloadArchive, saveFile } from '../api/employeeImport';
import { useReadOnly } from '../state/readOnly';
import { payOpeningApi } from '../api/payOpening';
import { payslipApi, type PayslipApi } from '../api/payslips';
import {
  ADJUST_REASON_MAX, CALC_MODE_LABEL, autoRunName, RUN_KIND_LABEL, STAGE_LABEL, addMonths, monthEnd, payRunApi, validateAdjust, validatePayRun,
  type CalcAdjustment, isInsuranceAdjust,
  type CalcResult, type PayRun, type PayRunApi, type PayRunDetail, type PayRunSave, type RunKind, type PayJob, type PayOperation,
} from '../api/payRuns';
import { EMPTY_TARGET_RULE } from '../api/targetRules';
import { seoulToday } from '../api/employees';
import { canManagePayrollInputs, canScreen, optionEnabled } from '../nav';
import { useData, useStore } from '../state/store';

/**
 * 급여관리 > 급여 차수 (#416). 서버 `/api/pay-runs` 와 같은 PAYROLL_CLOSE + 화면 권한(payRuns). 되돌리기는
 * PAYROLL_CLOSE_REVERT. 정기 차수 단계는 급여 월과 함께 움직이고(설계 3.3 D4), 상여·기타 차수는 자기 단계만 가진다.
 * 은행이체 탭은 옵션을 켠 확정 이후 차수에서만 열고 계좌 끝 네 자리만 보인다. 실제 차단은 서버가 한다.
 */
export function PayRunsPage() {
  const { me } = useData();
  const { toast } = useStore();
  const readOnly = !!useReadOnly();
  const [openingReload, setOpeningReload] = useState(0);
  if (!canManagePayrollInputs(me.permissions) || !canScreen(me.screens, 'payRuns', 'VIEW')) {
    return (
      <>
        <PageHead title="급여 차수" />
        <Card i={1}>
          <CardHead title="급여 담당자만 볼 수 있어요" sub="급여 마감 권한이 있는 계정으로 관리해요" right={<LuShieldAlert className="muted" />} />
        </Card>
      </>
    );
  }
  const canWrite = !readOnly && canScreen(me.screens, 'payRuns', 'WRITE');
  const jobKey = JSON.stringify(['payRuns.jobId', me.enterCd, me.homeEnterCd, me.loginId]);
  const canDelete = canScreen(me.screens, 'payRuns', 'DELETE');
  return (
    <>
      <PayRunManager key={jobKey} jobKey={jobKey} api={payRunApi} toast={toast} canWrite={canWrite} canDelete={canDelete}
        bankTransfer={optionEnabled('payroll.bank_transfer', me.options ?? [], me.modules)}
        canRevert={me.permissions.includes('PAYROLL_CLOSE_REVERT')} onStartMonthSaved={() => setOpeningReload((n) => n + 1)} />
      {/* #422: 급여 준비 순서 안내와 중간 구독 기초 데이터 가져오기. 시작 월을 저장하면 다시 조회한다. */}
      {!readOnly && <PayOpeningCard api={payOpeningApi} canWrite={canWrite} canDelete={canDelete} reloadKey={openingReload} />}
    </>
  );
}

const errText = (e: unknown, fallback: string) => (e instanceof Error ? e.message : fallback);
const TABS = ['대상자', '점검', '계산 결과', '급여대장', '명세서', '은행이체', '전표', '외부 대조', '임금 소급', '단계 이력'] as const;
type Tab = typeof TABS[number];
const STAGE_TONE = { INPUT: undefined, CALCULATED: 'blue', CONFIRMED: 'amber', PAID: 'green' } as const;
/** 편집 창. id 가 null 이면 새 차수. useRule 이 꺼져 있으면 대상자 조건 없음(귀속월 재직자 전체). */
interface Editing { id: number | null; form: PayRunSave; useRule: boolean }

export function PayRunManager({ api, bankTransfer = false, jobKey = 'payRuns.jobId', slipApi = payslipApi, extApi = payExtResultApi, retroApi = payRetroApi, toast, canWrite = true, canDelete = true, canRevert = false, today, onStartMonthSaved }: {
  bankTransfer?: boolean; jobKey?: string; api: PayRunApi; toast: (text: string) => void; canWrite?: boolean; canDelete?: boolean; canRevert?: boolean; today?: string;
  slipApi?: PayslipApi;
  /** 외부 결과 대조(#423) API. 테스트에서 바꿔 끼운다. */
  extApi?: PayExtResultApi;
  /** 임금 인상 소급(#511) API. 테스트에서 바꿔 끼운다. */
  retroApi?: PayRetroApi;
  /** 시작 귀속월 저장 성공 뒤 호출(#422: 같은 화면의 준비 순서 안내를 다시 조회). */
  onStartMonthSaved?: () => void;
}) {
  const archiveOnly = !!useReadOnly();
  const [ledgerId, setLedgerId] = useState<number | null>(null);
  const [password, setPassword] = useState('');
  const [exporting, setExporting] = useState(false);
  const day = today ?? seoulToday();
  const [runs, setRuns] = useState<PayRun[] | null>(null);
  const [startMonth, setStartMonth] = useState<string | null>(null);
  const [loadError, setLoadError] = useState<string | null>(null);
  const [reload, setReload] = useState(0);
  const [selected, setSelected] = useState<PayRunDetail | null>(null);
  const [selectedTab, setTab] = useState<Tab>('대상자');
  const showTransfer = bankTransfer && (selected?.stage === 'CONFIRMED' || selected?.stage === 'PAID');
  // #511: 임금 소급은 우리 계산 정기 차수에만 반영한다(기타 차수 반영은 후속).
  const showRetro = selected?.runKind === 'REGULAR' && selected?.calcMode === 'INTERNAL';
  // #515: 전표는 확정·지급 차수만(서버도 막는다).
  const showJournal = selected?.stage === 'CONFIRMED' || selected?.stage === 'PAID';
  const tab = (selectedTab === '은행이체' && !showTransfer) || (selectedTab === '전표' && !showJournal) || (selectedTab === '임금 소급' && !showRetro) ? '대상자' : selectedTab;
  const [editing, setEditing] = useState<Editing | null>(null);
  const [formError, setFormError] = useState<string | null>(null);
  const [settingOpen, setSettingOpen] = useState(false);
  const [settingMonth, setSettingMonth] = useState('');
  const [reverting, setReverting] = useState(false);
  const [reason, setReason] = useState('');
  const [deleting, setDeleting] = useState(false);
  const [saving, setBusy] = useState(false);
  const [job, setJob] = useState<PayJob | null>(null);
  const busy = saving || !!job;
  const [actionError, setActionError] = useState<string | null>(null);
  const [calc, setCalc] = useState<CalcResult | null>(null);
  const [calcReload, setCalcReload] = useState(0);
  const [showNotes, setShowNotes] = useState(false);
  // 차수 금액 조정(2026-12-30): 계산 결과의 항목 금액을 담당자가 고정. 저장 뒤 다시 계산해 반영한다.
  const [adjusts, setAdjusts] = useState<CalcAdjustment[]>([]);
  const [adjusting, setAdjusting] = useState<(AdjustTarget & { value: string; reason: string }) | null>(null);
  // 조회 기간(귀속월). 기본은 서버 기본과 같은 다음 달까지 최근 12개월. 범위 밖 차수도 기간을 바꿔 열 수 있다.
  const [range, setRange] = useState(() => {
    const to = addMonths(day.slice(0, 7), 1);
    return { from: addMonths(to, -12), to };
  });
  const rangeOk = /^\d{4}-\d{2}$/.test(range.from) && /^\d{4}-\d{2}$/.test(range.to) && range.from <= range.to;

  useEffect(() => {
    if (!rangeOk) return undefined;
    let alive = true;
    setLoadError(null);
    api.list(range.from, range.to).then((r) => { if (alive) setRuns(r); }, (e) => { if (alive) { setRuns([]); setLoadError(errText(e, '급여 차수를 불러오지 못했어요')); } });
    if (!archiveOnly) api.setting().then((s) => { if (alive) setStartMonth(s.startMonth); }, () => { if (alive) setStartMonth(null); });
    return () => { alive = false; };
  }, [api, reload, range.from, range.to, rangeOk, archiveOnly]);

  const exportPeriod = async () => {
    setExporting(true);
    try {
      const file = await downloadArchive('/pay-runs/archive?' + new URLSearchParams(range));
      saveFile(file);
      setPassword(file.password);
    } catch (e) {
      toast(errText(e, '급여 자료를 내려받지 못했어요'));
    } finally {
      setExporting(false);
    }
  };

  // 계산 결과는 탭을 열 때만 불러온다(금액 조회라 서버가 조회 로그를 남긴다).
  const selectedId = selected?.runId;
  useEffect(() => {
    if (tab !== '계산 결과' || selectedId == null) return undefined;
    let alive = true;
    api.results(selectedId).then((r) => { if (alive) setCalc(r); }, (e) => { if (alive) { setCalc(null); setActionError(errText(e, '계산 결과를 불러오지 못했어요')); } });
    setAdjusts([]);
    api.adjustments?.(selectedId).then((a) => { if (alive) setAdjusts(a); }, () => { if (alive) setAdjusts([]); });
    return () => { alive = false; };
  }, [api, tab, selectedId, calcReload]);

  /** 조정 저장(또는 취소) 뒤 바로 다시 계산해 결과에 반영한다. */
  const saveAdjust = async (e: FormEvent) => {
    e.preventDefault();
    if (!adjusting || !selected || !api.saveAdjustment) return;
    const err = validateAdjust({ amount: adjusting.value, reason: adjusting.reason });
    if (err) { setFormError(err); return; }
    setBusy(true);
    try {
      await api.saveAdjustment(selected.runId, { empId: adjusting.empId, itemCode: adjusting.itemCode, amount: Number(adjusting.value), reason: adjusting.reason.trim() });
      setAdjusting(null);
    } catch (ex) { setFormError(errText(ex, '조정을 저장하지 못했어요')); return; }
    finally { setBusy(false); }
    await recalcAfterAdjust(selected);
  };
  const removeAdjust = async (empId: number, itemCode: string) => {
    if (!selected || !api.removeAdjustment) return;
    setBusy(true);
    try { await api.removeAdjustment(selected.runId, empId, itemCode); }
    catch (ex) { setActionError(errText(ex, '조정을 취소하지 못했어요')); return; }
    finally { setBusy(false); }
    await recalcAfterAdjust(selected);
  };
  /** 조정 저장·취소는 계산 결과를 지우고 차수를 입력 단계로 돌릴 수 있다 → 현재 단계를 다시 읽어 맞는 작업을 요청한다. */
  const recalcAfterAdjust = async (run: PayRunDetail) => {
    const now = await api.detail(run.runId).catch(() => run);
    setSelected(now);
    await startJob(run.runId, now.stage === 'INPUT' ? 'CALCULATE' : 'RECALCULATE');
  };

  const refresh = () => setReload((n) => n + 1);
  // 새로 고침 도중 완료돼도 결과를 찾는다. 브라우저에는 작업 ID만 남긴다.
  useEffect(() => {
    if (archiveOnly || !canWrite) return;
    let alive = true;
    const resume = async () => {
      const id = sessionStorage.getItem(jobKey);
      if (id) {
        try { return await api.job(id); }
        catch (e) {
          if (!(e instanceof ApiError && e.status === 404)) throw e;
          if (alive) sessionStorage.removeItem(jobKey);
        }
      }
      return (await api.runningJobs())[0];
    };
    resume().then((active) => {
      if (alive && active) setJob((current) => current ?? active);
    }, (e) => { if (alive) setActionError(errText(e, '진행 중인 작업을 찾지 못했어요')); });
    return () => { alive = false; };
  }, [api, archiveOnly, canWrite, jobKey]);

  useEffect(() => {
    if (!job) return;
    sessionStorage.setItem(jobKey, job.jobId);
    if (job.status !== 'RUNNING') return;
    let alive = true;
    let timer: number;
    const poll = async () => {
      try {
        const current = await api.job(job.jobId);
        if (alive) setJob({ ...current });
      } catch (e) {
        if (!alive) return;
        if (e instanceof ApiError && (!e.status || e.status >= 500)) {
          timer = window.setTimeout(poll, 2000);
        } else {
          setJob({ ...job, status: 'FAILED', error: errText(e, '작업 상태를 확인하지 못했어요') });
        }
      }
    };
    timer = window.setTimeout(poll, 500);
    return () => { alive = false; window.clearTimeout(timer); };
  }, [api, job, jobKey]);

  const startJob = async (id: number, operation: PayOperation) => {
    setBusy(true);
    setActionError(null);
    try { setJob(await api.startJob(id, operation)); }
    catch (e) { setActionError(errText(e, '작업을 시작하지 못했어요')); }
    finally { setBusy(false); }
  };
  const dismissJob = async (finished: PayJob) => {
    sessionStorage.removeItem(jobKey);
    setJob(null);
    refresh();
    if (finished.status !== 'DONE') return;
    toast(finished.operation === 'CONFIRM' ? '확정 단계로 진행했어요' : '계산했어요');
    if (selectedId != null && selectedId !== finished.runId) return;
    setBusy(true);
    try {
      const updated = await api.detail(finished.runId);
      setSelected(updated);
      setCalc(null);
      setCalcReload((n) => n + 1);
      if (finished.operation !== 'CONFIRM') setTab('계산 결과');
    } catch (e) { toast(errText(e, '차수를 열지 못했어요')); }
    finally { setBusy(false); }
  };
  const open = async (id: number) => {
    setActionError(null);
    setCalc(null);
    try { setSelected(await api.detail(id)); } catch (e) { toast(errText(e, '차수를 열지 못했어요')); }
  };
  /** 상세에서 한 동작을 하고 결과로 바꾼다. 실패 문구는 상세 카드에 보인다. */
  const act = async (fn: () => Promise<PayRunDetail>, done: string) => {
    setBusy(true);
    setActionError(null);
    try {
      setSelected(await fn());
      // 명단 다시 불러오기 등은 서버 계산 결과를 지운다(대상자 삭제 → 결과 CASCADE). 화면의 이전 결과를 버리고 다시 조회한다.
      setCalc(null);
      setCalcReload((n) => n + 1);
      toast(done);
      refresh();
      return true;
    } catch (e) {
      setActionError(errText(e, '처리하지 못했어요'));
      return false;
    } finally { setBusy(false); }
  };

  const openNew = () => {
    const month = day.slice(0, 7);
    setEditing({ id: null, useRule: false, form: {
      payMonth: startMonth && month < startMonth ? startMonth : month, runKind: 'REGULAR', runName: '', payDate: '', calcMode: 'INTERNAL', targetRule: null,
    } });
    setFormError(null);
  };
  const openEdit = (r: PayRunDetail) => {
    setEditing({ id: r.runId, useRule: r.targetRule != null, form: {
      payMonth: r.payMonth, runKind: r.runKind, runName: r.runName, payDate: r.payDate, calcMode: r.calcMode, targetRule: r.targetRule,
    } });
    setFormError(null);
  };
  const set = (patch: Partial<PayRunSave>) => setEditing((e) => (e ? { ...e, form: { ...e.form, ...patch } } : e));

  const submit = async (e: FormEvent) => {
    e.preventDefault();
    if (!editing) return;
    const f: PayRunSave = { ...editing.form, runName: editing.form.runName.trim(), targetRule: editing.useRule ? editing.form.targetRule ?? EMPTY_TARGET_RULE : null };
    const err = validatePayRun(f, startMonth, editing.id === null, editing.id === null ? 'INTERNAL' : selected?.calcMode);
    if (err) { setFormError(err); return; }
    setBusy(true);
    try {
      const saved = editing.id === null ? await api.create(f) : await api.update(editing.id, f);
      setEditing(null);
      setSelected(saved);
      toast('저장했어요');
      // 조회 기간 밖 귀속월로 만들었으면 목록에 보이도록 기간을 넓힌다.
      if (rangeOk && (saved.payMonth < range.from || saved.payMonth > range.to)) {
        setRange((r) => ({ from: saved.payMonth < r.from ? saved.payMonth : r.from, to: saved.payMonth > r.to ? saved.payMonth : r.to }));
      }
      refresh();
    } catch (ex) {
      setFormError(errText(ex, '저장하지 못했어요'));
    } finally { setBusy(false); }
  };

  const saveSetting = async (e: FormEvent) => {
    e.preventDefault();
    if (!/^\d{4}-\d{2}$/.test(settingMonth)) { setFormError('급여 시작 귀속월을 골라 주세요'); return; }
    setBusy(true);
    try {
      const s = await api.saveSetting({ startMonth: settingMonth });
      setStartMonth(s.startMonth);
      onStartMonthSaved?.();
      setSettingOpen(false);
      toast('급여 시작 귀속월을 저장했어요');
    } catch (ex) {
      setFormError(errText(ex, '저장하지 못했어요'));
    } finally { setBusy(false); }
  };

  const confirmDelete = async () => {
    if (!selected) return;
    setBusy(true);
    try {
      await api.remove(selected.runId);
      setSelected(null);
      toast('삭제했어요');
      refresh();
    } catch (ex) {
      setActionError(errText(ex, '삭제하지 못했어요'));
    } finally { setDeleting(false); setBusy(false); }
  };

  const submitRevert = async (e: FormEvent) => {
    e.preventDefault();
    if (!selected) return;
    if (!reason.trim()) { setFormError('되돌리는 사유를 적어 주세요'); return; }
    const ok = await act(() => api.revert(selected.runId, selected.stage, reason.trim()), '한 단계 되돌렸어요');
    if (ok) setReverting(false);
  };

  const s = archiveOnly ? null : selected;
  const idx = s ? s.stages.indexOf(s.stage) : -1;
  const next = s && idx >= 0 && idx < s.stages.length - 1 ? s.stages[idx + 1] : null;
  // 정기 차수 입력 단계의 진행 버튼은 계산까지 한다(서버도 계산 결과 없이 계산 단계로 넘기지 않는다)
  const calcFirst = !!s && s.calcMode === 'INTERNAL' && s.runKind === 'REGULAR' && s.stage === 'INPUT' && next === 'CALCULATED';
  const prev = s && idx > 0 && s.stage !== 'PAID' ? s.stages[idx - 1] : null;
  const blocked = s?.stage === 'INPUT' && s.checks.some((c) => c.level === 'BLOCK');
  const f = editing?.form;

  return (
    <>
      <PageHead title="급여 차수" sub={archiveOnly ? '확정·지급한 급여대장만 열 수 있어요. 진행 중이던 차수는 그대로 보관해요.' : '급여를 지급하는 단위예요. 입력 → 계산 → 확정 → 지급 순서로 진행하고, 확정 뒤에는 고칠 수 없어요'} />
      {job && <ProgressDialog key={job.jobId} title={`급여 ${job.step}`} progress={job} onDismiss={() => void dismissJob(job)} />}
      <Card i={1}>
        <CardHead
          title="차수 목록"
          sub={archiveOnly ? '조회 기간의 확정 대장과 공개한 명세서를 내려받을 수 있어요' : startMonth ? `급여 시작 귀속월 ${startMonth}` : '급여 시작 귀속월을 먼저 정해 주세요'}
          right={
            <Actions primary={!archiveOnly && canWrite && <button type="button" className="btn btn--primary" disabled={busy || !startMonth} onClick={openNew}><LuPlus /> 신규 차수</button>}>
              <button type="button" className="glass pill" onClick={refresh} aria-label="새로고침"><LuRefreshCw /></button>
              <button type="button" className="glass pill" disabled={!rangeOk || exporting}
                title="조회 기간의 확정 급여대장 엑셀과 공개된 임금명세서 PDF" onClick={() => void exportPeriod()}>
                {exporting ? '급여 자료 만드는 중…' : '기간별 ZIP 내려받기'}
              </button>
              {!archiveOnly && canWrite && <button type="button" className="glass pill" disabled={busy}
                onClick={() => { setSettingMonth(startMonth ?? day.slice(0, 7)); setFormError(null); setSettingOpen(true); }}>시작 월 설정</button>}
            </Actions>
          }
        />
        <div className="toolbar btn-row" role="group" aria-label="조회 기간" style={{ flexWrap: 'wrap' }}>
          <MonthField aria-label="조회 시작 귀속월" value={range.from} onChange={(v) => setRange((r) => ({ ...r, from: v }))} />
          <span className="muted">~</span>
          <MonthField aria-label="조회 끝 귀속월" value={range.to} onChange={(v) => setRange((r) => ({ ...r, to: v }))} />
        </div>
        {!rangeOk && <p className="badge badge--red" role="alert">조회 시작 월이 끝 월보다 늦지 않게 골라 주세요</p>}
        {loadError && <p className="badge badge--red" role="alert">{loadError}</p>}
        <div className="section-stack">
          {(runs ?? []).length === 0 ? <p className="muted code-empty">{runs ? `${range.from} ~ ${range.to} 에 만든 차수가 없어요` : '불러오는 중이에요…'}</p> : (
            <div className="table-wrap">
              <table className="code-table table--cards" aria-label="급여 차수 목록">
                <thead><tr><th>귀속월·차수</th><th>종류</th><th>지급일</th><th>계산 방식</th><th>단계</th><th /></tr></thead>
                <tbody>
                  {(runs ?? []).map((r) => (
                    <tr key={r.runId}>
                      <td className="table__main">{r.payMonth} {r.runSeq}차 <span className="muted sm">{r.runName}</span></td>
                      <td data-label="종류">{RUN_KIND_LABEL[r.runKind]}</td>
                      <td data-label="지급일">{r.payDate}</td>
                      <td data-label="계산 방식">{CALC_MODE_LABEL[r.calcMode]}</td>
                      <td data-label="단계"><Badge tone={STAGE_TONE[r.stage]}>{STAGE_LABEL[r.stage]}</Badge></td>
                      <td className="btn-row code-table__actions">
                        <button type="button" className="glass pill" onClick={() => archiveOnly ? setLedgerId(r.runId) : void open(r.runId)}>열기</button>
                      </td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
          )}
        </div>
      </Card>

      <Modal open={!!password} onClose={() => setPassword('')} title="급여 자료 압축 암호">
        <div className="section-stack">
          <p>암호는 이 창에서만 볼 수 있어요. 닫기 전에 안전한 곳에 보관해 주세요.</p>
          <strong>{password}</strong>
        </div>
      </Modal>
      {archiveOnly && ledgerId != null && runs?.some((r) => r.runId === ledgerId) && (
        <Card i={2}>
          <CardHead title="급여대장" />
          <PayLedgerPanel key={ledgerId} api={api} runId={ledgerId} toast={toast} />
        </Card>
      )}
      {s && (
        <Card i={2}>
          <CardHead
            title={`${s.payMonth} ${s.runSeq}차 ${s.runName}`}
            sub={`${RUN_KIND_LABEL[s.runKind]} · 지급일 ${s.payDate} · ${CALC_MODE_LABEL[s.calcMode]}${s.externalBatchId ? ` · 출처 외부 묶음 #${s.externalBatchId}` : ''}${s.runKind === 'REGULAR' ? ' · 급여 월과 함께 진행' : ''}`}
            right={
              <Actions primary={canWrite && next && (calcFirst ? (
                <button type="button" className="btn btn--primary" disabled={busy || blocked} onClick={() => void startJob(s.runId, 'CALCULATE')}>
                  계산하기
                </button>
              ) : (
                <button type="button" className="btn btn--primary" disabled={busy || blocked}
                  onClick={() => next === 'CONFIRMED' ? void startJob(s.runId, 'CONFIRM')
                    : void act(() => api.advance(s.runId, s.stage), `${STAGE_LABEL[next]} 단계로 진행했어요`)}>
                  {STAGE_LABEL[next]}(으)로 진행
                </button>
              ))}>
                {canRevert && prev && <button type="button" className="glass pill" disabled={busy}
                  onClick={() => { setReason(''); setFormError(null); setReverting(true); }}>되돌리기</button>}
                {canWrite && s.editable && <button type="button" className="glass pill" disabled={busy}
                  onClick={() => void act(() => api.reloadTargets(s.runId), '대상자 명단을 다시 불러왔어요')}>명단 다시 불러오기</button>}
                {canWrite && s.calcMode === 'INTERNAL' && s.runKind === 'REGULAR' && s.stage === 'CALCULATED' && <button type="button" className="glass pill" disabled={busy}
                  onClick={() => void startJob(s.runId, 'RECALCULATE')}>다시 계산</button>}
                {canWrite && s.editable && <button type="button" className="glass pill" disabled={busy} onClick={() => openEdit(s)}>수정</button>}
                {canDelete && s.editable && <button type="button" className="glass pill" disabled={busy} onClick={() => setDeleting(true)}>삭제</button>}
              </Actions>
            }
          />
          <div className="section-stack">
            <ol className="stage-flow" aria-label="단계">
              {s.stages.map((st) => (
                <li key={st}><Badge tone={st === s.stage ? STAGE_TONE[st] ?? 'blue' : undefined}>{STAGE_LABEL[st]}{st === s.stage ? ' (현재)' : ''}</Badge></li>
              ))}
            </ol>
            {!s.editable && <p className="muted sm" role="note">입력 단계가 아니라 차수·대상자를 고칠 수 없어요. 고치려면 되돌리기 권한자가 사유를 적어 입력 단계로 되돌려야 해요.</p>}
            {canWrite && (s.editable || s.stage === 'CALCULATED') && <p className="muted sm">계산 방식은 외부 대조 탭에서 묶음과 함께 바꿀 수 있어요.</p>}
            {actionError && <p className="badge badge--red" role="alert">{actionError}</p>}
            <Segmented small scroll options={TABS.filter((t) => (t !== '은행이체' || showTransfer) && (t !== '전표' || showJournal) && (t !== '임금 소급' || showRetro))} value={tab} onChange={setTab} label="차수 상세 탭" />
            {tab === '대상자' && (s.targets.length === 0 ? <p className="muted code-empty">대상자 명단이 비어 있어요</p> : (
              <div className="table-wrap">
                <p className="muted sm">{s.targetCount}명 · 불러온 시각 {s.targetsLoadedAt?.replace('T', ' ').slice(0, 16) ?? '—'}</p>
                <table className="code-table table--cards" aria-label="대상자 명단">
                  <thead><tr><th>사원</th><th>입사일</th><th>퇴사일</th><th>표시</th></tr></thead>
                  <tbody>
                    {s.targets.map((t) => (
                      <tr key={t.empId}>
                        <td className="table__main">{t.name ?? '—'} <span className="muted sm">{t.empNo ?? ''}</span></td>
                        <td data-label="입사일">{t.hireDate}</td>
                        <td data-label="퇴사일">{t.retireDate ?? ''}</td>
                        <td data-label="표시" className="btn-row">
                          {t.joined && <Badge tone="blue">당월 입사</Badge>}
                          {t.retired && <Badge tone="amber">당월 퇴사</Badge>}
                          {t.onLeave && <Badge tone="amber">휴직</Badge>}
                        </td>
                      </tr>
                    ))}
                  </tbody>
                </table>
              </div>
            ))}
            {tab === '점검' && (s.checks.length === 0 ? <p className="muted code-empty">빠진 정보가 없어요</p> : (
              <ul className="section-stack check-list notice-list" aria-label="점검 결과">
                {s.checks.map((c) => (
                  <li key={c.code}><Badge tone={c.level === 'BLOCK' ? 'red' : 'amber'}>{c.level === 'BLOCK' ? '진행 막음' : '경고'}</Badge> {c.message}</li>
                ))}
              </ul>
            ))}
            {tab === '계산 결과' && (!calc || calc.calcVersion == null ? <p className="muted code-empty">{calc ? '아직 계산하지 않았어요' : '불러오는 중이에요…'}</p> : (
              <div className="section-stack">
                <div className="btn-row">
                  <p className="muted sm">{calc.empCount}명 · 경고 {calc.warningCount}건 · 계산 {calc.calculatedAt?.replace('T', ' ').slice(0, 16) ?? '—'} {calc.calculatedBy ?? ''}</p>
                  {(calc.noteCount ?? 0) > 0 && (
                    <button type="button" className="btn btn--ghost" aria-pressed={showNotes} onClick={() => setShowNotes((v) => !v)}>
                      {showNotes ? '확인 사항 숨기기' : `확인 사항 ${calc.noteCount}건 보기`}
                    </button>
                  )}
                </div>
                {canWrite && api.saveAdjustment && s.stage === 'CALCULATED' && s.calcMode === 'INTERNAL' && s.runKind === 'REGULAR' && (
                  <p className="muted sm">항목 금액이 계산과 달라야 하면 사원 상세에서 '조정'으로 고정하세요. 다시 계산해도 그 금액이 유지되고, 그 금액을 쓰는 식·과세 합계·세액은 바뀐 금액으로 다시 계산돼요.</p>
                )}
                <PayResultList results={calc.results} targets={s.targets} showNotes={showNotes} busy={busy}
                  adjustments={calc.runId === s.runId ? adjusts : []}
                  onAdjust={canWrite && api.saveAdjustment && calc.runId === s.runId && s.stage === 'CALCULATED' && s.calcMode === 'INTERNAL' && s.runKind === 'REGULAR'
                    ? (t) => {
                      const cur = adjusts.find((a) => a.empId === t.empId && a.itemCode === t.itemCode);
                      setFormError(null);
                      setAdjusting({ ...t, value: String(cur?.amount ?? t.amount ?? ''), reason: cur?.reason ?? '' });
                    } : undefined}
                  onUnadjust={canWrite && api.removeAdjustment && calc.runId === s.runId && s.stage === 'CALCULATED' ? (empId, code) => void removeAdjust(empId, code) : undefined}
                  onDefer={canWrite && api.defer && calc.runId === s.runId && s.runKind === 'REGULAR' && s.calcMode === 'INTERNAL'
                    && (s.stage === 'INPUT' || s.stage === 'CALCULATED') ? empId => void act(async () => {
                      const checks = await api.defer!(s.runId, empId, calc.calcVersion!);
                      const detail = await api.detail(s.runId);
                      return { ...detail, checks: [...detail.checks, ...checks] };
                    }, '부족액을 이월하고 다시 점검했어요') : undefined} />
              </div>
            ))}
            {/* #420: 급여대장(사원 × 항목, 합계·점검·확정본). 탭을 열 때만 불러온다(금액 조회 로그). */}
            {tab === '급여대장' && <PayLedgerPanel api={api} runId={s.runId} reloadKey={calcReload} toast={toast} />}
            {/* #421: 임금명세서 공개·취소·기재사항 점검·열람 현황. 확정·지급 차수만 공개할 수 있다(서버가 막는다). */}
            {showTransfer && tab === '은행이체' && <PayTransferPanel key={s.runId} runId={s.runId} canWrite={canWrite} toast={toast} />}
            {showJournal && tab === '전표' && <PayJournalPanel key={s.runId} api={payJournalApi} runId={s.runId} canWrite={canWrite} toast={toast} />}
            {tab === '명세서' && <PaySlipPanel key={s.runId} api={slipApi} runId={s.runId} canWrite={canWrite} toast={toast} />}
            {tab === '외부 대조' && <PayExtReconPanel key={s.runId} api={extApi} runId={s.runId} canWrite={canWrite} toast={toast}
              mode={s.calcMode} onApply={canWrite && (s.editable || s.stage === 'CALCULATED') ? async (mode, batch, decisions) => {
                const ok = await act(() => api.changeMode(s.runId, mode, batch, decisions),
                  mode === 'EXTERNAL' ? '외부 묶음을 급여대장에 반영했어요' : '우리 계산으로 바꿨어요. 다시 계산해 주세요');
                if (ok) setTab(mode === 'EXTERNAL' ? '급여대장' : '계산 결과');
              } : undefined} />}
            {showRetro && tab === '임금 소급' && <PayRetroPanel key={s.runId} api={retroApi} runId={s.runId} canWrite={canWrite} toast={toast}
              onApplied={() => setCalcReload((n) => n + 1)} />}
            {tab === '단계 이력' && (s.history.length === 0 ? <p className="muted code-empty">아직 단계를 바꾼 적이 없어요</p> : (
              <div className="table-wrap">
                <table className="code-table table--cards" aria-label="단계 이력">
                  <thead><tr><th>시각</th><th>동작</th><th>단계</th><th>사유</th><th>처리자</th></tr></thead>
                  <tbody>
                    {s.history.map((h, i) => (
                      <tr key={i}>
                        <td className="table__main">{h.actedAt.replace('T', ' ').slice(0, 16)}</td>
                        <td data-label="동작">{h.action === 'REVERT' ? '되돌리기' : '진행'}</td>
                        <td data-label="단계">{STAGE_LABEL[h.fromStage]} → {STAGE_LABEL[h.toStage]}</td>
                        <td data-label="사유">{h.reason ?? ''}</td>
                        <td data-label="처리자">{h.actorLoginId}</td>
                      </tr>
                    ))}
                  </tbody>
                </table>
              </div>
            ))}
          </div>
        </Card>
      )}

      <Modal open={editing !== null} onClose={() => setEditing(null)} title={editing?.id != null ? '급여 차수 수정' : '급여 차수 만들기'}>
        {editing && f && (
          <form className="form" onSubmit={(e) => void submit(e)} noValidate aria-label="급여 차수 저장">
            <label className="field">
              <span className="field__label">귀속월</span>
              <MonthField value={f.payMonth} min={startMonth ?? undefined} disabled={editing.id !== null} onChange={(v) => set({ payMonth: v })} />
            </label>
            <label className="field">
              <span className="field__label">종류</span>
              <select className="input" value={f.runKind} disabled={editing.id !== null} onChange={(e) => set({ runKind: e.target.value as RunKind })}>
                <option value="REGULAR">정기</option><option value="BONUS">상여</option><option value="OTHER">기타</option>
              </select>
            </label>
            <label className="field">
              <span className="field__label">차수 이름</span>
              <input className="input" maxLength={100} value={f.runName} placeholder={editing.id === null ? `비우면 '${autoRunName(f.payMonth, f.runKind)}'처럼 만들어요` : ''}
                onChange={(e) => set({ runName: e.target.value })} />
            </label>
            <label className="field">
              <span className="field__label">지급일</span>
              <DateField value={f.payDate} onChange={(v) => set({ payDate: v })} />
            </label>
            <label className="field">
              <span className="field__label">계산 방식</span>
              <select className="input" value={f.calcMode} disabled>
                <option value="INTERNAL">우리 계산</option>
                <option value="EXTERNAL" disabled>외부 결과 확정</option>
              </select>
              <span className="muted sm">저장 후 외부 대조 탭에서 외부 결과 확정을 선택할 수 있어요.</span>
            </label>
            <ToggleLine checked={editing.useRule} onChange={(v) => setEditing({ ...editing, useRule: v, form: { ...f, targetRule: v ? f.targetRule ?? EMPTY_TARGET_RULE : null } })} label="대상자 조건 지정 (끄면 귀속월 재직자 전체)" className="sm" />
            {editing.useRule && (
              <>
                {/* 명단은 귀속월 말일 기준으로 조건을 본다(PayRunService.loadTargets). 미리보기도 같은 날짜로 맞춘다. */}
                <TargetRuleEditor value={f.targetRule ?? EMPTY_TARGET_RULE} onChange={(r) => set({ targetRule: r })} date={monthEnd(f.payMonth)} />
                <p className="sm">미리보기는 귀속월 말일 기준이에요. 월 중 퇴사자는 저장할 때 마지막 재직일 기준으로 조건을 봐서 명단에 들어갈 수 있어요.</p>
              </>
            )}
            {formError && <p className="badge badge--red" role="alert">{formError}</p>}
            <div className="form__actions">
              <button type="button" className="btn btn--ghost" onClick={() => setEditing(null)}>닫기</button>
              <button type="submit" className="btn btn--primary" disabled={busy}>저장</button>
            </div>
          </form>
        )}
      </Modal>

      <Modal open={settingOpen} onClose={() => setSettingOpen(false)} title="급여 시작 귀속월">
        <form className="form" onSubmit={(e) => void saveSetting(e)} noValidate aria-label="급여 시작 귀속월 저장">
          <p className="muted sm">이 달부터 차수를 만들 수 있어요. 그 전 달은 만들 수 없어요.</p>
          <label className="field">
            <span className="field__label">시작 귀속월</span>
            <MonthField value={settingMonth} onChange={setSettingMonth} />
          </label>
          {formError && <p className="badge badge--red" role="alert">{formError}</p>}
          <div className="form__actions">
            <button type="button" className="btn btn--ghost" onClick={() => setSettingOpen(false)}>닫기</button>
            <button type="submit" className="btn btn--primary" disabled={busy}>저장</button>
          </div>
        </form>
      </Modal>

      <Modal open={adjusting !== null} onClose={() => setAdjusting(null)} title="항목 금액 조정">
        {adjusting && (
          <form className="form" onSubmit={(e) => void saveAdjust(e)} noValidate aria-label="항목 금액 조정">
            <p className="sm">{s?.targets.find((t) => t.empId === adjusting.empId)?.name ?? `사원 ${adjusting.empId}`} · <strong>{adjusting.itemName}</strong>
              <span className="muted"> (계산값 {adjusting.amount == null ? '미계산' : `${adjusting.amount.toLocaleString('ko-KR')}원`})</span></p>
            <label className="field">
              <span className="field__label">고정할 금액(원)</span>
              <MoneyInput aria-label="고정할 금액" value={adjusting.value} onChange={(v) => setAdjusting({ ...adjusting, value: v })} />
            </label>
            <label className="field">
              <span className="field__label">조정 사유</span>
              <textarea className="input" maxLength={ADJUST_REASON_MAX} value={adjusting.reason}
                onChange={(e) => setAdjusting({ ...adjusting, reason: e.target.value })} />
            </label>
            {isInsuranceAdjust(adjusting.itemCode) ? (
              <p className="muted sm">보험료는 덮어쓰지 않고, 지금 공제액과의 차액만큼 {adjusting.itemName} 정산 금액을 급여 입력 원장에 넣어요(휴직 분납·정산 기록과 맞게). 되돌리려면 급여 입력 원장에서 그 정산 행을 취소하세요. 저장하면 바로 다시 계산해요.</p>
            ) : (
              <p className="muted sm">저장하면 이 차수를 바로 다시 계산해요. 확정하기 전까지는 '조정 취소'로 계산값으로 되돌릴 수 있어요.</p>
            )}
            {formError && <p className="badge badge--red" role="alert">{formError}</p>}
            <Actions primary={<button type="submit" className="btn btn--primary" disabled={busy}>저장하고 다시 계산</button>} />
          </form>
        )}
      </Modal>

      <Modal open={reverting} onClose={() => setReverting(false)} title="한 단계 되돌리기">
        {s && prev && (
          <form className="form" onSubmit={(e) => void submitRevert(e)} noValidate aria-label="되돌리기">
            <p className="sm">{STAGE_LABEL[s.stage]} → {STAGE_LABEL[prev]}(으)로 되돌려요.{s.runKind === 'REGULAR' ? ' 정기 차수라 급여 월 단계도 함께 되돌아가요.' : ''}</p>
            <label className="field">
              <span className="field__label">사유</span>
              <textarea className="input" maxLength={500} value={reason} onChange={(e) => setReason(e.target.value)} />
            </label>
            {(formError || actionError) && <p className="badge badge--red" role="alert">{formError ?? actionError}</p>}
            <div className="form__actions">
              <button type="button" className="btn btn--ghost" onClick={() => setReverting(false)}>닫기</button>
              <button type="submit" className="btn btn--primary" disabled={busy}>되돌리기</button>
            </div>
          </form>
        )}
      </Modal>

      <Modal open={deleting} onClose={() => setDeleting(false)} title="급여 차수 삭제">
        {s && (
          <div className="form">
            <p className="sm">{s.payMonth} {s.runSeq}차 {s.runName} 차수를 삭제할까요? 입력 단계에서만 지울 수 있어요.</p>
            <div className="form__actions">
              <button type="button" className="btn btn--ghost" onClick={() => setDeleting(false)}>닫기</button>
              <button type="button" className="btn btn--primary" disabled={busy} onClick={() => void confirmDelete()}>삭제하기</button>
            </div>
          </div>
        )}
      </Modal>
    </>
  );
}
