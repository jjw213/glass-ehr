import { useEffect, useRef, useState } from 'react';
import { LuTrash2 } from 'react-icons/lu';
import { APPROVER_KIND_LABEL, needsRef, type ApproverKind, type FormApi, type TemplateStep, type TemplateView } from '../api/forms';
import { Actions, Card, CardHead, DateField, ToggleLine } from './ui';

const errorOf = (e: unknown, fallback: string) => (e instanceof Error ? e.message : fallback);

/** 결재선 연결(4.3). 결재 모듈 템플릿 API 를 신청 유형 CUSTOM:양식 키로 부른다. */
export function ApprovalLine({ api, requestType, today, canWrite, title = '결재선', i = 6 }: {
  api: FormApi; requestType: string; today: string; canWrite: boolean; title?: string; i?: number;
}) {
  const [list, setList] = useState<TemplateView[]>([]);
  const [steps, setSteps] = useState<TemplateStep[]>([{ approverKind: 'DEPT_HEAD', approverRef: null, skipIfSelf: true }]);
  const startLabel = useRef<HTMLLabelElement>(null);
  const [from, setFrom] = useState(today);
  const [msg, setMsg] = useState<{ ok: boolean; text: string } | null>(null);
  const [reload, setReload] = useState(0);
  useEffect(() => {
    let alive = true;
    api.templates(requestType).then((l) => { if (alive) setList(l); }, () => { if (alive) setList([]); });
    return () => { alive = false; };
  }, [api, requestType, reload]);
  const setStep = (i: number, p: Partial<TemplateStep>) => setSteps((l) => l.map((s, j) => (j === i ? { ...s, ...p } : s)));
  const save = async () => {
    const input = startLabel.current?.control;
    if (!(input instanceof HTMLInputElement) || !input.reportValidity() || !from) return;
    setMsg(null);
    if (steps.some((s) => needsRef(s.approverKind) && !s.approverRef?.trim())) { setMsg({ ok: false, text: '결재자 값을 넣어 주세요' }); return; }
    try {
      await api.createTemplate({ requestType, validFrom: from, steps: steps.map((s) => ({ ...s, approverRef: needsRef(s.approverKind) ? s.approverRef!.trim() : null })) });
      setMsg({ ok: true, text: `${from}부터 이 결재선으로 결재해요` });
      setReload((n) => n + 1);
    } catch (e) { setMsg({ ok: false, text: errorOf(e, '결재선을 저장하지 못했어요') }); }
  };
  const open = list.find((t) => t.validFrom <= today && (!t.validTo || t.validTo > today));
  return (
    <Card i={i}>
      <CardHead title={title} sub={open ? `지금 결재선: ${open.steps.map((s) => APPROVER_KIND_LABEL[s.approverKind] + (s.approverRef ? `(${s.approverRef})` : '')).join(' → ')}` : '결재선이 없으면 사원이 신청할 수 없어요'} />
      <ol aria-label="결재 단계">
        {steps.map((s, i) => (
          <li key={i} className="toolbar">
            <select className="input" aria-label={`${i + 1}단계 결재자 지정 방식`} value={s.approverKind} onChange={(e) => setStep(i, { approverKind: e.target.value as ApproverKind })}>
              {(Object.keys(APPROVER_KIND_LABEL) as ApproverKind[]).map((k) => <option key={k} value={k}>{APPROVER_KIND_LABEL[k]}</option>)}
            </select>
            {needsRef(s.approverKind) && <input className="input" aria-label={`${i + 1}단계 결재자 값`} value={s.approverRef ?? ''} onChange={(e) => setStep(i, { approverRef: e.target.value })} />}
            <ToggleLine checked={s.skipIfSelf} onChange={(v) => setStep(i, { skipIfSelf: v })} label="신청자 본인이면 건너뛰기" />
            {steps.length > 1 && <button type="button" className="btn btn--ghost" aria-label={`${i + 1}단계 삭제`} onClick={() => setSteps((l) => l.filter((_, j) => j !== i))}><LuTrash2 /></button>}
          </li>
        ))}
      </ol>
      <div className="toolbar">
        <Actions>
          <button type="button" className="btn btn--ghost" disabled={steps.length >= 10} onClick={() => setSteps((l) => [...l, { approverKind: 'DEPT_HEAD', approverRef: null, skipIfSelf: false }])}>단계 추가</button>
        </Actions>
        <label ref={startLabel} className="field"><span className="field__label">결재선 적용 시작일</span>
          <DateField required min={today} value={from} onChange={setFrom} />
        </label>
        {canWrite && <Actions primary={<button type="button" className="glass pill" onClick={() => void save()}>결재선 저장</button>} />}
      </div>
      {msg && <p className={msg.ok ? 'badge badge--green' : 'badge badge--red'} role={msg.ok ? 'status' : 'alert'}>{msg.text}</p>}
    </Card>
  );
}
