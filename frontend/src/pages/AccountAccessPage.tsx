import { useCallback, useEffect, useRef, useState, type FormEvent } from 'react';
import { LuHistory, LuUserCheck } from 'react-icons/lu';
import { Actions, Badge, Card, CardHead, DateField } from '../components/ui';
import {
  ACTION_RESULT_LABEL, END_REASON_LABEL, supportLoginApi,
  type SupportDetail, type SupportLoginApi, type SupportSearchQuery, type SupportSession, type SupportSessionPage,
} from '../api/supportLogin';
import { ITEM_LABEL, ACTION_LABEL, labelOf } from '../api/privacyLogs';
import { useSupportBlocked } from '../state/support';

/**
 * 지원 전환 기록 화면(#199, docs/support-login-design.md 5.4).
 * - 대상자: 설정 > 내 계정 아래 "계정 접속 기록" — 내가 대상자인 전환만(서버가 subject = 세션 사용자로 거른다).
 * - 관리자: 개인정보 조회 로그 > "지원 전환" 탭 — 현재 법인 전체(PRIVACY_LOG_READ).
 * 작업 요약은 서버가 마스킹해 저장한 값만 보여 준다.
 */

const fmtTime = (iso: string | null) => (iso ? iso.replace('T', ' ').slice(0, 19) : '');

function endLabel(s: SupportSession) {
  return s.endedAt ? `${fmtTime(s.endedAt)} (${labelOf(END_REASON_LABEL, s.endReason ?? '')})` : '진행 중';
}

