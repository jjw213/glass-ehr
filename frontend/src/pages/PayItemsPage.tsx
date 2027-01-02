import { useEffect, useMemo, useState, type FormEvent } from 'react';
import { LuPlus, LuRefreshCw, LuShieldAlert } from 'react-icons/lu';
import { Actions, Badge, Card, CardHead, DateField, Modal, PageHead, Segmented, Toggle, ToggleLine, cx } from '../components/ui';
import {
  CALC_METHOD_LABEL, KIND_LABEL, PREMIUM_LABEL, TAX_LABEL, limitText, payItemApi, validatePayItem,
  type CalcMethod, type ItemKind, type NontaxKind, type PayItem, type PayItemApi, type PayItemSave, type PremiumKind, type TaxType,
} from '../api/payItems';
import { seoulToday } from '../api/employees';
import { canManagePayrollInputs, canScreen } from '../nav';
import { useData, useStore } from '../state/store';
import { bonusRuleApi, type BonusRuleApi } from '../api/bonusRules';
import { PayItemRuleModal } from './PayItemRuleModal';
import { BonusRuleTab } from './BonusRuleTab';
import { leaveRateApi, type LeaveRateApi } from '../api/leaveRates';
import { LeaveRateTab } from './LeaveRateTab';
import { payJournalApi, type PayJournalApi } from '../api/payJournals';
import { PayJournalRuleTab } from './PayJournalRuleTab';

/**
 * 급여관리 > 급여항목 관리 (#297). 서버 `/api/pay-items` 와 같은 PAYROLL_CLOSE 권한 + 화면 권한(payItems). 서버가 다시 막는다.
 * 지급·공제 항목을 적용 기간별 버전으로 관리한다. 과세 구분 기본값은 과세 — 비과세는 비과세 종류를 골라야 한다.
 */
export function PayItemsPage() {
  const { me } = useData();
  const { toast } = useStore();
  if (!canManagePayrollInputs(me.permissions) || !canScreen(me.screens, 'payItems', 'VIEW')) {
    return (
      <>
        <PageHead title="급여항목 관리" />
        <Card i={1}>
          <CardHead title="급여 담당자만 볼 수 있어요" sub="급여 마감 권한이 있는 계정으로 관리해요" right={<LuShieldAlert className="muted" />} />
        </Card>
      </>
    );
  }
  return <PayItemManager api={payItemApi} bonusApi={bonusRuleApi} leaveRateApi={leaveRateApi} journalApi={payJournalApi} toast={toast}
    canWrite={canScreen(me.screens, 'payItems', 'WRITE')} canDelete={canScreen(me.screens, 'payItems', 'DELETE')} />;
}

const errText = (e: unknown, fallback: string) => (e instanceof Error ? e.message : fallback);
const TABS = ['급여항목', '상여 규칙', '휴직 지급률', '전표 기준', '비과세 종류'] as const;
type Tab = typeof TABS[number];
const KIND_FILTER = ['전체', '지급', '공제'] as const;
type KindFilter = typeof KIND_FILTER[number];

const blank = (): PayItemSave => ({
  itemCode: '', itemName: '', itemKind: 'PAY', taxType: 'TAXABLE', nontaxKind: null, insurance: false, ordinaryWage: false,
  averageWage: false, use: true, effectiveFrom: seoulToday(), effectiveTo: null,
  calcMethod: 'INPUT', formula: null, premiumKind: null, prorate: false, payDuringLeave: false,
});
const METHODS = Object.keys(CALC_METHOD_LABEL) as CalcMethod[];
const PREMIUMS = Object.keys(PREMIUM_LABEL) as PremiumKind[];

/** 편집 창 상태. id 가 null 이면 새로 만든다(newVersion 이면 같은 코드의 새 적용 기간). */
interface Editing { id: number | null; form: PayItemSave; newVersion: boolean }

const flags = (i: PayItem) => [i.insurance && '4대보험', i.ordinaryWage && '통상임금', i.averageWage && '평균임금'].filter(Boolean).join(' · ') || '—';

