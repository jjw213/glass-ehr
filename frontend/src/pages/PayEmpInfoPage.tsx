import { Severance } from '../components/Severance';
import { useEffect, useRef, useState, type FormEvent, type ReactNode } from 'react';
import { LuArrowLeft, LuFileUp, LuPlus, LuRefreshCw, LuShieldAlert } from 'react-icons/lu';
import { Actions, Badge, Card, CardHead, DateField, Modal, MoneyInput, PageHead, Segmented, Toggle } from '../components/ui';
import { EmployeeImportDialog, type ImportWording } from '../components/EmployeeImport';
import {
  INSURANCE_LABEL, MISSING_LABEL, REASON_MAX, REASON_MIN, STATUS_LABEL, WAGE_LABEL, payEmpInfoApi, validateSave,
  type Account, type Bank, type Detail, type InsuranceKind, type InsuranceStatus, type Kind, type PayEmpInfoApi, type SaveMap,
  type Summary, type WageType,
} from '../api/payEmpInfo';
import { seoulToday } from '../api/employees';
import { insuranceLeaveApi, type InsuranceLeaveApi } from '../api/insuranceLeave';
import { InsuranceLeaveSection } from '../components/InsuranceLeave';
import { PaySalaryTables } from '../components/PaySalaryTables';
import { paySalaryTableApi, type JobGrade, type PaySalaryTableApi } from '../api/paySalaryTables';
import { PaySalaryRaise } from '../components/PaySalaryRaise';
import { paySalaryRaiseApi, type Composition, type PaySalaryRaiseApi } from '../api/paySalaryRaise';
import { canManagePayrollInputs, canScreen } from '../nav';
import { useData, useStore } from '../state/store';

/**
 * 급여관리 > 사원 급여 정보 (#415). 서버 `/api/pay-emp-info` 와 같은 PAYROLL_CLOSE 권한 + 화면 권한(payEmpInfo). 서버가 다시 막는다.
 * 목록(기준일 재직 사원, 금액 없음·계좌는 가린 값) → 상세(임금·고정 수당·세금·보험·계좌 이력 탭). 상세를 열 때마다 서버가 조회 기록을 남긴다.
 * 근로계약의 임금은 참고로만 보여 주고 자동 반영하지 않는다.
 */
export function PayEmpInfoPage() {
  const { me } = useData();
  const { toast } = useStore();
  if (!canManagePayrollInputs(me.permissions) || !canScreen(me.screens, 'payEmpInfo', 'VIEW')) {
    return (
      <>
        <PageHead title="사원 급여 정보" />
        <Card i={1}>
          <CardHead title="급여 담당자만 볼 수 있어요" sub="급여 마감 권한이 있는 계정으로 관리해요" right={<LuShieldAlert className="muted" />} />
        </Card>
      </>
    );
  }
  return <PayEmpInfoManager api={payEmpInfoApi} toast={toast}
    canWrite={canScreen(me.screens, 'payEmpInfo', 'WRITE')} canDelete={canScreen(me.screens, 'payEmpInfo', 'DELETE')} />;
}

const errText = (e: unknown, fallback: string) => (e instanceof Error ? e.message : fallback);
const won = (n: number | null | undefined) => (n == null ? '—' : `${n.toLocaleString('ko-KR')}원`);
const period = (p: { effectiveFrom: string; effectiveTo: string | null }) => `${p.effectiveFrom} ~ ${p.effectiveTo ?? ''}`;
const VIEWS = ['사원 목록', '급여표', '인상 시뮬레이션'] as const;
type View = typeof VIEWS[number];
const FILTER = ['전체', '정보가 빠진 사원만'] as const;
type Filter = typeof FILTER[number];
const TABS = ['임금', '고정 수당', '세금', '외국인 단일세율', '보험', '계좌', '퇴직급여'] as const;
type Tab = typeof TABS[number];
const TAB_KIND: Record<Exclude<Tab, '퇴직급여'>, Kind> = {
  임금: 'wages', '고정 수당': 'fixed-items', 세금: 'tax-families', '외국인 단일세율': 'foreign-flats', 보험: 'insurances', 계좌: 'accounts',
};
/** 원문은 잠깐만 보이고 다시 가린다(주민등록번호 원문 보기와 같은 30초). */
const REVEAL_MS = 30_000;
const IMPORT_WORDING: ImportWording = {
  title: '사원 급여 정보 엑셀 가져오기', unit: '건', fileLabel: '사원 급여 정보 파일',
  undoNote: '사원 급여 정보 가져오기는 되돌리지 않아요. 잘못 넣은 이력은 상세에서 지워 주세요.',
};

