import { useEffect, useState } from 'react';
import { LuDownload, LuRefreshCw } from 'react-icons/lu';
import { Actions, Badge, Modal, Segmented } from './ui';
import { EmpFilter } from './EmpFilter';
import { saveFile, type DownloadedFile } from '../api/employeeImport';
import type { LedgerAmounts, LedgerChoice, LedgerComparison, LedgerPerson, LedgerFilter, LedgerKind, LedgerRow, PayLedger, PayRunApi } from '../api/payRuns';

/**
 * 급여대장 탭(#420, 설계 4.5·8장): 사원 × 항목 표, 부서·사원 필터, 합계, 회사 부담 포함 인건비, 지난 정기 차수와 차이,
 * 확정 전 점검(막음·경고). 행을 누르면 항목별 계산 근거. 확정·지급 차수는 서버가 확정본을 돌려준다.
 * 금액을 콘솔·오류 문구에 남기지 않는다. 내려받기 기록은 서버가 남긴다.
 */
const won = (n: number) => n.toLocaleString('ko-KR');
const KIND_LABEL: Record<LedgerKind, string> = { PAY: '지급', DEDUCT: '공제', EMPLOYER: '회사 부담' };
const errText = (e: unknown, fallback: string) => (e instanceof Error ? e.message : fallback);

function diff(now: number, prev: number | null) {
  if (prev == null) return '—';
  const d = now - prev;
  return d === 0 ? '0' : `${d > 0 ? '+' : ''}${won(d)}`;
}

const VIEWS = ['대장 내역', '차수 비교'] as const;
interface PanelProps {
  api: PayRunApi; runId: number; reloadKey?: number; toast: (text: string) => void;
  /** 파일 저장(테스트에서 바꿔 끼운다). */
  save?: (f: DownloadedFile) => void;
}

export function PayLedgerPanel(props: PanelProps) {
  const [view, setView] = useState<typeof VIEWS[number]>('대장 내역');
  return <div className="section-stack">
    <Segmented small options={VIEWS} value={view} onChange={setView} label="급여대장 보기" />
    {view === '차수 비교' ? <Comparison key={props.runId} {...props} /> : <LedgerDetails {...props} />}
  </div>;
}

