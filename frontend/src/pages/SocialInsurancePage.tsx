import { useEffect, useState, type FormEvent } from 'react';
import { LuPlus, LuRefreshCw, LuShieldAlert } from 'react-icons/lu';
import { Actions, Badge, Card, CardHead, DateField, Modal, MoneyInput, MonthField, PageHead, Segmented } from '../components/ui';
import { EmployeeImportDialog, type ImportWording } from '../components/EmployeeImport';
import {
  GROUP_LABEL, INSURANCE_LABEL, UNIT_LABEL, socialInsuranceApi, totalRate, validateAccident, validateOverride,
  type AdjustmentHistory, type AccidentRate, type AccidentRates, type AccidentSave, type InsuranceRates, type Ledger, type Notices, type OverrideSave,
  type RateOverride, type SocialInsuranceApi,
} from '../api/socialInsurance';
import { seoulToday } from '../api/employees';
import { insuranceLeaveApi, type InsuranceLeaveApi } from '../api/insuranceLeave';
import { InsuranceReconciliation } from '../components/InsuranceReconciliation';
import { InsuranceOverview } from '../components/InsuranceOverview';
import { InsuranceReports } from '../components/InsuranceReports';
import { InsuranceLeaveReportTab } from '../components/InsuranceLeave';
import { canManagePayrollInputs, canScreen } from '../nav';
import { useData, useStore } from '../state/store';

/**
 * 급여관리 > 4대보험 관리(2026-12-27). 서버 `/api/social-insurance` 와 같은 PAYROLL_CLOSE + 화면 권한(socialInsurance).
 * 요율: 기준일에 급여 계산이 쓰는 4대보험 요율·기준값(법령 데이터, 읽기 전용). 산재보험료율: 사업장별로 회사가 넣는 값.
 */
export function SocialInsurancePage() {
  const { me } = useData();
  const { toast } = useStore();
  if (!canManagePayrollInputs(me.permissions) || !canScreen(me.screens, 'socialInsurance', 'VIEW')) {
    return (
      <>
        <PageHead title="4대보험 관리" />
        <Card i={1}>
          <CardHead title="급여 담당자만 볼 수 있어요" sub="급여 마감 권한이 있는 계정으로 관리해요" right={<LuShieldAlert className="muted" />} />
        </Card>
      </>
    );
  }
  return <SocialInsuranceManager api={socialInsuranceApi} toast={toast}
    canWrite={canScreen(me.screens, 'socialInsurance', 'WRITE')} canDelete={canScreen(me.screens, 'socialInsurance', 'DELETE')} />;
}

const TABS = ['통합 현황', '요율', '산재보험료율', '보수월액·고지 금액', '통합 신고', '휴직 신고', '추징·환급', '예수금'] as const;
type Tab = typeof TABS[number];
const errText = (e: unknown, fallback: string) => (e instanceof Error ? e.message : fallback);
const TIER_LABEL: Record<number, string> = { 1: '150명 미만', 2: '150명 이상 우선지원대상', 3: '150~999명', 4: '1천명 이상·국가/지자체' };

export function SocialInsuranceManager({ api, leaveApi = insuranceLeaveApi, toast, canWrite, canDelete, today = seoulToday() }: {
  api: SocialInsuranceApi; leaveApi?: InsuranceLeaveApi; toast: (text: string) => void; canWrite: boolean; canDelete: boolean; today?: string;
}) {
  const [tab, setTab] = useState<Tab>('요율');
  return (
    <>
      <PageHead title="4대보험 관리" sub="4대보험 요율 확인, 사업장별 산재보험료율, 보수월액·공단 고지 금액, 예수금을 관리해요" />
      <Card i={1}>
        <CardHead title={<Segmented small scroll options={TABS} value={tab} onChange={setTab} label="4대보험 탭" />} />
        {tab === '통합 현황' ? <InsuranceOverview today={today} toast={toast} />
          : tab === '요율' ? <RatesTab api={api} toast={toast} canWrite={canWrite} canDelete={canDelete} today={today} />
          : tab === '산재보험료율' ? <AccidentTab api={api} toast={toast} canWrite={canWrite} canDelete={canDelete} today={today} />
            : tab === '보수월액·고지 금액' ? <NoticeTab api={api} toast={toast} canWrite={canWrite} canDelete={canDelete} today={today} />
              : tab === '통합 신고' ? <InsuranceReports canWrite={canWrite} toast={toast} today={today} />
              : tab === '추징·환급' ? <AdjustmentTab canDelete={canDelete} api={api} toast={toast} canWrite={canWrite} today={today} />
              : tab === '휴직 신고' ? <InsuranceLeaveReportTab canDelete={canDelete} api={leaveApi} toast={toast} canWrite={canWrite} today={today} />
                : <LedgerTab api={api} toast={toast} canWrite={canWrite} today={today} />}
      </Card>
    </>
  );
}

function fmt(v: number | null, unit: string | null) {
  if (v == null) return null;
  const n = unit === 'WON' ? v.toLocaleString('ko-KR') : String(v);
  return `${n}${unit ? UNIT_LABEL[unit] ?? '' : ''}`;
}