const blank = (kind: Kind, day: string): SaveMap[Kind] => {
  const p = { effectiveFrom: day, effectiveTo: null };
  switch (kind) {
    case 'wages': return { ...p, wageType: 'MONTHLY', amount: 0, reason: null, sourceRef: null, followTable: false, jobGradeCode: null, step: null };
    case 'fixed-items': return { ...p, itemCode: '', amount: 0 };
    case 'tax-families': return { ...p, familyCount: 1, childCount: 0, withholdingRatio: null };
    case 'insurances': return { ...p, insurance: 'NATIONAL_PENSION', status: 'ACQUIRED', baseAmount: null, eventDate: day, reason: null };
    case 'accounts': return { ...p, bankCode: '', accountNo: '', holderName: '' };
    case 'foreign-flats': return { ...p, payKind: 'REGULAR', firstWorkDate: '', reentryWorkDate: null, appliedOn: day };
  }
};

type HistoryRow = { id: number; effectiveFrom: string; effectiveTo: string | null };
/** 기존 이력을 그대로 다시 보내는 수정 요청(종료일만 바꾼다). 계좌번호는 비워 보내 서버가 번호를 그대로 둔다. */
const toSave = (kind: Kind, row: HistoryRow): SaveMap[Kind] => {
  if (kind !== 'accounts') {
    const rest: Record<string, unknown> = { ...row };
    delete rest.id;
    delete rest.empId;
    return rest as unknown as SaveMap[Kind];
  }
  const a = row as Account;
  return { bankCode: a.bankCode, accountNo: '', holderName: a.holderName, effectiveFrom: a.effectiveFrom, effectiveTo: a.effectiveTo };
};

