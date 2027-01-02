import { SettlementYearField } from '../components/SettlementYearField';
import { useEffect, useMemo, useState, type ReactNode } from 'react';
import { LuEye, LuEyeOff, LuPrinter, LuInfo, LuDownload } from 'react-icons/lu';
import { Actions, Card, CardHead, PageHead, Segmented, vars, cx, sum, won } from '../components/ui';
import { useData, useStore } from '../state/store';
import type { Payslip } from '../api';
import { payslipApi as defaultApi, monthLabel, hoursLabel, type MyPayslip, type MyPayslipItem, type PayslipApi } from '../api/payslips';
import { saveFile } from '../api/employeeImport';
import { seoulToday } from '../api/employees';
import { defaultYear } from '../api/yearEndSettlement';
import { myYeDeductionApi } from '../api/yeDeductions';
import { YeDeductionSheet } from '../components/YeDeductionSheet';
import { optionEnabled } from '../nav';

/**
 * 급여명세서(#421). 직원 본인에게 공개된 임금명세서만 서버(/api/me/payslips)에서 받는다 — 다른 사람·공개 전 명세는 서버가 404.
 * 월 선택 칩, 실지급액·지급일, 지급 내역(항목별 계산방법)·공제 내역, 근로일수·시간, 금액 가리기, PDF 내려받기.
 * 데모 모드(useData().payslips 샘플)는 예전 샘플 화면을 그대로 보여 준다(#81).
 */
export function PayrollPage({ api = defaultApi }: { api?: PayslipApi }) {
  const { payslips, me } = useData();
  const [view, setView] = useState<View>('급여명세서');
  if (payslips != null) return <DemoPayroll slips={payslips} />;
  // 연말정산 하위 옵션을 켠 고객사의 사원 계정만 본인 연말정산 탭을 보인다(서버가 다시 막음, #564).
  if (me?.empId == null || !optionEnabled('payroll.year_end_settlement', me.options, me.modules)) return <MyPayroll api={api} />;
  const tabs = <Segmented<View> small options={VIEWS} value={view} onChange={setView} label="급여 화면" />;
  return view === '급여명세서' ? <MyPayroll api={api} tabs={tabs} /> : <MyYearEnd tabs={tabs} />;
}

const VIEWS = ['급여명세서', '연말정산'] as const;
type View = typeof VIEWS[number];

/** 본인 연말정산 공제 자료(#564). 세션 사원의 정산만 서버가 돌려준다. 연초(1~2월)에는 작년 귀속. */
function MyYearEnd({ tabs }: { tabs: ReactNode }) {
  const { toast } = useStore();
  const today = seoulToday();
  const [year, setYear] = useState(() => defaultYear(today));
  const api = useMemo(() => myYeDeductionApi(year), [year]);
  return (
    <>
      <PageHead title="연말정산" sub={`${year}년 귀속 공제 자료와 증빙을 입력해요`} />
      {tabs}
      <Card i={1}>
        <div className="section-stack">
          <SettlementYearField year={year} onChange={setYear} thisYear={Number(today.slice(0, 4))} firstYear={2000} />
          <YeDeductionSheet key={year} api={api} toast={toast} self />
        </div>
      </Card>
    </>
  );
}

