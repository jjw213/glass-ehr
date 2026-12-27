import { useEffect, useState } from 'react';
import { LuRefreshCw } from 'react-icons/lu';
import { Actions, Badge, Card, CardHead, Modal, PageHead, Segmented } from '../components/ui';
import {
  ACTION_LABEL, approvalApi, BOX_LABEL, hm, shortDateTime, STATUS_LABEL, STATUS_TONE, STEP_LABEL, WORK_KIND_LABEL,
  type ApprovalApi, type Box, type DocDetail, type DocSummary,
} from '../api/overtime';
import { formApi as defaultFormApi, type FormApi, type FormRequestDetail } from '../api/forms';
import type { OvertimeRequestView } from '../api/overtime';
import { proofUrl, UNIT_LABEL, type LeaveView } from '../api/leave';
import { EXCEPTION_KIND_LABEL, fmtMin, type ExceptionCancelView, type ExceptionView } from '../api/attendanceExceptions';
import { periodOf, typeProofUrl, type TypeCancelView, type TypeRequestView } from '../api/attendanceTypeRequests';
import { ApproverChecks, FormValuesView } from '../components/FormFields';
import { SupportBlockedNote, useSupportBlocked } from '../state/support';
import { daysText } from '../api/leaveGrants';
import { useData, useStore } from '../state/store';
import { canScreen } from '../nav';

/** 사용자 신청서(CUSTOM:양식 키)는 제출 당시 버전의 칸과 값으로 그린다(#218). */
const isFormDetail = (doc: DocDetail): doc is DocDetail & { requestDetail: FormRequestDetail } =>
  doc.summary.requestType.startsWith('CUSTOM:') && !!doc.requestDetail && 'fields' in doc.requestDetail;
type Detail = NonNullable<DocDetail['requestDetail']>;
const isOvertimeDetail = (d: Detail): d is OvertimeRequestView => 'workKind' in d;
const isLeaveDetail = (d: Detail): d is LeaveView => 'leaveTypeCode' in d;
/** 근태 예외 신청(결근·지각·조퇴·외출, #285·#286). */
const isExceptionDetail = (doc: DocDetail): doc is DocDetail & { requestDetail: ExceptionView } =>
  doc.summary.requestType === 'ATTENDANCE_EXCEPTION' && !!doc.requestDetail && 'kind' in doc.requestDetail;
/** 승인된 근태 예외 신청의 취소(#286). */
const isExceptionCancelDetail = (doc: DocDetail): doc is DocDetail & { requestDetail: ExceptionCancelView } =>
  doc.summary.requestType === 'ATTENDANCE_EXCEPTION_CANCEL' && !!doc.requestDetail && 'cancelId' in doc.requestDetail;

/** 근태 구분 신청(출장·외근 등, #374). */
const isTypeDetail = (doc: DocDetail): doc is DocDetail & { requestDetail: TypeRequestView } =>
  doc.summary.requestType === 'ATTENDANCE_TYPE_REQUEST' && !!doc.requestDetail && 'fromDate' in doc.requestDetail;
/** 승인된 근태 구분 신청의 취소(#374). */
const isTypeCancelDetail = (doc: DocDetail): doc is DocDetail & { requestDetail: TypeCancelView } =>
  doc.summary.requestType === 'ATTENDANCE_TYPE_CANCEL' && !!doc.requestDetail && 'cancelId' in doc.requestDetail;

function TypeDetail({ v }: { v: TypeRequestView }) {
  return (
    <section aria-label="신청 내용">
      <h4>신청 내용</h4>
      <dl>
        <dt>구분</dt><dd>{v.code}</dd>
        <dt>기간</dt><dd>{periodOf(v)}</dd>
        {v.place && <><dt>장소</dt><dd>{v.place}</dd></>}
        <dt>사유</dt><dd>{v.reason}</dd>
        {v.hasProof && <><dt>증빙</dt><dd><a href={typeProofUrl(v.requestId)}>{v.proofFileName ?? '증빙 파일'}</a></dd></>}
      </dl>
    </section>
  );
}

function ExceptionDetail({ v }: { v: ExceptionView }) {
  return (
    <section aria-label="신청 내용">
      <h4>신청 내용</h4>
      <dl>
        <dt>구분</dt><dd>{EXCEPTION_KIND_LABEL[v.kind]}{v.code !== v.kind ? ` (${v.code})` : ''}</dd>
        <dt>근무일</dt><dd>{v.workDate}</dd>
        {v.minutes !== null && <><dt>시간</dt><dd>{v.minutes}분</dd></>}
        {v.outingStartMin !== null && v.outingEndMin !== null && (
          <><dt>외출</dt><dd>{fmtMin(v.outingStartMin)} ~ {fmtMin(v.outingEndMin)}</dd></>
        )}
        {v.registeredBy && <><dt>대리 등록</dt><dd>{v.registeredBy}</dd></>}
        <dt>신청 사유</dt><dd>{v.reason}</dd>
      </dl>
    </section>
  );
}