/** 전환 한 번의 작업 기록(데이터 변경·민감정보 열람). */
export function SupportDetailView({ detail }: { detail: SupportDetail }) {
  const { session: s, actions, accesses } = detail;
  return (
    <div className="support-detail" aria-label={`전환 ${s.supportId} 작업 기록`}>
      <p className="sm">
        <strong>{s.actorName}</strong>({s.actorLoginId}) → <strong>{s.subjectName}</strong>({s.subjectLoginId}) · {fmtTime(s.startedAt)} ~ {endLabel(s)}
      </p>
      <p className="muted sm">사유: {s.reason}</p>
      <h4>데이터 변경 ({actions.length}건)</h4>
      {actions.length === 0 ? <p className="muted sm">변경한 데이터가 없어요</p> : (
        <div className="table-wrap">
          <table className="code-table table--cards">
            <thead><tr><th>일시</th><th>요청</th><th className="hide-sm">대상</th><th>결과</th><th>요약</th></tr></thead>
            <tbody>
              {actions.map((a, i) => (
                <tr key={`${a.actedAt}-${i}`}>
                  <td className="nowrap table__main" data-label="일시">{fmtTime(a.actedAt)}</td>
                  <td data-label="요청">{a.httpMethod} {a.apiPattern}</td>
                  <td className="hide-sm" data-label="대상">{a.targetType ?? ''}{a.targetId ? ` ${a.targetId}` : ''}</td>
                  <td data-label="결과"><Badge tone={a.result === 'SUCCESS' ? 'green' : a.result === 'BLOCKED' ? 'amber' : 'red'}>{labelOf(ACTION_RESULT_LABEL, a.result)}</Badge></td>
                  <td className="sm" data-label="요약">{a.changeSummary ?? ''}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
      <h4>개인정보 열람 ({accesses.length}건)</h4>
      {accesses.length === 0 ? <p className="muted sm">열람한 개인정보가 없어요</p> : (
        <div className="table-wrap">
          <table className="code-table table--cards">
            <thead><tr><th>일시</th><th>항목</th><th>행위</th><th>대상 사원</th></tr></thead>
            <tbody>
              {accesses.map((a, i) => (
                <tr key={`${a.accessedAt}-${i}`}>
                  <td className="nowrap table__main" data-label="일시">{fmtTime(a.accessedAt)}</td>
                  <td data-label="항목">{labelOf(ITEM_LABEL, a.item)}</td>
                  <td data-label="행위">{labelOf(ACTION_LABEL, a.action)}</td>
                  <td data-label="대상 사원">{a.targetEmpId ?? '-'}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
    </div>
  );
}

/** 목록 + 고른 전환의 상세. */
function SessionList({ rows, loadDetail, showSubject }: {
  rows: SupportSession[]; loadDetail: (id: number) => Promise<SupportDetail>; showSubject: boolean;
}) {
  const [open, setOpen] = useState<number | null>(null);
  const [detail, setDetail] = useState<SupportDetail | null>(null);
  const [error, setError] = useState<string | null>(null);
  const requestId = useRef(0);

  const toggle = async (id: number) => {
    const currentRequest = ++requestId.current;
    if (open === id) { setOpen(null); setDetail(null); setError(null); return; }
    setOpen(id);
    setDetail(null);
    setError(null);
    try {
      const nextDetail = await loadDetail(id);
      if (requestId.current === currentRequest) setDetail(nextDetail);
    } catch (e) {
      if (requestId.current === currentRequest) setError(e instanceof Error ? e.message : '작업 기록을 불러오지 못했어요');
    }
  };

  if (rows.length === 0) return <p className="muted code-empty">전환 기록이 없어요</p>;
  return (
    <>
      <div className="table-wrap">
        <table className="code-table table--cards">
          <thead>
            <tr><th>시작</th><th>관리자</th>{showSubject && <th>대상자</th>}<th>사유</th><th className="hide-sm">종료</th><th /></tr>
          </thead>
          <tbody>
            {rows.map((s) => (
              <tr key={s.supportId}>
                <td className="nowrap table__main" data-label="시작">{fmtTime(s.startedAt)}</td>
                <td data-label="관리자">{s.actorName} <span className="muted sm">{s.actorLoginId}</span></td>
                {showSubject && <td data-label="대상자">{s.subjectName} <span className="muted sm">{s.subjectLoginId}</span></td>}
                <td data-label="사유">{s.reason}</td>
                <td className="hide-sm" data-label="종료">{endLabel(s)}</td>
                <td className="code-table__actions btn-row"><button className="btn btn--ghost" type="button" aria-expanded={open === s.supportId} onClick={() => void toggle(s.supportId)}>작업 기록</button></td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>
      {error && <p className="badge badge--red" role="alert">{error}</p>}
      {detail && <SupportDetailView detail={detail} />}
    </>
  );
}

/** 대상자: 설정 > 계정 접속 기록. 전환 중에는 서버가 막으므로(3.1) 부르지 않고 안내만 한다. */
export function MyAccountAccess({ api = supportLoginApi }: { api?: Pick<SupportLoginApi, 'mine' | 'myDetail'> }) {
  const blocked = useSupportBlocked();
  const [rows, setRows] = useState<SupportSession[] | null>(null);
  const [error, setError] = useState<string | null>(null);

  useEffect(() => {
    if (blocked) return;
    let alive = true;
    api.mine().then((r) => { if (alive) setRows(r); }, (e: unknown) => { if (alive) setError(e instanceof Error ? e.message : '기록을 불러오지 못했어요'); });
    return () => { alive = false; };
  }, [api, blocked]);

  return (
    <Card i={4} className="span-3">
      <CardHead title="계정 접속 기록" sub="관리자가 지원을 위해 내 화면으로 전환한 기록과 그때 한 작업이에요" right={<LuHistory className="muted" />} />
      {blocked ? <p className="muted sm" role="note">{blocked}</p> : (
        <>
          {error && <p className="badge badge--red" role="alert">{error}</p>}
          {rows && <SessionList rows={rows} loadDetail={(id) => api.myDetail(id)} showSubject={false} />}
        </>
      )}
    </Card>
  );
}

/** 관리자: 법인 전체 전환 기록(PRIVACY_LOG_READ). 개인정보 조회 로그 화면의 "지원 전환" 탭. */
export function SupportLoginLogViewer({ api = supportLoginApi, from, to }: {
  api?: Pick<SupportLoginApi, 'search' | 'detail'>; from: string; to: string;
}) {
  const [draft, setDraft] = useState<SupportSearchQuery>({ from, to, actorLoginId: '', subjectLoginId: '' });
  const [query, setQuery] = useState<SupportSearchQuery>(draft);
  const [page, setPage] = useState<SupportSessionPage | null>(null);
  const [error, setError] = useState<string | null>(null);

  const load = useCallback(async (q: SupportSearchQuery, alive: () => boolean) => {
    setError(null);
    try { const p = await api.search(q); if (alive()) setPage(p); } catch (e) {
      if (alive()) { setPage(null); setError(e instanceof Error ? e.message : '기록을 불러오지 못했어요'); }
    }
  }, [api]);

  useEffect(() => {
    let alive = true;
    void load(query, () => alive);
    return () => { alive = false; };
  }, [load, query]);

  const submit = (e: FormEvent) => {
    e.preventDefault();
    if (draft.from && draft.to && draft.from > draft.to) { setError('끝 날짜가 시작 날짜보다 빨라요'); return; }
    setQuery({ ...draft });
  };
  const set = (k: keyof SupportSearchQuery) => (e: { target: { value: string } }) => setDraft((d) => ({ ...d, [k]: e.target.value }));

  return (
    <>
      <Card i={1}>
        <CardHead title="지원 전환 조회 조건" sub="관리자가 사용자 화면으로 전환한 기록이에요" right={<LuUserCheck className="muted" />} />
        <form className="form form--filters" onSubmit={submit} aria-label="지원 전환 조회 조건">
          <label className="field"><span className="field__label">시작 날짜</span><DateField aria-label="시작 날짜" value={draft.from} onChange={(v) => setDraft((d) => ({ ...d, from: v }))} /></label>
          <label className="field"><span className="field__label">끝 날짜</span><DateField aria-label="끝 날짜" value={draft.to} onChange={(v) => setDraft((d) => ({ ...d, to: v }))} /></label>
          <label className="field"><span className="field__label">관리자(로그인 아이디)</span><input className="input" value={draft.actorLoginId} onChange={set('actorLoginId')} maxLength={50} autoComplete="off" /></label>
          <label className="field"><span className="field__label">대상자(로그인 아이디)</span><input className="input" value={draft.subjectLoginId} onChange={set('subjectLoginId')} maxLength={50} autoComplete="off" /></label>
          <Actions queryPrimary primary={<button className="btn btn--primary" type="submit">조회</button>} />
        </form>
      </Card>
      <Card i={2}>
        <CardHead title="전환 기록" sub={page ? `${page.rows.length}건${page.truncated ? ' (최근 일부만 표시)' : ''}` : undefined} />
        {error && <p className="badge badge--red" role="alert">{error}</p>}
        {page && (
          <SessionList
            key={`${query.from}|${query.to}|${query.actorLoginId}|${query.subjectLoginId}`}
            rows={page.rows}
            loadDetail={(id) => api.detail(id)}
            showSubject
          />
        )}
      </Card>
    </>
  );
}
