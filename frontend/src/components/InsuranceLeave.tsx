import { useEffect, useState, type FormEvent } from 'react';
import { LuPlus } from 'react-icons/lu';
import { Actions, Badge, DateField, Modal } from './ui';
import { EmployeeImportDialog, type ImportWording } from './EmployeeImport';
import {
  LEAVE_HANDLING_LABEL, LEAVE_INSURANCE_LABEL, LEAVE_STATUS_LABEL, blankLeave, toLeaveSave, validateLeave,
  type InsuranceLeave, type InsuranceLeaveApi, type LeaveInsurance, type LeaveReportItem, type LeaveSave,
} from '../api/insuranceLeave';

/**
 * 4대보험 휴직 처리(#493) 화면 부품. 사원 급여 정보 › 보험 탭의 {@link InsuranceLeaveSection}과
 * 4대보험 관리 › 휴직 신고 탭의 {@link InsuranceLeaveReportTab}.
 * 휴직 신고 탭은 신고일이 빈 행과 서버가 계산한 신고 기한·기한 지남 표시를 보여 준다.
 */
const errText = (e: unknown, fallback: string) => (e instanceof Error ? e.message : fallback);
const period = (r: InsuranceLeave) => `${r.startDate} ~ ${r.endDate ?? ''}`;
const label = (r: InsuranceLeave) => `${LEAVE_INSURANCE_LABEL[r.insurance]} ${LEAVE_HANDLING_LABEL[r.insurance]}`;

function Tags({ r }: { r: InsuranceLeave }) {
  return (
    <span className="btn-row">
      <Badge tone={r.status === 'ACTIVE' ? 'green' : r.status === 'PROPOSED' ? 'amber' : 'neutral'}>{LEAVE_STATUS_LABEL[r.status]}</Badge>
      {r.sourceApptId != null && <Badge tone="blue">{r.edited ? '발령에서 생성 · 담당자 수정' : '발령에서 생성'}</Badge>}
      {r.reduction && <Badge>경감 대상</Badge>}
    </span>
  );
}

