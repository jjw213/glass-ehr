import { useEffect, useState, type FormEvent } from 'react';
import { LuPlus, LuRefreshCw, LuShieldAlert } from 'react-icons/lu';
import { Actions, Badge, Card, CardHead, DateField, Modal, MonthField, PageHead, Segmented, won } from '../components/ui';
import {
  BASIS_LABEL, payPaymentDataApiAt, validateMap,
  type PayPaymentDataApi, type PayerMap, type PayerMapSave, type PaymentBasis, type PaymentView, type Site,
} from '../api/payPaymentData';
import { seoulToday } from '../api/employees';
import { withholdingReportApi, type WithholdingReportApi } from '../api/withholdingReport';
import { CycleGrantsTab, ReportsTab } from './WithholdingReportTabs';
import { withholdingManualApi, type WithholdingManualApi } from '../api/withholdingManual';
import { ManualLedgerTab } from './WithholdingManualTab';
import { simplePayStmtApi, type SimplePayStmtApi } from '../api/simplePayStmt';
import { StatementsTab } from './SimplePayStmtTabs';
import { canManagePayrollInputs, canScreen } from '../nav';
import { useData, useStore } from '../state/store';

/**
 * 급여관리 > 원천세 신고 / 간이지급명세서 (#554). 두 메뉴가 같은 확정 급여 지급 자료와 사업장 ↔ 지급자(원천징수의무자)·제출자·납세지
 * 매핑을 본다. 각각 다른 급여 하위 옵션(payroll.withholding_tax / payroll.simple_pay_stmt)과 화면 권한으로 열리고, 서버가 다시 막는다.
 * 원천세 신고 메뉴에는 원천징수이행상황신고서(작성·검증·마감·수정 신고)와 반기 승인 탭이 더 붙는다(#555). 간이지급명세서 메뉴에는 근로소득 명세서(검증·마감·재생성) 탭이 붙는다(#556).
 * 공식 서식·제출 파일은 후속 이슈.
 */
export type PaymentScreen = 'withholdingTax' | 'simplePayStmt';
const SCREEN: Record<PaymentScreen, { title: string; api: PayPaymentDataApi; report?: WithholdingReportApi; manual?: WithholdingManualApi; stmt?: SimplePayStmtApi }> = {
  withholdingTax: { title: '원천세 신고', api: payPaymentDataApiAt('/withholding-tax'), report: withholdingReportApi, manual: withholdingManualApi },
  simplePayStmt: { title: '간이지급명세서', api: payPaymentDataApiAt('/simple-pay-stmt'), stmt: simplePayStmtApi },
};

export function PayPaymentDataPage({ screen }: { screen: PaymentScreen }) {
  const { me } = useData();
  const { toast, go } = useStore();
  const s = SCREEN[screen];
  // 옵션이 꺼진 경우는 AppShell(optionOff)이 이 화면을 그리지 않는다.
  if (!canManagePayrollInputs(me.permissions) || !canScreen(me.screens, screen, 'VIEW')) {
    return (
      <>
        <PageHead title={s.title} />
        <Card i={1}>
          <CardHead title="급여 담당자만 볼 수 있어요" sub="급여 마감 권한이 있는 계정으로 관리해요" right={<LuShieldAlert className="muted" />} />
        </Card>
      </>
    );
  }
  return <PayPaymentDataManager title={s.title} api={s.api} report={s.report} manual={s.manual} stmt={s.stmt} toast={toast} onLedger={() => go('payRuns')}
    canWrite={canScreen(me.screens, screen, 'WRITE')} canDelete={canScreen(me.screens, screen, 'DELETE')} />;
}

const TABS = ['지급 자료', '지급자 매핑'] as const;
const REPORT_TABS = ['지급 자료', '지급자 매핑', '수기 원장', '신고서', '반기 승인'] as const;
const STMT_TABS = ['지급 자료', '지급자 매핑', '명세서'] as const;
type Tab = typeof REPORT_TABS[number] | typeof STMT_TABS[number];
const errText = (e: unknown, fallback: string) => (e instanceof Error ? e.message : fallback);
const tax = (n: number | null) => (n == null ? '확인 필요' : won(n));