function RatesTab({ api, toast, canWrite, canDelete, today }: {
  api: SocialInsuranceApi; toast: (text: string) => void; canWrite: boolean; canDelete: boolean; today: string;
}) {
  const [date, setDate] = useState(today);
  const [data, setData] = useState<InsuranceRates | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [reload, setReload] = useState(0);
  useEffect(() => {
    let alive = true;
    setError(null);
    api.rates(date).then((d) => { if (alive) setData(d); }, (e) => { if (alive) setError(errText(e, '요율을 불러오지 못했어요')); });
    return () => { alive = false; };
  }, [api, date, reload]);
  const missing = data?.rates.filter((r) => r.value == null) ?? [];
  return (
    <div className="section-stack">
      <p className="muted sm" role="note">
        요율·상하한·끝수 단위는 법령 데이터라 회사가 고치지 않아요. 기준일에 급여 계산이 쓰는 값을 보여 줘요. 법령 데이터가 아직 없는 값은
        아래 회사 임시 기준값으로 잠시 채울 수 있어요. 고용안정·직업능력개발 구간은
        회사 설정 › 급여에서, 산재보험료율은 옆 탭에서 정해요.
      </p>
      <div className="form__row">
        <label className="field"><span className="field__label">기준일</span>
          <DateField value={date} onChange={(v) => v && setDate(v)} aria-label="요율 기준일" /></label>
      </div>
      {error && <p className="badge badge--red" role="alert">{error}</p>}
      {data && (
        <>
          <p className="sm" aria-label="고용안정 구간">
            고용안정·직업능력개발 구간: {data.stabilityTier ? <b>{TIER_LABEL[data.stabilityTier] ?? data.stabilityTier}</b>
              : <Badge tone="amber">아직 안 골랐어요 — 고용보험을 계산하지 않아요</Badge>}
          </p>
          {missing.length > 0 && (
            <p className="badge badge--amber" role="status">그날 값이 없는 항목 {missing.length}개 — 그 항목을 쓰는 보험은 계산하지 않고 경고만 남겨요</p>
          )}
          <div className="table-wrap">
            <table className="code-table table--cards" aria-label="4대보험 요율">
              <thead><tr><th>보험</th><th>항목</th><th>값</th><th>적용 기간</th><th>근거</th></tr></thead>
              <tbody>
                {data.rates.map((r) => (
                  <tr key={r.itemCode}>
                    <td data-label="보험">{GROUP_LABEL[r.group]}</td>
                    <td className="table__main">{r.itemName} <span className="muted sm">{r.itemCode}</span></td>
                    <td data-label="값">{fmt(r.value, r.unit) ?? <Badge tone="amber">그날 값 없음</Badge>}
                      {r.source === 'COMPANY' && <> <Badge tone="amber">회사 임시</Badge></>}</td>
                    <td data-label="적용 기간">{r.effectiveFrom ? `${r.effectiveFrom} ~ ${r.effectiveUntil ?? ''}` : '—'}</td>
                    <td data-label="근거" className="sm">
                      {r.sourceUrl ? <a href={r.sourceUrl} target="_blank" rel="noreferrer">{(r.legalBasis ?? '').split('|')[0].trim() || '원문'}</a>
                        : (r.legalBasis ?? '').split('|')[0].trim()}
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
          <OverrideCard api={api} toast={toast} canWrite={canWrite} canDelete={canDelete} date={date} data={data}
            onChanged={() => setReload((n) => n + 1)} />
        </>
      )}
    </div>
  );
}

const blankOverride = (date: string, itemCode: string): OverrideSave => ({ itemCode, value: '', effectiveFrom: date, effectiveTo: '', memo: '' });

/**
 * 회사 임시 기준값(V152): 법령 데이터가 아직 반영되지 않았을 때 회사가 공단 안내·고시 값을 넣어 두는 곳.
 * 법령 데이터가 있으면 그 값이 우선이고, 쓴 사원에게는 급여 결과 확인 사항으로 남긴다.
 */
function OverrideCard({ api, toast, canWrite, canDelete, date, data, onChanged }: {
  api: SocialInsuranceApi; toast: (text: string) => void; canWrite: boolean; canDelete: boolean; date: string;
  data: InsuranceRates; onChanged: () => void;
}) {
  const [editing, setEditing] = useState<OverrideSave | null>(null);
  const [formError, setFormError] = useState<string | null>(null);
  const [deleting, setDeleting] = useState<RateOverride | null>(null);
  const [busy, setBusy] = useState(false);
  const list = data.overrides ?? [];
  const nameOf = (code: string) => data.rates.find((r) => r.itemCode === code)?.itemName ?? code;
  const options = data.rates.filter((r) => r.group !== 'OTHER');
  const firstMissing = data.rates.find((r) => r.value == null)?.itemCode ?? options[0]?.itemCode ?? '';
  const set = (p: Partial<OverrideSave>) => setEditing((e) => (e ? { ...e, ...p } : e));
  const submit = async (ev: FormEvent) => {
    ev.preventDefault();
    if (!editing) return;
    const err = validateOverride(editing);
    if (err) { setFormError(err); return; }
    setBusy(true);
    try {
      await api.addOverride(editing);
      toast('회사 임시 기준값을 저장했어요');
      setEditing(null);
      onChanged();
    } catch (e) {
      setFormError(errText(e, '저장하지 못했어요'));
    } finally {
      setBusy(false);
    }
  };
  const confirmDelete = async () => {
    if (!deleting) return;
    setBusy(true);
    try {
      await api.deleteOverride(deleting.overrideId);
      toast('회사 임시 기준값을 삭제했어요');
      setDeleting(null);
      onChanged();
    } catch (e) {
      toast(errText(e, '삭제하지 못했어요'));
    } finally {
      setBusy(false);
    }
  };
  return (
    <section className="section-stack" aria-label="회사 임시 기준값">
      <h3 className="sm"><b>회사 임시 기준값</b></h3>
      <p className="muted sm" role="note">
        새해 요율처럼 법령 데이터가 아직 반영되지 않은 값을 공단 안내·고시대로 잠시 넣어 두는 곳이에요. 법령 데이터가 들어오면 그 값이
        먼저 쓰이고, 회사 값을 쓴 사원은 급여 결과에 확인 사항으로 남아요. 출처 메모는 꼭 넣어 주세요.
      </p>
      <Actions primary={canWrite && (
        <button type="button" className="btn btn--primary" disabled={!firstMissing}
          onClick={() => { setFormError(null); setEditing(blankOverride(date, firstMissing)); }}><LuPlus /> 임시 기준값 추가</button>
      )} />
      {list.length === 0 ? <p className="muted code-empty">등록된 회사 임시 기준값이 없어요</p> : (
        <div className="table-wrap">
          <table className="code-table table--cards" aria-label="회사 임시 기준값 목록">
            <thead><tr><th>항목</th><th>값</th><th>적용 기간</th><th>출처 메모</th><th /></tr></thead>
            <tbody>
              {list.map((o) => (
                <tr key={o.overrideId}>
                  <td className="table__main">{nameOf(o.itemCode)} <span className="muted sm">{o.itemCode}</span></td>
                  <td data-label="값">{o.value}</td>
                  <td data-label="적용 기간">{o.effectiveFrom} ~ {o.effectiveTo ?? ''}</td>
                  <td data-label="출처 메모" className="sm">{o.memo}</td>
                  <td className="btn-row code-table__actions">
                    {canDelete && <button type="button" className="glass pill" disabled={busy} onClick={() => setDeleting(o)}>삭제</button>}
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
      <Modal open={editing !== null} onClose={() => setEditing(null)} title="회사 임시 기준값 추가">
        {editing && (
          <form className="form" onSubmit={(e) => void submit(e)} noValidate aria-label="회사 임시 기준값">
            <label className="field"><span className="field__label">항목</span>
              <select className="input" value={editing.itemCode} onChange={(e) => set({ itemCode: e.target.value })}>
                {options.map((r) => <option key={r.itemCode} value={r.itemCode}>{r.itemName}{r.value == null ? ' (그날 값 없음)' : ''}</option>)}
              </select></label>
            <label className="field"><span className="field__label">값 (법령 데이터와 같은 단위: %는 숫자만, 원은 원 단위)</span>
              <input className="input" inputMode="decimal" value={editing.value} onChange={(e) => set({ value: e.target.value })} /></label>
            <div className="form__row">
              <label className="field"><span className="field__label">적용 시작일</span>
                <DateField value={editing.effectiveFrom} onChange={(v) => set({ effectiveFrom: v })} required /></label>
              <label className="field"><span className="field__label">적용 종료일 (선택)</span>
                <DateField value={editing.effectiveTo} min={editing.effectiveFrom || undefined} onChange={(v) => set({ effectiveTo: v })} /></label>
            </div>
            <label className="field"><span className="field__label">출처 메모</span>
              <input className="input" maxLength={200} placeholder="예: 보건복지부 고시 제2026-○○호" value={editing.memo} onChange={(e) => set({ memo: e.target.value })} /></label>
            {formError && <p className="badge badge--red" role="alert">{formError}</p>}
            <div className="form__actions">
              <button type="button" className="btn btn--ghost" onClick={() => setEditing(null)}>닫기</button>
              <button type="submit" className="btn btn--primary" disabled={busy}>저장</button>
            </div>
          </form>
        )}
      </Modal>
      <Modal open={deleting !== null} onClose={() => setDeleting(null)} title="회사 임시 기준값 삭제">
        {deleting && (
          <div className="form">
            <p className="sm">{nameOf(deleting.itemCode)}의 {deleting.effectiveFrom} ~ {deleting.effectiveTo ?? ''} 값({deleting.value})을 삭제할까요? 이미 계산한 급여 결과는 바뀌지 않아요.</p>
            <div className="form__actions">
              <button type="button" className="btn btn--ghost" onClick={() => setDeleting(null)}>닫기</button>
              <button type="button" className="btn btn--primary" disabled={busy} onClick={() => void confirmDelete()}>삭제하기</button>
            </div>
          </div>
        )}
      </Modal>
    </section>
  );
}

const blank = (today: string, site: string): AccidentSave => ({
  siteCode: site, industryCode: '', industryName: '', industryRate: '', commuteRate: '', effectiveFrom: today, effectiveTo: '', memo: '',
});
const toSave = (r: AccidentRate): AccidentSave => ({
  siteCode: r.siteCode, industryCode: r.industryCode ?? '', industryName: r.industryName, industryRate: String(r.industryRate),
  commuteRate: String(r.commuteRate), effectiveFrom: r.effectiveFrom, effectiveTo: r.effectiveTo ?? '', memo: r.memo ?? '',
});

function AccidentTab({ api, toast, canWrite, canDelete, today }: {
  api: SocialInsuranceApi; toast: (text: string) => void; canWrite: boolean; canDelete: boolean; today: string;
}) {
  const [data, setData] = useState<AccidentRates | null>(null);
  const [reload, setReload] = useState(0);
  const [loadError, setLoadError] = useState<string | null>(null);
  const [editing, setEditing] = useState<{ id: number | null; f: AccidentSave } | null>(null);
  const [formError, setFormError] = useState<string | null>(null);
  const [deleting, setDeleting] = useState<AccidentRate | null>(null);
  const [busy, setBusy] = useState(false);
  useEffect(() => {
    let alive = true;
    api.accidentRates().then((d) => { if (alive) { setData(d); setLoadError(null); } },
      (e) => { if (alive) setLoadError(errText(e, '산재보험료율을 불러오지 못했어요')); });
    return () => { alive = false; };
  }, [api, reload]);

  const current = (site: string) => data?.rates.find((r) => r.siteCode === site && r.effectiveFrom <= today
    && (r.effectiveTo == null || r.effectiveTo >= today));
  const set = (p: Partial<AccidentSave>) => setEditing((e) => (e ? { ...e, f: { ...e.f, ...p } } : e));
  const submit = async (ev: FormEvent) => {
    ev.preventDefault();
    if (!editing) return;
    const err = validateAccident(editing.f);
    if (err) { setFormError(err); return; }
    setBusy(true);
    try {
      if (editing.id == null) await api.createAccident(editing.f);
      else await api.updateAccident(editing.id, editing.f);
      toast('산재보험료율을 저장했어요');
      setEditing(null);
      setReload((n) => n + 1);
    } catch (e) {
      setFormError(errText(e, '저장하지 못했어요'));
    } finally {
      setBusy(false);
    }
  };
  const confirmDelete = async () => {
    if (!deleting) return;
    setBusy(true);
    try {
      await api.deleteAccident(deleting.rateId);
      toast('산재보험료율을 삭제했어요');
      setDeleting(null);
      setReload((n) => n + 1);
    } catch (e) {
      toast(errText(e, '삭제하지 못했어요'));
    } finally {
      setBusy(false);
    }
  };

  return (
    <div className="section-stack">
      <p className="muted sm" role="note">
        산재보험료율은 사업종류별 고시 요율에 개별실적 요율 등이 더해져 사업장마다 달라요. 근로복지공단이 알려 준 최종 요율을 천분율(‰)로 넣어
        주세요. 급여 계산은 사원의 사업장에 귀속월 말일 기준 요율을 써서 사업주 부담(월평균보수 × 요율)을 계산해요.
      </p>
      <Actions primary={canWrite && (
        <button type="button" className="btn btn--primary" disabled={!data || data.sites.length === 0}
          onClick={() => { setFormError(null); setEditing({ id: null, f: blank(today, data?.sites[0]?.siteCode ?? '') }); }}><LuPlus /> 요율 추가</button>
      )}>
        <button type="button" className="glass pill" onClick={() => setReload((n) => n + 1)} aria-label="새로고침"><LuRefreshCw /></button>
      </Actions>
      {loadError && <p className="badge badge--red" role="alert">{loadError}</p>}
      {data && (
        <ul className="list-plain sm" aria-label="사업장별 현재 요율">
          {data.sites.map((s) => {
            const c = current(s.siteCode);
            return (
              <li key={s.siteCode}><b>{s.siteName}</b> <span className="muted">{s.siteCode}</span> —{' '}
                {c ? <>{totalRate(c)}‰ <span className="muted">({c.industryName})</span></> : <Badge tone="amber">오늘 요율 없음 — 산재보험을 계산하지 않아요</Badge>}
              </li>
            );
          })}
        </ul>
      )}
      {data && (data.rates.length === 0 ? <p className="muted code-empty">등록된 산재보험료율이 없어요</p> : (
        <div className="table-wrap">
          <table className="code-table table--cards" aria-label="산재보험료율 목록">
            <thead><tr><th>사업장</th><th>사업종류</th><th>요율(‰)</th><th>적용 기간</th><th>메모</th><th /></tr></thead>
            <tbody>
              {data.rates.map((r) => (
                <tr key={r.rateId}>
                  <td className="table__main">{r.siteName} <span className="muted sm">{r.siteCode}</span></td>
                  <td data-label="사업종류">{r.industryName}{r.industryCode && <span className="muted sm"> {r.industryCode}</span>}</td>
                  <td data-label="요율(‰)"><b>{totalRate(r)}</b> <span className="muted sm">사업종류 {r.industryRate} + 출퇴근 {r.commuteRate}</span></td>
                  <td data-label="적용 기간">{r.effectiveFrom} ~ {r.effectiveTo ?? ''}</td>
                  <td data-label="메모" className="sm">{r.memo ?? ''}</td>
                  <td className="btn-row code-table__actions">
                    {canWrite && <button type="button" className="glass pill" disabled={busy}
                      onClick={() => { setFormError(null); setEditing({ id: r.rateId, f: toSave(r) }); }}>수정</button>}
                    {canDelete && <button type="button" className="glass pill" disabled={busy} onClick={() => setDeleting(r)}>삭제</button>}
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      ))}

      <Modal open={editing !== null} onClose={() => setEditing(null)} title={editing?.id == null ? '산재보험료율 추가' : '산재보험료율 수정'}>
        {editing && data && (
          <form className="form" onSubmit={(e) => void submit(e)} noValidate aria-label="산재보험료율">
            <label className="field"><span className="field__label">사업장</span>
              <select className="input" value={editing.f.siteCode} onChange={(e) => set({ siteCode: e.target.value })}>
                {data.sites.map((s) => <option key={s.siteCode} value={s.siteCode}>{s.siteName} ({s.siteCode})</option>)}
              </select></label>
            <label className="field"><span className="field__label">사업종류 이름</span>
              <input className="input" maxLength={100} value={editing.f.industryName} onChange={(e) => set({ industryName: e.target.value })} /></label>
            <label className="field"><span className="field__label">사업종류 코드 (선택)</span>
              <input className="input" maxLength={20} value={editing.f.industryCode} onChange={(e) => set({ industryCode: e.target.value })} /></label>
            <div className="form__row">
              <label className="field"><span className="field__label">사업종류 요율(‰)</span>
                <input className="input" inputMode="decimal" value={editing.f.industryRate} onChange={(e) => set({ industryRate: e.target.value })} /></label>
              <label className="field"><span className="field__label">출퇴근재해 요율(‰)</span>
                <input className="input" inputMode="decimal" value={editing.f.commuteRate} placeholder="0" onChange={(e) => set({ commuteRate: e.target.value })} /></label>
            </div>
            <div className="form__row">
              <label className="field"><span className="field__label">적용 시작일</span>
                <DateField value={editing.f.effectiveFrom} onChange={(v) => set({ effectiveFrom: v })} required /></label>
              <label className="field"><span className="field__label">적용 종료일 (선택)</span>
                <DateField value={editing.f.effectiveTo} min={editing.f.effectiveFrom || undefined} onChange={(v) => set({ effectiveTo: v })} /></label>
            </div>
            <label className="field"><span className="field__label">메모 (선택)</span>
              <input className="input" maxLength={200} value={editing.f.memo} onChange={(e) => set({ memo: e.target.value })} /></label>
            {formError && <p className="badge badge--red" role="alert">{formError}</p>}
            <div className="form__actions">
              <button type="button" className="btn btn--ghost" onClick={() => setEditing(null)}>닫기</button>
              <button type="submit" className="btn btn--primary" disabled={busy}>저장</button>
            </div>
          </form>
        )}
      </Modal>
      <Modal open={deleting !== null} onClose={() => setDeleting(null)} title="산재보험료율 삭제">
        {deleting && (
          <div className="form">
            <p className="sm">{deleting.siteName}의 {deleting.effectiveFrom} ~ {deleting.effectiveTo ?? ''} 요율({totalRate(deleting)}‰)을 삭제할까요? 이미 계산한 급여 결과는 바뀌지 않아요.</p>
            <div className="form__actions">
              <button type="button" className="btn btn--ghost" onClick={() => setDeleting(null)}>닫기</button>
              <button type="button" className="btn btn--primary" disabled={busy} onClick={() => void confirmDelete()}>삭제하기</button>
            </div>
          </div>
        )}
      </Modal>
    </div>
  );
}

const BASE_WORDING: ImportWording = {
  title: '보수월액 일괄 업로드', selectRows: true, unit: '건', fileLabel: '보수월액 파일',
  undoNote: '보수월액 일괄 업로드는 되돌리지 않아요(앞 이력을 함께 닫아요). 잘못 넣은 이력은 사원 급여 정보에서 고쳐 주세요.',
};
const NOTICE_WORDING: ImportWording = {
  title: '공단 고지 금액 업로드', unit: '건', fileLabel: '고지 금액 파일',
  undoNote: '고지 금액 업로드는 되돌리지 않아요. 잘못 올렸으면 귀속월째 지우고 다시 올려 주세요.',
};
const won = (n: number) => `${n.toLocaleString('ko-KR')}원`;

function NoticeTab({ api, toast, canWrite, canDelete, today }: {
  api: SocialInsuranceApi; toast: (text: string) => void; canWrite: boolean; canDelete: boolean; today: string;
}) {
  const [month, setMonth] = useState(today.slice(0, 7));
  const [data, setData] = useState<Notices | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [reload, setReload] = useState(0);
  const [importing, setImporting] = useState<'bases' | 'notices' | null>(null);
  const [deleting, setDeleting] = useState(false);
  const [busy, setBusy] = useState(false);
  useEffect(() => {
    let alive = true;
    setError(null);
    api.notices(month).then((d) => { if (alive) setData(d); }, (e) => { if (alive) setError(errText(e, '고지 금액을 불러오지 못했어요')); });
    return () => { alive = false; };
  }, [api, month, reload]);
  const sum = (k: 'employeeAmount' | 'employerAmount') => (data?.totals ?? []).reduce((a, t) => a + t[k], 0);
  const removeMonth = async () => {
    if (!data?.rows.length || data.month !== month) return;
    setBusy(true);
    try {
      const r = await api.deleteNoticeMonth(data.month);
      toast(`${month} 고지 금액 ${r.deleted}건을 지웠어요`);
      setDeleting(false);
      setReload((n) => n + 1);
    } catch (e) {
      toast(errText(e, '지우지 못했어요'));
    } finally {
      setBusy(false);
    }
  };
  return (
    <div className="section-stack">
      <section aria-label="보수월액 일괄 업로드" className="section-stack">
        <h3>보수월액 일괄 업로드</h3>
        <p className="muted sm">
          국민연금 기준소득월액·건강보험 보수월액·고용·산재 월평균보수 같은 신고 기준 금액을 사원별로 한 번에 올려요. 정기 결정처럼 금액만
          바뀌면 같은 보험의 앞 이력을 새 시작일 전날로 자동으로 닫아요. 취득·상실·적용 제외 신고도 같은 파일로 올릴 수 있어요.
        </p>
        {canWrite && <Actions primary={<button type="button" className="btn btn--primary" onClick={() => setImporting('bases')}>보수월액 파일 올리기</button>} />}
      </section>

      <section aria-label="공단 고지 금액" className="section-stack">
        <h3>공단 고지 금액</h3>
        <p className="sm" aria-label="공제 방식">
          지금 공제 방식: {!data ? (error ? '확인 불가' : '조회 중') : data.mode === 1 ? <b>공단 고지 금액을 그대로 공제</b> : <b>신고 기준 금액으로 계산</b>}
          <span className="muted"> · 회사 설정 › 급여의 ‘4대보험 공제 방식’에서 바꿔요</span>
        </p>
        <p className="muted sm">고지 금액 방식이면 급여 계산이 보험료를 계산하지 않고, 귀속월에 올린 사원별 고지 금액을 근로자 공제·회사 부담으로 써요.</p>
        <div className="form__row">
          <label className="field"><span className="field__label">귀속월</span>
            <MonthField value={month} onChange={(v) => {
              if (v && v !== month) {
                setData(null);
                setDeleting(false);
                setMonth(v);
              }
            }} aria-label="고지 귀속월" /></label>
        </div>
        <Actions primary={canWrite && <button type="button" className="btn btn--primary" onClick={() => setImporting('notices')}>고지 금액 올리기</button>}>
          {canDelete && (data?.rows.length ?? 0) > 0 && <button type="button" className="glass pill" onClick={() => setDeleting(true)}>이 달 지우기</button>}
        </Actions>
        {error && <p className="badge badge--red" role="alert">{error}</p>}
        {data && (data.rows.length === 0 ? <p className="muted code-empty">{month} 고지 금액이 없어요</p> : (
          <>
            <div className="table-wrap">
              <table className="code-table table--cards" aria-label="고지 금액 합계">
                <thead><tr><th>보험</th><th>인원</th><th>근로자 부담</th><th>회사 부담</th></tr></thead>
                <tbody>
                  {data.totals.map((t) => (
                    <tr key={t.insurance}>
                      <td className="table__main">{INSURANCE_LABEL[t.insurance]}</td>
                      <td data-label="인원">{t.count}명</td>
                      <td data-label="근로자 부담" className="num">{won(t.employeeAmount)}</td>
                      <td data-label="회사 부담" className="num">{won(t.employerAmount)}</td>
                    </tr>
                  ))}
                  <tr><td className="table__main"><b>합계</b></td><td /><td className="num"><b>{won(sum('employeeAmount'))}</b></td><td className="num"><b>{won(sum('employerAmount'))}</b></td></tr>
                </tbody>
              </table>
            </div>
            <details>
              <summary className="sm">사원별 {data.rows.length}건 보기</summary>
              <div className="table-wrap">
                <table className="code-table table--scroll" aria-label="사원별 고지 금액">
                  <thead><tr><th>사번</th><th>이름</th><th>보험</th><th>근로자 부담</th><th>회사 부담</th></tr></thead>
                  <tbody>
                    {data.rows.map((r) => (
                      <tr key={r.noticeId}><td>{r.empNo}</td><td>{r.empName}</td><td>{INSURANCE_LABEL[r.insurance]}</td>
                        <td className="num">{won(r.employeeAmount)}</td><td className="num">{won(r.employerAmount)}</td></tr>
                    ))}
                  </tbody>
                </table>
              </div>
            </details>
          </>
        ))}
      </section>

      {importing && (
        <EmployeeImportDialog api={importing === 'bases' ? api.baseImports : api.noticeImports}
          wording={importing === 'bases' ? BASE_WORDING : NOTICE_WORDING} open canImport={canWrite} canUndo={false}
          onClose={() => setImporting(null)}
          onDone={(r) => { toast(`${r.created}건을 올렸어요`); setImporting(null); setReload((n) => n + 1); }} />
      )}
      <Modal open={deleting} onClose={() => setDeleting(false)} title="고지 금액 지우기">
        <div className="form">
          <p className="sm">{month} 공단 고지 금액 {data?.rows.length ?? 0}건을 모두 지울까요? 이미 계산한 급여 결과는 바뀌지 않아요.</p>
          <div className="form__actions">
            <button type="button" className="btn btn--ghost" onClick={() => setDeleting(false)}>닫기</button>
            <button type="button" className="btn btn--primary" disabled={busy} onClick={() => void removeMonth()}>지우기</button>
          </div>
        </div>
      </Modal>
    </div>
  );
}

const STAGE_TEXT: Record<string, string> = { INPUT: '입력', CALCULATED: '계산', CONFIRMED: '확정', PAID: '지급' };
const signed = (n: number) => `${n > 0 ? '+' : ''}${n.toLocaleString('ko-KR')}원`;

function LedgerTab({ api, toast, canWrite, today }: {
  api: SocialInsuranceApi; toast: (text: string) => void; canWrite: boolean; today: string;
}) {
  const [month, setMonth] = useState(today.slice(0, 7));
  const [data, setData] = useState<Ledger | null>(null);
  const [kind, setKind] = useState<keyof typeof INSURANCE_LABEL | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [edit, setEdit] = useState<Record<string, { total: string; memo: string }>>({});
  const [busy, setBusy] = useState(false);
  const fill = (d: Ledger) => {
    setData(d);
    setEdit(Object.fromEntries(d.rows.map((r) => [r.insurance, { total: r.noticeTotal == null ? '' : String(r.noticeTotal), memo: r.memo ?? '' }])));
  };
  useEffect(() => {
    let alive = true;
    setError(null);
    api.ledger(month).then((d) => { if (alive) fill(d); }, (e) => { if (alive) setError(errText(e, '예수금을 불러오지 못했어요')); });
    return () => { alive = false; };
  }, [api, month]);
  const rows = (Object.keys(INSURANCE_LABEL) as (keyof typeof INSURANCE_LABEL)[]).map((insurance) =>
    data?.rows.find((r) => r.insurance === insurance) ?? {
      insurance, employee: 0, employer: 0, total: 0, noticeTotal: null, uploadedNotice: null,
      diff: null, carriedBefore: 0, balance: 0, memo: null,
    });
  const toSave = rows.filter((r) => r.noticeTotal != null || edit[r.insurance]?.total);
  const save = async () => {
    if (busy || data?.month !== month || !toSave.length) return;
    const changes = toSave.map((r) => {
      const t = (edit[r.insurance]?.total ?? '').replace(/[^0-9]/g, '');
      return { insurance: r.insurance, noticeTotal: t === '' ? null : Number(t), memo: edit[r.insurance]?.memo?.trim() || null };
    });
    setBusy(true);
    try {
      fill(await api.saveRemits(month, changes));
      toast(`${month} 공단 고지 총액을 저장했어요`);
    } catch (e) {
      setError(errText(e, '저장하지 못했어요'));
    } finally {
      setBusy(false);
    }
  };
  if (kind && data?.month === month) {
    return <InsuranceReconciliation api={api} month={month} kind={kind} canWrite={canWrite} toast={toast}
      total={data.rows.find((r) => r.insurance === kind)?.noticeTotal ?? null} back={() => setKind(null)} />;
  }
  const excluded = data?.runs.filter((r) => !r.included) ?? [];
  return (
    <div className="section-stack">
      <p className="muted sm" role="note">
        귀속월 급여대장(확정·지급 단계 급여 차수)의 근로자 공제 + 회사 부담 합계에서 공단 고지 총액을 빼 차액을 봐요. 양수는 더 떼어 둔 돈,
        음수는 모자란 돈이에요. 잔액은 고지 총액을 넣은 달들의 차액을 이 달까지 더한 값이에요(고지 총액을 넣지 않은 달은 더하지 않아요).
      </p>
      <div className="form__row">
        <label className="field"><span className="field__label">귀속월</span>
          <MonthField value={month} disabled={busy} aria-label="예수금 귀속월" onChange={(v) => {
            if (!v || v === month) return;
            setData(null);
            setEdit({});
            setMonth(v);
          }} /></label>
      </div>
      {error && <p className="badge badge--red" role="alert">{error}</p>}
      {data?.month === month && (
        <>
          <p className="sm" aria-label="포함 급여 차수">
            포함한 급여 차수: {data.runs.filter((r) => r.included).map((r) => r.runName).join(', ') || '없음'}
            {excluded.length > 0 && <span className="muted"> · 확정 전이라 뺀 차수 {excluded.map((r) => `${r.runName}(${STAGE_TEXT[r.stage] ?? r.stage})`).join(', ')}</span>}
          </p>
            <div className="table-wrap">
              <table className="code-table table--scroll" aria-label="예수금">
                <thead><tr><th>보험</th><th>근로자 공제</th><th>회사 부담</th><th>합계</th><th>공단 고지 총액</th><th>차액</th><th>이월</th><th>잔액</th><th>메모</th><th>대사</th></tr></thead>
                <tbody>
                  {rows.map((r) => (
                    <tr key={r.insurance}>
                      <td className="table__main">{INSURANCE_LABEL[r.insurance]}</td>
                      <td className="num">{won(r.employee)}</td>
                      <td className="num">{won(r.employer)}</td>
                      <td className="num"><b>{won(r.total)}</b></td>
                      <td>
                        {canWrite ? (
                          <MoneyInput className="input input--sm num" aria-label={`${INSURANCE_LABEL[r.insurance]} 고지 총액`}
                            value={edit[r.insurance]?.total ?? ''} placeholder={r.uploadedNotice != null ? String(r.uploadedNotice) : '고지 총액'}
                            onChange={(v) => setEdit({ ...edit, [r.insurance]: { ...edit[r.insurance], total: v } })} />
                        ) : r.noticeTotal != null ? won(r.noticeTotal) : '—'}
                        {r.uploadedNotice != null && <span className="muted sm"> 업로드 합계 {won(r.uploadedNotice)}</span>}
                      </td>
                      <td className="num">{r.diff == null ? '—' : <span className={r.diff < 0 ? 'text-danger' : undefined}>{signed(r.diff)}</span>}</td>
                      <td className="num">{signed(r.carriedBefore)}</td>
                      <td className="num"><b>{signed(r.balance)}</b></td>
                      <td>
                        {canWrite ? <input className="input input--sm" maxLength={200} aria-label={`${INSURANCE_LABEL[r.insurance]} 메모`}
                          value={edit[r.insurance]?.memo ?? ''} onChange={(e) => setEdit({ ...edit, [r.insurance]: { ...edit[r.insurance], memo: e.target.value } })} />
                          : r.memo ?? ''}
                      </td>
                      <td><Actions><button className="btn btn--ghost" disabled={busy} aria-label={INSURANCE_LABEL[r.insurance] + ' 사원별 상세'}
                        onClick={() => setKind(r.insurance)}>사원별 상세</button></Actions></td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
          {canWrite && (
            <Actions primary={<button type="button" className="btn btn--primary" disabled={busy || !toSave.length} onClick={() => void save()}>고지 총액 저장</button>} />
          )}
          {data.costCenters.length > 0 && (
            <section aria-label="코스트센터별" className="section-stack">
              <h3>코스트센터별</h3>
              <p className="muted sm">사원의 귀속월 말일 소속 부서의 코스트센터로 나눴어요. 부서에 코스트센터가 없으면 미지정이에요(조직도에서 붙여요).</p>
              <div className="table-wrap">
                <table className="code-table table--scroll" aria-label="코스트센터별 예수금">
                  <thead><tr><th>코스트센터</th><th>보험</th><th>인원</th><th>근로자 공제</th><th>회사 부담</th><th>합계</th></tr></thead>
                  <tbody>
                    {data.costCenters.map((c) => (
                      <tr key={`${c.code ?? ''}|${c.insurance}`}>
                        <td>{c.name}{c.code && <span className="muted sm"> {c.code}</span>}</td>
                        <td>{INSURANCE_LABEL[c.insurance]}</td>
                        <td>{c.empCount}명</td>
                        <td className="num">{won(c.employee)}</td>
                        <td className="num">{won(c.employer)}</td>
                        <td className="num"><b>{won(c.employee + c.employer)}</b></td>
                      </tr>
                    ))}
                  </tbody>
                </table>
              </div>
            </section>
          )}
        </>
      )}
    </div>
  );
}

function AdjustmentTab({ api, toast, canWrite, canDelete, today }: {
  canDelete: boolean;
  api: SocialInsuranceApi; toast: (text: string) => void; canWrite: boolean; today: string;
}) {
  const [month, setMonth] = useState(today.slice(0, 7));
  const [rows, setRows] = useState<AdjustmentHistory[] | null>(null);
  const [error, setError] = useState('');
  const [reload, setReload] = useState(0);
  const [open, setOpen] = useState(false);
  useEffect(() => {
    let alive = true;
    api.adjustments(month).then((data) => { if (alive) setRows(data); },
      (e) => { if (alive) setError(errText(e, '정산 이력을 불러오지 못했어요')); });
    return () => { alive = false; };
  }, [api, month, reload]);
  return <section className="form">
    <CardHead title="보험료 추징·환급과 건강보험 연말정산" sub="발생월별 원본과 확정·지급 차수의 반영 이력을 조회해요" />
    <div className="form__row"><label className="field"><span className="field__label">발생월</span>
      <MonthField value={month} aria-label="정산 발생월" onChange={(v) => {
        if (v && v !== month) { setMonth(v); setRows(null); setError(''); }
      }} /></label></div>
    {canWrite && <>
      <p className="sm muted">일반 추징은 양수, 환급은 음수로 등록해요. 연말정산은 공단이 확정한 월별 금액만 입력하세요.
        고지 금액에 이미 포함된 회차는 금액 앞에 N을 붙이고 급여 입력 원장에 중복 등록하지 마세요.</p>
      <Actions primary={<button type="button" className="btn btn--primary" onClick={() => setOpen(true)}>정산 파일 올리기</button>} />
    </>}
    {error ? <p role="alert" className="badge badge--red">{error}</p> : !rows ? <p>조회 중</p>
      : !rows.length ? <p className="muted code-empty">{month} 발생한 정산이 없어요</p>
      : <div className="table-wrap"><table className="code-table table--cards" aria-label="보험 정산 반영 이력">
        <thead><tr>{['사원', '원본', '대상 기간', '보험·부담', '정산액', '확정 일정', '반영 차수', '회차', '반영액', '고지 포함', '반영 후 잔액']
          .map((label) => <th key={label}>{label}</th>)}</tr></thead>
        <tbody>{rows.map((r) => {
          const plan = r.plan.split('|');
          return <tr key={`${r.id}-${r.runId}`}>
            <td className="table__main">{r.name} · {r.empNo}</td>
            <td data-label="원본">{r.kind === 'ANNUAL' ? '연말정산' : '일반'} {r.ref} (#{r.id})</td>
            <td data-label="대상">{r.start} ~ {r.end}</td>
            <td data-label="보험">{INSURANCE_LABEL[r.insurance]} · {r.payer === 'EMPLOYEE' ? '근로자' : '사업주'}</td>
            <td data-label="정산액">{won(r.amount)}</td>
            <td><details><summary>일정 {plan.length}회</summary>{plan.map((part) => {
              const [due, value] = part.split(':');
              return <div key={due}>{due} {value.startsWith('N') && '고지 '}{won(Number(value.replace('N', '')))}</div>;
            })}</details></td>
            <td data-label="반영 차수">{r.month ? `${r.month.slice(0, 4)}-${r.month.slice(4)} #${r.runId}` : '미반영'}</td>
            <td data-label="회차">{r.installment}/{plan.length}</td>
            <td data-label="반영액">{won(r.applied)}</td>
            <td data-label="고지 포함">{won(r.included)}</td>
            <td data-label="반영 후 잔액">{won(r.balance)}</td>
          </tr>;
        })}</tbody>
      </table></div>}
    {open && <EmployeeImportDialog open api={api.adjustmentImports} canImport={canWrite} canUndo={canDelete}
      onUndone={() => { setRows(null); setError(''); setReload((v) => v + 1); }}
      wording={{ title: '보험 정산 등록', unit: '건', fileLabel: '정산 파일',
        undoNote: '보험과 부담 주체별로 한 행씩 입력하세요. 계산에 사용되지 않은 파일만 되돌린 뒤 다시 올릴 수 있어요.' }}
      onClose={() => setOpen(false)} onDone={(result) => {
        toast(`${result.created}건을 등록했어요`); setOpen(false); setRows(null); setError(''); setReload((v) => v + 1);
      }} />}
  </section>;
}