function MyPayroll({ api, tabs }: { api: PayslipApi; tabs?: ReactNode }) {
  const [items, setItems] = useState<MyPayslipItem[] | null>(null);
  const [sel, setSel] = useState<number | null>(null);
  const [slip, setSlip] = useState<MyPayslip | null>(null);
  const [hidden, setHidden] = useState(false);
  const [error, setError] = useState<string | null>(null);

  useEffect(() => {
    let alive = true;
    api.mine().then(
      (l) => { if (alive) { setItems(l); setSel(l[0]?.runId ?? null); } },
      (e: unknown) => { if (alive) { setItems([]); setError(message(e)); } },
    );
    return () => { alive = false; };
  }, [api]);

  useEffect(() => {
    if (sel == null) { setSlip(null); return; }
    let alive = true;
    setSlip(null);
    api.get(sel).then((s) => { if (alive) setSlip(s); }, (e: unknown) => { if (alive) setError(message(e)); });
    return () => { alive = false; };
  }, [api, sel]);

  const money = (n: number) => (hidden ? '•••••••원' : won(n));
  const maxNet = Math.max(1, ...(slip?.trend ?? []).map((m) => m.net));
  const pdf = () => {
    if (sel == null) return;
    api.pdf(sel).then(saveFile, (e: unknown) => setError(message(e)));
  };
  // 같은 달에 차수가 여럿이면(상여 등) 칩에 차수 이름을 붙인다.
  const label = (x: MyPayslipItem) =>
    (items ?? []).filter((y) => y.payMonth === x.payMonth).length > 1 ? `${monthLabel(x.payMonth)} ${x.runName}` : monthLabel(x.payMonth);

  const head = (<>
    <PageHead
      title="급여명세서"
      sub="회사가 공개한 내 임금명세서를 월별로 확인하세요"
      right={items?.length ? (
        <Actions primary={<button className="glass pill" type="button" onClick={pdf} disabled={slip == null}><LuDownload /> PDF 내려받기</button>}>
          <button className="glass pill" type="button" disabled={!slip} onClick={() => window.print()}><LuPrinter /> 인쇄</button>
          <button className="glass pill" type="button" onClick={() => setHidden((v) => !v)}>{hidden ? <LuEye /> : <LuEyeOff />} {hidden ? '금액 보기' : '금액 숨기기'}</button>
        </Actions>
      ) : undefined}
    />
    {tabs}
  </>);
  if (items == null) return <>{head}<Card i={1} className="empty">불러오는 중이에요</Card></>;
  if (!items.length) {
    return <>{head}<Card i={1} className="empty">{error ?? '아직 발급된 급여명세서가 없어요'}</Card></>;
  }

  return (
    <>
      {head}
      <div className="chips rise" style={vars({ i: 1 })}>
        {items.map((x) => (
          <button key={x.runId} type="button" className={cx('glass pill', x.runId === sel && 'active')} onClick={() => setSel(x.runId)}>{label(x)}</button>
        ))}
      </div>
      {error && <p className="error sm" role="alert">{error}</p>}
      {slip && (
        <div className="grid grid--pay" key={slip.runId}>
          <Card i={2} className="net-card span-2">
            <p className="muted sm">{monthLabel(slip.payMonth)} {slip.runName} 실지급액 · 지급일 {slip.payDate}</p>
            <strong className="net-card__value">{money(slip.net)}</strong>
            {!hidden && <div className="split">
              <span className="split__a" style={{ flex: Math.max(slip.net, 0) }} />
              <span className="split__b" style={{ flex: slip.deductionTotal }} />
            </div>}
            <div className="net-card__legend">
              <span><i className="lg-hire" />지급 총액 {money(slip.gross)}</span>
              <span><i className="lg-leave" />공제 총액 {money(slip.deductionTotal)}</span>
            </div>
          </Card>

          {!hidden && <Card i={3}>
            <CardHead title="최근 5개월" sub="월별 실지급액" />
            <div className="mini-bars">
              {slip.trend.slice().reverse().map((m, i) => (
                <button type="button" key={m.payMonth} className={cx('mini-bars__col', m.payMonth === slip.payMonth && 'now')}
                  aria-label={monthLabel(m.payMonth) + ' 실지급액 ' + won(m.net)} onClick={() => setSel(m.runId)}
                  style={vars({ i, h: `${(Math.max(0, m.net) / maxNet) * 100}%` })}>
                  <span className="mini-bars__bar" />
                  <span className="muted sm">{Number(m.payMonth.slice(-2))}월</span>
                </button>
              ))}
            </div>
          </Card>}
          <Card i={3}>
            <CardHead title="근로일수 · 시간" sub={`${slip.empName} · ${slip.empNo}`} />
            {slip.workDays == null ? <p className="muted sm">이번 명세서에는 근태 확정 기록이 없어요</p> : (
              <table className="lines"><tbody>
                <tr><td>근로일수</td><td>{slip.workDays}일</td></tr>
                <tr><td>근로시간</td><td>{hoursLabel(slip.workMinutes)}</td></tr>
                <tr><td>연장근로</td><td>{hoursLabel(slip.overtimeMin)}</td></tr>
                <tr><td>야간근로</td><td>{hoursLabel(slip.nightMin)}</td></tr>
                <tr><td>휴일근로</td><td>{hoursLabel(slip.holidayMin)}</td></tr>
              </tbody></table>
            )}
          </Card>

          <Card i={4}>
            <CardHead title="지급 내역" sub={money(slip.gross)} />
            <table className="lines"><tbody>
              {slip.pays.filter((l) => l.amount !== 0).map((l, i) => (
                <tr key={`${l.name}-${i}`}>
                  <td>{l.name}{!hidden && l.basis && <span className="muted sm payslip-basis">{l.basis}</span>}</td>
                  <td>{money(l.amount)}</td>
                </tr>
              ))}
            </tbody></table>
          </Card>

          <Card i={5}>
            <CardHead title="공제 내역" sub={money(slip.deductionTotal)} />
            <table className="lines"><tbody>
              {slip.deducts.filter((l) => l.amount !== 0).map((l, i) => <tr key={`${l.name}-${i}`}><td>{l.name}</td><td>-{money(l.amount)}</td></tr>)}
            </tbody></table>
          </Card>
        </div>
      )}
    </>
  );
}

