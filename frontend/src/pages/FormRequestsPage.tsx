import { useEffect, useState } from 'react';
import { LuRefreshCw } from 'react-icons/lu';
import type { CodeApi } from '../api/codes';
import { collectValues, formApi as defaultFormApi, limitLeftText, limitMaxText, limitText, unusedLimit, type AvailableForm, type FormApi, type FormRequestDetail, type FormRequestStatus, type FormRequestSummary } from '../api/forms';
import { shortDateTime } from '../api/overtime';
import { ApproverChecks, FormFieldsInput, FormValuesView } from '../components/FormFields';
import { Actions, Badge, Card, CardHead, Modal, PageHead } from '../components/ui';
import { canScreen } from '../nav';
import { useData } from '../state/store';

/**
 * 전자결재 > 신청서(#218, 모든 사원). 관리자가 게시한 양식 중 오늘 쓸 수 있는 것(대상자 조건, 신청일 기준)을 골라
 * 칸 정의대로 자동으로 만든 화면에서 신청한다. 제출하면 결재선(CUSTOM:양식 키)으로 결재가 올라가고, 결재는 '결재함'에서 한다.
 * 화면 검증은 안내용이고 서버가 제출 당시 버전으로 다시 검증한다(docs/common-parts-design.md 4.2).
 */
export function FormRequestsPage() {
  const { me } = useData();
  // 제출은 신청서 화면 저장 권한(#250). 버튼 표시용이며 서버가 다시 막는다.
  return <FormRequests canWrite={canScreen(me.screens, 'formRequests', 'WRITE')} />;
}

const errorOf = (e: unknown, fallback: string) => (e instanceof Error ? e.message : fallback);
export const FORM_STATUS_LABEL: Record<FormRequestStatus, string> = { IN_PROGRESS: '결재 중', APPROVED: '승인', REJECTED: '반려', WITHDRAWN: '회수', CANCELLED: '승인 후 취소' };
export const STATUS_TONE: Record<FormRequestStatus, 'amber' | 'green' | 'red' | 'neutral'> = { IN_PROGRESS: 'amber', APPROVED: 'green', REJECTED: 'red', WITHDRAWN: 'neutral', CANCELLED: 'neutral' };