/**
 * 결재함 (#30 공통 결재 모듈, 모든 사원). 결재할 문서·처리한 문서·내가 올린 문서를 보고 승인·반려·회수한다.
 * 차례·본인 여부는 서버가 검사하고(canAct·canWithdraw), 화면은 그 값으로 버튼만 보인다.
 * 연장·휴일근로 신청은 마지막 승인 때 서버가 1주 연장근로 한도(근로기준법 제53조 제1항)를 검사해, 넘으면 승인되지 않고 오류가 보인다.
 */
export function ApprovalInboxPage() {
  const { refreshApprovals } = useStore();
  const { me } = useData();
  // 승인·반려·회수는 전자결재 화면 저장 권한(#250, 설계 3.4). 버튼 표시용이며 서버가 다시 막는다.
  return <ApprovalInbox api={approvalApi} onChanged={refreshApprovals} canWrite={canScreen(me.screens, 'approvals', 'WRITE')} />;
}

/**
 * 옛 Node 전자결재 화면에 있던 결재 종류 중 Spring 에 아직 없는 것(#79). 목록에서 숨기고 '준비 중'으로만 알린다.
 * 휴가·연장근로·근태 정정·신청서 등 Spring 결재 종류는 서버가 주는 문서 그대로 보인다.
 */
export const PREPARING_KINDS = ['지출', '출장', '채용', '교육'] as const;

const errorOf = (e: unknown, fallback: string) => (e instanceof Error ? e.message : fallback);
const BOXES = Object.values(BOX_LABEL);
const boxOf = (label: string) => (Object.keys(BOX_LABEL) as Box[]).find((b) => BOX_LABEL[b] === label)!;