function message(e: unknown) {
  return e instanceof Error ? e.message : '급여명세서를 불러오지 못했어요';
}

/** 데모 모드 샘플 화면(#81). */
function DemoPayroll({ slips: PAYSLIPS }: { slips: Payslip[] }) {
  const [idx, setIdx] = useState(0);
  const [hidden, setHidden] = useState(false);
  if (!PAYSLIPS.length) return <><PageHead title="급여명세서" /><Card i={1} className="empty">아직 발급된 급여명세서가 없어요</Card></>;
  const p = PAYSLIPS[idx];
  const gross = sum(p.earnings), ded = sum(p.deductions), net = gross - ded;
  const nets = PAYSLIPS.map((x) => sum(x.earnings) - sum(x.deductions));
  const maxNet = Math.max(...nets);
  const money = (n: number) => (hidden ? '•••••••원' : won(n));

  return (
    <>
      <PageHead
        title="급여명세서"
        sub="월별 지급 내역과 공제 내역을 확인하세요"
        right={
          <>
            <button className="glass pill" onClick={() => setHidden((v) => !v)}>{hidden ? <LuEye /> : <LuEyeOff />} {hidden ? '금액 보기' : '금액 숨기기'}</button>
            <button className="glass pill" onClick={() => { try { window.print(); } catch { /* blocked */ } }}><LuPrinter /> 인쇄</button>
          </>
        }
      />

      <div className="chips rise" style={vars({ i: 1 })}>
        {PAYSLIPS.map((x, i) => (
          <button key={x.month} className={cx('glass pill', i === idx && 'active')} onClick={() => setIdx(i)}>{x.month}</button>
        ))}
      </div>

      <div className="grid grid--pay" key={idx}>
        <Card i={2} className="net-card span-2">
          <p className="muted sm">{p.month} 실지급액 · 지급일 {p.payDate}</p>
          <strong className="net-card__value">{money(net)}</strong>
          <div className="split">
            <span className="split__a" style={{ flex: net }} />
            <span className="split__b" style={{ flex: ded }} />
          </div>
          <div className="net-card__legend">
            <span><i className="lg-hire" />지급 총액 {money(gross)}</span>
            <span><i className="lg-leave" />공제 총액 {money(ded)}</span>
          </div>
        </Card>

        <Card i={3}>
          <CardHead title="최근 5개월" sub="실지급액" />
          <div className="mini-bars">
            {nets.slice().reverse().map((n, i, arr) => {
              const real = arr.length - 1 - i;
              return (
                <button key={real} className={cx('mini-bars__col', real === idx && 'now')} onClick={() => setIdx(real)} style={vars({ i, h: `${(n / maxNet) * 100}%` })}>
                  <span className="mini-bars__bar" />
                  <span className="muted sm">{PAYSLIPS[real].month.replace(/^\d+년 /, '')}</span>
                </button>
              );
            })}
          </div>
        </Card>

        <Card i={4}>
          <CardHead title="지급 내역" sub={money(gross)} />
          <table className="lines"><tbody>
            {p.earnings.map((l) => <tr key={l.label}><td>{l.label}</td><td>{money(l.amount)}</td></tr>)}
          </tbody></table>
        </Card>

        <Card i={5}>
          <CardHead title="공제 내역" sub={money(ded)} />
          <table className="lines"><tbody>
            {p.deductions.map((l) => <tr key={l.label}><td>{l.label}</td><td>-{money(l.amount)}</td></tr>)}
          </tbody></table>
        </Card>

        <Card i={6} className="note-card">
          <LuInfo />
          <p className="sm">샘플 데이터예요. 공제 금액은 요율을 단순 적용한 예시로, 실제 세액과 다를 수 있어요. 실서비스에서는 급여 시스템 API에서 받아온 값을 그대로 보여주면 돼요.</p>
        </Card>
      </div>
    </>
  );
}
