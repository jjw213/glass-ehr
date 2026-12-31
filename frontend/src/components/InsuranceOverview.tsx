import { useEffect, useState } from 'react';
import { overviewApi, type InsuranceDetail, type Member, type OverviewRow } from '../api/insuranceOverview';
import { INSURANCE_LABEL, STATUS_LABEL } from '../api/payEmpInfo';
import { LEAVE_HANDLING_LABEL, LEAVE_STATUS_LABEL } from '../api/insuranceLeave';
import { Actions, DateField, Modal, Segmented } from './ui';

const statusLabel = { ...STATUS_LABEL, ACQUIRED: '가입', MISSING: '미등록' };
const filters = { ...statusLabel, ACTIVE: '휴직 적용', PROPOSED: '휴직 제안' };
const won = (n: number) => `${n.toLocaleString('ko-KR')}원`;
const message = (e: unknown) => e instanceof Error ? e.message : '보험 정보를 불러오지 못했어요';
const tabs = ['자격·변동', '휴직 처리', '월별 공제'] as const;

export function Filter({ label, value, set, options }: {
  label: string; value: string; set: (v: string) => void; options: Record<string, string>;
}) {
  return <label className="field"><span className="field__label">{label}</span>
    <select className="input" value={value} onChange={(e) => set(e.target.value)}>
      <option value="">전체</option>
      {Object.entries(options).map(([key, name]) => <option key={key} value={key}>{name}</option>)}
    </select>
  </label>;
}

function EmpFilter({ value, set }: { value: string; set: (v: string) => void }) {
  return <label className="field"><span className="field__label">사원</span>
    <input className="input" type="search" placeholder="이름·사번" value={value} onChange={(e) => set(e.target.value)} />
  </label>;
}

export function InsuranceOverview({ today, toast }: { today: string; toast: (text: string) => void }) {
  const [date, setDate] = useState(today);
  const [site, setSite] = useState('');
  const [dept, setDept] = useState('');
  const [query, setQuery] = useState('');
  const [insurance, setInsurance] = useState('');
  const [status, setStatus] = useState('');
  const [data, setData] = useState<OverviewRow[] | null>(null);
  const [error, setError] = useState('');
  const [selected, setSelected] = useState<Member | null>(null);
  const [reload, setReload] = useState(0);
  useEffect(() => {
    let alive = true;
    overviewApi.list(date).then((rows) => { if (alive) setData(rows); },
      (e) => { if (alive) setError(message(e)); });
    return () => { alive = false; };
  }, [date, reload]);

  const sites: Record<string, string> = {};
  const departments: Record<string, string> = {};
  const search = query.trim().toLowerCase();
  const rows = (data ?? []).filter((r) => {
    const m = r.member;
    if (m.siteCode) sites[m.siteCode] = m.siteName ?? m.siteCode;
    if (r.deptId != null) departments[r.deptId] = r.deptName ?? String(r.deptId);
    return (!site || site === m.siteCode) && (!dept || dept === String(r.deptId))
      && (!insurance || insurance === r.insurance) && (!status || status === r.status || status === r.leaveStatus)
      && (m.empNo.toLowerCase().includes(search) || m.empName.toLowerCase().includes(search));
  });
  return <div className="section-stack">
    <div className="form__row">
      <label className="field"><span className="field__label">기준일</span>
        <DateField value={date} aria-label="현황 기준일" onChange={(v) => {
          if (v && v !== date) { setData(null); setError(''); setDate(v); setSite(''); setDept(''); }
        }} /></label>
      <Filter label="사업장" value={site} set={setSite} options={sites} />
      <Filter label="부서" value={dept} set={setDept} options={departments} />
      <EmpFilter value={query} set={setQuery} />
      <Filter label="보험" value={insurance} set={setInsurance} options={INSURANCE_LABEL} />
      <Filter label="상태" value={status} set={setStatus} options={filters} />
    </div>
    <Actions>
      <button className="btn btn--ghost" onClick={() => { setData(null); setError(''); setReload(reload + 1); }}>새로 고침</button>
      <button className="btn btn--primary" disabled={!rows.length}
        onClick={() => overviewApi.exportRows(date, rows).catch((e) => toast(message(e)))}>현황 내려받기</button>
    </Actions>
    <p className="muted sm">사원 급여 정보에 등록한 자격 기준이에요. 보험 이력이 있는 퇴직자도 포함해요.</p>
    {error ? <p role="alert">{error}</p> : !data ? <p>불러오는 중…</p> : !rows.length ? <p>조회 결과가 없어요</p> :
      <div className="table-wrap"><table className="code-table table--cards" aria-label="보험 통합 현황">
        <thead><tr><th>사원</th><th>사업장</th><th>부서</th><th>보험</th><th>상태</th><th>변동일</th><th>휴직 처리</th><th /></tr></thead>
        <tbody>{rows.map(({ member: m, deptName, insurance: kind, status: s, eventDate, leaveStatus }) =>
          <tr key={m.empId + kind}>
            <td className="table__main nowrap">{m.empName} · {m.empNo}</td>
            <td data-label="사업장">{m.siteName ?? m.siteCode ?? '—'}</td><td data-label="부서">{deptName ?? '—'}</td>
            <td data-label="보험">{INSURANCE_LABEL[kind]}</td><td data-label="상태">{statusLabel[s]}</td>
            <td data-label="변동일" className="nowrap">{eventDate ?? '—'}</td>
            <td data-label="휴직 처리">{leaveStatus && kind !== 'LONG_TERM_CARE'
              ? LEAVE_HANDLING_LABEL[kind] + ' · ' + LEAVE_STATUS_LABEL[leaveStatus] : '—'}</td>
            <td className="btn-row"><button className="glass pill" onClick={() => setSelected(m)}>상세</button></td>
          </tr>)}</tbody>
      </table></div>}
    {selected && <Modal open title={selected.empName + ' · ' + selected.empNo} onClose={() => setSelected(null)}>
      <History empId={selected.empId} date={date} toast={toast} />
    </Modal>}
  </div>;
}

