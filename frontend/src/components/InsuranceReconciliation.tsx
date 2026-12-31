import { useEffect, useState } from 'react';
import { INSURANCE_LABEL, type InsuranceKind } from '../api/payEmpInfo';
import type { LedgerDetail, LedgerReview, SocialInsuranceApi } from '../api/socialInsurance';
import { EmpFilter } from './EmpFilter';
import { Filter } from './InsuranceOverview';
import { Actions, Modal, Segmented, won } from './ui';

const states = { OPEN: '미처리', CHECKING: '확인 중', DONE: '완료' };
const tabs = ['고지·급여 대사', '정산 내역'] as const;
const amount = (n: number | null) => n == null ? '미등록' : won(n);
const message = (e: unknown) => e instanceof Error ? e.message : '대사 처리에 실패했어요';
const difference = (r: LedgerDetail) => r.employeeDiff !== 0 || r.employerDiff !== 0;
const settlement = (r: LedgerDetail) => !!(r.settlement || r.included || r.leave?.worker || r.leave?.company);
function result(r: LedgerDetail) {
  const flags = [r.missingNotice && '고지 누락', r.missingPay && '급여 반영 누락', r.changed && '고지 변경 확인',
    r.directRuns > 1 && '직접 공제 중복 확인', settlement(r) && '정산', difference(r) && '차액'];
  return flags.filter(Boolean).join(' · ') || (r.noticeEmployee == null || r.employee == null ? '비교 대상 없음' : '일치');
}

