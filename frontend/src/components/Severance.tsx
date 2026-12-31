import { useEffect, useState, type ReactNode } from 'react';
import { call } from '../api/http';
import { Actions, CardHead, DateField, Modal, MoneyInput, Segmented } from './ui';

const plans = { SEVERANCE: '퇴직금', DB: '확정급여형(DB)', DC: '확정기여형(DC)' };
const reasons = { PROBATION: '수습', EMPLOYER_SHUTDOWN: '사용자 귀책 휴업', MATERNITY: '출산전후휴가',
  OCCUPATIONAL_INJURY: '업무상 재해 휴업', CHILDCARE_LEAVE: '육아휴직' };
const sources = { CALC: '자체 확정', OPENING: '기초 자료', EXTERNAL: '외부 확정', MANUAL: '직접 입력' };
type Plan = keyof typeof plans;
type Range = { from: string; to: string };
type Exclusion = Range & { reason: keyof typeof reasons };
type Wage = Range & { amount: number | null; source: keyof typeof sources };
type Bonus = { payDate: string; amount: number | null; targetFrom: string; targetTo: string };
type Leave = { payDate: string; amount: number | null; fromSeparation: boolean };
type Issue = { message: string };
type Detail = { carryBalance?: number | null; settings: { plan: Plan | null; incomeTax: number | null }; hireDate: string; lastDay: string | null;
  weeklyMinutes: number | null; attendance: Exclusion[]; proposal: null | { wages: Wage[]; bonusCandidates: Bonus[];
    exclusions: { exclusion: Exclusion }[]; issues: Issue[]; period: Range | null } };
type Result = { period: { days: number; eligible: boolean }; amount: number | null;
  wage: null | { issues: Issue[]; totalDays: number; ordinaryApplied: boolean; finalDaily: number | null } };
const won = (n: number | null) => n == null ? '—' : n.toLocaleString('ko-KR') + '원';
const empty = { from: '', to: '' };
const tabs = ['근속·제외', '임금', '상여·연차'] as const;

// NUMBER(15) 범위를 지키고 빈 칸과 0원을 구분한다.
const changeAmount = (set: (amount: number | null) => void) => (digits: string) => {
  if (digits.length <= 15) set(digits === '' ? null : Number(digits));
};

export function SeveranceLink({ empId, canWrite }: { empId: number; canWrite: boolean }) {
  const [open, setOpen] = useState(false);
  return <><Actions><button className="glass pill" onClick={() => setOpen(true)}>퇴직급여 금액 확인</button></Actions>
    {open && <Modal open onClose={() => setOpen(false)} title="퇴직급여">
      <Severance empId={empId} canWrite={canWrite} />
    </Modal>}</>;
}

function Rows<T extends object>({ label, items, set, blank, children }: {
  label: string; items: T[]; set: (items: T[]) => void; blank: T;
  children: (item: T, patch: (change: Partial<T>) => void) => ReactNode;
}) {
  return <div className="form-stack">
    <CardHead title={label} right={<Actions><button className="glass pill" onClick={() => set([...items, blank])}>{label} 추가</button></Actions>} />
    {items.map((row, i) => <div className="form-grid" key={i}>
      {children(row, change => set(items.map((x, j) => j === i ? { ...x, ...change } : x)))}
      <Actions><button className="glass pill" onClick={() => set(items.filter((_, j) => j !== i))}>삭제</button></Actions>
    </div>)}
  </div>;
}

function dates(row: Range, patch: (change: Partial<Range>) => void) {
  return <><label className="field">시작일<DateField value={row.from} onChange={from => patch({ from })} /></label>
    <label className="field">종료일<DateField value={row.to} onChange={to => patch({ to })} /></label></>;
}

export function Severance({ empId, canWrite }: { empId: number; canWrite: boolean }) {
  const path = '/pay-emp-info/' + empId + '/severance';
  const [detail, setDetail] = useState<Detail>();
  const [error, setError] = useState('');
  const [version, reload] = useState(0);
  useEffect(() => {
    let active = true;
    call<Detail>('GET', path).then(d => { if (active) setDetail(d); },
      () => { if (active) setError('퇴직급여 정보를 불러오지 못했어요.'); });
    return () => { active = false; };
  }, [path, version]);
  if (error) return <p role="alert">{error}</p>;
  if (!detail) return <p>퇴직급여 조회 중…</p>;
  return <Editor path={path} d={detail} canWrite={canWrite} saved={() => { setDetail(undefined); reload(v => v + 1); }} />;
}