export function PayPaymentDataManager({ title, api, report, manual, stmt, toast, onLedger, canWrite, canDelete, today = seoulToday() }: {
  title: string; api: PayPaymentDataApi; report?: WithholdingReportApi; manual?: WithholdingManualApi; stmt?: SimplePayStmtApi;
  toast: (text: string) => void; onLedger: () => void; canWrite: boolean; canDelete: boolean; today?: string;
}) {
  const [tab, setTab] = useState<Tab>('지급 자료');
  // 수기 원장(#561)은 원천세 메뉴에만 붙는다.
  const options: readonly Tab[] = report ? REPORT_TABS.filter((t) => manual || t !== '수기 원장') : stmt ? STMT_TABS : TABS;
  return (
    <>
      <PageHead title={title} sub="확정된 급여대장의 지급 건과 사업장별 지급자(원천징수의무자)·제출자 매핑을 확인해요" />
      <Card i={1}>
        <CardHead title={<Segmented<Tab> small scroll={!!report || !!stmt} options={options} value={tab} onChange={setTab} label={`${title} 탭`} />} />
        {tab === '지급 자료' ? <PaymentsTab api={api} onLedger={onLedger} today={today} />
          : tab === '지급자 매핑' ? <MapsTab api={api} toast={toast} canWrite={canWrite} canDelete={canDelete} today={today} />
            : manual && tab === '수기 원장' ? <ManualLedgerTab api={manual} sites={api.sites} toast={toast} canWrite={canWrite} canDelete={canDelete} today={today} />
            : stmt && tab === '명세서' ? <StatementsTab api={stmt} toast={toast} canWrite={canWrite} canDelete={canDelete} today={today} />
            : report && tab === '신고서' ? <ReportsTab api={report} sites={api.sites} toast={toast} canWrite={canWrite} canDelete={canDelete} today={today} />
              : report ? <CycleGrantsTab api={report} sites={api.sites} toast={toast} canWrite={canWrite} canDelete={canDelete} today={today} /> : null}
      </Card>
    </>
  );
}