export function InsuranceReconciliation({ api, month, kind, total, canWrite, toast, back }: {
  api: SocialInsuranceApi; month: string; kind: InsuranceKind; total: number | null;
  canWrite: boolean; toast: (text: string) => void; back: () => void;
}) {
  const [data, setData] = useState<LedgerDetail[] | null>(null);
  const [error, setError] = useState('');
  const [site, setSite] = useState('');
  const [empId, setEmpId] = useState<number>();
  const [filter, setFilter] = useState('');
  const [tab, setTab] = useState<typeof tabs[number]>(tabs[0]);
  const [edit, setEdit] = useState<LedgerReview | null>(null);
  const [busy, setBusy] = useState(false);
  useEffect(() => {
    let alive = true;
    api.details(month, kind).then((rows) => { if (alive) setData(rows); },
      (e) => { if (alive) setError(message(e)); });
    return () => { alive = false; };
  }, [api, month, kind]);

  const sites: Record<string, string> = {};
  const emps = (data ?? []).map(({ member: m }) => ({ empId: m.empId, name: m.empName, empNo: m.empNo }));
  const rows = (data ?? []).filter((r) => {
    const m = r.member;
    sites[m.siteCode ?? '-'] = m.siteName ?? m.siteCode ?? '미지정';
    if (site && site !== (m.siteCode ?? '-')) return false;
    if (empId != null && m.empId !== empId) return false;
    switch (filter) {
      case 'diff': return difference(r);
      case 'notice': return r.missingNotice;
      case 'pay': return r.missingPay;
      case 'change': return r.changed || r.directRuns > 1;
      case 'settle': return settlement(r);
      default: return true;
    }
  });
  const sum = (key: 'employee' | 'employer' | 'noticeEmployee' | 'noticeEmployer' | 'employeeDiff' | 'employerDiff' | 'settlement') =>
    rows.reduce((n, r) => n + (r[key] ?? 0), 0);
  const uploaded = sum('noticeEmployee') + sum('noticeEmployer');
  const diff = sum('employeeDiff') + sum('employerDiff');
  const save = async () => {
    if (!edit || busy) return;
    setBusy(true);
    try {
      await api.review(month, kind, edit);
      setData(rows => rows?.map(r => r.member.empId === edit.empId
        ? { ...r, status: edit.status, memo: edit.memo?.trim() || null } : r) ?? null);
      setEdit(null);
      toast('처리 기록을 저장했어요');
    } catch (e) { toast(message(e)); } finally { setBusy(false); }
  };

  return <section className="section-stack" aria-label="사원별 예수금">
    <h3>{month} · {INSURANCE_LABEL[kind]} 사원별 상세</h3>
    <div className="form__row">
      <Filter label="사업장" value={site} set={setSite} options={sites} />
      <div className="field"><span className="field__label">사원</span>
        <EmpFilter emps={emps} value={empId} onChange={setEmpId} /></div>
      <Filter label="대사 결과" value={filter} set={setFilter} options={{
        diff: '차액', notice: '고지 누락', pay: '급여 반영 누락', change: '고지 변경·중복 확인', settle: '정산',
      }} />
    </div>
    <Actions>
      <button className="btn btn--ghost" onClick={back}>예수금으로 돌아가기</button>
      <button className="btn btn--primary" disabled={!rows.length}
        onClick={() => api.exportDetails(month, kind, rows.map(r => r.member.empId)).catch(e => toast(message(e)))}>
        대사 내역 내려받기</button>
    </Actions>
    {error ? <p role="alert">{error}</p> : !data ? <p>불러오는 중이에요</p> : <>
      <p className="sm">선택 {rows.length}명 · 업로드 고지 {won(uploaded)} · 급여 {won(sum('employee') + sum('employer'))}
         {' · '}차액 {won(diff)} (근로자 {won(sum('employeeDiff'))} · 사업주 {won(sum('employerDiff'))})</p>
      <p className="sm">근로자 고지 {won(sum('noticeEmployee'))} · 급여 {won(sum('employee'))} · 별도 정산 {won(sum('settlement'))}
        {' / '}사업주 고지 {won(sum('noticeEmployer'))} · 급여 {won(sum('employer'))} · 별도 정산 {won(rows.reduce((n, r) => n + (r.leave?.separateCompany ?? 0), 0))}</p>
      {!site && !filter && empId == null && total != null && <p className="sm">
        예수금 차액 {won(diff + uploaded - total)} = 사원별 차액 {won(diff)} + 업로드 합계와 입력 고지 총액의 차이 {won(uploaded - total)}
      </p>}
      <p className="muted sm">확정·지급 차수 대상자의 월말 가입 신고와 실제 고지·급여를 비교해요. 미등록은 합계에서만 0원으로 봐요.
        별도 정산은 급여에 이미 포함돼요. 직접 공제는 정산을 뺀 금액과 현재 고지, 계산 이후 고지 갱신을 확인해요.</p>
      <Segmented options={tabs} value={tab} onChange={setTab} label="대사 구분" />
      {!rows.length ? <p>조건에 맞는 사원이 없어요.</p> :
        <div className="table-wrap"><table className="code-table table--scroll" aria-label={tab}>
          <thead><tr><th>이름 · 사번</th><th>사업장</th><th>방식</th><th>대사 결과</th>
            {tab === tabs[0] ? <>
              <th>근로자 고지</th><th>근로자 급여</th><th>근로자 차이</th>
              <th>사업주 고지</th><th>사업주 급여</th><th>사업주 차이</th><th>차액</th>
            </> : <>
              <th>고지 포함 정산</th><th>근로자 별도 정산</th><th>사업주 별도 정산</th>
              <th>휴직 근로자 반영</th><th>휴직 사업주 반영</th><th>휴직 중 고지 포함</th><th>휴직 중 원장 포함</th>
            </>}
            <th>상태</th><th>메모</th>{canWrite && <th>처리</th>}
          </tr></thead>
          <tbody>{rows.map(r => <tr key={r.member.empId}>
            <td className="table__main">{r.member.empName} · {r.member.empNo}</td>
            <td>{r.member.siteName ?? r.member.siteCode ?? '미지정'}</td>
            <td>{r.direct ? '고지 직접 공제' : '자체 계산'}</td><td>{result(r)}</td>
            {(tab === tabs[0] ? [r.noticeEmployee, r.employee, r.employeeDiff, r.noticeEmployer, r.employer,
              r.employerDiff, r.employeeDiff + r.employerDiff] :
              [r.included, r.settlement, r.leave?.separateCompany ?? 0, r.leave?.worker ?? 0, r.leave?.company ?? 0,
                r.leave?.inNotice ?? 0, r.leave?.inInput ?? 0]).map((n, i) => <td className="num" key={i}>{amount(n)}</td>)}
            <td>{states[r.status]}</td><td className="wrap">{r.memo}</td>
            {canWrite && <td><Actions><button className="btn btn--ghost" onClick={() => setEdit({
              empId: r.member.empId, status: r.status, memo: r.memo,
            })}>처리 기록</button></Actions></td>}
          </tr>)}</tbody>
        </table></div>}
    </>}
    {edit && <Modal open locked={busy} title={'처리 기록 · ' + data?.find(r => r.member.empId === edit.empId)?.member.empName}
      onClose={() => setEdit(null)}>
      <div className="section-stack">
        <label className="field"><span className="field__label">처리 상태</span>
          <select className="input" value={edit.status} disabled={busy}
            onChange={e => setEdit({ ...edit, status: e.target.value as LedgerReview['status'] })}>
            {Object.entries(states).map(([k, label]) => <option key={k} value={k}>{label}</option>)}</select></label>
        <label className="field"><span className="field__label">처리 메모</span>
          <input className="input" maxLength={200} disabled={busy} value={edit.memo ?? ''}
            onChange={e => setEdit({ ...edit, memo: e.target.value })} /></label>
        <Actions primary={<button className="btn btn--primary" disabled={busy} onClick={() => void save()}>처리 기록 저장</button>} />
      </div>
    </Modal>}
  </section>;
}