export function PayEmpInfoManager({ api, salaryApi = paySalaryTableApi, raiseApi = paySalaryRaiseApi, toast, canWrite = true, canDelete = true }: {
  api: PayEmpInfoApi; salaryApi?: PaySalaryTableApi; raiseApi?: PaySalaryRaiseApi; toast: (text: string) => void; canWrite?: boolean; canDelete?: boolean;
}) {
  const [view, setView] = useState<View>('사원 목록');
  const [asOf, setAsOf] = useState(seoulToday());
  const [filter, setFilter] = useState<Filter>('전체');
  const [list, setList] = useState<Summary[] | null>(null);
  const [loadError, setLoadError] = useState<string | null>(null);
  const [reload, setReload] = useState(0);
  const [sel, setSel] = useState<number | null>(null);
  const [importing, setImporting] = useState(false);
  const [banks, setBanks] = useState<Bank[]>([]);

  useEffect(() => {
    let alive = true;
    setLoadError(null);
    api.list(asOf, filter !== '전체').then((r) => { if (alive) setList(r); },
      (e) => { if (alive) { setList([]); setLoadError(errText(e, '사원 급여 정보를 불러오지 못했어요')); } });
    return () => { alive = false; };
  }, [api, asOf, filter, reload]);
  useEffect(() => { api.banks().then(setBanks, () => setBanks([])); }, [api]);
  const bankName = (code: string | null) => (code == null ? '—' : banks.find((b) => b.code === code)?.name ?? code);

  if (sel != null) {
    return <PayEmpDetail api={api} salaryApi={salaryApi} raiseApi={raiseApi} empId={sel} asOf={asOf} banks={banks} bankName={bankName} toast={toast}
      canWrite={canWrite} canDelete={canDelete} onBack={() => { setSel(null); setReload((n) => n + 1); }} />;
  }

  const head = <PageHead title="사원 급여 정보" sub="급여 계산에 쓰는 임금·고정 수당·세금·보험·지급 계좌를 적용 시작일별 이력으로 관리해요" />;
  const viewTabs = <Segmented small options={VIEWS} value={view} onChange={setView} label="사원 급여 정보 보기" />;
  if (view === '급여표') {
    return <>{head}<PaySalaryTables api={salaryApi} today={asOf} toast={toast} canWrite={canWrite} canDelete={canDelete} tabs={viewTabs} /></>;
  }
  if (view === '인상 시뮬레이션') {
    return <>{head}<PaySalaryRaise api={raiseApi} today={asOf} toast={toast} canWrite={canWrite} tabs={viewTabs} /></>;
  }

  return (
    <>
      {head}
      <Card i={1}>
        <CardHead
          title={viewTabs}
          right={
            <Actions primary={canWrite && <button type="button" className="btn btn--primary" onClick={() => setImporting(true)}><LuFileUp /> 엑셀 가져오기</button>}>
              <button type="button" className="glass pill" onClick={() => setReload((n) => n + 1)} aria-label="새로고침"><LuRefreshCw /></button>
            </Actions>
          }
        />
        <div className="section-stack">
          <div className="toolbar btn-row" role="group" aria-label="필터">
            <label className="field">
              <span className="field__label">기준일</span>
              <DateField value={asOf} onChange={(v) => v && setAsOf(v)} />
            </label>
            <Segmented small options={FILTER} value={filter} onChange={setFilter} label="빠진 정보 필터" />
          </div>
          {loadError && <p className="badge badge--red" role="alert">{loadError}</p>}
          {!list || list.length === 0 ? <p className="muted code-empty">{list ? '해당하는 사원이 없어요' : '불러오는 중이에요…'}</p> : (
            <div className="table-wrap">
              <table className="code-table table--cards" aria-label="사원 급여 정보 목록">
                <thead><tr><th>사원</th><th>임금 형태</th><th>지급 계좌</th><th>가족 수</th><th>보험</th><th>빠진 정보</th><th /></tr></thead>
                <tbody>
                  {list.map((s) => (
                    <tr key={s.empId}>
                      <td className="table__main">{s.empName} <span className="muted sm">{s.empNo}</span></td>
                      <td data-label="임금 형태">{s.wageType ? WAGE_LABEL[s.wageType] : '—'}</td>
                      <td data-label="지급 계좌">{s.accountNoMasked ? `${bankName(s.bankCode)} ${s.accountNoMasked}` : '—'}</td>
                      <td data-label="가족 수">{s.familyCount ?? '—'}</td>
                      <td data-label="보험">{s.insuranceCount}건 취득</td>
                      <td data-label="빠진 정보">
                        {s.missing.length === 0 ? <Badge tone="green">모두 있음</Badge>
                          : s.missing.map((m) => <Badge key={m} tone="amber">{MISSING_LABEL[m]}</Badge>)}
                      </td>
                      <td className="btn-row code-table__actions">
                        <button type="button" className="glass pill" onClick={() => setSel(s.empId)}>상세</button>
                      </td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
          )}
        </div>
      </Card>
      {importing && (
        <EmployeeImportDialog api={api.imports} wording={IMPORT_WORDING} open canImport={canWrite} canUndo={false}
          onClose={() => setImporting(false)}
          onDone={(r) => { setImporting(false); setReload((n) => n + 1); toast(`${r.created}건을 가져왔어요`); }} />
      )}
    </>
  );
}

function PayEmpDetail({ api, salaryApi, raiseApi, leaveApi = insuranceLeaveApi, empId, asOf, banks, bankName, toast, canWrite, canDelete, onBack }: {
  api: PayEmpInfoApi; salaryApi: PaySalaryTableApi; raiseApi: PaySalaryRaiseApi; leaveApi?: InsuranceLeaveApi; empId: number; asOf: string; banks: Bank[]; bankName: (c: string | null) => string; toast: (t: string) => void;
  canWrite: boolean; canDelete: boolean; onBack: () => void;
}) {
  const [d, setD] = useState<Detail | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [tab, setTab] = useState<Tab>('임금');
  const [reload, setReload] = useState(0);
  const [editing, setEditing] = useState<{ kind: Kind; form: SaveMap[Kind] } | null>(null);
  const [formError, setFormError] = useState<string | null>(null);
  const [deleting, setDeleting] = useState<{ kind: Kind; id: number; label: string } | null>(null);
  const [ending, setEnding] = useState<{ kind: Kind; id: number; label: string; req: SaveMap[Kind]; to: string } | null>(null);
  const [endError, setEndError] = useState<string | null>(null);
  const [revealing, setRevealing] = useState<Account | null>(null);
  const [shown, setShown] = useState<{ id: number; no: string } | null>(null);
  const [busy, setBusy] = useState(false);
  const [grades, setGrades] = useState<JobGrade[]>([]);
  const hide = useRef<ReturnType<typeof setTimeout> | null>(null);

  useEffect(() => { salaryApi.list().then((r) => setGrades(r.grades), () => setGrades([])); }, [salaryApi]);
  const [comp, setComp] = useState<Composition | null>(null);
  useEffect(() => {
    if (tab !== '임금') return;
    let alive = true;
    raiseApi.composition(empId).then((r) => { if (alive) setComp(r); }, () => { if (alive) setComp(null); });
    return () => { alive = false; };
  }, [raiseApi, empId, tab, reload]);
  const gradeName = (code: string | null | undefined) => (code ? grades.find((g) => g.code === code)?.name ?? code : '');

  useEffect(() => {
    let alive = true;
    api.detail(empId, asOf).then((r) => { if (alive) setD(r); }, (e) => { if (alive) setError(errText(e, '상세를 불러오지 못했어요')); });
    return () => { alive = false; };
  }, [api, empId, asOf, reload]);
  useEffect(() => () => { if (hide.current) clearTimeout(hide.current); }, []);

  const set = (patch: Record<string, unknown>) => setEditing((e) => (e ? { ...e, form: { ...e.form, ...patch } as SaveMap[Kind] } : e));
  const submit = async (ev: FormEvent) => {
    ev.preventDefault();
    if (!editing) return;
    const f = { ...editing.form, effectiveTo: editing.form.effectiveTo || null } as SaveMap[Kind];
    const err = validateSave(editing.kind, f);
    if (err) { setFormError(err); return; }
    setBusy(true);
    try {
      await api.create(empId, editing.kind, f);
      setEditing(null);
      toast('저장했어요');
      setReload((n) => n + 1);
    } catch (ex) { setFormError(errText(ex, '저장하지 못했어요')); } finally { setBusy(false); }
  };
  const confirmDelete = async () => {
    if (!deleting) return;
    setBusy(true);
    try { await api.remove(deleting.kind, deleting.id); toast('삭제했어요'); } catch (ex) { toast(errText(ex, '삭제하지 못했어요')); } finally {
      setDeleting(null); setBusy(false); setReload((n) => n + 1);
    }
  };
  const revealed = (id: number, no: string) => {
    setShown({ id, no });
    setRevealing(null);
    if (hide.current) clearTimeout(hide.current);
    hide.current = setTimeout(() => setShown(null), REVEAL_MS);
  };

  const confirmEnd = async (ev: FormEvent) => {
    ev.preventDefault();
    if (!ending) return;
    if (!ending.to) { setEndError('적용 종료일을 넣어 주세요'); return; }
    const req = { ...ending.req, effectiveTo: ending.to } as SaveMap[Kind];
    if (req.effectiveTo! < req.effectiveFrom) { setEndError('적용 종료일은 시작일과 같거나 뒤여야 해요'); return; }
    setBusy(true);
    try {
      await api.update(ending.kind, ending.id, req);
      setEnding(null);
      toast('종료일을 저장했어요');
      setReload((n) => n + 1);
    } catch (ex) { setEndError(errText(ex, '종료일을 저장하지 못했어요')); } finally { setBusy(false); }
  };

  const rowActions = (kind: Kind, row: HistoryRow, label: string, extra?: ReactNode) => (
    <td className="btn-row code-table__actions">
      {extra}
      {canWrite && <button type="button" className="glass pill" disabled={busy} onClick={() => {
        setEnding({ kind, id: row.id, label, req: toSave(kind, row), to: row.effectiveTo ?? '' }); setEndError(null);
      }}>종료일</button>}
      {canDelete && <button type="button" className="glass pill" disabled={busy} onClick={() => setDeleting({ kind, id: row.id, label })}>삭제</button>}
    </td>
  );
  const kind = tab === '퇴직급여' ? null : TAB_KIND[tab];
  const f = editing?.form as Record<string, unknown> | undefined;
  const num = (v: string) => (v.trim() === '' ? null : Number(v));

  return (
    <>
      <PageHead title="사원 급여 정보" sub={d ? `${d.empName} (${d.empNo}) · 기준일 ${asOf}` : undefined}
        right={<Actions><button type="button" className="glass pill" onClick={onBack}><LuArrowLeft /> 목록</button></Actions>} />
      {error && <p className="badge badge--red" role="alert">{error}</p>}
      {d && (
        <Card i={1}>
          <CardHead
            title={<Segmented small scroll options={TABS} value={tab} onChange={setTab} label="급여 정보 탭" />}
            right={<Actions primary={kind && canWrite && <button type="button" className="btn btn--primary" disabled={busy}
              onClick={() => { setEditing({ kind, form: blank(kind, asOf) }); setFormError(null); }}><LuPlus /> 새 적용 기간</button>} />}
          />
          <div className="section-stack">
            {d.missing.length > 0 && (
              <p className="badge badge--amber" role="status">기준일에 빠진 정보: {d.missing.map((m) => MISSING_LABEL[m]).join(', ')}</p>
            )}
            {tab === '퇴직급여' && <Severance key={empId} empId={empId} canWrite={canWrite} />}
            {tab === '임금' && (
              <>
                <History label="임금 이력" head={['임금 형태', '금액', '적용 기간', '사유']} empty={d.wages.length === 0}>
                  {d.wages.map((w) => (
                    <tr key={w.id}>
                      <td className="table__main">{WAGE_LABEL[w.wageType]}</td>
                      <td data-label="금액">
                        {w.followTable ? <><Badge tone="blue">급여표 {gradeName(w.jobGradeCode)} {w.step}호봉</Badge> <span className="muted sm">저장 당시 {won(w.amount)}</span></> : won(w.amount)}
                      </td>
                      <td data-label="적용 기간">{period(w)}</td><td data-label="사유">{w.reason ?? ''}</td>
                      {rowActions('wages', w, `${WAGE_LABEL[w.wageType]} ${period(w)}`)}
                    </tr>
                  ))}
                </History>
                <History label="연봉 구성 이력" head={['적용 기간', '기본 임금', '고정 수당(월)', '월 합계', '연 환산 합계']} empty={!comp || comp.history.length === 0} noActions>
                  {comp?.history.map((h) => (
                    <tr key={h.from}>
                      <td className="table__main nowrap">{h.from} ~ {h.to ?? ''}</td>
                      <td data-label="기본 임금" className="num nowrap">{h.wageType === 'ANNUAL' ? `연 ${won(h.baseAnnual)}` : won(h.baseMonthly)}</td>
                      <td data-label="고정 수당(월)" className="num nowrap">{won(h.fixedMonthly)}</td>
                      <td data-label="월 합계" className="num nowrap">{won(h.monthlyTotal)}</td>
                      <td data-label="연 환산 합계" className="num nowrap">{won(h.annualTotal)}</td>
                    </tr>
                  ))}
                </History>
                <p className="muted sm" role="note">연봉의 월 금액은 연봉 ÷ 12(원 미만 버림), 연 환산은 월급 × 12 + 고정 수당 × 12예요. 일급·시급은 환산하지 않아요.</p>
                <p className="muted sm" role="note">근로계약의 임금은 참고로만 보여 줘요. 급여 계산에는 위 임금 이력만 써요.</p>
                <History label="근로계약 임금(참고)" head={['계약 기간', '임금', '단위']} empty={d.contractWages.length === 0} noActions>
                  {d.contractWages.map((c) => (
                    <tr key={c.contractId}>
                      <td className="table__main">{c.startDate} ~ {c.endDate ?? ''}</td><td data-label="임금">{won(c.wageAmount)}</td>
                      <td data-label="단위">{c.wageUnit ?? ''}</td>
                    </tr>
                  ))}
                </History>
              </>
            )}
            {tab === '고정 수당' && (
              <History label="고정 수당 이력" head={['급여항목', '금액', '적용 기간']} empty={d.fixedItems.length === 0}>
                {d.fixedItems.map((x) => (
                  <tr key={x.id}>
                    <td className="table__main">{x.itemCode}</td><td data-label="금액">{won(x.amount)}</td><td data-label="적용 기간">{period(x)}</td>
                    {rowActions('fixed-items', x, `${x.itemCode} ${period(x)}`)}
                  </tr>
                ))}
              </History>
            )}
            {tab === '세금' && (
              <History label="세금 기준 이력" head={['공제대상 가족 수', '자녀 수', '원천징수 비율', '적용 기간']} empty={d.taxFamilies.length === 0}>
                {d.taxFamilies.map((t) => (
                  <tr key={t.id}>
                    <td className="table__main">{t.familyCount}명</td><td data-label="자녀 수">{t.childCount}명</td>
                    <td data-label="원천징수 비율">{t.withholdingRatio == null ? '기본' : `${t.withholdingRatio}%`}</td><td data-label="적용 기간">{period(t)}</td>
                    {rowActions('tax-families', t, period(t))}
                  </tr>
                ))}
              </History>
            )}
            {tab === '외국인 단일세율' && (
              <>
                <p className="muted sm" role="note">
                  조세특례제한법 제18조의2의 외국인근로자 단일세율 적용신청서를 받은 정기 급여에만 써요. 세율과 적용 요건(근로 개시 시한·적용 기간)은
                  법령 기준값으로 확인하고, 요건을 넘긴 달은 소득세를 계산하지 않고 경고로 알려요. 상여·기타 급여는 국세청 해석 확인 전이라 받지 않아요.
                </p>
                <History label="단일세율 신청 이력" head={['급여 구분', '국내 최초 근로일', '신청서 제출일', '포기신청서 제출일', '적용 기간']} empty={d.foreignFlats.length === 0}>
                  {d.foreignFlats.map((x) => (
                    <tr key={x.id}>
                      <td className="table__main">정기 급여</td><td data-label="국내 최초 근로일">{x.firstWorkDate}{x.reentryWorkDate ? ` (재입국 ${x.reentryWorkDate})` : ''}</td>
                      <td data-label="신청서 제출일">{x.appliedOn}</td>
                      <td data-label="포기신청서 제출일">{x.withdrawnOn ?? '—'}</td><td data-label="적용 기간">{period(x)}</td>
                      {rowActions('foreign-flats', x, `단일세율 ${period(x)}`)}
                    </tr>
                  ))}
                </History>
              </>
            )}
            {tab === '보험' && (
              <>
              <History label="보험 이력" head={['보험', '상태', '취득·상실일', '신고 기준 금액', '적용 기간']} empty={d.insurances.length === 0}>
                {d.insurances.map((i) => (
                  <tr key={i.id}>
                    <td className="table__main">{INSURANCE_LABEL[i.insurance]}</td><td data-label="상태">{STATUS_LABEL[i.status]}</td>
                    <td data-label="취득·상실일">{i.eventDate}</td><td data-label="신고 기준 금액">{won(i.baseAmount)}</td><td data-label="적용 기간">{period(i)}</td>
                    {rowActions('insurances', i, `${INSURANCE_LABEL[i.insurance]} ${period(i)}`)}
                  </tr>
                ))}
              </History>
              <InsuranceLeaveSection api={leaveApi} empId={empId} today={asOf} toast={toast} canWrite={canWrite} canDelete={canDelete} />
              </>
            )}
            {tab === '계좌' && (
              <History label="지급 계좌 이력" head={['은행', '계좌번호', '예금주', '적용 기간']} empty={d.accounts.length === 0}>
                {d.accounts.map((a) => (
                  <tr key={a.id}>
                    <td className="table__main">{bankName(a.bankCode)}</td>
                    <td data-label="계좌번호">{shown?.id === a.id ? shown.no : a.accountNoMasked}</td>
                    <td data-label="예금주">{a.holderName}</td><td data-label="적용 기간">{period(a)}</td>
                    {rowActions('accounts', a, `${bankName(a.bankCode)} ${a.accountNoMasked}`,
                      shown?.id === a.id
                        ? <button type="button" className="glass pill" onClick={() => setShown(null)}>가리기</button>
                        : <button type="button" className="glass pill" onClick={() => setRevealing(a)}>원문 보기</button>)}
                  </tr>
                ))}
              </History>
            )}
          </div>
        </Card>
      )}

      <Modal open={editing !== null} onClose={() => setEditing(null)} title={`${tab} 새 적용 기간`}>
        {editing && f && (
          <form className="form" onSubmit={(e) => void submit(e)} noValidate aria-label="급여 정보 저장">
            {editing.kind === 'wages' && (
              <>
                <Field label="임금 형태">
                  <select className="input" value={f.wageType as string} onChange={(e) => set({ wageType: e.target.value as WageType })}>
                    {Object.entries(WAGE_LABEL).map(([k, v]) => <option key={k} value={k}>{v}</option>)}
                  </select>
                </Field>
                <Field label="급여표 따름(끄면 개인 금액이 우선)">
                  <Toggle checked={Boolean(f.followTable)} label="급여표 따름"
                    onChange={(on) => set(on ? { followTable: true, jobGradeCode: grades[0]?.code ?? null, step: 1 } : { followTable: false, jobGradeCode: null, step: null })} />
                </Field>
                {f.followTable ? (
                  <>
                    <Field label="직급">
                      <select className="input" value={(f.jobGradeCode as string) ?? ''} onChange={(e) => set({ jobGradeCode: e.target.value || null })}>
                        <option value="">직급 고르기</option>
                        {grades.map((g) => <option key={g.code} value={g.code}>{g.name}</option>)}
                      </select>
                    </Field>
                    <Field label="호봉"><input className="input num" inputMode="numeric" value={f.step == null ? '' : String(f.step)} onChange={(e) => set({ step: num(e.target.value) })} /></Field>
                    <p className="muted sm">금액은 적용 시작일에 유효한 급여표에서 읽고, 급여 계산은 그 달 말일에 유효한 급여표 금액을 써요.</p>
                  </>
                ) : (
                  <Field label="금액(원)"><MoneyInput value={f.amount as number | null} onChange={(v) => set({ amount: num(v) })} /></Field>
                )}
                <Field label="변경 사유"><input className="input" maxLength={200} value={(f.reason as string) ?? ''} onChange={(e) => set({ reason: e.target.value || null })} /></Field>
              </>
            )}
            {editing.kind === 'fixed-items' && (
              <>
                <Field label="급여항목 코드"><input className="input" value={f.itemCode as string} placeholder="급여항목 관리의 지급·공제 항목 코드(공제는 매달 빼는 고정 공제)"
                  onChange={(e) => set({ itemCode: e.target.value.toUpperCase() })} /></Field>
                <Field label="금액(원)"><MoneyInput value={f.amount as number | null} onChange={(v) => set({ amount: num(v) })} /></Field>
              </>
            )}
            {editing.kind === 'tax-families' && (
              <>
                <Field label="공제대상 가족 수"><input className="input" inputMode="numeric" value={String(f.familyCount ?? '')} onChange={(e) => set({ familyCount: num(e.target.value) })} /></Field>
                <Field label="자녀 수"><input className="input" inputMode="numeric" value={String(f.childCount ?? '')} onChange={(e) => set({ childCount: num(e.target.value) ?? 0 })} /></Field>
                <Field label="원천징수 비율(%)"><input className="input" inputMode="numeric" value={f.withholdingRatio == null ? '' : String(f.withholdingRatio)}
                  placeholder="비우면 기본" onChange={(e) => set({ withholdingRatio: num(e.target.value) })} /></Field>
                <p className="muted sm">선택할 수 있는 비율은 법령 기준값으로 급여 계산에서 확인해요.</p>
              </>
            )}
            {editing.kind === 'insurances' && (
              <>
                <Field label="보험">
                  <select className="input" value={f.insurance as string} onChange={(e) => set({ insurance: e.target.value as InsuranceKind })}>
                    {Object.entries(INSURANCE_LABEL).map(([k, v]) => <option key={k} value={k}>{v}</option>)}
                  </select>
                </Field>
                <Field label="상태">
                  <select className="input" value={f.status as string} onChange={(e) => set({ status: e.target.value as InsuranceStatus })}>
                    {Object.entries(STATUS_LABEL).map(([k, v]) => <option key={k} value={k}>{v}</option>)}
                  </select>
                </Field>
                <Field label="취득·상실·변경일"><DateField value={f.eventDate as string} onChange={(v) => set({ eventDate: v })} /></Field>
                <Field label="신고 기준 금액(원)"><MoneyInput value={f.baseAmount as number | null} onChange={(v) => set({ baseAmount: num(v) })} /></Field>
              </>
            )}
            {editing.kind === 'accounts' && (
              <>
                <Field label="은행">
                  <select className="input" value={f.bankCode as string} onChange={(e) => set({ bankCode: e.target.value })}>
                    <option value="">은행 고르기</option>
                    {banks.map((b) => <option key={b.code} value={b.code}>{b.name}</option>)}
                  </select>
                </Field>
                {banks.length === 0 && <p className="muted sm">공통코드 관리의 은행(PAY_BANK)에 쓰는 은행을 먼저 넣어 주세요.</p>}
                <Field label="계좌번호"><input className="input" autoComplete="off" inputMode="numeric" value={f.accountNo as string} onChange={(e) => set({ accountNo: e.target.value })} /></Field>
                <Field label="예금주"><input className="input" maxLength={100} value={f.holderName as string} onChange={(e) => set({ holderName: e.target.value })} /></Field>
                <p className="muted sm">계좌번호는 암호화해 저장하고 화면에는 뒤 4자리만 보여요.</p>
              </>
            )}
            {editing.kind === 'foreign-flats' && (
              <>
                <Field label="급여 구분"><input className="input" value="정기 급여" readOnly /></Field>
                <Field label="국내 최초 근로일"><DateField value={f.firstWorkDate as string} onChange={(v) => set({ firstWorkDate: v })} /></Field>
                <Field label="재입국 근무일(해당자만)"><DateField value={(f.reentryWorkDate as string) ?? ''} onChange={(v) => set({ reentryWorkDate: v || null })} /></Field>
                <p className="muted sm">최초 근로일이 2014-01-01 전이면 그날부터 적용 기간을 세요. 2013년 이전에 출국했다가 2014년 이후 다시 근무했다면 그 첫 근무일을 넣어요.</p>
                <Field label="적용신청서 제출일"><DateField value={f.appliedOn as string} onChange={(v) => set({ appliedOn: v })} /></Field>
                <p className="muted sm">같은 급여 구분의 앞 신청은 새 적용 시작일 전날로 끝나요.</p>
              </>
            )}
            <Field label="적용 시작일"><DateField value={f.effectiveFrom as string} onChange={(v) => set({ effectiveFrom: v })} /></Field>
            {editing.kind === 'foreign-flats'
              ? <FlatEndFields value={editing.form as SaveMap['foreign-flats']} onChange={set} />
              : <Field label="적용 종료일"><DateField value={(f.effectiveTo as string) ?? ''} onChange={(v) => set({ effectiveTo: v || null })} /></Field>}
            {formError && <p className="badge badge--red" role="alert">{formError}</p>}
            <div className="form__actions">
              <button type="button" className="btn btn--ghost" onClick={() => setEditing(null)}>닫기</button>
              <button type="submit" className="btn btn--primary" disabled={busy}>저장</button>
            </div>
          </form>
        )}
      </Modal>

      <Modal open={ending !== null} onClose={() => setEnding(null)} title="적용 종료일">
        {ending && (
          <form className="form" onSubmit={(e) => void confirmEnd(e)} noValidate aria-label="적용 종료일 저장">
            {ending.kind === 'foreign-flats' ? (
              <FlatEndFields value={{ ...ending.req as SaveMap['foreign-flats'], effectiveTo: ending.to }}
                onChange={(patch) => setEnding({ ...ending, req: { ...ending.req, ...patch }, to: patch.effectiveTo ?? '' })} />
            ) : (
              <>
                <p className="sm">{ending.label} 이력을 이 날짜(포함)까지 적용하고 끝내요. 다음 기간은 그다음 날부터 새 적용 기간으로 넣어 주세요.</p>
                <Field label="적용 종료일"><DateField value={ending.to} onChange={(v) => setEnding((x) => (x ? { ...x, to: v } : x))} /></Field>
              </>
            )}
            {endError && <p className="badge badge--red" role="alert">{endError}</p>}
            <div className="form__actions">
              <button type="button" className="btn btn--ghost" onClick={() => setEnding(null)}>닫기</button>
              <button type="submit" className="btn btn--primary" disabled={busy}>저장</button>
            </div>
          </form>
        )}
      </Modal>

      <Modal open={deleting !== null} onClose={() => setDeleting(null)} title="이력 삭제">
        {deleting && (
          <div className="form">
            <p className="sm">{deleting.label} 이력을 삭제할까요?</p>
            <div className="form__actions">
              <button type="button" className="btn btn--ghost" onClick={() => setDeleting(null)}>닫기</button>
              <button type="button" className="btn btn--primary" disabled={busy} onClick={() => void confirmDelete()}>삭제하기</button>
            </div>
          </div>
        )}
      </Modal>

      {revealing && <RevealDialog api={api} account={revealing} onClose={() => setRevealing(null)} onRevealed={revealed} />}
    </>
  );
}

function FlatEndFields({ value, onChange }: {
  value: SaveMap['foreign-flats'];
  onChange: (patch: { withdrawnOn: string | null; effectiveTo: string | null }) => void;
}) {
  return (
    <>
      <p className="muted sm">포기신청서를 제출하면 그해 말까지 단일세율을 적용해요. 연도 중 종료일은 퇴직일만 입력할 수 있어요.</p>
      <Field label="포기신청서 제출일">
        {/* 조세특례제한법 시행령 제16조의2제7항, 소득세법 제5조제1항 */}
        <DateField value={value.withdrawnOn ?? ''} onChange={(v) => onChange({
          withdrawnOn: v || null, effectiveTo: v ? `${v.slice(0, 4)}-12-31` : null,
        })} />
      </Field>
      <Field label="적용 종료일">
        <DateField value={value.effectiveTo ?? ''} disabled={!!value.withdrawnOn}
          onChange={(v) => onChange({ withdrawnOn: null, effectiveTo: v || null })} />
      </Field>
    </>
  );
}

function Field({ label, children }: { label: string; children: ReactNode }) {
  return <label className="field"><span className="field__label">{label}</span>{children}</label>;
}

function History({ label, head, empty, noActions, children }: { label: string; head: string[]; empty: boolean; noActions?: boolean; children: ReactNode }) {
  if (empty) return <p className="muted code-empty">{label}이 없어요</p>;
  return (
    <div className="table-wrap">
      <table className="code-table table--cards" aria-label={label}>
        <thead><tr>{head.map((h) => <th key={h}>{h}</th>)}{!noActions && <th />}</tr></thead>
        <tbody>{children}</tbody>
      </table>
    </div>
  );
}

/** 계좌번호 원문 보기. 사유 2~200자를 받은 뒤 서버가 조회 기록(PAY_ACCOUNT)을 남기고 원문을 준다. */
function RevealDialog({ api, account, onClose, onRevealed }: {
  api: PayEmpInfoApi; account: Account; onClose: () => void; onRevealed: (id: number, no: string) => void;
}) {
  const [reason, setReason] = useState('');
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const trimmed = reason.trim();
  const ok = trimmed.length >= REASON_MIN && trimmed.length <= REASON_MAX;
  const submit = async (e: FormEvent) => {
    e.preventDefault();
    if (!ok || busy) return;
    setBusy(true); setError(null);
    try {
      const r = await api.reveal(account.id, trimmed);
      onRevealed(r.accountId, r.accountNo);
    } catch (ex) { setError(errText(ex, '원문을 불러오지 못했어요')); } finally { setBusy(false); }
  };
  return (
    <Modal open onClose={onClose} title="계좌번호 원문 보기">
      <form className="form" onSubmit={(e) => void submit(e)}>
        <p className="muted sm">{account.accountNoMasked} · {account.holderName}</p>
        <label className="field">
          <span className="field__label">열람 사유 (필수, {REASON_MIN}~{REASON_MAX}자)</span>
          <textarea className="input" aria-label="열람 사유" rows={3} maxLength={REASON_MAX} value={reason}
            placeholder="예: 급여 이체 오류 확인" onChange={(e) => setReason(e.target.value)} />
        </label>
        <p className="muted sm">열 때마다 누가·언제·누구의 계좌를·왜 봤는지 개인정보 조회 기록에 남아요. 원문은 30초 뒤 다시 가려져요.</p>
        {error && <p className="badge badge--red" role="alert">{error}</p>}
        <Actions primary={<button type="submit" className="btn btn--primary" disabled={!ok || busy}>원문 보기</button>}>
          <button type="button" className="btn btn--ghost" onClick={onClose}>닫기</button>
        </Actions>
      </form>
    </Modal>
  );
}