function PaymentsTab({ api, onLedger, today }: { api: PayPaymentDataApi; onLedger: () => void; today: string }) {
  const [basis, setBasis] = useState<PaymentBasis>('PAY_MONTH');
  const [from, setFrom] = useState(today.slice(0, 7));
  const [to, setTo] = useState(today.slice(0, 7));
  const [site, setSite] = useState('');
  const [data, setData] = useState<PaymentView | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [reload, setReload] = useState(0);
  useEffect(() => {
    let alive = true;
    setError(null);
    setData(null);
    api.payments({ basis, from, to, siteCode: site || undefined })
      .then((d) => { if (alive) setData(d); }, (e) => { if (alive) setError(errText(e, '지급 자료를 불러오지 못했어요')); });
    return () => { alive = false; };
  }, [api, basis, from, to, site, reload]);
  const sites = data?.siteTotals.filter((t) => t.siteCode) ?? [];
  return (
    <div className="section-stack">
      <p className="muted sm" role="note">
        확정·지급 단계 급여 차수의 가장 최근 확정본만 읽어요(확정 취소·미확정 차수는 빼요). 사업장은 확정 당시 사업장이고, 지급자는 그 사업장과
        지급일로 찾아요. 확정만 하고 지급 단계가 아닌 차수는 실제 지급 여부를 확인해야 해요. 지급의제일은 기준 자료가 확보되면 계산해요.
      </p>
      <div className="form__row">
        <label className="field"><span className="field__label">기간 기준</span>
          <select className="input" value={basis} onChange={(e) => setBasis(e.target.value as PaymentBasis)} aria-label="기간 기준">
            {(Object.keys(BASIS_LABEL) as PaymentBasis[]).map((b) => <option key={b} value={b}>{BASIS_LABEL[b]}</option>)}
          </select></label>
        <label className="field"><span className="field__label">시작 월</span>
          <MonthField value={from} onChange={(v) => v && setFrom(v)} aria-label="시작 월" /></label>
        <label className="field"><span className="field__label">끝 월</span>
          <MonthField value={to} min={from} onChange={(v) => v && setTo(v)} aria-label="끝 월" /></label>
        <label className="field"><span className="field__label">사업장</span>
          <select className="input" value={site} onChange={(e) => setSite(e.target.value)} aria-label="사업장">
            <option value="">전체</option>
            {site && !sites.some((t) => t.siteCode === site) && <option value={site}>{site}</option>}
            {sites.map((t) => <option key={t.siteCode} value={t.siteCode ?? ''}>{t.siteName ?? t.siteCode}</option>)}
          </select></label>
      </div>
      <Actions>
        <button type="button" className="glass pill" onClick={onLedger}>급여대장 열기</button>
        <button type="button" className="glass pill" onClick={() => setReload((n) => n + 1)} aria-label="새로고침"><LuRefreshCw /></button>
      </Actions>
      {error && <p className="badge badge--red" role="alert">{error}</p>}
      {!data && !error && <p className="muted">불러오는 중…</p>}
      {data && (
        <>
          {(data.errors.length > 0 || data.reviews.length > 0) && (
            <ul className="notice-list" aria-label="확인할 차수">
              {data.errors.map((i) => <li key={`e${i.runId}`}><Badge tone="red">오류</Badge> {i.runName} ({i.payMonth}) — {i.message}</li>)}
              {data.reviews.map((i) => <li key={`r${i.runId}`}><Badge tone="amber">검토</Badge> {i.runName} ({i.payMonth}) — {i.message}</li>)}
            </ul>
          )}
          {data.blocked && <p className="badge badge--amber" role="status">오류·검토 대상이 있어 이 자료로 신고를 마감할 수 없어요</p>}
          {data.rows.length === 0 ? <p className="muted code-empty">기간 안에 확정된 지급 건이 없어요</p> : (
            <>
              <div className="table-wrap">
                <table className="code-table table--scroll" aria-label="사업장별 합계">
                  <thead><tr><th>사업장</th><th>건수</th><th>인원</th><th>지급액</th><th>비과세</th><th>과세</th><th>소득세</th><th>지방소득세</th></tr></thead>
                  <tbody>
                    {[...data.siteTotals, data.total].map((t, i) => (
                      <tr key={t.siteCode ?? `total${i}`}>
                        <td className="table__main">{t === data.total ? <b>합계</b> : (t.siteName ?? t.siteCode ?? '사업장 없음')}</td>
                        <td className="num">{t.count}건</td><td className="num">{t.empCount}명</td>
                        <td className="num">{won(t.gross)}</td><td className="num">{won(t.nontax)}</td><td className="num">{won(t.taxable)}</td>
                        <td className="num">{won(t.incomeTax)}</td>
                        <td className="num">{won(t.localTax)}{t.taxUnknown > 0 && <span className="muted sm"> 미확인 {t.taxUnknown}건</span>}</td>
                      </tr>
                    ))}
                  </tbody>
                </table>
              </div>
              <div className="table-wrap">
                <table className="code-table table--scroll" aria-label="지급 건">
                  <thead><tr><th>사번</th><th>이름</th><th>차수</th><th>사업장</th><th>귀속월</th><th>지급일</th><th>실제 지급일</th><th>징수일</th>
                    <th>지급액</th><th>비과세</th><th>과세</th><th>소득세</th><th>지방소득세</th><th>지급자</th><th>확인</th></tr></thead>
                  <tbody>
                    {data.rows.map((r) => (
                      <tr key={`${r.runId}-${r.confirmNo}-${r.empId}`}>
                        <td>{r.empNo}</td><td className="table__main">{r.empName}</td>
                        <td>{r.runName} <span className="muted sm">확정 {r.confirmNo}차</span></td>
                        <td>{r.siteName ?? r.siteCode ?? '—'}</td>
                        <td>{r.payMonth}</td><td>{r.payDate ?? '—'}</td><td>{r.paidDate ?? '—'}</td><td>{r.withholdDate ?? '—'}</td>
                        <td className="num">{won(r.gross)}</td><td className="num">{won(r.nontax)}</td><td className="num">{won(r.taxable)}</td>
                        <td className="num">{tax(r.incomeTax)}</td><td className="num">{tax(r.localTax)}</td>
                        <td>{r.payerName ?? '—'}</td>
                        <td>
                          {r.error && <Badge tone="red">{r.error}</Badge>}
                          {r.reviews.map((v) => <Badge key={v} tone="amber">{v}</Badge>)}
                        </td>
                      </tr>
                    ))}
                  </tbody>
                </table>
              </div>
            </>
          )}
        </>
      )}
    </div>
  );
}

