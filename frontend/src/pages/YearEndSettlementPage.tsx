import { useEffect, useMemo, useState, type FormEvent } from 'react';
import { LuPlus, LuRefreshCw, LuShieldAlert, LuUpload } from 'react-icons/lu';
import { Actions, Badge, Card, CardHead, DateField, Modal, MoneyInput, PageHead, Segmented, won } from '../components/ui';
import { EmpNoInput } from '../components/EmpNoInput';
import { EmployeeImportDialog, type ImportWording } from '../components/EmployeeImport';
import { EmpFilter } from '../components/EmpFilter';
import { YeDeductionSheet } from '../components/YeDeductionSheet';
import { adminYeDeductionApi, yeDeductionImportApi } from '../api/yeDeductions';
import {
  DEPENDENT_LABEL, KIND_LABEL, PERIOD_LABEL, STAGE_LABEL, grossOf, yearEndSettlementApi,
  type DependentSource, type IncomeDetail, type IncomeList, type PeriodBasis, type PrevWork, type PrevWorkSave,
  type SettingView, type TargetList, type YearEndSettlementApi,
} from '../api/yearEndSettlement';
import { seoulToday } from '../api/employees';
import { canManagePayrollInputs, canScreen } from '../nav';
import { useData, useStore } from '../state/store';

/**
 * 급여관리 > 연말정산 (#563, docs/year-end-settlement-design.md 1·2장, 8장 1번): 연도 기준판·법인 운영 설정, 대상자 생성·관리,
 * 현 근무지 소득 대사(확정 급여 월별 누계 ↔ 연간 누계), 종(전)근무지 등록. 연말정산 하위 옵션(payroll.year_end_settlement)을 켠
 * 고객사만 보이고 서버가 다시 막는다. 공제·세액 계산은 후속 이슈.
 */
export function YearEndSettlementPage() {
  const { me } = useData();
  const { toast } = useStore();
  // 옵션이 꺼진 경우는 AppShell(optionOff)이 이 화면을 그리지 않는다.
  if (!canManagePayrollInputs(me.permissions) || !canScreen(me.screens, 'yearEndSettlement', 'VIEW')) {
    return (
      <>
        <PageHead title="연말정산" />
        <Card i={1}>
          <CardHead title="급여 담당자만 볼 수 있어요" sub="급여 마감 권한이 있는 계정으로 관리해요" right={<LuShieldAlert className="muted" />} />
        </Card>
      </>
    );
  }
  return <YearEndSettlementManager api={yearEndSettlementApi} toast={toast}
    canWrite={canScreen(me.screens, 'yearEndSettlement', 'WRITE')} canDelete={canScreen(me.screens, 'yearEndSettlement', 'DELETE')} />;
}

const TABS = ['기준 설정', '대상자', '소득 대사', '종(전)근무지', '공제 자료'] as const;
type Tab = typeof TABS[number];
const errText = (e: unknown, fallback: string) => (e instanceof Error ? e.message : fallback);
/** 귀속연도 기본값: 연초(1~2월)에는 작년 귀속을 정산한다. */
export const defaultYear = (today: string) => {
  const y = Number(today.slice(0, 4));
  return Number(today.slice(5, 7)) <= 2 ? y - 1 : y;
};

interface TabProps { api: YearEndSettlementApi; year: number; toast: (text: string) => void; canWrite: boolean; canDelete: boolean }

export function YearEndSettlementManager({ api, toast, canWrite, canDelete, today = seoulToday() }: {
  api: YearEndSettlementApi; toast: (text: string) => void; canWrite: boolean; canDelete: boolean; today?: string;
}) {
  const [tab, setTab] = useState<Tab>('기준 설정');
  const [year, setYear] = useState(defaultYear(today));
  // 서버는 올해까지만 받는다(미래 귀속 없음).
  const thisYear = Number(today.slice(0, 4));
  const years = [thisYear, thisYear - 1, thisYear - 2];
  const p: TabProps = { api, year, toast, canWrite, canDelete };
  return (
    <>
      <PageHead title="연말정산" sub="귀속연도 기준판과 운영 설정, 대상자, 확정 급여 소득 대사, 종(전)근무지, 공제 자료를 관리해요" />
      <Card i={1}>
        <CardHead title={<Segmented<Tab> small scroll options={TABS} value={tab} onChange={setTab} label="연말정산 탭" />} />
        <div className="section-stack">
          <div className="form__row">
            <label className="field"><span className="field__label">귀속연도</span>
              <select className="input" value={year} onChange={(e) => setYear(Number(e.target.value))} aria-label="귀속연도">
                {years.map((y) => <option key={y} value={y}>{y}년 귀속</option>)}
              </select></label>
          </div>
          {tab === '기준 설정' ? <SettingTab key={year} {...p} />
            : tab === '대상자' ? <TargetsTab key={year} {...p} />
              : tab === '소득 대사' ? <IncomeTab key={year} {...p} />
                : tab === '종(전)근무지' ? <PrevWorksTab key={year} {...p} />
                  : <DeductionsTab key={year} {...p} />}
        </div>
      </Card>
    </>
  );
}

