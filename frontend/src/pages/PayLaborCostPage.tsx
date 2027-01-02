import { useEffect, useState } from 'react';
import { LuDownload, LuRefreshCw, LuShieldAlert } from 'react-icons/lu';
import { Actions, Badge, Card, CardHead, MonthField, PageHead, Segmented, won } from '../components/ui';
import { saveFile, type DownloadedFile } from '../api/employeeImport';
import {
  BASIS_LABEL, GROUP_LABEL, SOURCE_LABEL, payLaborCostApi, type Basis, type GroupBy, type PayLaborCostApi, type Report,
} from '../api/payLaborCost';
import { seoulToday } from '../api/employees';
import { canManagePayrollInputs, canScreen } from '../nav';
import { useData, useStore } from '../state/store';

/**
 * 급여관리 > 인건비 통계 (#516): 귀속월 기간의 확정 급여를 부서·직급별로 모아 지급·공제·회사 부담·인건비를 보여 주고,
 * 출처(우리 계산·외부 결과·기초 데이터)별 합계와 차수별 급여대장 대사 결과를 함께 보여 준다. 엑셀 내려받기는 조회 로그를 남긴다.
 */
export function PayLaborCostPage() {
  const { me } = useData();
  const { toast } = useStore();
  if (!canManagePayrollInputs(me.permissions) || !canScreen(me.screens, 'payLaborCost', 'VIEW')) {
    return (
      <>
        <PageHead title="인건비 통계" />
        <Card i={1}>
          <CardHead title="급여 담당자만 볼 수 있어요" sub="급여 마감 권한이 있는 계정으로 봐요" right={<LuShieldAlert className="muted" />} />
        </Card>
      </>
    );
  }
  return <PayLaborCostManager api={payLaborCostApi} toast={toast} />;
}

const TABS = ['묶음별 통계', '출처·대사'] as const;
type Tab = typeof TABS[number];
const BASES = Object.values(BASIS_LABEL);
const GROUPS = Object.values(GROUP_LABEL);
const keyOf = <K extends string>(labels: Record<K, string>, label: string) =>
  (Object.keys(labels) as K[]).find((k) => labels[k] === label)!;
const errText = (e: unknown, fallback: string) => (e instanceof Error ? e.message : fallback);