const blank = (today: string, siteCode: string): PayerMapSave => ({
  siteCode, payerName: '', payerBizNo: '', submitterName: '', submitterBizNo: '', taxPlace: '', basis: '', effectiveFrom: today, effectiveTo: '',
});
const toSave = (m: PayerMap): PayerMapSave => ({
  siteCode: m.siteCode, payerName: m.payerName, payerBizNo: m.payerBizNo, submitterName: m.submitterName, submitterBizNo: m.submitterBizNo,
  taxPlace: m.taxPlace, basis: m.basis, effectiveFrom: m.effectiveFrom, effectiveTo: m.effectiveTo ?? '',
});

function MapsTab({ api, toast, canWrite, canDelete, today }: {
  api: PayPaymentDataApi; toast: (text: string) => void; canWrite: boolean; canDelete: boolean; today: string;
}) {
  const [maps, setMaps] = useState<PayerMap[] | null>(null);
  const [sites, setSites] = useState<Site[]>([]);
  const [error, setError] = useState<string | null>(null);
  const [reload, setReload] = useState(0);
  const [editing, setEditing] = useState<{ id: number | null; f: PayerMapSave } | null>(null);
  const [formError, setFormError] = useState<string | null>(null);
  const [deleting, setDeleting] = useState<PayerMap | null>(null);
  const [busy, setBusy] = useState(false);
  useEffect(() => {
    let alive = true;
    Promise.all([api.maps(), api.sites()]).then(([m, s]) => { if (alive) { setMaps(m); setSites(s); setError(null); } },
      (e) => { if (alive) setError(errText(e, '지급자 매핑을 불러오지 못했어요')); });
    return () => { alive = false; };
  }, [api, reload]);
  const covered = (code: string) => (maps ?? []).some((m) => m.siteCode === code && m.effectiveFrom <= today && (m.effectiveTo == null || m.effectiveTo >= today));
  const missing = maps ? sites.filter((s) => !covered(s.siteCode)) : [];
  const set = (p: Partial<PayerMapSave>) => setEditing((e) => (e ? { ...e, f: { ...e.f, ...p } } : e));
  const submit = async (ev: FormEvent) => {
    ev.preventDefault();
    if (!editing) return;
    const err = validateMap(editing.f);
    if (err) { setFormError(err); return; }
    setBusy(true);
    try {
      setMaps(editing.id == null ? await api.createMap(editing.f) : await api.updateMap(editing.id, editing.f));
      toast('지급자 매핑을 저장했어요');
      setEditing(null);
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
      setMaps(await api.deleteMap(deleting.mapId));
      toast('지급자 매핑을 삭제했어요');
      setDeleting(null);
    } catch (e) {
      toast(errText(e, '삭제하지 못했어요'));
    } finally {
      setBusy(false);
    }
  };
  return (
    <div className="section-stack">
      <p className="muted sm" role="note">
        사업장마다 원천징수의무자(지급자)·제출자·납세지를 적용 기간과 근거와 함께 넣어요. 같은 사업장에 기간이 겹치는 매핑은 저장할 수 없고,
        지급일에 맞는 매핑이 없거나 둘 이상이면 지급 자료에 오류로 표시돼요. 지난 지급 건은 확정 당시 사업장으로 찾아요.
      </p>
      <Actions primary={canWrite && (
        <button type="button" className="btn btn--primary" disabled={sites.length === 0}
          onClick={() => { setFormError(null); setEditing({ id: null, f: blank(today, missing[0]?.siteCode ?? sites[0]?.siteCode ?? '') }); }}><LuPlus /> 매핑 추가</button>
      )}>
        <button type="button" className="glass pill" onClick={() => setReload((n) => n + 1)} aria-label="새로고침"><LuRefreshCw /></button>
      </Actions>
      {error && <p className="badge badge--red" role="alert">{error}</p>}
      {missing.length > 0 && (
        <ul className="notice-list" aria-label="매핑이 없는 사업장">
          {missing.map((s) => <li key={s.siteCode}><Badge tone="amber">매핑 없음</Badge> {s.siteName} ({s.siteCode}) — 오늘 적용되는 지급자가 없어요</li>)}
        </ul>
      )}
      {maps && (maps.length === 0 ? <p className="muted code-empty">등록된 지급자 매핑이 없어요</p> : (
        <div className="table-wrap">
          <table className="code-table table--cards" aria-label="지급자 매핑 목록">
            <thead><tr><th>사업장</th><th>지급자</th><th>제출자</th><th>납세지</th><th>적용 기간</th><th>근거</th><th /></tr></thead>
            <tbody>
              {maps.map((m) => (
                <tr key={m.mapId}>
                  <td className="table__main">{m.siteName} <span className="muted sm">{m.siteCode}</span></td>
                  <td data-label="지급자">{m.payerName} <span className="muted sm">{m.payerBizNo}</span></td>
                  <td data-label="제출자">{m.submitterName} <span className="muted sm">{m.submitterBizNo}</span></td>
                  <td data-label="납세지">{m.taxPlace}</td>
                  <td data-label="적용 기간">{m.effectiveFrom} ~ {m.effectiveTo ?? ''}</td>
                  <td data-label="근거" className="sm">{m.basis}</td>
                  <td className="btn-row code-table__actions">
                    {canWrite && <button type="button" className="glass pill" disabled={busy}
                      onClick={() => { setFormError(null); setEditing({ id: m.mapId, f: toSave(m) }); }}>수정</button>}
                    {canDelete && <button type="button" className="glass pill" disabled={busy} onClick={() => setDeleting(m)}>삭제</button>}
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      ))}
      <Modal open={editing !== null} onClose={() => setEditing(null)} title={editing?.id == null ? '지급자 매핑 추가' : '지급자 매핑 수정'}>
        {editing && (
          <form className="form" onSubmit={(e) => void submit(e)} noValidate aria-label="지급자 매핑">
            <label className="field"><span className="field__label">사업장</span>
              <select className="input" value={editing.f.siteCode} disabled={editing.id != null} onChange={(e) => set({ siteCode: e.target.value })}>
                {sites.map((s) => <option key={s.siteCode} value={s.siteCode}>{s.siteName} ({s.siteCode})</option>)}
              </select></label>
            <div className="form__row">
              <label className="field"><span className="field__label">지급자(원천징수의무자)</span>
                <input className="input" maxLength={100} value={editing.f.payerName} onChange={(e) => set({ payerName: e.target.value })} /></label>
              <label className="field"><span className="field__label">지급자 사업자등록번호</span>
                <input className="input" inputMode="numeric" maxLength={12} value={editing.f.payerBizNo} onChange={(e) => set({ payerBizNo: e.target.value })} /></label>
            </div>
            <div className="form__row">
              <label className="field"><span className="field__label">제출자</span>
                <input className="input" maxLength={100} value={editing.f.submitterName} onChange={(e) => set({ submitterName: e.target.value })} /></label>
              <label className="field"><span className="field__label">제출자 사업자등록번호</span>
                <input className="input" inputMode="numeric" maxLength={12} value={editing.f.submitterBizNo} onChange={(e) => set({ submitterBizNo: e.target.value })} /></label>
            </div>
            <label className="field"><span className="field__label">납세지</span>
              <input className="input" maxLength={200} value={editing.f.taxPlace} onChange={(e) => set({ taxPlace: e.target.value })} /></label>
            <label className="field"><span className="field__label">근거 (본점 일괄납부 승인·사업자 단위 과세 등)</span>
              <input className="input" maxLength={500} value={editing.f.basis} onChange={(e) => set({ basis: e.target.value })} /></label>
            <div className="form__row">
              <label className="field"><span className="field__label">적용 시작일</span>
                <DateField value={editing.f.effectiveFrom} onChange={(v) => set({ effectiveFrom: v })} required /></label>
              <label className="field"><span className="field__label">적용 종료일 (선택)</span>
                <DateField value={editing.f.effectiveTo} min={editing.f.effectiveFrom || undefined} onChange={(v) => set({ effectiveTo: v })} /></label>
            </div>
            {formError && <p className="badge badge--red" role="alert">{formError}</p>}
            <div className="form__actions">
              <button type="submit" className="btn btn--primary" disabled={busy}>저장</button>
            </div>
          </form>
        )}
      </Modal>
      <Modal open={deleting !== null} onClose={() => setDeleting(null)} title="지급자 매핑 삭제">
        {deleting && (
          <div className="form">
            <p className="sm">{deleting.siteName}의 {deleting.effectiveFrom} ~ {deleting.effectiveTo ?? ''} 지급자 매핑({deleting.payerName})을 삭제할까요?</p>
            <div className="form__actions">
              <button type="button" className="btn btn--primary" disabled={busy} onClick={() => void confirmDelete()}>삭제하기</button>
            </div>
          </div>
        )}
      </Modal>
    </div>
  );
}