function History({ empId, date, toast }: { empId: number; date: string; toast: (text: string) => void }) {
  const [tab, setTab] = useState<typeof tabs[number]>('자격·변동');
  const [data, setData] = useState<InsuranceDetail | null>(null);
  const [error, setError] = useState('');
  useEffect(() => {
    let alive = true;
    overviewApi.detail(empId, date).then((d) => { if (alive) setData(d); }, (e) => { if (alive) setError(message(e)); });
    return () => { alive = false; };
  }, [empId, date]);
  if (error) return <p role="alert">{error}</p>;
  if (!data) return <p>불러오는 중…</p>;
  return <div className="section-stack">
    <Segmented small scroll options={tabs} value={tab} onChange={setTab} label="사원 보험 이력" />
    {tab === '자격·변동' && (!data.qualifications.length ? <p>자격 이력이 없어요</p> :
      <div className="table-wrap"><table className="code-table table--cards" aria-label={tab}>
        <thead><tr><th>보험</th><th>상태</th><th>변동일</th><th>적용 기간</th><th>신고 기준 금액</th><th>사유</th></tr></thead>
        <tbody>{data.qualifications.map((q) => <tr key={q.id}>
          <td className="table__main">{INSURANCE_LABEL[q.insurance]}</td><td data-label="상태">{STATUS_LABEL[q.status]}</td>
          <td data-label="변동일">{q.eventDate}</td><td data-label="적용 기간">{q.effectiveFrom} ~ {q.effectiveTo}</td>
          <td className="num" data-label="신고 기준 금액">{q.baseAmount == null ? '—' : won(q.baseAmount)}</td>
          <td data-label="사유">{q.reason ?? '—'}</td>
        </tr>)}</tbody>
      </table></div>)}
    {tab === '휴직 처리' && (!data.leaves.length ? <p>휴직 이력이 없어요</p> :
      <div className="table-wrap"><table className="code-table table--cards" aria-label={tab}>
        <thead><tr><th>보험</th><th>처리</th><th>상태</th><th>휴직 기간</th><th>신고일</th></tr></thead>
        <tbody>{data.leaves.map((l) => <tr key={l.leaveId}>
          <td className="table__main">{INSURANCE_LABEL[l.insurance]}</td><td data-label="처리">{LEAVE_HANDLING_LABEL[l.insurance]}</td>
          <td data-label="상태">{LEAVE_STATUS_LABEL[l.status]}</td><td data-label="휴직 기간">{l.startDate} ~ {l.endDate}</td>
          <td data-label="신고일">{l.reportDate ?? '—'}</td>
        </tr>)}</tbody>
      </table></div>)}
    {tab === '월별 공제' && (!data.premiums.length ? <p>확정·지급한 보험료가 없어요</p> : <>
      <p className="muted sm">근로자 공제에 정산액이 포함돼요. 환급은 음수로 표시해요.</p>
      <Actions><button className="btn btn--primary"
        onClick={() => overviewApi.exportPremiums(empId).catch((e) => toast(message(e)))}>공제 이력 내려받기</button></Actions>
      <div className="table-wrap"><table className="code-table table--cards" aria-label={tab}>
        <thead><tr><th>귀속월·차수</th><th>보험</th><th>근로자 공제</th><th>공제 중 정산</th><th>사업주 부담</th></tr></thead>
        <tbody>{data.premiums.map((p) => <tr key={p.runId + p.insurance}>
          <td className="table__main">{p.month} · {p.runSeq}차 {p.runName} ({p.stage === 'PAID' ? '지급' : '확정'})</td>
          <td data-label="보험">{INSURANCE_LABEL[p.insurance]}</td>
          <td className="num" data-label="근로자 공제">{won(p.employee)}</td>
          <td className="num" data-label="공제 중 정산">{won(p.settlement)}</td>
          <td className="num" data-label="사업주 부담">{won(p.employer)}</td>
        </tr>)}</tbody>
      </table></div>
    </>)}
  </div>;
}
