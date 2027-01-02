import { useEffect, useState, type FormEvent } from 'react';
import { LuPlus, LuRefreshCw } from 'react-icons/lu';
import { Actions, Badge, DateField, Modal, MoneyInput, MonthField, Segmented, won } from '../components/ui';
import type { Site } from '../api/payPaymentData';
import {
  CYCLE_LABEL, STATUS_LABEL, periodLabel, validateAdj, validateGrant, ymLabel,
  type AdjSave, type CycleGrant, type GrantSave, type ReportCheck, type ReportCreate, type ReportCycle, type ReportDetail,
  type ReportItem, type ReportStatus, type ReportSum, type WithholdingReportApi,
} from '../api/withholdingReport';
import { formPrintApi, type FormPrintApi } from '../api/formPrint';
import { FormPrintPanel } from './FormPrintPanel';

/**
 * 급여관리 > 원천세 신고 > 신고서·반기 승인 탭 (#555). 기간·사업장 목록 → 신고서 미리보기(내부 검토용, 제출 불가) → 검증·마감.
 * 마감 후 원본이 바뀌면 알림을 보이고 이전 본을 잇는 수정 신고(새 버전)를 만든다. 서식 출력·출력 이력·접수 근거는 '출력' 탭(#557).
 */
const errText = (e: unknown, fallback: string) => (e instanceof Error ? e.message : fallback);
const STATUS_TONE: Record<ReportStatus, 'neutral' | 'blue' | 'green'> = { DRAFT: 'neutral', VERIFIED: 'blue', CLOSED: 'green' };
const LEVEL: Record<ReportCheck['level'], { tone: 'red' | 'amber' | 'blue'; text: string }> = {
  ERROR: { tone: 'red', text: '오류' }, REVIEW: { tone: 'amber', text: '보류' }, WARN: { tone: 'blue', text: '안내' },
};
const signed = (n: number) => (n > 0 ? `+${won(n)}` : won(n));
const tax = (n: number | null) => (n == null ? '확인 필요' : won(n));

