import { useEffect, useState, type FormEvent } from 'react';
import { LuPlus, LuRefreshCw, LuShieldAlert } from 'react-icons/lu';
import { Actions, Badge, Card, CardHead, DateField, Modal, PageHead, Segmented } from '../components/ui';
import {
  GROUP_LABEL, UNIT_LABEL, socialInsuranceApi, totalRate, validateAccident,
  type AccidentRate, type AccidentRates, type AccidentSave, type InsuranceRates, type SocialInsuranceApi,
} from '../api/socialInsurance';
import { seoulToday } from '../api/employees';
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

const TABS = ['요율', '산재보험료율'] as const;
type Tab = typeof TABS[number];
const errText = (e: unknown, fallback: string) => (e instanceof Error ? e.message : fallback);
const TIER_LABEL: Record<number, string> = { 1: '150명 미만', 2: '150명 이상 우선지원대상', 3: '150~999명', 4: '1천명 이상·국가/지자체' };

export function SocialInsuranceManager({ api, toast, canWrite, canDelete, today = seoulToday() }: {
  api: SocialInsuranceApi; toast: (text: string) => void; canWrite: boolean; canDelete: boolean; today?: string;
}) {
  const [tab, setTab] = useState<Tab>('요율');
  return (
    <>
      <PageHead title="4대보험 관리" sub="급여 계산에 쓰는 4대보험 요율을 확인하고, 사업장별 산재보험료율을 관리해요" />
      <Card i={1}>
        <CardHead title={<Segmented small options={TABS} value={tab} onChange={setTab} label="4대보험 탭" />} />
        {tab === '요율' ? <RatesTab api={api} today={today} />
          : <AccidentTab api={api} toast={toast} canWrite={canWrite} canDelete={canDelete} today={today} />}
      </Card>
    </>
  );
}

function fmt(v: number | null, unit: string | null) {
  if (v == null) return null;
  const n = unit === 'WON' ? v.toLocaleString('ko-KR') : String(v);
  return `${n}${unit ? UNIT_LABEL[unit] ?? '' : ''}`;
}

function RatesTab({ api, today }: { api: SocialInsuranceApi; today: string }) {
  const [date, setDate] = useState(today);
  const [data, setData] = useState<InsuranceRates | null>(null);
  const [error, setError] = useState<string | null>(null);
  useEffect(() => {
    let alive = true;
    setError(null);
    api.rates(date).then((d) => { if (alive) setData(d); }, (e) => { if (alive) setError(errText(e, '요율을 불러오지 못했어요')); });
    return () => { alive = false; };
  }, [api, date]);
  const missing = data?.rates.filter((r) => r.value == null) ?? [];
  return (
    <div className="section-stack">
      <p className="muted sm" role="note">
        요율·상하한·끝수 단위는 법령 데이터라 회사가 고치지 않아요. 기준일에 급여 계산이 쓰는 값을 보여 줘요. 고용안정·직업능력개발 구간은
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
                    <td data-label="값">{fmt(r.value, r.unit) ?? <Badge tone="amber">그날 값 없음</Badge>}</td>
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
        </>
      )}
    </div>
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