function Editor({ path, d, canWrite, saved }: { path: string; d: Detail; canWrite: boolean; saved: () => void }) {
  const p = d.proposal;
  const [plan, choose] = useState<Plan | ''>(d.settings.plan ?? '');
  const [incomeTax, tax] = useState(d.settings.incomeTax);
  const [tab, select] = useState<typeof tabs[number]>(tabs[0]);
  const [weekly, minutes] = useState(String(d.weeklyMinutes ?? ''));
  const [privateLeaves, privateSet] = useState<Range[]>([]);
  const [exclusions, exclude] = useState<Exclusion[]>([...(p?.exclusions.map(x => x.exclusion) ?? []), ...d.attendance]);
  const [ordinaryDaily, ordinary] = useState<number | null>(null);
  const [manual, toggle] = useState(false);
  const [wages, edit] = useState<Wage[]>(p?.wages ?? []);
  const [bonuses, bonus] = useState<Bonus[]>(p?.bonusCandidates ?? []);
  const [leavePays, leave] = useState<Leave[]>([]);
  const [dcFrom, start] = useState('');
  const [dcWages, total] = useState<number | null>(null);
  const inputs = JSON.stringify([plan, incomeTax, weekly, privateLeaves, exclusions, ordinaryDaily, manual,
    wages, bonuses, leavePays, dcFrom, dcWages]);
  const [checked, confirm] = useState('');
  const confirmed = checked === inputs;
  const [result, show] = useState<Result>();
  const [busy, wait] = useState(false);
  const [error, fail] = useState('');
  const dirty = plan !== d.settings.plan || incomeTax !== d.settings.incomeTax;
  async function run(save: boolean) {
    wait(true); fail(''); show(undefined);
    try {
      if (save) {
        await call('PUT', path, { plan, incomeTax });
        saved();
      } else {
        if (!weekly || (manual && wages.some(w => w.amount == null)) ||
          [...bonuses, ...leavePays].some(x => x.amount == null)) throw Error('입력하지 않은 시간이나 금액을 확인해 주세요.');
        show(await call<Result>('POST', path + '/calculate', { plan, lastDay: d.lastDay, weeklyMinutes: Number(weekly),
          privateLeaves, confirmed, exclusions, bonuses, leavePays, ordinaryDaily, dcFrom: dcFrom || null, dcWages,
          manualWages: manual ? wages.map(w => ({ ...w, source: 'MANUAL', ref: null })) : null }));
      }
    } catch (e) { fail(e instanceof Error ? e.message : '퇴직급여 정보를 확인해 주세요.'); }
    finally { wait(false); }
  }
  const issues = confirmed && result ? result.wage?.issues ?? [] : p?.issues ?? [];
  return <fieldset className="form-stack" disabled={busy}
    onChangeCapture={() => { show(undefined); fail(''); }}>
    {d.carryBalance != null && <p>확정 급여의 공제 이월 잔액 {won(d.carryBalance)} · 퇴직급여에서 자동 공제하지 않아요.</p>}
    <label className="field">퇴직급여 유형<select className="input" disabled={!canWrite} value={plan}
      onChange={e => choose(e.target.value as Plan)}><option value="">선택</option>
      {Object.entries(plans).map(([k, name]) => <option key={k} value={k}>{name}</option>)}</select></label>
    <label className="field">퇴직소득세 (직접 입력)<MoneyInput aria-label="퇴직소득세" value={incomeTax} onChange={changeAmount(tax)} disabled={!canWrite} /></label>
    {canWrite && <Actions primary={<button className="btn btn--primary" disabled={!plan || !dirty} onClick={() => run(true)}>급여 정보 저장</button>} />}
    {!d.lastDay ? <p>인사에서 퇴직일을 등록하면 계산할 수 있어요.</p> : dirty || !plan ? <p>퇴직급여 유형을 저장한 뒤 계산해 주세요.</p> : <>
      <p>입사일 {d.hireDate} · 마지막 근무일 {d.lastDay}</p>
      {plan !== 'DC' && <Segmented small scroll options={tabs} value={tab} onChange={select} label="퇴직급여 산정 내역" />}
      {(tab === tabs[0] || plan === 'DC') && <>
        <label className="field">주 소정근로시간 (분, 재직 중 일정한 경우)
          <input className="input" inputMode="numeric" value={weekly} onChange={e => { if (/^\d*$/.test(e.target.value)) minutes(e.target.value); }} /></label>
        <Rows label="취업규칙상 근속 제외 사적 휴직" items={privateLeaves} set={privateSet} blank={empty}>{dates}</Rows>
        {plan === 'DC' ? <>
          <label className="field">퇴직연도 부담기간 시작일<DateField value={dcFrom} onChange={start} /></label>
          <label className="field">마지막 근무일까지 임금총액<MoneyInput aria-label="기간 임금총액" value={dcWages} onChange={changeAmount(total)} /></label>
        </> : <>
          <p>인사·근태에서 제안한 기간을 확인하고 누락된 기간은 직접 추가하세요. 육아휴직은 근속에 포함돼요.</p>
          <Rows<Exclusion> label="평균임금 제외 기간" items={exclusions} set={exclude} blank={{ ...empty, reason: 'PROBATION' }}>
            {(r, patch) => <><select aria-label="제외 사유" className="input" value={r.reason} onChange={e => patch({ reason: e.target.value as Exclusion['reason'] })}>
              {Object.entries(reasons).map(([k, name]) => <option key={k} value={k}>{name}</option>)}</select>{dates(r, patch)}</>}
          </Rows>
        </>}
      </>}
      {tab === tabs[1] && <>
        <label className="field">1일 통상임금<MoneyInput aria-label="1일 통상임금" value={ordinaryDaily} onChange={changeAmount(ordinary)} /></label>
        {p?.period && <p>제안 산정기간 {p.period.from} ~ {p.period.to}</p>}
        <label><input type="checkbox" checked={manual} onChange={e => toggle(e.target.checked)} /> 기간 임금 전체 직접 입력</label>
        {manual ? <Rows<Wage> label="기간 임금" items={wages} set={edit} blank={{ ...empty, source: 'MANUAL', amount: null }}>
          {(r, patch) => <>{dates(r, patch)}<MoneyInput aria-label="기간 임금" value={r.amount} onChange={changeAmount(amount => patch({ amount }))} /></>}
        </Rows> : p?.wages.map((w, i) => <p key={i}>{sources[w.source]} · {w.from} ~ {w.to} · {won(w.amount)}</p>)}
      </>}
      {tab === tabs[2] && <>
        <p>기간 임금과 중복되지 않도록 상여금 지급 대상 기간과 연차수당을 확인해 주세요. 퇴직으로 발생한 연차수당은 제외하세요.</p>
        <Rows<Bonus> label="상여금" items={bonuses} set={bonus} blank={{ payDate: '', amount: null, targetFrom: '', targetTo: '' }}>
          {(r, patch) => <><label className="field">지급일<DateField value={r.payDate} onChange={payDate => patch({ payDate })} /></label>
            <MoneyInput aria-label="상여금" value={r.amount} onChange={changeAmount(amount => patch({ amount }))} />
            {dates({ from: r.targetFrom ?? '', to: r.targetTo ?? '' }, v => patch({ targetFrom: v.from ?? r.targetFrom, targetTo: v.to ?? r.targetTo }))}</>}
        </Rows>
        <Rows<Leave> label="연차수당" items={leavePays} set={leave} blank={{ payDate: '', amount: null, fromSeparation: false }}>
          {(r, patch) => <><label className="field">지급일<DateField value={r.payDate} onChange={payDate => patch({ payDate })} /></label>
            <MoneyInput aria-label="연차수당" value={r.amount} onChange={changeAmount(amount => patch({ amount }))} /></>}
        </Rows>
      </>}
      <label><input type="checkbox" checked={confirmed} onChange={e => confirm(e.target.checked ? inputs : '')} /> 근속·제외 기간과 임금 내역을 확인했습니다</label>
      <Actions primary={<button className="btn btn--primary" disabled={!confirmed} onClick={() => run(false)}>{plan === 'DC' ? '부담금 계산' : '퇴직급여 계산'}</button>} />
      {issues.length > 0 && <ul className="notice-list">{issues.map((x, i) => <li key={i}>{x.message}</li>)}</ul>}
      {confirmed && result && <div role="status" className="section-stack"><p>계속근로 {result.period.days}일 · {result.period.eligible ? '지급 대상' : '지급 대상 아님'}</p>
        {result.wage && !result.wage.issues.length && <p>산정 {result.wage.totalDays}일 · {result.wage.ordinaryApplied ? '통상임금 적용' : '평균임금 적용'} · 일액 {won(result.wage.finalDaily)}</p>}
        {result.amount != null && <strong>{plan === 'DC' ? '사용자 부담금' : '세전 퇴직급여'} {won(result.amount)}</strong>}</div>}
    </>}
    {error && <p role="alert">{error}</p>}
  </fieldset>;
}