export function PayItemManager({ api, bonusApi, leaveRateApi: leaveApi, journalApi, toast, canWrite = true, canDelete = true, asOf }: {
  api: PayItemApi; bonusApi?: BonusRuleApi; leaveRateApi?: LeaveRateApi; journalApi?: PayJournalApi; toast: (text: string) => void; canWrite?: boolean; canDelete?: boolean; asOf?: string;
}) {
  const [items, setItems] = useState<PayItem[] | null>(null);
  const [kinds, setKinds] = useState<NontaxKind[]>([]);
  const [loadError, setLoadError] = useState<string | null>(null);
  const [reload, setReload] = useState(0);
  const [tab, setTab] = useState<Tab>('급여항목');
  const [kindFilter, setKindFilter] = useState<KindFilter>('전체');
  const [ruleItem, setRuleItem] = useState<PayItem | null>(null);
  const [editing, setEditing] = useState<Editing | null>(null);
  const [formError, setFormError] = useState<string | null>(null);
  const [deleting, setDeleting] = useState<PayItem | null>(null);
  const [busy, setBusy] = useState(false);
  const day = asOf ?? seoulToday();

  useEffect(() => {
    let alive = true;
    setLoadError(null);
    api.list().then((r) => { if (alive) setItems(r); }, (e) => { if (alive) { setItems([]); setLoadError(errText(e, '급여항목을 불러오지 못했어요')); } });
    api.nontaxKinds(day).then((k) => { if (alive) setKinds(k); }, () => { if (alive) setKinds([]); });
    return () => { alive = false; };
  }, [api, reload, day]);

  const shown = useMemo(() => (items ?? []).filter((i) =>
    kindFilter === '전체' || KIND_LABEL[i.itemKind] === kindFilter), [items, kindFilter]);
  const kindName = (code: string | null) => kinds.find((k) => k.kindCode === code)?.kindName ?? code ?? '';

  const openNew = () => { setEditing({ id: null, form: blank(), newVersion: false }); setFormError(null); };
  const openEdit = (i: PayItem) => { const { payItemId, ...form } = i; setEditing({ id: payItemId, form, newVersion: false }); setFormError(null); };
  const openVersion = (i: PayItem) => {
    const { payItemId, ...form } = i;
    void payItemId;
    setEditing({ id: null, form: { ...form, effectiveFrom: '', effectiveTo: null }, newVersion: true });
    setFormError(null);
  };

  const set = (patch: Partial<PayItemSave>) => setEditing((e) => (e ? { ...e, form: { ...e.form, ...patch } } : e));
  const setKind = (k: ItemKind) => set(k === 'DEDUCT'
    ? { itemKind: k, carryPriority: 1, carryCount: 1, taxType: 'TAXABLE', nontaxKind: null, insurance: false, ordinaryWage: false, averageWage: false,
      calcMethod: 'INPUT', formula: null, premiumKind: null, prorate: false, payDuringLeave: false }
    : { itemKind: k });
  // 계산 방식을 바꾸면 그 방식에 맞지 않는 칸을 비운다(서버 PayItemService 검사와 같은 기준).
  const setMethod = (m: CalcMethod) => set({
    calcMethod: m, formula: m === 'FORMULA' ? editing?.form.formula ?? '' : null,
    premiumKind: m === 'PREMIUM' ? editing?.form.premiumKind ?? null : null,
    payDuringLeave: m === 'INPUT' || m === 'PREMIUM' ? false : editing?.form.payDuringLeave ?? false,
    prorate: m === 'INPUT' || m === 'PREMIUM' ? false : editing?.form.prorate ?? false,
    ...(m === 'PREMIUM' ? { ordinaryWage: false } : {}),
  });
  const setTax = (t: TaxType) => set({ taxType: t, nontaxKind: t === 'NONTAX' ? editing?.form.nontaxKind ?? null : null });

  const submit = async (e: FormEvent) => {
    e.preventDefault();
    if (!editing) return;
    const isNew = editing.id === null;
    const f = { ...editing.form, itemCode: editing.form.itemCode.trim(), itemName: editing.form.itemName.trim(), effectiveTo: editing.form.effectiveTo || null,
      formula: editing.form.formula?.trim() || null };
    const err = validatePayItem(f, isNew && !editing.newVersion);
    if (err) { setFormError(err); return; }
    setBusy(true);
    try {
      if (editing.id === null) await api.create(f); else await api.update(editing.id, f);
      setEditing(null);
      toast('저장했어요');
      setReload((n) => n + 1);
    } catch (ex) {
      setFormError(errText(ex, '저장하지 못했어요'));
    } finally { setBusy(false); }
  };

  const confirmDelete = async () => {
    if (!deleting) return;
    setBusy(true);
    try {
      await api.remove(deleting.payItemId);
      toast('삭제했어요');
    } catch (ex) {
      toast(errText(ex, '삭제하지 못했어요'));
    } finally {
      setDeleting(null);
      setBusy(false);
      setReload((n) => n + 1);
    }
  };

  const f = editing?.form;
  const deduct = f?.itemKind === 'DEDUCT';

  return (
    <>
      <PageHead title="급여항목 관리" sub="지급·공제 항목과 과세 구분·4대보험·통상임금·평균임금 포함 여부를 적용 기간별로 관리해요" />
      <Card i={1}>
        <CardHead
          title={<Segmented small options={TABS.filter((t) => (t !== '상여 규칙' || bonusApi) && (t !== '휴직 지급률' || leaveApi) && (t !== '전표 기준' || journalApi))} value={tab} onChange={setTab} label="급여항목 탭" />}
          right={
            <Actions primary={canWrite && tab === '급여항목' && <button type="button" className="btn btn--primary" disabled={busy} onClick={openNew}><LuPlus /> 신규 등록</button>}>
              <button type="button" className="glass pill" onClick={() => setReload((n) => n + 1)} aria-label="새로고침"><LuRefreshCw /></button>
            </Actions>
          }
        />
        {loadError && <p className="badge badge--red" role="alert">{loadError}</p>}
        {tab === '급여항목' ? (
          <div className="section-stack">
            <div className="toolbar btn-row" role="group" aria-label="필터">
              <Segmented small options={KIND_FILTER} value={kindFilter} onChange={setKindFilter} label="지급·공제" />
            </div>
            {shown.length === 0 ? <p className="muted code-empty">{items ? '등록된 급여항목이 없어요' : '불러오는 중이에요…'}</p> : (
              <div className="table-wrap">
                <table className="code-table table--cards" aria-label="급여항목 목록">
                  <thead><tr><th>코드·이름</th><th>구분</th><th>계산</th><th>과세</th><th>포함</th><th>적용 기간</th><th>사용</th><th /></tr></thead>
                  <tbody>
                    {shown.map((i) => (
                      <tr key={i.payItemId} className={cx(!i.use && 'off')}>
                        <td className="table__main">{i.itemName} <span className="muted sm">{i.itemCode}</span></td>
                        <td data-label="구분">{KIND_LABEL[i.itemKind]}</td>
                        <td data-label="계산">
                          {CALC_METHOD_LABEL[i.calcMethod]}
                          {i.premiumKind && <span className="muted sm"> {PREMIUM_LABEL[i.premiumKind]}</span>}
                          {i.itemKind === 'DEDUCT' && <span className="muted sm"> · {i.carryPriority === 0 ? '이월 불가' : `공제 ${i.carryPriority ?? 1}순위 · ${i.carryCount ?? 1}회 회수`}</span>}
                          {i.payDuringLeave && <span className="muted sm"> · 휴직 중 지급</span>}
                          {i.prorate && <span className="muted sm"> · 일할</span>}
                        </td>
                        <td data-label="과세">
                          {i.itemKind === 'DEDUCT' ? '—' : i.taxType === 'NONTAX'
                            ? <><Badge tone="blue">비과세</Badge> <span className="sm">{kindName(i.nontaxKind)}</span></>
                            : TAX_LABEL[i.taxType]}
                        </td>
                        <td data-label="포함">{flags(i)}</td>
                        <td data-label="적용 기간">{i.effectiveFrom} ~ {i.effectiveTo ?? ''}</td>
                        <td data-label="사용">{i.use ? <Badge tone="green">사용</Badge> : <Badge>사용 안 함</Badge>}</td>
                        <td className="btn-row code-table__actions">
                          <button type="button" className="glass pill" disabled={busy} onClick={() => setRuleItem(i)}>조건·예외</button>
                          {canWrite && <button type="button" className="glass pill" disabled={busy} onClick={() => openEdit(i)}>수정</button>}
                          {canWrite && <button type="button" className="glass pill" disabled={busy} onClick={() => openVersion(i)}>새 기간</button>}
                          {canDelete && <button type="button" className="glass pill" disabled={busy} onClick={() => setDeleting(i)}>삭제</button>}
                        </td>
                      </tr>
                    ))}
                  </tbody>
                </table>
              </div>
            )}
          </div>
        ) : tab === '상여 규칙' && bonusApi ? (
          <BonusRuleTab api={bonusApi} items={items ?? []} toast={toast} canWrite={canWrite} canDelete={canDelete} reload={reload} />
        ) : tab === '휴직 지급률' && leaveApi ? (
          <LeaveRateTab api={leaveApi} items={items ?? []} toast={toast} canWrite={canWrite} canDelete={canDelete} reload={reload} />
        ) : tab === '전표 기준' && journalApi ? (
          <PayJournalRuleTab api={journalApi} toast={toast} canWrite={canWrite} canDelete={canDelete} reload={reload} />
        ) : (
          <div className="section-stack">
            <p className="muted sm" role="note">비과세 종류와 한도는 법령 기준값(기준일 {day})에서 읽어요. 급여항목은 이 중 하나를 명시적으로 고른 경우만 비과세예요.</p>
            {kinds.length === 0 ? <p className="muted code-empty">등록된 비과세 종류가 없어요(법령 데이터 등록 전)</p> : (
              <div className="table-wrap">
                <table className="code-table table--cards" aria-label="비과세 종류">
                  <thead><tr><th>종류</th><th>한도</th><th>근거</th></tr></thead>
                  <tbody>
                    {kinds.map((k) => (
                      <tr key={k.kindCode}>
                        <td className="table__main">{k.kindName} <span className="muted sm">{k.kindCode}</span></td>
                        <td data-label="한도">{k.limitMissing ? <Badge tone="amber">{limitText(k)}</Badge> : limitText(k)}</td>
                        <td data-label="근거">{k.legalBasis}</td>
                      </tr>
                    ))}
                  </tbody>
                </table>
              </div>
            )}
          </div>
        )}
      </Card>

      {ruleItem && <PayItemRuleModal item={ruleItem} api={api} canWrite={canWrite} canDelete={canDelete} close={() => setRuleItem(null)} />}
      <Modal open={editing !== null} onClose={() => setEditing(null)} title={editing?.id != null ? '급여항목 수정' : editing?.newVersion ? '새 적용 기간' : '급여항목 등록'}>
        {editing && f && (
          <form className="form form--grid" onSubmit={(e) => void submit(e)} noValidate aria-label="급여항목 저장">
            <label className="field">
              <span className="field__label">항목 코드</span>
              <input className="input" value={f.itemCode} disabled={editing.id !== null || editing.newVersion} placeholder="예: MEAL_PAY"
                onChange={(e) => set({ itemCode: e.target.value.toUpperCase() })} />
            </label>
            <label className="field">
              <span className="field__label">항목 이름</span>
              <input className="input" maxLength={100} value={f.itemName} onChange={(e) => set({ itemName: e.target.value })} />
            </label>
            <label className="field">
              <span className="field__label">지급/공제</span>
              <select className="input" value={f.itemKind} disabled={editing.newVersion} onChange={(e) => setKind(e.target.value as ItemKind)}>
                <option value="PAY">지급</option><option value="DEDUCT">공제</option>
              </select>
            </label>
            {!deduct && (
              <>
                <label className="field">
                  <span className="field__label">과세 구분</span>
                  <select className="input" value={f.taxType} onChange={(e) => setTax(e.target.value as TaxType)}>
                    <option value="TAXABLE">과세</option><option value="NONTAX">비과세</option><option value="REDUCED">감면</option>
                  </select>
                </label>
                {f.taxType === 'NONTAX' && (
                  <label className="field">
                    <span className="field__label">비과세 종류</span>
                    <select className="input" value={f.nontaxKind ?? ''} onChange={(e) => set({ nontaxKind: e.target.value || null })}>
                      <option value="">종류 고르기</option>
                      {kinds.map((k) => <option key={k.kindCode} value={k.kindCode}>{k.kindName} ({limitText(k)})</option>)}
                    </select>
                  </label>
                )}
                <p className="muted sm">기본은 과세예요. 요건을 갖춘 경우만 비과세 종류를 골라 주세요(예: 같은 학자금도 본인·자녀에 따라 다를 수 있어요).</p>
                <div className="check-row" role="group" aria-label="산정 포함">
                  <label className="check"><input type="checkbox" checked={f.insurance} onChange={(e) => set({ insurance: e.target.checked })} /> 4대보험 산정 포함</label>
                  <label className="check"><input type="checkbox" checked={f.ordinaryWage} disabled={f.calcMethod === 'PREMIUM'} onChange={(e) => set({ ordinaryWage: e.target.checked })} /> 통상임금 포함</label>
                  <label className="check"><input type="checkbox" checked={f.averageWage} onChange={(e) => set({ averageWage: e.target.checked })} /> 평균임금 포함</label>
                </div>
                <label className="field">
                  <span className="field__label">계산 방식</span>
                  <select className="input" value={f.calcMethod} onChange={(e) => setMethod(e.target.value as CalcMethod)}>
                    {METHODS.map((m) => <option key={m} value={m}>{CALC_METHOD_LABEL[m]}</option>)}
                  </select>
                </label>
                {f.calcMethod === 'FORMULA' && (
                  <label className="field">
                    <span className="field__label">계산식</span>
                    <textarea className="input" maxLength={1000} value={f.formula ?? ''}
                      onChange={(e) => set({ formula: e.target.value })} />
                  </label>
                )}
                {f.calcMethod === 'PREMIUM' && (
                  <label className="field">
                    <span className="field__label">원장 분 항목</span>
                    <select className="input" value={f.premiumKind ?? ''} onChange={(e) => set({ premiumKind: (e.target.value || null) as PremiumKind | null })}>
                      <option value="">항목 고르기</option>
                      {PREMIUMS.map((p) => <option key={p} value={p}>{PREMIUM_LABEL[p]}</option>)}
                    </select>
                  </label>
                )}
                {f.calcMethod !== 'INPUT' && f.calcMethod !== 'PREMIUM' && (
                  <>
                    <ToggleLine checked={f.prorate} onChange={(v) => set({ prorate: v })} label="중도 입·퇴사 일할" />
                    <ToggleLine checked={f.payDuringLeave} onChange={(v) => set({ payDuringLeave: v })} label="휴직 중 지급" />
                    <p className="muted sm">휴직 중 지급을 끄면 무급 휴직 일수만큼 월 지급액을 줄여요.</p>
                  </>
                )}
                <p className="muted sm">가산수당은 원장의 분 × 통상시급 × 법정 가산율로 계산해요. 원장 금액·가산수당은 그 달 원장에 입력이 없으면 0으로 보고 계산 결과의 확인 사항에 남겨요. 원장 금액 항목은 상여 규칙 탭에서 지급월·지급률을 정할 수 있어요.</p>
              </>
            )}
            {deduct && (
              <>
                <ToggleLine label="부족액 이월 허용" checked={f.carryPriority !== 0}
                  onChange={v => set({ carryPriority: v ? 1 : 0 })} />
                {f.carryPriority !== 0 && <>
                  <p className="muted sm">세금·보험료를 먼저 공제해요. 일반 공제는 순위 숫자가 작을수록 먼저 공제하고, 같으면 항목 코드순이에요.</p>
                  <label className="field">공제 순위<input type="number" className="input" min={1} max={99999}
                    value={f.carryPriority ?? 1} onChange={e => set({ carryPriority: Math.max(1, Number(e.target.value)) })} /></label>
                  <label className="field">회수 횟수 (1회는 일시 회수)<input type="number" className="input" min={1} max={99999}
                    value={f.carryCount ?? 1} onChange={e => set({ carryCount: Math.max(1, Number(e.target.value)) })} /></label>
                </>}
                <label className="field">
                  <span className="field__label">계산 방식</span>
                  <select className="input" value={f.calcMethod} onChange={(e) => setMethod(e.target.value as CalcMethod)} aria-label="공제 계산 방식">
                    <option value="INPUT">원장 금액(입력·고정 공제)</option>
                    <option value="FORMULA">계산식(비율 공제 등)</option>
                  </select>
                </label>
                {f.calcMethod === 'FORMULA' && (
                  <label className="field">
                    <span className="field__label">계산식</span>
                    <textarea className="input" maxLength={1000} value={f.formula ?? ''} placeholder="floor(ITEM_BASE_PAY * 0.01, 0)"
                      onChange={(e) => set({ formula: e.target.value })} />
                  </label>
                )}
                <p className="muted sm">원장 금액은 그 달 급여 입력 금액과 사원 급여 정보의 고정 공제를 더해요. 계산식은 지급 항목 금액(ITEM_코드)과
                  그 달 입력 값(INPUT_코드)을 읽어요 — 예: 기본급의 1%는 floor(ITEM_BASE_PAY * 0.01, 0)(원 미만 버림).</p>
              </>
            )}
            <label className="field">
              <span className="field__label">적용 시작일</span>
              <DateField value={f.effectiveFrom} onChange={(v) => set({ effectiveFrom: v })} required />
            </label>
            <label className="field">
              <span className="field__label">적용 종료일</span>
              <DateField value={f.effectiveTo ?? ''} min={f.effectiveFrom || undefined} onChange={(v) => set({ effectiveTo: v || null })} />
            </label>
            <div className="field">
              <span className="field__label">사용 여부</span>
              <Toggle checked={f.use} onChange={(v) => set({ use: v })} label="사용 여부" />
            </div>
            {formError && <p className="badge badge--red" role="alert">{formError}</p>}
            <div className="form__actions">
              <button type="button" className="btn btn--ghost" onClick={() => setEditing(null)}>닫기</button>
              <button type="submit" className="btn btn--primary" disabled={busy}>저장</button>
            </div>
          </form>
        )}
      </Modal>

      <Modal open={deleting !== null} onClose={() => setDeleting(null)} title="급여항목 삭제">
        {deleting && (
          <div className="form">
            <p className="sm">{deleting.itemName}({deleting.effectiveFrom} ~ {deleting.effectiveTo ?? ''}) 버전을 삭제할까요? 급여 입력 원장이 쓰는 달이 빠지면 삭제할 수 없어요 — 그때는 사용 안 함으로 바꿔 주세요.</p>
            <div className="form__actions">
              <button type="button" className="btn btn--ghost" onClick={() => setDeleting(null)}>닫기</button>
              <button type="button" className="btn btn--primary" disabled={busy} onClick={() => void confirmDelete()}>삭제하기</button>
            </div>
          </div>
        )}
      </Modal>
    </>
  );
}