function SettingTab({ api, year, toast, canWrite }: TabProps) {
  const [s, setS] = useState<SettingView | null>(null);
  const [dep, setDep] = useState<DependentSource>('LAST_YEAR');
  const [basis, setBasis] = useState<PeriodBasis>('HIRE_DATE');
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  useEffect(() => {
    let alive = true;
    api.setting(year).then((v) => { if (alive) { setS(v); setDep(v.dependentSource); setBasis(v.periodBasis); } },
      (e) => { if (alive) setError(errText(e, '설정을 불러오지 못했어요')); });
    return () => { alive = false; };
  }, [api, year]);
  const save = async (e: FormEvent) => {
    e.preventDefault();
    setBusy(true);
    try { setS(await api.saveSetting(year, { dependentSource: dep, periodBasis: basis })); toast('운영 설정을 저장했어요'); } catch (err) { toast(errText(err, '저장하지 못했어요')); } finally { setBusy(false); }
  };
  if (error) return <p className="badge badge--red" role="alert">{error}</p>;
  if (!s) return <p className="muted">불러오는 중…</p>;
  const editable = canWrite && s.edition.available;
  return (
    <form className="section-stack" onSubmit={save}>
      <ul className="notice-list" aria-label="기준판">
        <li><Badge tone={s.edition.available ? 'green' : 'amber'}>{s.edition.available ? '기준판 있음' : '기준판 없음'}</Badge> {s.edition.message}</li>
        {!s.saved && <li><Badge>기본값</Badge> 아직 저장하지 않아 기본값을 보여 줘요</li>}
      </ul>
      <div className="form__row">
        <label className="field"><span className="field__label">부양가족 기본값 출처</span>
          <select className="input" value={dep} disabled={!editable} onChange={(e) => setDep(e.target.value as DependentSource)} aria-label="부양가족 기본값 출처">
            {(Object.keys(DEPENDENT_LABEL) as DependentSource[]).map((k) => <option key={k} value={k}>{DEPENDENT_LABEL[k]}</option>)}
          </select></label>
        <label className="field"><span className="field__label">근무기간 기준</span>
          <select className="input" value={basis} disabled={!editable} onChange={(e) => setBasis(e.target.value as PeriodBasis)} aria-label="근무기간 기준">
            {(Object.keys(PERIOD_LABEL) as PeriodBasis[]).map((k) => <option key={k} value={k}>{PERIOD_LABEL[k]}</option>)}
          </select></label>
      </div>
      <p className="muted sm" role="note">그룹입사일은 인사 정보에 그룹입사일 항목이 생기면 고를 수 있어요.</p>
      {editable && <Actions primary={<button type="submit" className="btn btn--primary" disabled={busy}>저장</button>} />}
    </form>
  );
}