function LedgerDetails({ api, runId, reloadKey = 0, toast, save = saveFile }: PanelProps) {
  const [ledger, setLedger] = useState<PayLedger | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [filter, setFilter] = useState<LedgerFilter>({});
  const [options, setOptions] = useState<{ depts: [number, string][]; emps: LedgerRow[] }>({ depts: [], emps: [] });
  const [reload, setReload] = useState(0);
  const [busy, setBusy] = useState(false);
  const [opened, setOpened] = useState<LedgerRow | null>(null);

  useEffect(() => { setFilter({}); setOptions({ depts: [], emps: [] }); }, [runId]);

  useEffect(() => {
    let alive = true;
    setError(null);
    api.ledger(runId, filter).then((l) => {
      if (!alive) return;
      setLedger(l);
      if (filter.deptId == null && filter.empId == null) {
        const depts = new Map<number, string>();
        l.rows.forEach((r) => { if (r.deptId != null) depts.set(r.deptId, r.deptName ?? String(r.deptId)); });
        setOptions({ depts: [...depts.entries()], emps: l.rows });
      }
    }, (e) => { if (alive) { setLedger(null); setError(errText(e, '급여대장을 불러오지 못했어요')); } });
    return () => { alive = false; };
  }, [api, runId, filter, reload, reloadKey]);

  const exportCsv = async () => {
    setBusy(true);
    try {
      save(await api.exportLedger(runId, filter));
      toast('급여대장을 내려받았어요');
    } catch (e) {
      setError(errText(e, '급여대장을 내려받지 못했어요'));
    } finally {
      setBusy(false);
    }
  };

  const l = ledger;
  const blocks = l?.checks.filter((c) => c.level === 'BLOCK') ?? [];
  const warns = l?.checks.filter((c) => c.level === 'WARN') ?? [];
  const pay = l?.columns.filter((c) => c.kind === 'PAY') ?? [];
  const ded = l?.columns.filter((c) => c.kind === 'DEDUCT') ?? [];
  const cell = (r: LedgerRow, kind: LedgerKind, code: string) => {
    const x = r.lines.find((v) => v.kind === kind && v.itemCode === code);
    return x ? won(x.amount) : '';
  };
  const colTotal = (kind: LedgerKind, code: string) =>
    won(l?.totals.columns.find((c) => c.kind === kind && c.itemCode === code)?.amount ?? 0);

  return (
    <div className="section-stack">
      <div className="btn-row" role="group" aria-label="급여대장 필터와 동작">
        <select className="input" value={filter.deptId ?? ''} aria-label="부서 필터"
          onChange={(e) => setFilter({ deptId: e.target.value ? Number(e.target.value) : undefined })}>
          <option value="">부서 전체</option>
          {options.depts.map(([id, name]) => <option key={id} value={id}>{name}</option>)}
        </select>
        <EmpFilter emps={options.emps.map((r) => ({ empId: r.empId, empNo: r.empNo, name: r.empName }))} value={filter.empId}
          onChange={(id) => setFilter({ empId: id })} />
        <Actions queryPrimary primary={
          <button type="button" className="btn btn--primary" disabled={busy || !l || l.rows.length === 0} onClick={() => void exportCsv()}>
            <LuDownload aria-hidden /> 엑셀 내려받기
          </button>
        }>
          <button type="button" className="glass pill" disabled={busy} onClick={() => setReload((n) => n + 1)}>
            <LuRefreshCw aria-hidden /> 새로 고침
          </button>
        </Actions>
      </div>
      {error && <p className="badge badge--red" role="alert">{error}</p>}
      {!l ? (!error && <p className="muted code-empty">불러오는 중이에요…</p>) : (
        <>
          <p className="muted sm" role="note">
            {l.confirmed
              ? `확정본${l.confirmNo != null ? ` ${l.confirmNo}회차` : ''}${l.confirmedAt ? ` · ${l.confirmedAt.replace('T', ' ').slice(0, 16)} ${l.confirmedBy ?? ''}` : ''} — 확정 뒤 사원·부서·항목 이름이 바뀌어도 이 값 그대로예요.`
              : '확정 전 대장이에요. 확정하면 지금 값을 확정본으로 보관해요.'}
            {l.prevPayMonth ? ` 비교: ${l.prevPayMonth} 정기 차수 확정본.` : ' 비교할 지난 정기 차수 확정본이 없어요.'}
          </p>
          {!l.confirmed && (l.checks.length === 0 ? <p className="muted sm">확정 전 점검: 걸린 항목이 없어요</p> : (
            <ul className="notice-list" aria-label="확정 전 점검">
              {blocks.map((c) => <li key={c.code}><Badge tone="red">확정 막음</Badge> {c.message}</li>)}
              {warns.map((c) => <li key={c.code}><Badge tone="amber">경고</Badge> {c.message}</li>)}
            </ul>
          ))}
          <dl className="btn-row" aria-label="급여대장 합계">
            <div><dt className="muted sm">인원</dt><dd>{l.totals.empCount}명</dd></div>
            <div><dt className="muted sm">지급 합계</dt><dd>{won(l.totals.gross)}원</dd></div>
            <div><dt className="muted sm">공제 합계</dt><dd>{won(l.totals.deduction)}원</dd></div>
            <div><dt className="muted sm">실지급 합계</dt><dd>{won(l.totals.net)}원</dd></div>
            <div><dt className="muted sm">회사 부담</dt><dd>{won(l.totals.employer)}원</dd></div>
            <div><dt className="muted sm">인건비(지급+회사 부담)</dt><dd>{won(l.totals.laborCost)}원</dd></div>
            <div><dt className="muted sm">지난 정기 대비 지급</dt><dd>{diff(l.totals.gross, l.totals.prevGross)}</dd></div>
          </dl>
          {l.rows.length === 0 ? <p className="muted code-empty">대장에 보일 사원이 없어요</p> : (
            <div className="table-wrap">
              <table className="code-table table--cards" aria-label="급여대장">
                <thead>
                  <tr>
                    <th>사원</th><th>부서</th>
                    {pay.map((c) => <th key={`P${c.itemCode}`} className="num">{c.itemName}</th>)}
                    <th className="num">지급 합계</th>
                    {ded.map((c) => <th key={`D${c.itemCode}`} className="num">{c.itemName}</th>)}
                    <th className="num">공제 합계</th><th className="num">실지급</th><th className="num">회사 부담</th>
                    <th className="num">지난 정기 대비</th>
                  </tr>
                </thead>
                <tbody>
                  {l.rows.map((r) => (
                    <tr key={r.empId} className="row-click" tabIndex={0} aria-label={`${r.empNo} ${r.empName} 계산 근거 보기`}
                      onClick={() => setOpened(r)} onKeyDown={(e) => { if (e.key === 'Enter' || e.key === ' ') { e.preventDefault(); setOpened(r); } }}>
                      <td className="table__main">{r.empName} <span className="muted sm">{r.empNo}</span></td>
                      <td data-label="부서">{r.deptName ?? '—'}</td>
                      {pay.map((c) => <td key={`P${c.itemCode}`} className="num" data-label={c.itemName}>{cell(r, 'PAY', c.itemCode)}</td>)}
                      <td className="num" data-label="지급 합계">{won(r.gross)}</td>
                      {ded.map((c) => <td key={`D${c.itemCode}`} className="num" data-label={c.itemName}>{cell(r, 'DEDUCT', c.itemCode)}</td>)}
                      <td className="num" data-label="공제 합계">{won(r.deductionTotal)}</td>
                      <td className="num" data-label="실지급">{won(r.net)}</td>
                      <td className="num" data-label="회사 부담">{won(r.employerAmount)}</td>
                      <td className="num" data-label="지난 정기 대비">{diff(r.gross, r.prevGross)}</td>
                    </tr>
                  ))}
                </tbody>
                <tfoot>
                  <tr>
                    <td className="table__main">합계 {l.totals.empCount}명</td>
                    <td className="hide-sm" />
                    {pay.map((c) => <td key={`P${c.itemCode}`} className="num" data-label={c.itemName}>{colTotal('PAY', c.itemCode)}</td>)}
                    <td className="num" data-label="지급 합계">{won(l.totals.gross)}</td>
                    {ded.map((c) => <td key={`D${c.itemCode}`} className="num" data-label={c.itemName}>{colTotal('DEDUCT', c.itemCode)}</td>)}
                    <td className="num" data-label="공제 합계">{won(l.totals.deduction)}</td>
                    <td className="num" data-label="실지급">{won(l.totals.net)}</td>
                    <td className="num" data-label="회사 부담">{won(l.totals.employer)}</td>
                    <td className="num" data-label="지난 정기 대비">{diff(l.totals.gross, l.totals.prevGross)}</td>
                  </tr>
                </tfoot>
              </table>
            </div>
          )}
        </>
      )}
      <Modal open={opened != null} onClose={() => setOpened(null)} title={opened ? `${opened.empName} 계산 근거` : '계산 근거'}>
        {opened && (
          <div className="section-stack">
            <p className="muted sm">{opened.empNo} · {opened.deptName ?? '—'}{opened.workDays != null ? ` · 근로일수 ${opened.workDays}일` : ''}</p>
            <div className="table-wrap">
              <table className="code-table table--cards" aria-label="항목별 계산 근거">
                <thead><tr><th>항목</th><th>구분</th><th className="num">금액</th><th>계산 근거</th></tr></thead>
                <tbody>
                  {opened.lines.map((x) => (
                    <tr key={`${x.kind}${x.itemCode}`}>
                      <td className="table__main">{x.itemName}</td>
                      <td data-label="구분">{KIND_LABEL[x.kind]}</td>
                      <td className="num" data-label="금액">{won(x.amount)}원</td>
                      <td data-label="계산 근거">{x.basis || <Badge tone="red">근거 없음</Badge>}</td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
          </div>
        )}
      </Modal>
    </div>
  );
}

const amountLabels = { gross: '지급 합계', deduction: '공제 합계', net: '실지급' } as const;
const status = (current: unknown, base: unknown) => current == null ? '제외' : base == null ? '신규' : '공통';
const identity = (p: LedgerPerson | null) => p ? `${p.empName} · ${p.empNo} · ${p.deptName ?? '—'}` : '—';

function AmountCells({ current, base, delta }: { current?: number | null; base?: number | null; delta: number }) {
  return <>
    <td className="num">{current == null ? '—' : won(current)}</td>
    <td className="num">{base == null ? '—' : won(base)}</td>
    <td className="num">{diff(delta, 0)}</td>
  </>;
}

function SummaryRows({ current, base, delta }: { current?: LedgerAmounts; base?: LedgerAmounts; delta: LedgerAmounts }) {
  return (Object.keys(amountLabels) as (keyof LedgerAmounts)[]).map((key) => (
    <tr key={key}>
      <th colSpan={3} scope="row">{amountLabels[key]}</th>
      <AmountCells current={current?.[key]} base={base?.[key]} delta={delta[key]} />
    </tr>
  ));
}

function Comparison({ api, runId, reloadKey, toast, save = saveFile }: PanelProps) {
  const [choices, setChoices] = useState<LedgerChoice[] | null>(null);
  const [baseId, setBaseId] = useState<number>();
  const [report, setReport] = useState<LedgerComparison | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const [reload, setReload] = useState(0);

  useEffect(() => {
    let alive = true;
    setError(null);
    setReport(null);
    setChoices(null);
    api.ledgerChoices(runId).then((list) => {
      if (!alive) return;
      setChoices(list);
      setBaseId((id) => list.some((x) => x.runId === id) ? id : undefined);
    }, (e) => { if (alive) { setChoices([]); setError(errText(e, '차수를 불러오지 못했어요')); } });
    return () => { alive = false; };
  }, [api, runId, reloadKey, reload]);

  useEffect(() => {
    if (!baseId || !choices?.some((x) => x.runId === baseId)) return;
    let alive = true;
    api.compareLedger(runId, baseId).then((data) => { if (alive) setReport(data); },
      (e) => { if (alive) setError(errText(e, '급여대장을 비교하지 못했어요')); });
    return () => { alive = false; };
  }, [api, runId, choices, baseId]);

  const download = async () => {
    if (!baseId) return;
    setBusy(true);
    setError(null);
    try {
      save(await api.exportComparison(runId, baseId));
      toast('차수 비교표를 내려받았어요');
    } catch (e) {
      setError(errText(e, '비교표를 내려받지 못했어요'));
    } finally { setBusy(false); }
  };

  return <div className="section-stack">
    <div className="btn-row">
      <select aria-label="비교 차수" className="input" value={baseId ?? ''} disabled={busy}
        onChange={(e) => { setError(null); setReport(null); setBaseId(Number(e.target.value) || undefined); }}>
        <option value="">비교 차수 선택</option>
        {choices?.map((c) => <option key={c.runId} value={c.runId}>{c.payMonth} · {c.runSeq}차 · {c.runName}</option>)}
      </select>
      <Actions queryPrimary primary={<button type="button" className="btn btn--primary" disabled={!report || busy} onClick={() => void download()}>
        <LuDownload aria-hidden /> 비교표 엑셀 내려받기
      </button>}>
        <button type="button" className="glass pill" disabled={busy} onClick={() => setReload((n) => n + 1)}>
          <LuRefreshCw aria-hidden /> 새로 고침
        </button>
      </Actions>
    </div>
    {error && <p role="alert" className="badge badge--red">{error}</p>}
    {!error && !choices?.length && <p className="muted sm">{choices ? '비교할 다른 확정 차수가 없어요.' : '불러오는 중이에요…'}</p>}
    {!error && choices && baseId && !report && <p className="muted sm">비교하는 중이에요…</p>}
    {report && <>
      <p role="status" className="muted sm">
        <Badge tone={report.reconciled ? 'green' : 'red'}>{report.reconciled ? '대사 일치' : '대사 불일치'}</Badge>
        {' '}현재 차수에서 비교 차수를 뺀 금액이에요. 신규·제외 사원도 전체 합계에 포함해요.
      </p>
      <div className="table-wrap">
        <table className="code-table table--scroll" aria-label="차수별 증감">
          <thead><tr><th>구분 · 코드</th><th>현재 항목</th><th>비교 항목</th><th>현재 금액</th><th>비교 금액</th><th>증감</th></tr></thead>
          <tbody><tr><th colSpan={6}>전체 합계</th></tr><SummaryRows {...report} /></tbody>
          {report.rows.map((r) => <tbody key={r.empId}>
            <tr><th colSpan={6}>{status(r.current, r.base)} · 현재 {identity(r.current)} / 비교 {identity(r.base)}</th></tr>
            <SummaryRows current={r.current?.amounts} base={r.base?.amounts} delta={r.delta} />
            {r.items.map((i) => <tr key={`${i.kind}:${i.itemCode}`}>
              <td>{KIND_LABEL[i.kind]} · {i.itemCode} · {status(i.current, i.base)}</td>
              <td>{i.currentName ?? '—'}</td><td>{i.baseName ?? '—'}</td>
              <AmountCells {...i} />
            </tr>)}
          </tbody>)}
        </table>
      </div>
    </>}
  </div>;
}
