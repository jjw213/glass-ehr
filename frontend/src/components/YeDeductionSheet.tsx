import { useEffect, useState, type FormEvent } from 'react';
import { LuDownload, LuPlus, LuRefreshCw, LuUpload } from 'react-icons/lu';
import { Actions, Badge, DateField, Modal, MoneyInput, Segmented, won } from './ui';
import { saveFile } from '../api/employeeImport';
import {
  CATEGORY_LABEL, KIND_LABEL, RELATION_LABEL,
  type Category, type Deduction, type DeductionSave, type Dependent, type DependentSave, type Hist, type Relation,
  type Sheet, type YeDeductionApi,
} from '../api/yeDeductions';

/**
 * 연말정산 공제 자료·증빙 입력(#564, 설계 3장). 직원 본인 화면과 관리자 대리 등록이 같이 쓴다.
 * 인적공제·항목별 탭에서 수기 입력하고 증빙을 연결한다. 같은 증빙·중복 후보·부양가족 중복·기준판 한도 초과는 서버가 경고로 돌려준다.
 * 공제액·세액 계산은 하지 않는다(계산 이슈).
 */
const CATS = Object.keys(CATEGORY_LABEL) as Category[];
const TABS = ['인적공제', ...CATS.map((c) => CATEGORY_LABEL[c]), '증빙', '수정 이력'] as const;
type Tab = string;
const errText = (e: unknown, fallback: string) => (e instanceof Error ? e.message : fallback);
const ENTITY_LABEL: Record<string, string> = { DEPENDENT: '부양가족', DEDUCTION: '공제 자료', EVIDENCE: '증빙' };
const ACTION_LABEL: Record<string, string> = { CREATE: '등록', UPDATE: '수정', DELETE: '삭제', DISTINCT: '별개 거래 확인', IMPORT: '일괄 등록' };