/** 사원 급여 정보 › 보험 탭: 그 사원의 휴직 처리 기간 등록·수정·삭제. */
export function InsuranceLeaveSection({ api, empId, today, toast, canWrite, canDelete }: {
  api: InsuranceLeaveApi; empId: number; today: string; toast: (t: string) => void; canWrite: boolean; canDelete: boolean;
}) {
  const [rows, setRows] = useState<InsuranceLeave[] | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [reload, setReload] = useState(0);
  const [editing, setEditing] = useState<{ id: number | null; form: LeaveSave; proposal?: LeaveSave } | null>(null);
  const [formError, setFormError] = useState<string | null>(null);
  const [deleting, setDeleting] = useState<InsuranceLeave | null>(null);
  const [busy, setBusy] = useState(false);
  useEffect(() => {
    let alive = true;
    api.byEmp(empId).then((r) => { if (alive) setRows(r); }, (e) => { if (alive) setError(errText(e, '휴직 처리를 불러오지 못했어요')); });
    return () => { alive = false; };
  }, [api, empId, reload]);
  const set = (patch: Partial<LeaveSave>) => setEditing((e) => (e ? { ...e, form: { ...e.form, ...patch } } : e));
  const submit = async (ev: FormEvent) => {
    ev.preventDefault();
    if (!editing) return;
    const err = validateLeave(editing.form);
    if (err) { setFormError(err); return; }
    setBusy(true);
    try {
      const { id, form, proposal } = editing;
      if (id == null) {
        await api.create(empId, form);
      } else if (proposal && (Object.keys(proposal) as (keyof LeaveSave)[]).every((key) => proposal[key] === form[key])) {
        // 그대로 적용한 제안은 이후 복직·취소 발령과 계속 연동한다.
        await api.accept(id);
      } else {
        await api.update(id, form);
      }
      setEditing(null);
      toast('저장했어요');
      setReload((n) => n + 1);
    } catch (ex) { setFormError(errText(ex, '저장하지 못했어요')); } finally { setBusy(false); }
  };
  const remove = async () => {
    if (!deleting) return;
    setBusy(true);
    try { await api.remove(deleting.leaveId); toast('삭제했어요'); } catch (ex) { toast(errText(ex, '삭제하지 못했어요')); } finally {
      setDeleting(null); setBusy(false); setReload((n) => n + 1);
    }
  };
  const f = editing?.form;
  return (
    <section aria-label="4대보험 휴직 처리" className="section-stack">
      <h3>휴직 처리(납부예외·납입고지 유예·휴직 신고)</h3>
      <p className="muted sm">
        가입은 유지하고 휴직 기간만 부과·공제가 달라지는 상태예요. 적용 제외와 달라요. 휴직 발령을 확정하면 회사 설정에 따라 자동으로 만들거나 제안해요.
        담당자가 고친 값은 이후 복직·취소 발령이 바꾸지 않아요.
      </p>
      {canWrite && <Actions primary={<button type="button" className="btn btn--primary" disabled={busy}
        onClick={() => { setEditing({ id: null, form: blankLeave(today) }); setFormError(null); }}><LuPlus /> 휴직 처리 등록</button>} />}
      {error && <p className="badge badge--red" role="alert">{error}</p>}
      {rows && (rows.length === 0 ? <p className="muted code-empty">휴직 처리 기간이 없어요</p> : (
        <div className="table-wrap">
          <table className="code-table table--cards" aria-label="휴직 처리 기간">
            <thead><tr><th>보험·처리</th><th>기간</th><th>상태</th><th>신고일</th><th>메모</th><th /></tr></thead>
            <tbody>
              {rows.map((r) => (
                <tr key={r.leaveId}>
                  <td className="table__main">{label(r)}</td>
                  <td data-label="기간">{period(r)}</td>
                  <td data-label="상태"><Tags r={r} /></td>
                  <td data-label="신고일">{r.reportDate ?? '미신고'}</td>
                  <td data-label="메모">{r.memo ?? ''}</td>
                  <td className="btn-row code-table__actions">
                    {canWrite && <button type="button" className="glass pill" disabled={busy}
                      onClick={() => {
                        const form = toLeaveSave(r);
                        setEditing({ id: r.leaveId, form, proposal: r.status === 'PROPOSED' ? form : undefined });
                        setFormError(null);
                      }}>{r.status === 'PROPOSED' ? '확인·적용' : '수정'}</button>}
                    {canDelete && <button type="button" className="glass pill" disabled={busy} onClick={() => setDeleting(r)}>삭제</button>}
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      ))}
      <Modal open={editing != null} onClose={() => setEditing(null)} title={editing?.id == null ? '휴직 처리 등록' : '휴직 처리 수정'}>
        {f && (
          <form className="form" onSubmit={submit}>
            <label className="field"><span className="field__label">보험</span>
              <select className="input" value={f.insurance} onChange={(e) => {
                const insurance = e.target.value as LeaveInsurance;
                set({ insurance, reduction: insurance === 'HEALTH' && f.reduction });
              }}>
                {(Object.keys(LEAVE_INSURANCE_LABEL) as LeaveInsurance[]).map((k) => (
                  <option key={k} value={k}>{LEAVE_INSURANCE_LABEL[k]} · {LEAVE_HANDLING_LABEL[k]}</option>
                ))}
              </select></label>
            <label className="field"><span className="field__label">시작일</span><DateField value={f.startDate} onChange={(v) => set({ startDate: v })} required /></label>
            <label className="field"><span className="field__label">종료일(비우면 계속)</span><DateField value={f.endDate} onChange={(v) => set({ endDate: v })} /></label>
            <label className="field"><span className="field__label">휴직 유형 코드</span>
              <input className="input" value={f.leaveKind} maxLength={30} placeholder="예: PARENTAL_LEAVE" onChange={(e) => set({ leaveKind: e.target.value })} /></label>
            <label className="field"><span className="field__label">신고일</span><DateField value={f.reportDate} onChange={(v) => set({ reportDate: v })} /></label>
            {f.insurance === 'HEALTH' && (
              <label className="field"><span className="field__label">복직 보험료 분납 신청일(미신청 시 일괄)</span>
                <DateField value={f.installmentRequestDate ?? ''} onChange={(v) => set({ installmentRequestDate: v })} /></label>
            )}
            {f.insurance === 'HEALTH' && (
              <label className="sm"><input type="checkbox" checked={f.reduction} onChange={(e) => set({ reduction: e.target.checked })} /> 육아휴직 경감 대상</label>
            )}
            <label className="field"><span className="field__label">메모</span>
              <input className="input" value={f.memo} maxLength={200} onChange={(e) => set({ memo: e.target.value })} /></label>
            {formError && <p className="badge badge--red" role="alert">{formError}</p>}
            <Actions primary={<button type="submit" className="btn btn--primary" disabled={busy}>저장</button>}>
              <button type="button" className="glass pill" onClick={() => setEditing(null)}>취소</button>
            </Actions>
          </form>
        )}
      </Modal>
      <Modal open={deleting != null} onClose={() => setDeleting(null)} title="휴직 처리 삭제">
        <p>{deleting && `${label(deleting)} ${period(deleting)}`}을(를) 지울까요?</p>
        <Actions primary={<button type="button" className="btn btn--primary" disabled={busy} onClick={remove}>삭제</button>}>
          <button type="button" className="glass pill" onClick={() => setDeleting(null)}>취소</button>
        </Actions>
      </Modal>
    </section>
  );
}

const LEAVE_WORDING: ImportWording = {
  title: '휴직 처리 업로드', unit: '건', fileLabel: '휴직 처리 파일',
  undoNote: '가져온 휴직 처리 행을 묶음째 지워요.',
};

/** 4대보험 관리 › 휴직 신고 탭: 신고일이 빈 휴직 처리 목록, 신고일 일괄 입력, 제안 적용, 엑셀 가져오기. */
export function InsuranceLeaveReportTab({ api, today, toast, canWrite, canDelete }: {
  api: InsuranceLeaveApi; today: string; toast: (t: string) => void; canWrite: boolean; canDelete: boolean;
}) {
  const [rows, setRows] = useState<LeaveReportItem[] | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [reload, setReload] = useState(0);
  const [picked, setPicked] = useState<number[]>([]);
  const [reportDate, setReportDate] = useState(today);
  const [importing, setImporting] = useState(false);
  const [busy, setBusy] = useState(false);
  useEffect(() => {
    let alive = true;
    setError(null);
    api.list(true).then((r) => { if (alive) { setRows(r); setPicked([]); } }, (e) => { if (alive) setError(errText(e, '휴직 신고 목록을 불러오지 못했어요')); });
    return () => { alive = false; };
  }, [api, reload]);
  const toggle = (id: number) => setPicked((p) => (p.includes(id) ? p.filter((x) => x !== id) : [...p, id]));
  const all = rows != null && rows.length > 0 && picked.length === rows.length;
  const report = async () => {
    if (!reportDate || picked.length === 0) { toast('신고일과 행을 골라 주세요'); return; }
    setBusy(true);
    try {
      const r = await api.report(picked, reportDate);
      toast(`${r.length}건에 신고일을 넣었어요`);
      setReload((n) => n + 1);
    } catch (ex) { toast(errText(ex, '신고일을 저장하지 못했어요')); } finally { setBusy(false); }
  };
  const accept = async (r: InsuranceLeave) => {
    setBusy(true);
    try { await api.accept(r.leaveId); toast('제안을 적용했어요'); setReload((n) => n + 1); } catch (ex) { toast(errText(ex, '적용하지 못했어요')); } finally { setBusy(false); }
  };
  return (
    <div className="section-stack">
      <p className="muted sm">
        국민연금 납부예외·건강보험 납입고지 유예·고용/산재보험 근로자 휴직 등 신고가 필요한(신고일이 빈) 휴직 처리예요. 공단에 신고한 뒤 신고일을 넣어요.
        신고 기한은 휴직 처리 시작일 기준이에요. 건강·고용·산재는 말일이 토요일·공휴일이면 다음 날로 넘기고, 국민연금은 다음 달 지정일이에요.
      </p>
      {canWrite && (
        <div className="form__row">
          <label className="field"><span className="field__label">신고일</span><DateField value={reportDate} onChange={setReportDate} /></label>
        </div>
      )}
      <Actions primary={canWrite && <button type="button" className="btn btn--primary" disabled={busy || picked.length === 0} onClick={report}>
        고른 {picked.length}건 신고일 넣기</button>}>
        {canWrite && <button type="button" className="glass pill" onClick={() => setImporting(true)}>엑셀 가져오기</button>}
      </Actions>
      {error && <p className="badge badge--red" role="alert">{error}</p>}
      {rows && (rows.length === 0 ? <p className="muted code-empty">신고할 휴직 처리가 없어요</p> : (
        <div className="table-wrap">
          <table className="code-table table--cards" aria-label="신고할 휴직 처리">
            <thead><tr>
              <th>{canWrite && <input type="checkbox" aria-label="모두 고르기" checked={all} onChange={() => setPicked(all ? [] : rows.map((i) => i.leave.leaveId))} />}</th>
              <th>사번</th><th>이름</th><th>보험·처리</th><th>기간</th><th>신고 기한</th><th>상태</th><th />
            </tr></thead>
            <tbody>
              {rows.map(({ leave: r, reportDeadline, overdue }) => (
                <tr key={r.leaveId}>
                  <td>{canWrite && <input type="checkbox" aria-label={`${r.empName} ${label(r)} 고르기`} checked={picked.includes(r.leaveId)} onChange={() => toggle(r.leaveId)} />}</td>
                  <td data-label="사번">{r.empNo}</td>
                  <td className="table__main">{r.empName}</td>
                  <td data-label="보험·처리">{label(r)}</td>
                  <td data-label="기간">{period(r)}</td>
                  <td data-label="신고 기한">
                    <span className="btn-row">
                      {reportDeadline ?? <span className="muted">법령 데이터 없음</span>}
                      {overdue && <Badge tone="red">기한 지남</Badge>}
                    </span>
                  </td>
                  <td data-label="상태"><Tags r={r} /></td>
                  <td className="btn-row code-table__actions">
                    {canWrite && r.status === 'PROPOSED' && <button type="button" className="glass pill" disabled={busy} onClick={() => accept(r)}>제안 적용</button>}
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      ))}
      {importing && (
        <EmployeeImportDialog api={api.imports} wording={LEAVE_WORDING} open canImport={canWrite} canUndo={canDelete}
          onUndone={() => setReload((n) => n + 1)}
          onClose={() => setImporting(false)}
          onDone={(r) => { toast(`${r.created}건을 올렸어요`); setImporting(false); setReload((n) => n + 1); }} />
      )}
    </div>
  );
}