function TargetsTab({ api, year, toast, canWrite }: TabProps) {
  const [data, setData] = useState<TargetList | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [reload, setReload] = useState(0);
  const [busy, setBusy] = useState(false);
  useEffect(() => {
    let alive = true;
    setError(null);
    api.targets(year).then((d) => { if (alive) setData(d); }, (e) => { if (alive) setError(errText(e, '대상자를 불러오지 못했어요')); });
    return () => { alive = false; };
  }, [api, year, reload]);
  const generate = async () => {
    setBusy(true);
    try {
      const r = await api.generate(year);
      toast(`새로 ${r.created}명 · 갱신 ${r.refreshed}명 · 그대로 ${r.unchanged}명${r.locked ? ` · 진행 중이라 그대로 ${r.locked}명` : ''}`);
      setReload((n) => n + 1);
    } catch (e) { toast(errText(e, '대상자를 만들지 못했어요')); } finally { setBusy(false); }
  };
  const toggle = async (targetId: number, excluded: boolean) => {
    const reason = excluded ? window.prompt('제외 사유를 적어 주세요') : '';
    if (reason === null) return;
    try { await api.exclusion(targetId, excluded, reason); setReload((n) => n + 1); } catch (e) { toast(errText(e, '바꾸지 못했어요')); }
  };
  return (
    <div className="section-stack">
      <p className="muted sm" role="note">귀속연도에 재직했던 사원(연도 중 퇴사 포함)으로 대상자를 만들어요. 다시 만들면 근무기간·구분이 바뀐 사람만 갱신하고, 제출·마감이 진행된 사람은 건드리지 않아요.</p>
      <Actions primary={canWrite && <button type="button" className="btn btn--primary" disabled={busy} onClick={generate}>대상자 만들기</button>}>
        <button type="button" className="glass pill" onClick={() => setReload((n) => n + 1)} aria-label="새로고침"><LuRefreshCw /></button>
      </Actions>
      {error && <p className="badge badge--red" role="alert">{error}</p>}
      {!data && !error && <p className="muted">불러오는 중…</p>}
      {data && (
        <>
          <ul className="notice-list" aria-label="작업 단계 인원">
            <li><Badge tone="blue">전체 {data.summary.total}명</Badge> 정산 {data.summary.active}명 · 제외 {data.summary.excluded}명 · 계속근무 {data.summary.continuing}명 · 연도 중 퇴사 {data.summary.retired}명</li>
            {data.summary.stages.map((s) => <li key={s.stage}><Badge>{STAGE_LABEL[s.stage] ?? s.stage}</Badge> {s.count}명</li>)}
          </ul>
          {data.targets.length === 0 ? <p className="muted code-empty">아직 대상자가 없어요</p> : (
            <div className="table-wrap">
              <table className="code-table table--cards" aria-label="연말정산 대상자">
                <thead><tr><th>사원</th><th>구분</th><th>근무기간</th><th>단계</th><th>정산</th></tr></thead>
                <tbody>
                  {data.targets.map((t) => (
                    <tr key={t.targetId}>
                      <td className="table__main">{t.empName} <span className="muted sm">{t.empNo}</span></td>
                      <td data-label="구분">{KIND_LABEL[t.settleKind]}</td>
                      <td data-label="근무기간" className="nowrap">{t.periodFrom} ~ {t.periodTo}</td>
                      <td data-label="단계">{STAGE_LABEL[t.stage] ?? t.stage}</td>
                      <td data-label="정산">
                        {t.excluded ? <Badge tone="amber">제외{t.excludeReason ? ` · ${t.excludeReason}` : ''}</Badge> : <Badge tone="green">정산</Badge>}
                        {canWrite && <button type="button" className="glass pill sm" onClick={() => toggle(t.targetId, !t.excluded)}>{t.excluded ? '다시 포함' : '제외'}</button>}
                      </td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
          )}
        </>
      )}
    </div>
  );
}

const SOURCE_LABEL: Record<string, string> = { OPENING: '기초 데이터', CALC: '급여 계산', EXTERNAL: '외부 계산' };

function IncomeTab({ api, year }: TabProps) {
  const [data, setData] = useState<IncomeList | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [reload, setReload] = useState(0);
  const [detail, setDetail] = useState<IncomeDetail | null>(null);
  const [detailError, setDetailError] = useState<string | null>(null);
  useEffect(() => {
    let alive = true;
    setError(null);
    api.income(year).then((d) => { if (alive) setData(d); }, (e) => { if (alive) setError(errText(e, '소득 대사를 불러오지 못했어요')); });
    return () => { alive = false; };
  }, [api, year, reload]);
  const open = async (empId: number) => {
    setDetailError(null);
    try { setDetail(await api.incomeDetail(year, empId)); } catch (e) { setDetailError(errText(e, '상세를 불러오지 못했어요')); }
  };
  return (
    <div className="section-stack">
      <p className="muted sm" role="note">확정·지급 단계 급여 차수와 중간 구독 기초 데이터로 월별 누계를 만들고 급여 연간 누계와 맞춰 봐요. 차이가 있으면 상세에서 원본 차수를 확인해 원천에서 고쳐 주세요.</p>
      <Actions>
        <button type="button" className="glass pill" onClick={() => setReload((n) => n + 1)} aria-label="새로고침"><LuRefreshCw /></button>
      </Actions>
      {error && <p className="badge badge--red" role="alert">{error}</p>}
      {detailError && <p className="badge badge--red" role="alert">{detailError}</p>}
      {!data && !error && <p className="muted">불러오는 중…</p>}
      {data && (
        <>
          <ul className="notice-list" aria-label="대사 요약">
            <li><Badge tone="green">일치 {data.reconciled}명</Badge> 전체 {data.total}명 중</li>
            {data.withErrors > 0 && <li><Badge tone="red">오류 {data.withErrors}명</Badge> 본계산 전에 원천에서 고쳐 주세요</li>}
          </ul>
          {data.rows.length === 0 ? <p className="muted code-empty">대상자가 없어요. 대상자 탭에서 먼저 만들어 주세요</p> : (
            <div className="table-wrap">
              <table className="code-table table--cards" aria-label="현 근무지 소득 대사">
                <thead><tr><th>사원</th><th>현 근무지 과세</th><th>비과세</th><th>소득세</th><th>종(전)근무지 과세</th><th>대사</th><th /></tr></thead>
                <tbody>
                  {data.rows.map((r) => (
                    <tr key={r.targetId}>
                      <td className="table__main">{r.empName} <span className="muted sm">{r.empNo}</span>{r.excluded && <> <Badge tone="amber">제외</Badge></>}</td>
                      <td data-label="현 근무지 과세" className="num">{won(r.current.taxable)}</td>
                      <td data-label="비과세" className="num">{won(r.current.nontax)}</td>
                      <td data-label="소득세" className="num">{won(r.current.incomeTax)}</td>
                      <td data-label="종(전)근무지 과세" className="num">{won(r.prevWork.taxable)}</td>
                      <td data-label="대사">
                        {r.errors > 0 ? <Badge tone="red">오류 {r.errors}</Badge> : r.reconciled ? <Badge tone="green">일치</Badge> : <Badge tone="amber">차이</Badge>}
                        {r.warnings > 0 && <> <Badge tone="amber">확인 {r.warnings}</Badge></>}
                      </td>
                      <td><button type="button" className="glass pill sm" onClick={() => open(r.empId)}>상세</button></td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
          )}
        </>
      )}
      <Modal open={!!detail} onClose={() => setDetail(null)} title={detail ? `${detail.empName} ${detail.year}년 귀속 소득` : ''}>
        {detail && <IncomeDetailView d={detail} />}
      </Modal>
    </div>
  );
}

const INSURANCE_FIELDS = [
  ['npEmp', '국민연금 근로자분'], ['hiEmp', '건강보험 근로자분'], ['ltcEmp', '장기요양 근로자분'], ['eiEmp', '고용보험 근로자분'],
] as const;
const RECON_FIELDS = [
  ['taxable', '과세'], ['nontax', '비과세'], ['incomeTax', '소득세'], ['localTax', '지방소득세'],
  ...INSURANCE_FIELDS, ['count', '건수'],
] as const;
const reconValue = (key: typeof RECON_FIELDS[number][0], value: number) =>
  key === 'count' ? `${value.toLocaleString('ko-KR')}건` : won(value);

function IncomeDetailView({ d }: { d: IncomeDetail }) {
  return (
    <div className="section-stack">
      {d.issues.length > 0 && (
        <ul className="notice-list" aria-label="확인할 점">
          {d.issues.map((i, n) => <li key={n}><Badge tone={i.level === 'ERROR' ? 'red' : 'amber'}>{i.level === 'ERROR' ? '오류' : '확인'}</Badge> {i.message}</li>)}
        </ul>
      )}
      <ul className="notice-list" aria-label="누계 대조">
        <li><Badge tone={d.reconciled ? 'green' : 'red'}>{d.reconciled ? '일치' : '차이'}</Badge> 월별 합계 과세 {won(d.current.taxable)} · 급여 연간 누계 과세 {won(d.yearTotal.taxable)}</li>
      </ul>
      {d.checks.map((c) => {
        const source = SOURCE_LABEL[c.source] ?? c.source;
        return (
          <details key={c.source} open={!c.match}>
            <summary>
              {source} <Badge tone={c.match ? 'green' : 'red'}>{c.match ? '일치' : '차이'}</Badge>
              {' '}지급총액 월별 {won(grossOf(c.monthly))} · 연간 누계 {won(grossOf(c.yearTotal))}
            </summary>
            <div className="section-stack">
              <p className="muted sm">차액은 월별 합계에서 연간 누계를 뺀 값이에요.</p>
              <div className="table-wrap">
                <table className="code-table table--cards" aria-label={`${source} 누계 대조`}>
                  <thead><tr><th>항목</th><th>월별 합계</th><th>연간 누계</th><th>차액</th></tr></thead>
                  <tbody>
                    {RECON_FIELDS.map(([key, label]) => {
                      const diff = c.monthly[key] - c.yearTotal[key];
                      return (
                        <tr key={key}>
                          <td className="table__main nowrap">{label} {diff !== 0 && <Badge tone="red">차이</Badge>}</td>
                          <td data-label="월별 합계" className="num">{reconValue(key, c.monthly[key])}</td>
                          <td data-label="연간 누계" className="num">{reconValue(key, c.yearTotal[key])}</td>
                          <td data-label="차액" className="num">{reconValue(key, diff)}</td>
                        </tr>
                      );
                    })}
                  </tbody>
                </table>
              </div>
            </div>
          </details>
        );
      })}
      <h4>월별 원본</h4>
      <div className="table-wrap">
        <table className="code-table table--cards" aria-label="월별 원본">
          <thead><tr><th>귀속월</th><th>원본</th><th>단계</th>{RECON_FIELDS.map(([key, label]) => <th key={key}>{label}</th>)}<th>반영</th></tr></thead>
          <tbody>
            {d.months.flatMap((m) => m.lines.map((l, n) => (
              <tr key={`${m.month}-${n}`}>
                <td className="table__main nowrap">{m.month}</td>
                <td data-label="원본">{SOURCE_LABEL[l.source] ?? l.source}{l.runSeq != null && ` ${l.runSeq}차`}</td>
                <td data-label="단계">{l.stage ?? '-'}</td>
                {RECON_FIELDS.map(([key, label]) => (
                  <td key={key} data-label={label} className="num">{reconValue(key, l.amounts[key])}</td>
                ))}
                <td data-label="반영">{l.included ? <Badge tone="green">반영</Badge> : <Badge tone="amber">미확정</Badge>}</td>
              </tr>
            )))}
          </tbody>
        </table>
      </div>
    </div>
  );
}

const DEDUCTION_WORDING: ImportWording = {
  title: '공제 자료 일괄 등록', unit: '건', fileLabel: '공제 자료 파일',
  undoNote: '가져온 공제 자료를 묶음째 지워요. 담당자 마감이 지난 사원이 있으면 되돌릴 수 없어요.',
};

/** 공제 자료 대리 등록·항목별 일괄 등록(#564). 사원을 찾아 고르면 그 사원의 공제 자료 화면을 연다. */
function DeductionsTab({ api, year, toast, canWrite, canDelete }: TabProps) {
  const [data, setData] = useState<TargetList | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [empId, setEmpId] = useState<number | undefined>();
  const [importOpen, setImportOpen] = useState(false);
  const [reload, setReload] = useState(0);
  useEffect(() => {
    let alive = true;
    api.targets(year).then((d) => { if (alive) setData(d); }, (e) => { if (alive) setError(errText(e, '대상자를 불러오지 못했어요')); });
    return () => { alive = false; };
  }, [api, year]);
  const active = (data?.targets ?? []).filter((t) => !t.excluded);
  const targetId = active.find((t) => t.empId === empId)?.targetId;
  const sheetApi = useMemo(() => (targetId == null ? null : adminYeDeductionApi(targetId)), [targetId]);
  const bump = () => setReload((n) => n + 1);
  return (
    <div className="section-stack">
      <p className="muted sm" role="note">직원이 입력한 공제 자료를 보고 대신 등록해요(담당자 마감 전까지). 항목별 파일로 여러 사원을 한 번에 등록할 수도 있어요.</p>
      <div className="form__row">
        <EmpFilter emps={active.map((t) => ({ empId: t.empId, empNo: t.empNo, name: t.empName }))} value={empId} onChange={setEmpId} ariaLabel="정산 사원" />
      </div>
      {(canWrite || canDelete) && (
        <Actions><button type="button" className="glass pill" onClick={() => setImportOpen(true)}><LuUpload /> 일괄 등록</button></Actions>
      )}
      {error && <p className="badge badge--red" role="alert">{error}</p>}
      {!data && !error && <p className="muted">불러오는 중…</p>}
      {data && sheetApi == null && <p className="muted code-empty">사원 이름·사번으로 정산 사원을 찾아 주세요</p>}
      {sheetApi && <YeDeductionSheet key={`${targetId}-${reload}`} api={sheetApi} toast={toast} canWrite={canWrite} canDelete={canDelete} self={false} />}
      {importOpen && (
        <EmployeeImportDialog api={yeDeductionImportApi} wording={DEDUCTION_WORDING} open canImport={canWrite} canUndo={canDelete}
          onClose={() => setImportOpen(false)} onDone={bump} onUndone={bump} />
      )}
    </div>
  );
}

const PREV_WORDING: ImportWording = {
  title: '종(전)근무지 일괄 등록', unit: '건', fileLabel: '종(전)근무지 파일',
  undoNote: '가져온 종(전)근무지 소득을 묶음째 지워요. 담당자 마감이 지난 사원이 있으면 되돌릴 수 없어요.',
};

const REQUIRED_AMOUNTS = [
  ['totalPay', '지급총액'], ['taxable', '과세급여'], ['nontax', '비과세급여'], ['incomeTax', '결정세액 소득세'], ['localTax', '결정세액 지방소득세'],
] as const;
const AMOUNT_FIELDS = [...REQUIRED_AMOUNTS, ...INSURANCE_FIELDS] as const;
type AmountKey = typeof AMOUNT_FIELDS[number][0];

function PrevWorksTab({ api, year, toast, canWrite, canDelete }: TabProps) {
  const [rows, setRows] = useState<PrevWork[] | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [reload, setReload] = useState(0);
  const [importOpen, setImportOpen] = useState(false);
  const [adding, setAdding] = useState(false);
  useEffect(() => {
    let alive = true;
    setError(null);
    api.prevWorks(year).then((d) => { if (alive) setRows(d); }, (e) => { if (alive) setError(errText(e, '종(전)근무지를 불러오지 못했어요')); });
    return () => { alive = false; };
  }, [api, year, reload]);
  const done = () => setReload((n) => n + 1);
  const remove = async (p: PrevWork) => {
    if (!window.confirm(`${p.empName}의 ${p.companyName} 소득을 지울까요?`)) return;
    try { await api.deletePrevWork(p.prevId); done(); } catch (e) { toast(errText(e, '지우지 못했어요')); }
  };
  return (
    <div className="section-stack">
      <p className="muted sm" role="note">같은 해에 다른 회사에서 받은 근로소득이에요(근로소득 원천징수영수증 기준). 중간 구독 기초 데이터(우리 회사의 구독 전 급여)와는 따로 관리해요. 같은 사원·사업자등록번호·증빙번호는 한 번만 등록돼요.</p>
      <Actions primary={canWrite && <button type="button" className="btn btn--primary" onClick={() => setAdding(true)}><LuPlus /> 개별 등록</button>}>
        {(canWrite || canDelete) && <button type="button" className="glass pill" onClick={() => setImportOpen(true)}><LuUpload /> 일괄 등록</button>}
        <button type="button" className="glass pill" onClick={done} aria-label="새로고침"><LuRefreshCw /></button>
      </Actions>
      {error && <p className="badge badge--red" role="alert">{error}</p>}
      {!rows && !error && <p className="muted">불러오는 중…</p>}
      {rows && (rows.length === 0 ? <p className="muted code-empty">등록된 종(전)근무지가 없어요</p> : (
        <div className="table-wrap">
          <table className="code-table table--cards" aria-label="종(전)근무지">
            <thead><tr><th>사원</th><th>회사</th><th>근무기간</th><th>과세급여</th><th>비과세급여</th><th>결정세액 소득세</th><th>등록</th><th /></tr></thead>
            <tbody>
              {rows.map((p) => (
                <tr key={p.prevId}>
                  <td className="table__main">{p.empName} <span className="muted sm">{p.empNo}</span></td>
                  <td data-label="회사">{p.companyName} <span className="muted sm">{p.bizNo}</span></td>
                  <td data-label="근무기간" className="nowrap">{p.periodFrom} ~ {p.periodTo}</td>
                  <td data-label="과세급여" className="num">{won(p.taxable)}</td>
                  <td data-label="비과세급여" className="num">{won(p.nontax)}</td>
                  <td data-label="결정세액 소득세" className="num">{won(p.incomeTax)}</td>
                  <td data-label="등록">{p.inputSource === 'IMPORT' ? '일괄' : '개별'}</td>
                  <td>{canDelete && <button type="button" className="glass pill sm" onClick={() => remove(p)}>삭제</button>}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      ))}
      {importOpen && (
        <EmployeeImportDialog api={api.imports} wording={PREV_WORDING} open canImport={canWrite} canUndo={canDelete}
          onClose={() => setImportOpen(false)} onDone={done} onUndone={done} />
      )}
      <Modal open={adding} onClose={() => setAdding(false)} title="종(전)근무지 개별 등록">
        {adding && <PrevWorkForm api={api} year={year} toast={toast} onSaved={() => { setAdding(false); done(); }} />}
      </Modal>
    </div>
  );
}

function PrevWorkForm({ api, year, toast, onSaved }: { api: YearEndSettlementApi; year: number; toast: (t: string) => void; onSaved: () => void }) {
  const [f, setF] = useState({ empNo: '', companyName: '', bizNo: '', periodFrom: `${year}-01-01`, periodTo: `${year}-01-31`, evidenceNo: '' });
  const [amt, setAmt] = useState<Record<AmountKey, string>>(
    Object.fromEntries(AMOUNT_FIELDS.map(([k]) => [k, ''])) as Record<AmountKey, string>);
  const [busy, setBusy] = useState(false);
  const submit = async (e: FormEvent) => {
    e.preventDefault();
    const missing = REQUIRED_AMOUNTS.find(([key]) => amt[key] === '');
    if (missing) { toast(`${missing[1]} 항목을 입력해 주세요`); return; }
    const amounts = Object.fromEntries(AMOUNT_FIELDS.map(([k]) => [k, Number(amt[k] || '0')])) as Record<AmountKey, number>;
    const body: PrevWorkSave = { ...f, year, ...amounts };
    setBusy(true);
    try { await api.addPrevWork(body); toast('종(전)근무지를 등록했어요'); onSaved(); } catch (err) { toast(errText(err, '등록하지 못했어요')); } finally { setBusy(false); }
  };
  const text = (k: 'companyName' | 'bizNo' | 'evidenceNo', label: string) => (
    <label className="field"><span className="field__label">{label}</span>
      <input className="input" value={f[k]} onChange={(e) => setF({ ...f, [k]: e.target.value })} aria-label={label} required /></label>
  );
  return (
    <form className="section-stack" onSubmit={submit}>
      <label className="field"><span className="field__label">사번</span>
        <EmpNoInput value={f.empNo} onChange={(empNo) => setF({ ...f, empNo })} includeRetired ariaLabel="사번" /></label>
      <div className="form__row">
        {text('companyName', '회사명')}
        {text('bizNo', '사업자등록번호')}
        {text('evidenceNo', '증빙번호')}
      </div>
      <div className="form__row">
        <label className="field"><span className="field__label">근무시작일</span>
          <DateField value={f.periodFrom} min={`${year}-01-01`} max={`${year}-12-31`} onChange={(v) => v && setF({ ...f, periodFrom: v })} aria-label="근무시작일" /></label>
        <label className="field"><span className="field__label">근무종료일</span>
          <DateField value={f.periodTo} min={f.periodFrom} max={`${year}-12-31`} onChange={(v) => v && setF({ ...f, periodTo: v })} aria-label="근무종료일" /></label>
      </div>
      <p className="muted sm">지급총액·과세급여·비과세급여와 두 결정세액은 0원이어도 입력해 주세요. 보험료는 비워 두면 0원으로 등록돼요.</p>
      <div className="form__row">
        {AMOUNT_FIELDS.map(([k, label]) => (
          <label key={k} className="field"><span className="field__label">{label}</span>
            <MoneyInput required={REQUIRED_AMOUNTS.some(([key]) => key === k)} value={amt[k]} onChange={(v) => setAmt({ ...amt, [k]: v })} aria-label={label} /></label>
        ))}
      </div>
      <Actions primary={<button type="submit" className="btn btn--primary" disabled={busy || !f.empNo}>등록</button>} />
    </form>
  );
}