export function YeDeductionSheet({ api, toast, canWrite = true, canDelete = true, self }: {
  api: YeDeductionApi; toast: (t: string) => void; canWrite?: boolean; canDelete?: boolean; self: boolean;
}) {
  const [sheet, setSheet] = useState<Sheet | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [tab, setTab] = useState<Tab>('인적공제');
  const [reload, setReload] = useState(0);
  const [hist, setHist] = useState<Hist[] | null>(null);
  const [editDep, setEditDep] = useState<Dependent | 'new' | null>(null);
  const [editDed, setEditDed] = useState<Deduction | 'new' | null>(null);
  const [addingEv, setAddingEv] = useState(false);
  useEffect(() => {
    let alive = true;
    setError(null);
    api.sheet().then((s) => { if (alive) setSheet(s); }, (e) => { if (alive) setError(errText(e, '공제 자료를 불러오지 못했어요')); });
    return () => { alive = false; };
  }, [api, reload]);
  useEffect(() => {
    if (tab !== '수정 이력') return;
    let alive = true;
    api.history().then((h) => { if (alive) setHist(h); }, (e) => { if (alive) setError(errText(e, '수정 이력을 불러오지 못했어요')); });
    return () => { alive = false; };
  }, [api, tab, reload]);
  const done = () => setReload((n) => n + 1);
  const run = async (f: () => Promise<unknown>, ok: string, fail: string) => {
    try { await f(); toast(ok); done(); } catch (e) { toast(errText(e, fail)); }
  };

  if (error && !sheet) return <p className="badge badge--red" role="alert">{error}</p>;
  if (!sheet) return <p className="muted">불러오는 중…</p>;
  const write = sheet.editable && canWrite;
  const del = sheet.editable && canDelete;
  const cat = CATS.find((c) => CATEGORY_LABEL[c] === tab);
  const depName = (id: number | null) => (id == null ? '본인' : sheet.dependents.find((d) => d.depId === id)?.name ?? '대상자');
  const evName = (id: number | null) => (id == null ? '' : sheet.evidences.find((v) => v.evidenceId === id)?.issuerName ?? '');
  const warnOf = (type: string, id: number) => sheet.warnings.filter((w) => w.refType === type && w.refId === id);
  const distinct = (d: Deduction) => {
    const reason = window.prompt('별개 거래인 사유를 적어 주세요');
    if (!reason) return;
    void run(() => api.distinct(d.dedId, reason), '별개 거래로 확인했어요', '확인하지 못했어요');
  };

  return (
    <div className="section-stack">
      <p className="muted sm" role="note">
        {sheet.year}년 귀속 · {sheet.empName} <span className="muted">{sheet.empNo}</span> ·{' '}
        {sheet.editable ? '작성할 수 있어요' : self ? '제출·마감된 정산이라 고칠 수 없어요. 고칠 게 있으면 담당자에게 반려를 요청해 주세요' : '담당자 마감 이후라 고칠 수 없어요'}
      </p>
      {sheet.warnings.length > 0 && (
        <ul className="notice-list" aria-label="점검 결과">
          {sheet.warnings.map((w, i) => (
            <li key={`${w.code}-${w.refId ?? i}-${i}`}><Badge tone={w.level === 'ERROR' ? 'red' : 'amber'}>{w.level === 'ERROR' ? '고쳐 주세요' : '확인'}</Badge> {w.message}</li>
          ))}
        </ul>
      )}
      <Segmented<Tab> small scroll options={TABS} value={tab} onChange={setTab} label="공제 자료 탭" />
      {error && <p className="badge badge--red" role="alert">{error}</p>}

      {tab === '인적공제' && (
        <>
          <Actions primary={write && <button type="button" className="btn btn--primary" onClick={() => setEditDep('new')}><LuPlus /> 부양가족 추가</button>}>
            <button type="button" className="glass pill" onClick={done} aria-label="새로고침"><LuRefreshCw /></button>
          </Actions>
          {sheet.dependents.length === 0 ? <p className="muted code-empty">등록한 부양가족이 없어요. 본인 기본공제는 따로 등록하지 않아요</p> : (
            <div className="table-wrap">
              <table className="code-table table--cards" aria-label="부양가족">
                <thead><tr><th>이름</th><th>관계</th><th>생년월일</th><th>공제 구분</th><th /></tr></thead>
                <tbody>
                  {sheet.dependents.map((d) => (
                    <tr key={d.depId}>
                      <td className="table__main">{d.name}{warnOf('DEPENDENT', d.depId).length > 0 && <> <Badge tone="amber">중복 확인</Badge></>}</td>
                      <td data-label="관계">{RELATION_LABEL[d.relation] ?? d.relation}</td>
                      <td data-label="생년월일" className="nowrap">{d.birthDate}</td>
                      <td data-label="공제 구분">{[d.basic && '기본', d.disabled && '장애인', d.woman && '부녀자', d.singleParent && '한부모'].filter(Boolean).join(' · ') || '-'}</td>
                      <td>
                        {write && <button type="button" className="glass pill sm" onClick={() => setEditDep(d)}>수정</button>}
                        {del && <button type="button" className="glass pill sm" onClick={() => {
                          if (window.confirm(`${d.name}을(를) 지울까요?`)) void run(() => api.deleteDependent(d.depId), '지웠어요', '지우지 못했어요');
                        }}>삭제</button>}
                      </td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
          )}
        </>
      )}

      {cat && (() => {
        const rows = sheet.deductions.filter((d) => d.category === cat);
        return (
          <>
            {cat === 'DONATION' && <p className="muted sm">이전 연도 기부금을 이월하려면 기부 연도를 고르고 그 해 안의 날짜로 적어 주세요.</p>}
            <Actions primary={write && <button type="button" className="btn btn--primary" onClick={() => setEditDed('new')}><LuPlus /> {CATEGORY_LABEL[cat]} 추가</button>}>
              <button type="button" className="glass pill" onClick={done} aria-label="새로고침"><LuRefreshCw /></button>
            </Actions>
            {rows.length === 0 ? <p className="muted code-empty">등록한 {CATEGORY_LABEL[cat]} 자료가 없어요</p> : (
              <div className="table-wrap">
                <table className="code-table table--cards" aria-label={`${CATEGORY_LABEL[cat]} 자료`}>
                  <thead><tr><th>지급처</th><th>세부 구분</th><th>대상자</th><th>기간</th><th>금액</th><th>증빙</th><th /></tr></thead>
                  <tbody>
                    {rows.map((d) => {
                      const dup = warnOf('DEDUCTION', d.dedId).some((w) => w.code === 'DUPLICATE_CANDIDATE');
                      return (
                        <tr key={d.dedId}>
                          <td className="table__main">{d.payeeName}{d.inputSource === 'IMPORT' && <span className="muted sm"> 일괄</span>}
                            {dup && <> <Badge tone="red">중복 후보</Badge></>}{d.distinctReason && <> <Badge tone="blue">별개 거래</Badge></>}</td>
                          <td data-label="세부 구분">{KIND_LABEL[cat][d.itemKind] ?? d.itemKind}{d.donationYear != null && d.donationYear !== sheet.year ? ` · ${d.donationYear}년 이월` : ''}</td>
                          <td data-label="대상자">{depName(d.depId)}</td>
                          <td data-label="기간" className="nowrap">{d.paidFrom} ~ {d.paidTo}</td>
                          <td data-label="금액" className="num">{won(d.amount)}</td>
                          <td data-label="증빙">{evName(d.evidenceId) || <span className="muted">없음</span>}</td>
                          <td>
                            {write && dup && <button type="button" className="glass pill sm" onClick={() => distinct(d)}>별개 거래</button>}
                            {write && <button type="button" className="glass pill sm" onClick={() => setEditDed(d)}>수정</button>}
                            {del && <button type="button" className="glass pill sm" onClick={() => {
                              if (window.confirm(`${d.payeeName} 자료를 지울까요?`)) void run(() => api.deleteDeduction(d.dedId), '지웠어요', '지우지 못했어요');
                            }}>삭제</button>}
                          </td>
                        </tr>
                      );
                    })}
                  </tbody>
                </table>
              </div>
            )}
          </>
        );
      })()}

      {tab === '증빙' && (
        <>
          <p className="muted sm">PDF·PNG·JPG 파일(10MB 이하)을 올리고 공제 자료에 연결해요. 같은 파일이나 같은 발급처·문서번호는 한 번만 올릴 수 있고, 연결한 금액 합계는 증빙 금액을 넘을 수 없어요.</p>
          <Actions primary={write && <button type="button" className="btn btn--primary" onClick={() => setAddingEv(true)}><LuUpload /> 증빙 올리기</button>} />
          {sheet.evidences.length === 0 ? <p className="muted code-empty">올린 증빙이 없어요</p> : (
            <div className="table-wrap">
              <table className="code-table table--cards" aria-label="증빙">
                <thead><tr><th>발급처</th><th>문서번호</th><th>증빙 금액</th><th>연결 금액</th><th>파일</th><th /></tr></thead>
                <tbody>
                  {sheet.evidences.map((v) => (
                    <tr key={v.evidenceId}>
                      <td className="table__main">{v.issuerName}{warnOf('EVIDENCE', v.evidenceId).length > 0 && <> <Badge tone="amber">중복 확인</Badge></>}</td>
                      <td data-label="문서번호">{v.docNo ?? '-'}</td>
                      <td data-label="증빙 금액" className="num">{won(v.totalAmount)}</td>
                      <td data-label="연결 금액" className="num">{won(v.allocated)}</td>
                      <td data-label="파일"><button type="button" className="glass pill sm" onClick={() => {
                        api.evidenceFile(v.evidenceId).then(saveFile, (e: unknown) => toast(errText(e, '내려받지 못했어요')));
                      }}><LuDownload /> {v.fileName}</button></td>
                      <td>{del && v.allocated === 0 && <button type="button" className="glass pill sm" onClick={() => {
                        if (window.confirm(`${v.issuerName} 증빙을 지울까요?`)) void run(() => api.deleteEvidence(v.evidenceId), '지웠어요', '지우지 못했어요');
                      }}>삭제</button>}</td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
          )}
        </>
      )}

      {tab === '수정 이력' && (!hist ? <p className="muted">불러오는 중…</p> : hist.length === 0 ? <p className="muted code-empty">수정 이력이 없어요</p> : (
        <div className="table-wrap">
          <table className="code-table table--cards" aria-label="수정 이력">
            <thead><tr><th>시각</th><th>대상</th><th>작업</th><th>작업자</th><th>사유</th></tr></thead>
            <tbody>
              {hist.map((h) => (
                <tr key={h.histId}>
                  <td className="table__main nowrap">{h.actedAt.replace('T', ' ').slice(0, 16)}</td>
                  <td data-label="대상">{ENTITY_LABEL[h.entity] ?? h.entity}</td>
                  <td data-label="작업">{ACTION_LABEL[h.action] ?? h.action}</td>
                  <td data-label="작업자">{h.actedBy}</td>
                  <td data-label="사유">{h.reason ?? '-'}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      ))}

      <Modal open={editDep != null} onClose={() => setEditDep(null)} title={editDep === 'new' ? '부양가족 추가' : '부양가족 수정'}>
        {editDep != null && <DependentForm year={sheet.year} initial={editDep === 'new' ? null : editDep} onSubmit={async (d) => {
          try {
            if (editDep === 'new') await api.addDependent(d); else await api.updateDependent(editDep.depId, d);
            toast('저장했어요'); setEditDep(null); done();
          } catch (e) { toast(errText(e, '저장하지 못했어요')); }
        }} />}
      </Modal>
      <Modal open={editDed != null} onClose={() => setEditDed(null)} title={cat ? `${CATEGORY_LABEL[cat]} ${editDed === 'new' ? '추가' : '수정'}` : '공제 자료'}>
        {editDed != null && cat && <DeductionForm sheet={sheet} category={cat} initial={editDed === 'new' ? null : editDed} onSubmit={async (d) => {
          try {
            if (editDed === 'new') await api.addDeduction(d); else await api.updateDeduction(editDed.dedId, d);
            toast('저장했어요'); setEditDed(null); done();
          } catch (e) { toast(errText(e, '저장하지 못했어요')); }
        }} />}
      </Modal>
      <Modal open={addingEv} onClose={() => setAddingEv(false)} title="증빙 올리기">
        {addingEv && <EvidenceForm onSubmit={async (file, issuerName, docNo, totalAmount) => {
          try { await api.addEvidence({ file, issuerName, docNo, totalAmount }); toast('증빙을 올렸어요'); setAddingEv(false); done(); }
          catch (e) { toast(errText(e, '올리지 못했어요')); }
        }} />}
      </Modal>
    </div>
  );
}

function DependentForm({ year, initial, onSubmit }: { year: number; initial: Dependent | null; onSubmit: (d: DependentSave) => Promise<void> }) {
  const [f, setF] = useState<DependentSave>(initial
    ? { relation: initial.relation, name: initial.name, birthDate: initial.birthDate, basic: initial.basic, disabled: initial.disabled, woman: initial.woman, singleParent: initial.singleParent }
    : { relation: 'LINEAL_DESC', name: '', birthDate: '', basic: true, disabled: false, woman: false, singleParent: false });
  const [busy, setBusy] = useState(false);
  const submit = async (e: FormEvent) => { e.preventDefault(); setBusy(true); try { await onSubmit(f); } finally { setBusy(false); } };
  const check = (k: 'basic' | 'disabled' | 'woman' | 'singleParent', label: string) => (
    <label className="check"><input type="checkbox" checked={f[k]} onChange={(e) => setF({ ...f, [k]: e.target.checked })} /> {label}</label>
  );
  return (
    <form className="section-stack" onSubmit={submit}>
      <div className="form__row">
        <label className="field"><span className="field__label">관계</span>
          <select className="input" value={f.relation} onChange={(e) => setF({ ...f, relation: e.target.value as Relation })} aria-label="관계">
            {(Object.keys(RELATION_LABEL) as Relation[]).map((r) => <option key={r} value={r}>{RELATION_LABEL[r]}</option>)}
          </select></label>
        <label className="field"><span className="field__label">이름</span>
          <input className="input" value={f.name} maxLength={50} onChange={(e) => setF({ ...f, name: e.target.value })} aria-label="이름" required /></label>
        <label className="field"><span className="field__label">생년월일</span>
          <DateField value={f.birthDate} max={`${year}-12-31`} onChange={(v) => setF({ ...f, birthDate: v || '' })} aria-label="생년월일" /></label>
      </div>
      <div className="form__row">
        {check('basic', '기본공제')}{check('disabled', '장애인')}{check('woman', '부녀자')}{check('singleParent', '한부모')}
      </div>
      <p className="muted sm">공제 요건(나이·소득)은 정산 계산 때 기준판으로 확인해요. 다른 직원과 같은 가족을 기본공제로 올리면 경고가 떠요.</p>
      <Actions primary={<button type="submit" className="btn btn--primary" disabled={busy || !f.name.trim() || !f.birthDate}>저장</button>} />
    </form>
  );
}

function DeductionForm({ sheet, category, initial, onSubmit }: {
  sheet: Sheet; category: Category; initial: Deduction | null; onSubmit: (d: DeductionSave) => Promise<void>;
}) {
  const kinds = Object.keys(KIND_LABEL[category]);
  const y = sheet.year;
  const [f, setF] = useState({
    itemKind: initial?.itemKind ?? kinds[0], depId: initial?.depId ?? null as number | null, payeeName: initial?.payeeName ?? '',
    payeeBizNo: initial?.payeeBizNo ?? '', paidFrom: initial?.paidFrom ?? `${y}-01-01`, paidTo: initial?.paidTo ?? `${y}-12-31`,
    amount: initial ? String(initial.amount) : '', donationYear: initial?.donationYear ?? null as number | null,
    evidenceId: initial?.evidenceId ?? null as number | null, memo: initial?.memo ?? '',
  });
  const [busy, setBusy] = useState(false);
  const dy = f.donationYear ?? y;
  const submit = async (e: FormEvent) => {
    e.preventDefault();
    setBusy(true);
    try {
      await onSubmit({
        category, itemKind: f.itemKind, depId: f.depId, payeeName: f.payeeName, payeeBizNo: f.payeeBizNo.trim() || null,
        paidFrom: f.paidFrom, paidTo: f.paidTo, amount: Number(f.amount), donationYear: category === 'DONATION' ? f.donationYear : null,
        evidenceId: f.evidenceId, memo: f.memo.trim() || null,
      });
    } finally { setBusy(false); }
  };
  const years = Array.from({ length: 11 }, (_, i) => y - i);
  return (
    <form className="section-stack" onSubmit={submit}>
      <div className="form__row">
        <label className="field"><span className="field__label">세부 구분</span>
          <select className="input" value={f.itemKind} onChange={(e) => setF({ ...f, itemKind: e.target.value })} aria-label="세부 구분">
            {kinds.map((k) => <option key={k} value={k}>{KIND_LABEL[category][k]}</option>)}
          </select></label>
        <label className="field"><span className="field__label">대상자</span>
          <select className="input" value={f.depId ?? ''} onChange={(e) => setF({ ...f, depId: e.target.value ? Number(e.target.value) : null })} aria-label="대상자">
            <option value="">본인</option>
            {sheet.dependents.map((d) => <option key={d.depId} value={d.depId}>{d.name}({RELATION_LABEL[d.relation]})</option>)}
          </select></label>
        {category === 'DONATION' && (
          <label className="field"><span className="field__label">기부 연도</span>
            <select className="input" value={dy} aria-label="기부 연도" onChange={(e) => {
              const v = Number(e.target.value);
              setF({ ...f, donationYear: v === y ? null : v, paidFrom: `${v}-01-01`, paidTo: `${v}-12-31` });
            }}>
              {years.map((v) => <option key={v} value={v}>{v === y ? `${v}년(올해)` : `${v}년 이월`}</option>)}
            </select></label>
        )}
      </div>
      <div className="form__row">
        <label className="field"><span className="field__label">지급처</span>
          <input className="input" value={f.payeeName} maxLength={100} onChange={(e) => setF({ ...f, payeeName: e.target.value })} aria-label="지급처" required /></label>
        <label className="field"><span className="field__label">사업자등록번호(선택)</span>
          <input className="input" value={f.payeeBizNo} inputMode="numeric" maxLength={12} onChange={(e) => setF({ ...f, payeeBizNo: e.target.value })} aria-label="사업자등록번호" /></label>
      </div>
      <div className="form__row">
        <label className="field"><span className="field__label">시작일</span>
          <DateField value={f.paidFrom} min={`${dy}-01-01`} max={`${dy}-12-31`} onChange={(v) => v && setF({ ...f, paidFrom: v })} aria-label="시작일" /></label>
        <label className="field"><span className="field__label">종료일</span>
          <DateField value={f.paidTo} min={f.paidFrom} max={`${dy}-12-31`} onChange={(v) => v && setF({ ...f, paidTo: v })} aria-label="종료일" /></label>
        <label className="field"><span className="field__label">금액</span>
          <MoneyInput value={f.amount} onChange={(v) => setF({ ...f, amount: v })} aria-label="금액" required /></label>
      </div>
      <div className="form__row">
        <label className="field"><span className="field__label">증빙</span>
          <select className="input" value={f.evidenceId ?? ''} onChange={(e) => setF({ ...f, evidenceId: e.target.value ? Number(e.target.value) : null })} aria-label="증빙">
            <option value="">연결 안 함</option>
            {sheet.evidences.map((v) => <option key={v.evidenceId} value={v.evidenceId}>{v.issuerName} · {won(v.totalAmount)} (연결 {won(v.allocated)})</option>)}
          </select></label>
        <label className="field"><span className="field__label">메모(선택)</span>
          <input className="input" value={f.memo} maxLength={500} onChange={(e) => setF({ ...f, memo: e.target.value })} aria-label="메모" /></label>
      </div>
      <p className="muted sm">한도를 넘는 금액은 공제되지 않아요(한도는 {y}년 기준판). 공제액·세액은 정산 계산 때 정해져요.</p>
      <Actions primary={<button type="submit" className="btn btn--primary" disabled={busy || !f.payeeName.trim() || !f.amount}>저장</button>} />
    </form>
  );
}

function EvidenceForm({ onSubmit }: { onSubmit: (file: File, issuerName: string, docNo: string, totalAmount: number) => Promise<void> }) {
  const [file, setFile] = useState<File | null>(null);
  const [issuer, setIssuer] = useState('');
  const [docNo, setDocNo] = useState('');
  const [amount, setAmount] = useState('');
  const [busy, setBusy] = useState(false);
  const submit = async (e: FormEvent) => {
    e.preventDefault();
    if (!file) return;
    setBusy(true);
    try { await onSubmit(file, issuer, docNo.trim(), Number(amount)); } finally { setBusy(false); }
  };
  return (
    <form className="section-stack" onSubmit={submit}>
      <label className="field"><span className="field__label">증빙 파일</span>
        <input className="input" type="file" accept="application/pdf,image/png,image/jpeg" aria-label="증빙 파일"
          onChange={(e) => setFile(e.target.files?.[0] ?? null)} required /></label>
      <div className="form__row">
        <label className="field"><span className="field__label">발급처</span>
          <input className="input" value={issuer} maxLength={100} onChange={(e) => setIssuer(e.target.value)} aria-label="발급처" required /></label>
        <label className="field"><span className="field__label">문서번호(선택)</span>
          <input className="input" value={docNo} maxLength={50} onChange={(e) => setDocNo(e.target.value)} aria-label="문서번호" /></label>
        <label className="field"><span className="field__label">증빙 금액</span>
          <MoneyInput value={amount} onChange={setAmount} aria-label="증빙 금액" required /></label>
      </div>
      <Actions primary={<button type="submit" className="btn btn--primary" disabled={busy || !file || !issuer.trim() || !amount}>올리기</button>} />
    </form>
  );
}