export function ReportsTab({ api, sites, toast, canWrite, canDelete, today }: {
  api: WithholdingReportApi; sites: () => Promise<Site[]>; toast: (text: string) => void; canWrite: boolean; canDelete: boolean; today: string;
}) {
  const [from, setFrom] = useState(`${today.slice(0, 4)}-01`);
  const [to, setTo] = useState(today.slice(0, 7));
  const [items, setItems] = useState<ReportItem[] | null>(null);
  const [siteList, setSiteList] = useState<Site[]>([]);
  const [error, setError] = useState<string | null>(null);
  const [reload, setReload] = useState(0);
  const [openId, setOpenId] = useState<number | null>(null);
  const [creating, setCreating] = useState<ReportCreate | null>(null);
  const [formError, setFormError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  useEffect(() => {
    let alive = true;
    setError(null);
    Promise.all([api.list(from, to), sites()]).then(([l, s]) => { if (alive) { setItems(l); setSiteList(s); } },
      (e) => { if (alive) setError(errText(e, '신고서 목록을 불러오지 못했어요')); });
    return () => { alive = false; };
  }, [api, sites, from, to, reload]);

  const startCreate = (p: Partial<ReportCreate> = {}) => {
    setFormError(null);
    setCreating({ siteCode: siteList[0]?.siteCode ?? '', cycle: 'MONTHLY', period: today.slice(0, 7), reason: '', ...p });
  };
  const submit = async (ev: FormEvent) => {
    ev.preventDefault();
    if (!creating) return;
    if (!creating.siteCode) { setFormError('사업장을 골라 주세요'); return; }
    setBusy(true);
    try {
      const d = await api.create(creating);
      toast(d.report.versionNo > 1 ? `수정 신고(${d.report.versionNo}번째 버전)를 만들었어요` : '신고서 초안을 만들었어요');
      setCreating(null);
      setOpenId(d.report.reportId);
      setReload((n) => n + 1);
    } catch (e) {
      setFormError(errText(e, '신고서를 만들지 못했어요'));
    } finally {
      setBusy(false);
    }
  };

  if (openId != null) {
    return <ReportDetailView api={api} id={openId} toast={toast} canWrite={canWrite} canDelete={canDelete}
      onBack={() => { setOpenId(null); setReload((n) => n + 1); }}
      onRevise={(h) => { setOpenId(null); startCreate({ siteCode: h.siteCode, cycle: h.cycle, period: ymLabel(h.periodFrom) }); }} />;
  }
  const changed = (items ?? []).filter((i) => i.changedAfterClose);
  return (
    <div className="section-stack">
      <p className="muted sm" role="note">
        사업장(신고 단위)·징수 기간(실제 지급일 기준)별로 확정 급여를 집계해요. 기본은 월별이고, 반기는 '반기 승인' 탭에 승인·지정 근거와 기간이
        확인된 사업장만 마감할 수 있어요. 여기 신고서는 내부 검토용이라 그대로 제출할 수 없어요.
      </p>
      <div className="form__row">
        <label className="field"><span className="field__label">시작 월</span>
          <MonthField value={from} onChange={(v) => v && setFrom(v)} aria-label="시작 월" /></label>
        <label className="field"><span className="field__label">끝 월</span>
          <MonthField value={to} min={from} onChange={(v) => v && setTo(v)} aria-label="끝 월" /></label>
      </div>
      <Actions primary={canWrite && (
        <button type="button" className="btn btn--primary" disabled={siteList.length === 0} onClick={() => startCreate()}><LuPlus /> 신고서 작성</button>
      )}>
        <button type="button" className="glass pill" onClick={() => setReload((n) => n + 1)} aria-label="새로고침"><LuRefreshCw /></button>
      </Actions>
      {error && <p className="badge badge--red" role="alert">{error}</p>}
      {changed.length > 0 && (
        <ul className="notice-list" aria-label="수정 신고가 필요한 신고서">
          {changed.map((i) => (
            <li key={i.report.reportId}><Badge tone="amber">원본 변경</Badge> {i.report.siteName} {periodLabel(i.report)} — 마감 후 재확정·추가 지급이 생겼어요. 수정 신고를 작성해 주세요.</li>
          ))}
        </ul>
      )}
      {!items && !error && <p className="muted">불러오는 중…</p>}
      {items && (items.length === 0 ? <p className="muted code-empty">기간 안에 작성한 신고서가 없어요</p> : (
        <div className="table-wrap">
          <table className="code-table table--cards" aria-label="신고서 목록">
            <thead><tr><th>사업장</th><th>주기</th><th>징수 기간</th><th>버전</th><th>상태</th><th>작성·마감</th><th /></tr></thead>
            <tbody>
              {items.map(({ report: h, latest, changedAfterClose }) => (
                <tr key={h.reportId}>
                  <td className="table__main">{h.siteName} <span className="muted sm">{h.siteCode}</span></td>
                  <td data-label="주기">{CYCLE_LABEL[h.cycle]}</td>
                  <td data-label="징수 기간">{periodLabel(h)}</td>
                  <td data-label="버전">{h.versionNo}번째{!latest && <span className="muted sm"> (이전 본)</span>}</td>
                  <td data-label="상태">
                    <Badge tone={STATUS_TONE[h.status]}>{STATUS_LABEL[h.status]}</Badge>
                    {changedAfterClose && <Badge tone="amber">원본 변경</Badge>}
                  </td>
                  <td data-label="작성·마감" className="sm">{h.createdBy}{h.closedBy && ` · 마감 ${h.closedBy}`}</td>
                  <td className="btn-row code-table__actions">
                    <button type="button" className="glass pill" onClick={() => setOpenId(h.reportId)}>열기</button>
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      ))}
      <Modal open={creating !== null} onClose={() => setCreating(null)} title="신고서 작성">
        {creating && (
          <form className="form" onSubmit={(e) => void submit(e)} noValidate aria-label="신고서 작성">
            <label className="field"><span className="field__label">사업장(신고 단위)</span>
              <select className="input" value={creating.siteCode} onChange={(e) => setCreating({ ...creating, siteCode: e.target.value })}>
                {siteList.map((s) => <option key={s.siteCode} value={s.siteCode}>{s.siteName} ({s.siteCode})</option>)}
              </select></label>
            <div className="form__row">
              <label className="field"><span className="field__label">신고 주기</span>
                <select className="input" value={creating.cycle} onChange={(e) => setCreating({ ...creating, cycle: e.target.value as ReportCycle })}>
                  {(Object.keys(CYCLE_LABEL) as ReportCycle[]).map((c) => <option key={c} value={c}>{CYCLE_LABEL[c]}</option>)}
                </select></label>
              <label className="field"><span className="field__label">{creating.cycle === 'SEMIANNUAL' ? '반기 안의 월' : '징수 월'}</span>
                <MonthField value={creating.period} onChange={(v) => v && setCreating({ ...creating, period: v })} aria-label="징수 월" /></label>
            </div>
            <label className="field"><span className="field__label">수정 사유 (마감본이 있을 때 필수)</span>
              <input className="input" maxLength={500} value={creating.reason} onChange={(e) => setCreating({ ...creating, reason: e.target.value })} /></label>
            {formError && <p className="badge badge--red" role="alert">{formError}</p>}
            <div className="form__actions">
              <button type="submit" className="btn btn--primary" disabled={busy}>만들기</button>
            </div>
          </form>
        )}
      </Modal>
    </div>
  );
}

const DETAIL_TABS = ['집계·대사', '지급 건', '원본 밖 조정', '차이', '출력'] as const;
const WHT_FORMS = formPrintApi('WHT');
type DetailTab = typeof DETAIL_TABS[number];
const blankAdj = (): AdjSave => ({ adjKind: 'REFUND', incomeTax: '', localTax: '', reason: '', basis: '', excludedClause: '' });

function SumCells({ s }: { s: ReportSum }) {
  return (
    <>
      <td className="num">{s.count}건</td><td className="num">{s.empCount}명</td><td className="num">{s.noTaxEmpCount}명</td>
      <td className="num">{won(s.gross)}</td><td className="num">{won(s.nontax)}</td><td className="num">{won(s.taxable)}</td>
      <td className="num">{won(s.incomeTax)}</td>
      <td className="num">{won(s.localTax)}{s.taxUnknown > 0 && <span className="muted sm"> 미확인 {s.taxUnknown}건</span>}</td>
    </>
  );
}
const SUM_HEAD = <><th>건수</th><th>실인원</th><th>무세액자</th><th>지급액</th><th>비과세</th><th>과세</th><th>소득세</th><th>지방소득세</th></>;

export function ReportDetailView({ api, id, toast, canWrite, canDelete, onBack, onRevise, formApi = WHT_FORMS }: {
  api: WithholdingReportApi; id: number; toast: (text: string) => void; canWrite: boolean; canDelete: boolean; onBack: () => void;
  onRevise: (h: ReportDetail['report']) => void; formApi?: FormPrintApi;
}) {
  const [d, setD] = useState<ReportDetail | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [tab, setTab] = useState<DetailTab>('집계·대사');
  const [busy, setBusy] = useState(false);
  const [adj, setAdj] = useState<AdjSave | null>(null);
  const [adjError, setAdjError] = useState<string | null>(null);
  const [reload, setReload] = useState(0);
  useEffect(() => {
    let alive = true;
    api.detail(id).then((r) => { if (alive) { setD(r); setError(null); } }, (e) => { if (alive) setError(errText(e, '신고서를 불러오지 못했어요')); });
    return () => { alive = false; };
  }, [api, id, reload]);

  const run = async (f: (lockNo: number) => Promise<ReportDetail>, done: (r: ReportDetail) => string) => {
    if (!d) return;
    setBusy(true);
    try {
      const r = await f(d.report.lockNo);
      setD(r);
      toast(done(r));
    } catch (e) {
      toast(errText(e, '처리하지 못했어요'));
      setReload((n) => n + 1);
    } finally {
      setBusy(false);
    }
  };
  const submitAdj = async (ev: FormEvent) => {
    ev.preventDefault();
    if (!adj || !d) return;
    const err = validateAdj(adj);
    if (err) { setAdjError(err); return; }
    setBusy(true);
    try {
      setD(await api.addAdjustment(id, d.report.lockNo, adj));
      toast('조정을 추가했어요. 다시 검증해 주세요');
      setAdj(null);
    } catch (e) {
      setAdjError(errText(e, '조정을 추가하지 못했어요'));
    } finally {
      setBusy(false);
    }
  };

  if (error) return <div className="section-stack"><Actions><button type="button" className="glass pill" onClick={onBack}>목록</button></Actions><p className="badge badge--red" role="alert">{error}</p></div>;
  if (!d) return <p className="muted">불러오는 중…</p>;
  const h = d.report;
  const closed = h.status === 'CLOSED';
  const editable = canWrite && !closed;
  const r = d.reconcile;
  return (
    <div className="section-stack">
      <Actions primary={editable && (
        h.status === 'VERIFIED'
          ? <button type="button" className="btn btn--primary" disabled={busy}
            onClick={() => void run((l) => api.close(id, l), () => '신고서를 마감했어요')}>마감</button>
          : <button type="button" className="btn btn--primary" disabled={busy}
            onClick={() => void run((l) => api.verify(id, l), (x) => (x.report.status === 'VERIFIED' ? '검증을 마쳤어요' : '막는 항목이 있어 검증을 마치지 못했어요'))}>검증</button>
      )}>
        <button type="button" className="glass pill" onClick={onBack}>목록</button>
        {editable && <button type="button" className="glass pill" disabled={busy}
          onClick={() => void run((l) => api.refresh(id, l), () => '원본을 다시 집계했어요')}>다시 집계</button>}
        {canWrite && closed && d.latest && <button type="button" className="glass pill" onClick={() => onRevise(h)}>수정 신고 작성</button>}
      </Actions>
      <p className="badge badge--red" role="status">내부 검토용 미리보기 · 제출 불가</p>
      <dl className="kv" aria-label="신고서 정보">
        <div><dt>사업장</dt><dd>{h.siteName} ({h.siteCode})</dd></div>
        <div><dt>징수 기간</dt><dd>{CYCLE_LABEL[h.cycle]} {periodLabel(h)}</dd></div>
        <div><dt>버전·상태</dt><dd>{h.versionNo}번째 <Badge tone={STATUS_TONE[h.status]}>{STATUS_LABEL[h.status]}</Badge></dd></div>
        <div><dt>신고·납부 기한</dt><dd>{d.deadline ?? '기준값 없음'}</dd></div>
        <div><dt>작성</dt><dd>{h.createdBy}{h.verifiedBy && ` · 검증 ${h.verifiedBy}`}{h.closedBy && ` · 마감 ${h.closedBy}`}</dd></div>
        {h.parentId != null && <div><dt>수정 사유</dt><dd>{h.reason} <span className="muted sm">(이전 본 대비 {h.diffNote})</span></dd></div>}
      </dl>
      {d.changedAfterClose && (
        <ul className="notice-list" aria-label="마감 후 변경">
          <li><Badge tone="amber">원본 변경</Badge> 마감 후 재확정·추가 지급이 생겼어요. 이 본은 그대로 두고 '수정 신고 작성'으로 새 버전을 만들어 주세요.</li>
        </ul>
      )}
      {d.checks.length > 0 && (
        <ul className="notice-list" aria-label="검증 결과">
          {d.checks.map((c, i) => <li key={`${c.code}-${i}`}><Badge tone={LEVEL[c.level].tone}>{LEVEL[c.level].text}</Badge> {c.message}</li>)}
        </ul>
      )}
      {!closed && d.checks.every((c) => c.level === 'WARN') && <p className="badge badge--green" role="status">막는 항목이 없어요</p>}
      <Segmented small scroll options={DETAIL_TABS} value={tab} onChange={setTab} label="신고서 보기" />
      {tab === '출력' && <FormPrintPanel api={formApi} id={id} closed={closed} canWrite={canWrite} canDelete={canDelete} toast={toast} />}
      {tab === '집계·대사' && (
        <>
          <div className="table-wrap">
            <table className="code-table table--scroll" aria-label="귀속월·지급월별 집계">
              <thead><tr><th>귀속월</th><th>지급월</th><th>소득</th>{SUM_HEAD}</tr></thead>
              <tbody>
                {d.lines.map((l) => (
                  <tr key={`${l.payMonth}-${l.paidMonth}`}>
                    <td className="table__main">{ymLabel(l.payMonth)}</td><td>{ymLabel(l.paidMonth)}</td><td>근로(일용 제외)</td><SumCells s={l.sum} />
                  </tr>
                ))}
                <tr><td className="table__main"><b>합계</b></td><td /><td /><SumCells s={d.total} /></tr>
              </tbody>
            </table>
          </div>
          <div className="table-wrap">
            <table className="code-table table--scroll" aria-label="대사">
              <thead><tr><th>대사</th>{SUM_HEAD}</tr></thead>
              <tbody>
                <tr><td className="table__main">신고서(사본)</td><SumCells s={r.report} /></tr>
                <tr><td className="table__main">현재 원본</td><SumCells s={r.source} /></tr>
              </tbody>
            </table>
          </div>
          <ul className="notice-list" aria-label="원본 밖 금액">
            <li><Badge tone="neutral">근거 있는 조정</Badge> 소득세 {signed(r.adjIncomeTax)} · 지방소득세 {signed(r.adjLocalTax)} (합계에 더하지 않고 따로 표시)</li>
            {(r.unbasedIncomeTax !== 0 || r.unbasedLocalTax !== 0) && (
              <li><Badge tone="red">차액</Badge> 근거 없는 조정 소득세 {signed(r.unbasedIncomeTax)} · 지방소득세 {signed(r.unbasedLocalTax)}</li>
            )}
            {(r.excludedIncomeTax !== 0 || r.excludedLocalTax !== 0) && (
              <li><Badge tone="blue">반기 제외</Badge> 소득세 {signed(r.excludedIncomeTax)} · 지방소득세 {signed(r.excludedLocalTax)}</li>
            )}
          </ul>
        </>
      )}
      {tab === '지급 건' && (d.sources.length === 0 ? <p className="muted code-empty">지급 건이 없어요</p> : (
        <div className="table-wrap">
          <table className="code-table table--scroll" aria-label="지급 건">
            <thead><tr><th>사번</th><th>이름</th><th>차수</th><th>귀속월</th><th>실제 지급일</th><th>지급액</th><th>비과세</th><th>과세</th><th>소득세</th><th>지방소득세</th></tr></thead>
            <tbody>
              {d.sources.map((s) => (
                <tr key={`${s.runId}-${s.empId}`}>
                  <td>{s.empNo ?? '—'}</td><td className="table__main">{s.empName ?? '—'}</td>
                  <td>#{s.runId} <span className="muted sm">확정 {s.confirmNo}차</span></td>
                  <td>{ymLabel(s.payMonth)}</td><td>{s.paidDate ?? '미지급'}</td>
                  <td className="num">{won(s.gross)}</td><td className="num">{won(s.nontax)}</td><td className="num">{won(s.taxable)}</td>
                  <td className="num">{tax(s.incomeTax)}</td><td className="num">{tax(s.localTax)}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      ))}
      {tab === '원본 밖 조정' && (
        <>
          <Actions primary={editable && (
            <button type="button" className="btn btn--primary" disabled={busy} onClick={() => { setAdjError(null); setAdj(blankAdj()); }}><LuPlus /> 조정 추가</button>
          )} />
          {d.adjustments.length === 0 ? <p className="muted code-empty">원본 밖 환급·조정이 없어요</p> : (
            <div className="table-wrap">
              <table className="code-table table--cards" aria-label="원본 밖 조정">
                <thead><tr><th>사유</th><th>종류</th><th>소득세</th><th>지방소득세</th><th>근거</th><th>반기 제외</th><th /></tr></thead>
                <tbody>
                  {d.adjustments.map((a) => (
                    <tr key={a.adjId}>
                      <td className="table__main">{a.reason}</td>
                      <td data-label="종류">{a.adjKind === 'REFUND' ? '환급' : '조정'}</td>
                      <td data-label="소득세" className="num">{signed(a.incomeTax)}</td>
                      <td data-label="지방소득세" className="num">{signed(a.localTax)}</td>
                      <td data-label="근거">{a.basis ?? <Badge tone="red">근거 없음 · 차액</Badge>}</td>
                      <td data-label="반기 제외">{a.excludedClause ?? '—'}</td>
                      <td className="btn-row code-table__actions">
                        {canDelete && !closed && <button type="button" className="glass pill" disabled={busy}
                          onClick={() => void run((l) => api.deleteAdjustment(id, a.adjId, l), () => '조정을 지웠어요. 다시 검증해 주세요')}>삭제</button>}
                      </td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
          )}
        </>
      )}
      {tab === '차이' && (d.diffs.length === 0 ? <p className="muted code-empty">신고서와 현재 원본이 같아요</p> : (
        <div className="table-wrap">
          <table className="code-table table--scroll" aria-label="원본 차이">
            <thead><tr><th>사번</th><th>이름</th><th>차수</th><th>구분</th><th>확정번호</th><th>지급액</th><th>소득세</th><th>지방소득세</th></tr></thead>
            <tbody>
              {d.diffs.map((x) => (
                <tr key={`${x.runId}-${x.empId}`}>
                  <td>{x.empNo ?? '—'}</td><td className="table__main">{x.empName ?? '—'}</td><td>#{x.runId}</td>
                  <td>{x.kind === 'ADDED' ? '추가' : x.kind === 'REMOVED' ? '제외' : '변경'}</td>
                  <td>{x.beforeConfirmNo ?? '—'} → {x.afterConfirmNo ?? '—'}</td>
                  <td className="num">{signed(x.grossDiff)}</td><td className="num">{signed(x.incomeTaxDiff)}</td><td className="num">{signed(x.localTaxDiff)}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      ))}
      <Modal open={adj !== null} onClose={() => setAdj(null)} title="원본 밖 조정 추가">
        {adj && (
          <form className="form" onSubmit={(e) => void submitAdj(e)} noValidate aria-label="원본 밖 조정">
            <label className="field"><span className="field__label">종류</span>
              <select className="input" value={adj.adjKind} onChange={(e) => setAdj({ ...adj, adjKind: e.target.value as AdjSave['adjKind'] })}>
                <option value="REFUND">환급</option><option value="ADJUST">조정</option>
              </select></label>
            <div className="form__row">
              <label className="field"><span className="field__label">소득세</span>
                <MoneyInput allowNegative value={adj.incomeTax} onChange={(v) => setAdj({ ...adj, incomeTax: v })} aria-label="소득세" /></label>
              <label className="field"><span className="field__label">지방소득세</span>
                <MoneyInput allowNegative value={adj.localTax} onChange={(v) => setAdj({ ...adj, localTax: v })} aria-label="지방소득세" /></label>
            </div>
            <label className="field"><span className="field__label">사유</span>
              <input className="input" maxLength={500} value={adj.reason} onChange={(e) => setAdj({ ...adj, reason: e.target.value })} /></label>
            <label className="field"><span className="field__label">근거 (없으면 차액으로만 표시되고 마감할 수 없어요)</span>
              <input className="input" maxLength={500} value={adj.basis} onChange={(e) => setAdj({ ...adj, basis: e.target.value })} /></label>
            <label className="field"><span className="field__label">반기 제외 조항 (소득세법 제128조 제2항 각 호에 해당할 때만)</span>
              <input className="input" maxLength={100} value={adj.excludedClause} onChange={(e) => setAdj({ ...adj, excludedClause: e.target.value })} /></label>
            {adjError && <p className="badge badge--red" role="alert">{adjError}</p>}
            <div className="form__actions">
              <button type="submit" className="btn btn--primary" disabled={busy}>추가</button>
            </div>
          </form>
        )}
      </Modal>
    </div>
  );
}

const GRANT_KIND = { APPROVED: '승인', DESIGNATED: '지정' } as const;
const blankGrant = (siteCode: string, today: string): GrantSave => ({ siteCode, grantKind: 'APPROVED', basis: '', effectiveFrom: today, effectiveTo: '', clear: false });

export function CycleGrantsTab({ api, sites, toast, canWrite, canDelete, today }: {
  api: WithholdingReportApi; sites: () => Promise<Site[]>; toast: (text: string) => void; canWrite: boolean; canDelete: boolean; today: string;
}) {
  const [grants, setGrants] = useState<CycleGrant[] | null>(null);
  const [siteList, setSiteList] = useState<Site[]>([]);
  const [error, setError] = useState<string | null>(null);
  const [reload, setReload] = useState(0);
  const [editing, setEditing] = useState<{ id: number | null; f: GrantSave } | null>(null);
  const [formError, setFormError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  useEffect(() => {
    let alive = true;
    Promise.all([api.grants(), sites()]).then(([g, s]) => { if (alive) { setGrants(g); setSiteList(s); setError(null); } },
      (e) => { if (alive) setError(errText(e, '반기 승인 설정을 불러오지 못했어요')); });
    return () => { alive = false; };
  }, [api, sites, reload]);
  const set = (p: Partial<GrantSave>) => setEditing((e) => (e ? { ...e, f: { ...e.f, ...p } } : e));
  const submit = async (ev: FormEvent) => {
    ev.preventDefault();
    if (!editing) return;
    const err = validateGrant(editing.f);
    if (err) { setFormError(err); return; }
    setBusy(true);
    try {
      setGrants(editing.id == null ? await api.createGrant(editing.f) : await api.updateGrant(editing.id, editing.f));
      toast('반기 승인 설정을 저장했어요');
      setEditing(null);
    } catch (e) {
      setFormError(errText(e, '저장하지 못했어요'));
    } finally {
      setBusy(false);
    }
  };
  const remove = async (g: CycleGrant) => {
    setBusy(true);
    try {
      setGrants(await api.deleteGrant(g.cycleId));
      toast('반기 승인 설정을 삭제했어요');
    } catch (e) {
      toast(errText(e, '삭제하지 못했어요'));
    } finally {
      setBusy(false);
    }
  };
  return (
    <div className="section-stack">
      <p className="muted sm" role="note">
        소득세법 제128조 제2항에 따라 관할 세무서장의 반기 납부 승인·지정을 받은 사업장만 반기로 신고해요. 통지서 등 근거와 적용 기간을 넣고,
        근거·기간을 확인했을 때만 '확인함'으로 두세요. 확인하지 않았거나 기간이 반기 전체를 덮지 않으면 신고서 마감을 보류해요. 신청만 한 경우는 넣지 않아요.
      </p>
      <Actions primary={canWrite && (
        <button type="button" className="btn btn--primary" disabled={siteList.length === 0}
          onClick={() => { setFormError(null); setEditing({ id: null, f: blankGrant(siteList[0]?.siteCode ?? '', today) }); }}><LuPlus /> 승인·지정 추가</button>
      )}>
        <button type="button" className="glass pill" onClick={() => setReload((n) => n + 1)} aria-label="새로고침"><LuRefreshCw /></button>
      </Actions>
      {error && <p className="badge badge--red" role="alert">{error}</p>}
      {grants && (grants.length === 0 ? <p className="muted code-empty">반기 승인·지정 설정이 없어요(모든 사업장 월별)</p> : (
        <div className="table-wrap">
          <table className="code-table table--cards" aria-label="반기 승인·지정 목록">
            <thead><tr><th>사업장</th><th>구분</th><th>적용 기간</th><th>근거</th><th>확인</th><th /></tr></thead>
            <tbody>
              {grants.map((g) => (
                <tr key={g.cycleId}>
                  <td className="table__main">{g.siteName} <span className="muted sm">{g.siteCode}</span></td>
                  <td data-label="구분">{GRANT_KIND[g.grantKind]}</td>
                  <td data-label="적용 기간">{g.effectiveFrom} ~ {g.effectiveTo ?? ''}</td>
                  <td data-label="근거" className="sm">{g.basis}</td>
                  <td data-label="확인">{g.clear ? <Badge tone="green">확인함</Badge> : <Badge tone="amber">불명확</Badge>}</td>
                  <td className="btn-row code-table__actions">
                    {canWrite && <button type="button" className="glass pill" disabled={busy} onClick={() => {
                      setFormError(null);
                      setEditing({ id: g.cycleId, f: { siteCode: g.siteCode, grantKind: g.grantKind, basis: g.basis, effectiveFrom: g.effectiveFrom, effectiveTo: g.effectiveTo ?? '', clear: g.clear } });
                    }}>수정</button>}
                    {canDelete && <button type="button" className="glass pill" disabled={busy} onClick={() => void remove(g)}>삭제</button>}
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      ))}
      <Modal open={editing !== null} onClose={() => setEditing(null)} title={editing?.id == null ? '반기 승인·지정 추가' : '반기 승인·지정 수정'}>
        {editing && (
          <form className="form" onSubmit={(e) => void submit(e)} noValidate aria-label="반기 승인·지정">
            <div className="form__row">
              <label className="field"><span className="field__label">사업장</span>
                <select className="input" value={editing.f.siteCode} disabled={editing.id != null} onChange={(e) => set({ siteCode: e.target.value })}>
                  {siteList.map((s) => <option key={s.siteCode} value={s.siteCode}>{s.siteName} ({s.siteCode})</option>)}
                </select></label>
              <label className="field"><span className="field__label">구분</span>
                <select className="input" value={editing.f.grantKind} onChange={(e) => set({ grantKind: e.target.value as GrantSave['grantKind'] })}>
                  <option value="APPROVED">승인</option><option value="DESIGNATED">지정</option>
                </select></label>
            </div>
            <label className="field"><span className="field__label">근거 (통지서 번호·일자 등)</span>
              <input className="input" maxLength={500} value={editing.f.basis} onChange={(e) => set({ basis: e.target.value })} /></label>
            <div className="form__row">
              <label className="field"><span className="field__label">적용 시작일</span>
                <DateField value={editing.f.effectiveFrom} onChange={(v) => set({ effectiveFrom: v })} required /></label>
              <label className="field"><span className="field__label">적용 종료일 (선택)</span>
                <DateField value={editing.f.effectiveTo} min={editing.f.effectiveFrom || undefined} onChange={(v) => set({ effectiveTo: v })} /></label>
            </div>
            <label className="check"><input type="checkbox" checked={editing.f.clear} onChange={(e) => set({ clear: e.target.checked })} /> 근거와 적용 기간을 확인함</label>
            {formError && <p className="badge badge--red" role="alert">{formError}</p>}
            <div className="form__actions">
              <button type="submit" className="btn btn--primary" disabled={busy}>저장</button>
            </div>
          </form>
        )}
      </Modal>
    </div>
  );
}