export function PayLaborCostManager({ api, toast, today = seoulToday(), save = saveFile }: {
  api: PayLaborCostApi; toast: (text: string) => void; today?: string; save?: (f: DownloadedFile) => void;
}) {
  const [tab, setTab] = useState<Tab>('묶음별 통계');
  const [from, setFrom] = useState(`${today.slice(0, 4)}-01`);
  const [to, setTo] = useState(today.slice(0, 7));
  const [basis, setBasis] = useState<Basis>('PERIOD');
  const [groupBy, setGroupBy] = useState<GroupBy>('DEPT');
  const [data, setData] = useState<Report | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [reload, setReload] = useState(0);
  const [busy, setBusy] = useState(false);
  const q = { from, to, basis, groupBy };

  useEffect(() => {
    let alive = true;
    setError(null);
    setData(null);
    api.report({ from, to, basis, groupBy }).then((d) => { if (alive) setData(d); },
      (e) => { if (alive) setError(errText(e, '인건비 통계를 불러오지 못했어요')); });
    return () => { alive = false; };
  }, [api, from, to, basis, groupBy, reload]);

  const exportXlsx = async () => {
    setBusy(true);
    try {
      save(await api.exportReport(q));
      toast('인건비 통계를 내려받았어요');
    } catch (e) {
      setError(errText(e, '인건비 통계를 내려받지 못했어요'));
    } finally {
      setBusy(false);
    }
  };

  const showDept = groupBy !== 'GRADE';
  const showGrade = groupBy !== 'DEPT';
  return (
    <>
      <PageHead title="인건비 통계" sub="확정·지급 단계 급여 차수의 지급·공제·회사 부담을 귀속월 기간과 부서·직급별로 모아요" />
      <Card i={1}>
        <CardHead title={<Segmented<Tab> small scroll options={TABS} value={tab} onChange={setTab} label="인건비 통계 탭" />} />
        <div className="section-stack">
          <div className="form__row">
            <label className="field"><span className="field__label">시작 귀속월</span>
              <MonthField value={from} max={to} onChange={(v) => { if (v) setFrom(v); }} aria-label="시작 귀속월" /></label>
            <label className="field"><span className="field__label">끝 귀속월</span>
              <MonthField value={to} min={from} onChange={(v) => { if (v) setTo(v); }} aria-label="끝 귀속월" /></label>
          </div>
          <div className="form__row">
            <Segmented<string> small options={BASES} value={BASIS_LABEL[basis]} onChange={(v) => setBasis(keyOf(BASIS_LABEL, v))} label="조직 기준" />
            <Segmented<string> small options={GROUPS} value={GROUP_LABEL[groupBy]} onChange={(v) => setGroupBy(keyOf(GROUP_LABEL, v))} label="묶음 기준" />
          </div>
          <Actions primary={<button type="button" className="btn btn--primary" disabled={busy || !data} onClick={exportXlsx}><LuDownload /> 엑셀 내려받기</button>}>
            <button type="button" className="glass pill" onClick={() => setReload((n) => n + 1)} aria-label="새로고침"><LuRefreshCw /></button>
          </Actions>
          {error && <p className="badge badge--red" role="alert">{error}</p>}
          {!data && !error && <p className="muted">불러오는 중…</p>}
          {data && (
            <ul className="notice-list" aria-label="통계 요약">
              <li>{data.ledgerMatched ? <Badge tone="green">급여대장 대사 일치</Badge> : <Badge tone="red">급여대장 대사 차이</Badge>} 차수 {data.checks.length}개 · 인원 {data.total.empCount}명</li>
              <li><Badge tone="blue">인건비 {won(data.total.laborCost)}</Badge> 지급 합계 + 회사 부담(4대보험 사용자 부담)</li>
              {data.skippedOpening > 0 && <li><Badge tone="amber">기초 데이터 {data.skippedOpening}건 제외</Badge> 같은 사원·귀속월에 확정 급여가 있어 두 번 세지 않았어요</li>}
              {basis === 'PERIOD' && <li><Badge>귀속월 당시 조직</Badge> 급여대장 확정본에 남은 부서·직급으로 묶어요. 기록이 없으면 ‘미기록’이에요</li>}
            </ul>
          )}
          {data && tab === '묶음별 통계' && (data.rows.length === 0 ? <p className="muted code-empty">이 기간에 확정된 급여가 없어요</p> : (
            <div className="table-wrap">
              <table className="code-table table--cards" aria-label="인건비 통계">
                <thead><tr>{showDept && <th>부서</th>}{showGrade && <th>직급</th>}<th>인원</th><th>지급 합계</th><th>공제 합계</th><th>실지급</th><th>회사 부담</th><th>인건비</th></tr></thead>
                <tbody>
                  {data.rows.map((r, i) => (
                    <tr key={`${r.deptId}-${r.gradeCode}-${i}`}>
                      {showDept && <td className="table__main">{r.deptName}</td>}
                      {showGrade && <td className={showDept ? undefined : 'table__main'} data-label="직급">{r.gradeName}</td>}
                      <td data-label="인원" className="num">{r.amounts.empCount}명</td>
                      <td data-label="지급 합계" className="num">{won(r.amounts.gross)}</td>
                      <td data-label="공제 합계" className="num">{won(r.amounts.deduction)}</td>
                      <td data-label="실지급" className="num">{won(r.amounts.net)}</td>
                      <td data-label="회사 부담" className="num">{won(r.amounts.employer)}</td>
                      <td data-label="인건비" className="num">{won(r.amounts.laborCost)}</td>
                    </tr>
                  ))}
                  <tr>
                    <td className="table__main" colSpan={showDept && showGrade ? 2 : 1}><b>합계</b></td>
                    <td data-label="인원" className="num">{data.total.empCount}명</td>
                    <td data-label="지급 합계" className="num">{won(data.total.gross)}</td>
                    <td data-label="공제 합계" className="num">{won(data.total.deduction)}</td>
                    <td data-label="실지급" className="num">{won(data.total.net)}</td>
                    <td data-label="회사 부담" className="num">{won(data.total.employer)}</td>
                    <td data-label="인건비" className="num">{won(data.total.laborCost)}</td>
                  </tr>
                </tbody>
              </table>
            </div>
          ))}
          {data && tab === '출처·대사' && (
            <>
              <div className="table-wrap">
                <table className="code-table table--cards" aria-label="출처별 합계">
                  <thead><tr><th>출처</th><th>건수</th><th>지급 합계</th><th>공제 합계</th><th>회사 부담</th><th>인건비</th></tr></thead>
                  <tbody>
                    {data.bySource.map((s) => (
                      <tr key={s.source}>
                        <td className="table__main">{SOURCE_LABEL[s.source]}{s.source === 'OPENING' && <span className="muted sm"> 회사 부담·조직 기록 없음</span>}</td>
                        <td data-label="건수" className="num">{s.records}</td>
                        <td data-label="지급 합계" className="num">{won(s.amounts.gross)}</td>
                        <td data-label="공제 합계" className="num">{won(s.amounts.deduction)}</td>
                        <td data-label="회사 부담" className="num">{won(s.amounts.employer)}</td>
                        <td data-label="인건비" className="num">{won(s.amounts.laborCost)}</td>
                      </tr>
                    ))}
                  </tbody>
                </table>
              </div>
              {data.checks.length === 0 ? <p className="muted code-empty">이 기간에 확정된 급여 차수가 없어요</p> : (
                <div className="table-wrap">
                  <table className="code-table table--cards" aria-label="급여대장 대사">
                    <thead><tr><th>차수</th><th>급여대장 지급</th><th>통계 지급</th><th>급여대장 회사 부담</th><th>통계 회사 부담</th><th>대사</th></tr></thead>
                    <tbody>
                      {data.checks.map((c) => (
                        <tr key={c.runId}>
                          <td className="table__main">{c.runName} <span className="muted sm">{c.payMonth} · 확정 {c.confirmNo}회</span></td>
                          <td data-label="급여대장 지급" className="num">{won(c.ledger.gross)}</td>
                          <td data-label="통계 지급" className="num">{won(c.stats.gross)}</td>
                          <td data-label="급여대장 회사 부담" className="num">{won(c.ledger.employer)}</td>
                          <td data-label="통계 회사 부담" className="num">{won(c.stats.employer)}</td>
                          <td data-label="대사">{c.matched ? <Badge tone="green">일치</Badge> : <Badge tone="red">차이</Badge>}</td>
                        </tr>
                      ))}
                    </tbody>
                  </table>
                </div>
              )}
            </>
          )}
        </div>
      </Card>
    </>
  );
}