export function FormRequests({ api = defaultFormApi, codeApi, canWrite = true }: { api?: FormApi; codeApi?: CodeApi; canWrite?: boolean }) {
  const [forms, setForms] = useState<AvailableForm[] | null>(null);
  const [formId, setFormId] = useState<number | null>(null);
  const [values, setValues] = useState<Record<string, unknown>>({});
  const [mine, setMine] = useState<FormRequestSummary[] | null>(null);
  const [msg, setMsg] = useState<{ ok: boolean; text: string } | null>(null);
  const [busy, setBusy] = useState(false);
  const [openId, setOpenId] = useState<number | null>(null);
  const [reload, setReload] = useState(0);

  useEffect(() => {
    let alive = true;
    api.available().then((l) => { if (alive) { setForms(l); setFormId((id) => (l.some((f) => f.formId === id) ? id : l[0]?.formId ?? null)); } },
      (e: unknown) => { if (alive) { setForms([]); setMsg({ ok: false, text: errorOf(e, '양식을 불러오지 못했어요') }); } });
    return () => { alive = false; };
  }, [api, reload]);
  useEffect(() => {
    let alive = true;
    api.mine().then((l) => { if (alive) setMine(l); }, () => { if (alive) setMine([]); });
    return () => { alive = false; };
  }, [api, reload]);

  const form = forms?.find((f) => f.formId === formId) ?? null;
  const submit = async (element: HTMLFormElement) => {
    if (!form) return;
    const checked = collectValues(form.fields, values);
    if (checked.error) { setMsg({ ok: false, text: checked.error }); return; }
    // 날짜·시간 선택기에만 남아 있는 잘못된 입력도 제출 전에 확인한다.
    if (!element.reportValidity()) { setMsg(null); return; }
    setBusy(true); setMsg(null);
    try {
      await api.submit(form.formId, checked.values);
      setValues({});
      setMsg({ ok: true, text: `${form.name}을(를) 올렸어요. 결재 진행은 아래 목록과 결재함에서 볼 수 있어요` });
      setReload((n) => n + 1);
    } catch (e) { setMsg({ ok: false, text: errorOf(e, '신청하지 못했어요') }); } finally { setBusy(false); }
  };

  return (
    <>
      <PageHead title="신청서" sub="회사가 만든 신청서를 골라 작성하면 결재로 올라가요" />
      <Card i={1}>
        <CardHead title="새 신청" right={forms && forms.length > 0 && (
          <select className="input" aria-label="신청서 종류" value={formId ?? ''} onChange={(e) => { setFormId(Number(e.target.value)); setValues({}); setMsg(null); }}>
            {forms.map((f) => <option key={f.formId} value={f.formId}>{f.name}</option>)}
          </select>
        )} />
        {forms === null ? <p className="muted">불러오는 중…</p> : !form ? <p className="muted">지금 쓸 수 있는 신청서가 없어요</p> : (
          <form onSubmit={(e) => { e.preventDefault(); void submit(e.currentTarget); }} noValidate>
            {form.limit && <LimitNote form={form} values={values} />}
            <FormFieldsInput fields={form.fields} values={values} onChange={setValues} codeApi={codeApi} disabled={busy} />
            {canWrite ? <Actions primary={<button type="submit" className="glass pill" disabled={busy}>신청</button>} />
              : <p className="muted sm" role="note">신청 권한이 없어요</p>}
          </form>
        )}
        {msg && <p className={msg.ok ? 'badge badge--green' : 'badge badge--red'} role={msg.ok ? 'status' : 'alert'}>{msg.text}</p>}
      </Card>
      <Card i={2} className="emp-list">
        <CardHead title="내 신청서" right={<button className="glass pill" onClick={() => setReload((n) => n + 1)} aria-label="새로 고침"><LuRefreshCw /></button>} />
        {mine === null ? <p className="muted">불러오는 중…</p> : mine.length === 0 ? <p className="muted">올린 신청서가 없어요</p> : (
          <div className="table-wrap">
            <table className="emp-table table--cards">
              <thead><tr><th>제목</th><th>상신</th><th>상태</th></tr></thead>
              <tbody>
                {mine.map((r) => (
                  <tr key={r.requestId} tabIndex={0} onClick={() => setOpenId(r.requestId)} onKeyDown={(e) => { if (e.key === 'Enter') setOpenId(r.requestId); }}>
                    <td className="table__main"><strong>{r.title}</strong></td>
                    <td className="num" data-label="상신">{shortDateTime(r.submittedAt)}</td>
                    <td><Badge tone={STATUS_TONE[r.status]}>{FORM_STATUS_LABEL[r.status]}</Badge></td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        )}
      </Card>
      {openId !== null && <RequestModal api={api} requestId={openId} onClose={() => setOpenId(null)} />}
    </>
  );
}

/**
 * 남은 한도 안내(#294). 진행 중·승인 건을 세고 반려·회수 건은 빼서 서버가 준 사용량이다.
 * 기준 칸(예: 자녀 이름)이 있으면 지금 입력한 값의 남은 한도와, 이미 쓴 값별 남은 한도를 보인다. 넘으면 서버가 거부한다.
 */
function LimitNote({ form, values }: { form: AvailableForm; values: Record<string, unknown> }) {
  const rule = form.limit!;
  if (!rule.perField) {
    return <p className="badge badge--amber" role="note">{limitText(rule, form.usages[0] ?? unusedLimit(rule, null))}</p>;
  }
  const label = form.fields.find((f) => f.key === rule.perField)?.label ?? rule.perField;
  const typed = values[rule.perField];
  const cur = typed === undefined || typed === null || String(typed).trim() === '' ? null : String(typed).trim();
  return (
    <div className="form-stack" role="note">
      <p className="badge badge--amber">
        {label}마다 {cur === null ? `${limitMaxText(rule)}까지`
          : `'${cur}' ${limitText(rule, form.usages.find((u) => u.perValue === cur) ?? unusedLimit(rule, cur))}`}
      </p>
      {form.usages.length > 0 && (
        <p className="muted sm">이미 신청한 {label}: {form.usages.map((u) => `${u.perValue} 남은 ${limitLeftText(u)}`).join(', ')}</p>
      )}
    </div>
  );
}

function RequestModal({ api, requestId, onClose }: { api: FormApi; requestId: number; onClose: () => void }) {
  const [doc, setDoc] = useState<FormRequestDetail | null>(null);
  const [error, setError] = useState<string | null>(null);
  useEffect(() => {
    let alive = true;
    api.get(requestId).then((d) => { if (alive) setDoc(d); }, (e: unknown) => { if (alive) setError(errorOf(e, '신청서를 불러오지 못했어요')); });
    return () => { alive = false; };
  }, [api, requestId]);
  return (
    <Modal open onClose={onClose} title={doc?.title ?? '신청서'}>
      {error && <p className="badge badge--red" role="alert">{error}</p>}
      {doc && (
        <>
          <p className="muted">{doc.formName} {doc.versionNo}번째 버전 · 상신 {shortDateTime(doc.submittedAt)} <Badge tone={STATUS_TONE[doc.status]}>{FORM_STATUS_LABEL[doc.status]}</Badge></p>
          <FormValuesView fields={doc.fields} values={doc.values} />
          <ApproverChecks fields={doc.fields} checks={doc.checks ?? {}} />
        </>
      )}
    </Modal>
  );
}