export function ApprovalInbox({ api, formApi = defaultFormApi, onChanged, canWrite = true }: {
  api: ApprovalApi; formApi?: FormApi; onChanged?: () => void; canWrite?: boolean;
}) {
  const [box, setBox] = useState<Box>('inbox');
  const [rows, setRows] = useState<DocSummary[] | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [openId, setOpenId] = useState<number | null>(null);
  const [reload, setReload] = useState(0);

  useEffect(() => {
    let alive = true;
    setRows(null);
    api.list(box).then((l) => { if (alive) { setRows(l); setError(null); } }, (e: unknown) => {
      if (alive) { setRows([]); setError(errorOf(e, '결재 문서를 불러오지 못했어요')); }
    });
    return () => { alive = false; };
  }, [api, box, reload]);

  return (
    <>
      <PageHead title="전자결재" sub="결재선 순서대로 한 단계씩 승인해요. 회수는 첫 승인 전까지만 할 수 있어요" />
      <p className="muted sm" role="note">{PREPARING_KINDS.join('·')} 결재는 준비 중이에요</p>
      <Card i={1} className="emp-list">
        <CardHead title={BOX_LABEL[box]} right={
          <div className="toolbar">
            <Segmented small options={BOXES} value={BOX_LABEL[box]} onChange={(v) => setBox(boxOf(v))} />
            <button className="glass pill" onClick={() => setReload((n) => n + 1)} aria-label="새로 고침"><LuRefreshCw /></button>
          </div>
        } />
        {error && <p className="badge badge--red" role="alert">{error}</p>}
        {rows === null ? (
          <p className="muted code-empty">불러오는 중…</p>
        ) : rows.length === 0 ? (
          <p className="muted code-empty">문서가 없어요</p>
        ) : (
          <div className="table-wrap">
            <table className="emp-table table--cards">
              <thead><tr><th>종류</th><th>제목</th><th>신청자</th><th>단계</th><th>상신</th><th>상태</th></tr></thead>
              <tbody>
                {rows.map((d) => (
                  <tr key={d.approvalId} tabIndex={0} onClick={() => setOpenId(d.approvalId)}
                    onKeyDown={(e) => { if (e.key === 'Enter') setOpenId(d.approvalId); }}>
                    <td data-label="종류">{d.requestTypeLabel}</td>
                    <td className="table__main"><strong>{d.title}</strong></td>
                    <td data-label="신청자">{d.requester.name}</td>
                    <td className="num" data-label="단계">{d.currentStepNo ? `${d.currentStepNo}/${d.stepCount}` : `-/${d.stepCount}`}</td>
                    <td className="num" data-label="상신">{shortDateTime(d.submittedAt)}</td>
                    <td><Badge tone={STATUS_TONE[d.status]}>{STATUS_LABEL[d.status]}</Badge></td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        )}
      </Card>
      {openId !== null && (
        <DocModal api={api} formApi={formApi} approvalId={openId} canWrite={canWrite} onClose={() => setOpenId(null)} onChanged={() => { setReload((n) => n + 1); onChanged?.(); }} />
      )}
    </>
  );
}

function DocModal({ api, formApi, approvalId, canWrite, onClose, onChanged }: {
  api: ApprovalApi; formApi: FormApi; approvalId: number; canWrite: boolean; onClose: () => void; onChanged: () => void;
}) {
  const [doc, setDoc] = useState<DocDetail | null>(null);
  const [comment, setComment] = useState('');
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  // 지원 전환 중 승인·반려·회수는 서버가 막는다(#197). 버튼은 보조로 끈다.
  const blocked = useSupportBlocked();

  useEffect(() => {
    let alive = true;
    api.detail(approvalId).then((d) => { if (alive) setDoc(d); }, (e: unknown) => { if (alive) setError(errorOf(e, '문서를 불러오지 못했어요')); });
    return () => { alive = false; };
  }, [api, approvalId]);

  const act = async (run: () => Promise<DocDetail>, fallback: string) => {
    setBusy(true);
    setError(null);
    try { setDoc(await run()); setComment(''); onChanged(); } catch (e) { setError(errorOf(e, fallback)); } finally { setBusy(false); }
  };
  // 결재자 확인 칸(#294): 신청서 API 로 남기고, 돌려받은 신청서로 상세만 바꾼다(결재 단계는 그대로).
  const check = async (d: DocDetail, key: string, on: boolean) => {
    setBusy(true);
    setError(null);
    try {
      const r = await formApi.check(d.summary.requestRef, { [key]: on });
      setDoc((cur) => (cur ? { ...cur, requestDetail: r } : cur));
    } catch (e) { setError(errorOf(e, '확인 칸을 저장하지 못했어요')); } finally { setBusy(false); }
  };
  const warning = doc?.requestDetail && isOvertimeDetail(doc.requestDetail)
    ? doc.requestDetail.designatedLeaveWarning : null;
  const reject = () => {
    if (!comment.trim()) { setError('반려 사유를 입력해 주세요'); return; }
    void act(() => api.reject(approvalId, comment), '반려하지 못했어요');
  };

  return (
    <Modal open onClose={onClose} title={doc ? doc.summary.title : '결재 문서'}>
      {!doc ? (
        error ? <p className="badge badge--red" role="alert">{error}</p> : <p className="muted">불러오는 중…</p>
      ) : (
        <div className="approval-doc">
          <p className="muted">{doc.summary.requestTypeLabel} · {doc.summary.requester.name} · 상신 {shortDateTime(doc.summary.submittedAt)}{' '}
            <Badge tone={STATUS_TONE[doc.summary.status]}>{STATUS_LABEL[doc.summary.status]}</Badge></p>
          {doc.moduleOff && <p className="badge badge--amber" role="note">구독하지 않은 기능의 결재 문서라 조회만 할 수 있어요</p>}
          {isFormDetail(doc) && (
            <section aria-label="신청 내용">
              <h4>신청 내용 <span className="muted">({doc.requestDetail.formName} {doc.requestDetail.versionNo}번째 버전)</span></h4>
              <FormValuesView fields={doc.requestDetail.fields} values={doc.requestDetail.values} />
              <ApproverChecks fields={doc.requestDetail.fields} checks={doc.requestDetail.checks ?? {}} disabled={busy || !!blocked}
                onToggle={canWrite && doc.canAct ? (key, on) => void check(doc, key, on) : undefined} />
            </section>
          )}
          {doc.requestDetail && isOvertimeDetail(doc.requestDetail) && (
            <section aria-label="신청 내용">
              <h4>신청 내용</h4>
              <dl>
                <dt>근로 구분</dt><dd>{WORK_KIND_LABEL[doc.requestDetail.workKind]}</dd>
                <dt>신청 시점</dt><dd>{doc.requestDetail.post
                  ? <><Badge tone="amber">사후 신청</Badge> <span className="muted">근로를 시작한 뒤에 낸 신청이에요</span></>
                  : '사전 신청'}</dd>
                <dt>예정 시간</dt><dd>{shortDateTime(doc.requestDetail.startAt)}–{shortDateTime(doc.requestDetail.endAt)} ({hm(doc.requestDetail.plannedMinutes)})</dd>
                <dt>휴게 시간</dt><dd>{hm(doc.requestDetail.breakMinutes)}</dd>
                <dt>신청 사유</dt><dd>{doc.requestDetail.reason}</dd>
              </dl>
              {doc.requestDetail.noRecord && (
                <p className="badge badge--amber" role="note">기록 없음: 그 날 출퇴근 기록이 없어 신청 시간을 기록과 맞춰 보지 못했어요</p>
              )}
            </section>
          )}
          {isExceptionDetail(doc) && <ExceptionDetail v={doc.requestDetail} />}
          {isExceptionCancelDetail(doc) && (
            <>
              <section aria-label="취소 요청">
                <h4>취소 요청</h4>
                <dl><dt>취소 사유</dt><dd>{doc.requestDetail.reason}</dd></dl>
              </section>
              <ExceptionDetail v={doc.requestDetail.request} />
            </>
          )}
          {isTypeDetail(doc) && <TypeDetail v={doc.requestDetail} />}
          {isTypeCancelDetail(doc) && (
            <>
              <section aria-label="취소 요청">
                <h4>취소 요청</h4>
                <dl><dt>취소 사유</dt><dd>{doc.requestDetail.reason}</dd></dl>
              </section>
              <TypeDetail v={doc.requestDetail.request} />
            </>
          )}
          {doc.requestDetail && isLeaveDetail(doc.requestDetail) && (
            <section aria-label="신청 내용">
              <h4>신청 내용</h4>
              <dl>
                <dt>휴가 종류</dt><dd>{doc.requestDetail.leaveTypeName} ({UNIT_LABEL[doc.requestDetail.unit]}, {doc.requestDetail.paid ? '유급' : '무급'})</dd>
                <dt>기간</dt><dd>{doc.requestDetail.startDate} ~ {doc.requestDetail.endDate} ({daysText(doc.requestDetail.days)}일, 휴일 제외)</dd>
                <dt>신청 사유</dt><dd>{doc.requestDetail.reason ?? '-'}</dd>
                {doc.requestDetail.hasProof && !doc.moduleOff && (
                  <><dt>증빙</dt><dd><a href={proofUrl(doc.requestDetail.requestId)}>{doc.requestDetail.proofFileName ?? '내려받기'}</a></dd></>
                )}
              </dl>
              {doc.canAct && doc.requestDetail.processType === 'ANNUAL' && (
                <p className="muted">연차는 근로자가 청구한 시기에 줘야 해요. 사업 운영에 막대한 지장이 있을 때만 반려(시기 변경)할 수 있고, 반려 사유가 기록돼요 (근로기준법 제60조 제5항).</p>
              )}
            </section>
          )}
          {warning && <p className="approval-doc__warning" role="alert">{warning}</p>}
          <h4>결재선</h4>
          <ol className="approval-steps">
            {doc.steps.map((s) => (
              <li key={s.stepNo}>
                <strong>{s.stepNo}단계</strong> {s.actedBy ? s.actedBy.name : s.approvers.map((p) => p.name).join(', ') || '결재자 없음'}{' '}
                <Badge tone={s.status === 'APPROVED' ? 'green' : s.status === 'REJECTED' ? 'red' : 'neutral'}>{STEP_LABEL[s.status]}</Badge>
                {s.actedAt && <span className="muted"> {shortDateTime(s.actedAt)}</span>}
                {s.comment && <div className="muted">“{s.comment}”</div>}
              </li>
            ))}
          </ol>
          <h4>이력</h4>
          <ul className="approval-history">
            {doc.history.map((h) => (
              <li key={h.actionId}>{shortDateTime(h.actedAt)} {h.actor.name} {ACTION_LABEL[h.action]}{h.comment ? ` — ${h.comment}` : ''}</li>
            ))}
          </ul>
          {canWrite && (doc.canAct || doc.canWithdraw) && (
            <>
              {doc.canAct && (
                <label className="field">
                  <span className="field__label">{warning ? '의견 (승인·반려 시 사유 필수)' : '의견 (반려 시 필수)'}</span>
                  <textarea className="input" rows={2} maxLength={500} value={comment} onChange={(e) => setComment(e.target.value)} />
                </label>
              )}
              <Actions primary={doc.canAct && <button className="glass pill" disabled={busy || !!blocked || (!!warning && !comment.trim())} title={blocked ?? undefined} onClick={() => void act(() => api.approve(approvalId, comment), '승인하지 못했어요')}>승인</button>}>
                {doc.canWithdraw && <button className="glass pill" disabled={busy || !!blocked} title={blocked ?? undefined} onClick={() => void act(() => api.withdraw(approvalId), '회수하지 못했어요')}>회수</button>}
                {doc.canAct && <button className="glass pill" disabled={busy || !!blocked} title={blocked ?? undefined} onClick={reject}>반려</button>}
              </Actions>
              {(doc.canAct || doc.canWithdraw) && <SupportBlockedNote />}
            </>
          )}
          {error && <p className="badge badge--red" role="alert">{error}</p>}
        </div>
      )}
    </Modal>
  );
}
