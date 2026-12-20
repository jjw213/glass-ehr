import { useEffect, useState, type FormEvent } from 'react';
import { LuRefreshCw } from 'react-icons/lu';
import { CHANGE_KINDS, type ChangeKind, type ChangePage, type ChangeQuery, type ChangeValue, type MenuApi } from '../api/menus';
import { Actions, Card, CardHead } from '../components/ui';

/** 전후 JSON 을 한 줄 글로. null = 없음(추가·삭제). */
export function summarize(v: ChangeValue): string {
  if (v === null) return '-';
  if (Array.isArray(v)) return v.length === 0 ? '(없음)' : v.map((x) => (typeof x === 'object' && x !== null ? summarize(x) : String(x))).join(', ');
  if (typeof v === 'object') {
    return Object.entries(v).map(([k, x]) => `${k}: ${typeof x === 'object' && x !== null ? `[${summarize(x)}]` : x === null ? '기본' : String(x)}`).join(' · ');
  }
  return String(v);
}

const fmtTime = (iso: string) => iso.replace('T', ' ').slice(0, 19);
const errText = (e: unknown) => (e instanceof Error ? e.message : '알 수 없는 오류가 발생했어요');

/**
 * 메뉴·화면 권한·역할 변경 기록(#252, docs/menu-permission-design.md 6장). 메뉴 관리와 역할·권한 화면이 같이 쓴다.
 * 서버(GET /api/admin/menus/changes, ROLE_MANAGE)가 현재 법인 기록만 돌려준다. 기록은 지우거나 고칠 수 없다.
 */
export function MenuChangeLogPanel({ api, defaultKind = '' }: { api: MenuApi; defaultKind?: ChangeKind | '' }) {
  const [draft, setDraft] = useState({ from: '', to: '', kind: defaultKind as ChangeKind | '' });
  const [query, setQuery] = useState<ChangeQuery>({ from: '', to: '', kind: defaultKind, page: 0 });
  const [reload, setReload] = useState(0);
  const [data, setData] = useState<ChangePage | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [loading, setLoading] = useState(false);

  useEffect(() => {
    let alive = true;
    setLoading(true); setError(null);
    api.changes(query).then(
      (d) => { if (alive) setData(d); },
      (e) => { if (alive) { setData(null); setError(errText(e)); } },
    ).finally(() => { if (alive) setLoading(false); });
    return () => { alive = false; };
  }, [api, query, reload]);

  const submit = (e: FormEvent) => {
    e.preventDefault();
    if (draft.from && draft.to && draft.from > draft.to) { setError('시작 날짜가 끝 날짜보다 늦어요'); return; }
    setQuery({ ...draft, page: 0 });
  };
  const pages = data ? Math.max(1, Math.ceil(data.total / data.size)) : 1;

  return (
    <>
      <Card i={1}>
        <CardHead title="조회 조건" sub="기간을 비우면 오늘까지 최근 1년을 보여요. 한 번에 1년까지 볼 수 있어요" />
        <form className="form" onSubmit={submit} noValidate aria-label="변경 기록 조회 조건">
          <label className="field">
            <span className="field__label">시작 날짜</span>
            <input className="input" type="date" value={draft.from} onChange={(e) => setDraft({ ...draft, from: e.target.value })} />
          </label>
          <label className="field">
            <span className="field__label">끝 날짜</span>
            <input className="input" type="date" value={draft.to} onChange={(e) => setDraft({ ...draft, to: e.target.value })} />
          </label>
          <label className="field">
            <span className="field__label">종류</span>
            <select className="input" value={draft.kind} onChange={(e) => setDraft({ ...draft, kind: e.target.value as ChangeKind | '' })}>
              <option value="">전체</option>
              {(Object.keys(CHANGE_KINDS) as ChangeKind[]).map((k) => <option key={k} value={k}>{CHANGE_KINDS[k]}</option>)}
            </select>
          </label>
          <Actions primary={<button className="btn btn--primary" type="submit" disabled={loading}>조회</button>}>
            <button className="btn btn--ghost" type="button" onClick={() => setReload((n) => n + 1)} aria-label="새로 고침"><LuRefreshCw /> 새로 고침</button>
          </Actions>
        </form>
      </Card>

      <Card i={2}>
        <CardHead title="변경 기록" sub={loading ? '불러오는 중…' : data ? `${data.total}건` : undefined} />
        {error && <p className="badge badge--red" role="alert">{error}</p>}
        {data && data.items.length === 0 ? (
          <p className="muted code-empty">기록이 없어요</p>
        ) : data ? (
          <table className="code-table table--cards" aria-label="변경 기록">
            <thead>
              <tr><th>일시</th><th>바꾼 사람</th><th>종류</th><th>대상</th><th>전</th><th>후</th></tr>
            </thead>
            <tbody>
              {data.items.map((r) => (
                <tr key={r.logId}>
                  <td className="nowrap" data-label="일시">{fmtTime(r.changedAt)}</td>
                  <td data-label="바꾼 사람">{r.actorLoginId} <span className="muted sm">({r.actorEnterCd})</span></td>
                  <td data-label="종류">{CHANGE_KINDS[r.targetKind] ?? r.targetKind}</td>
                  <td data-label="대상">{r.targetKey}</td>
                  <td data-label="전">{summarize(r.before)}</td>
                  <td data-label="후">{summarize(r.after)}</td>
                </tr>
              ))}
            </tbody>
          </table>
        ) : null}
        {data && data.total > data.size && (
          <Actions>
            <span className="muted sm">{query.page + 1} / {pages}</span>
            <button className="btn btn--ghost" disabled={query.page === 0 || loading} onClick={() => setQuery({ ...query, page: query.page - 1 })}>이전</button>
            <button className="btn btn--ghost" disabled={query.page + 1 >= pages || loading} onClick={() => setQuery({ ...query, page: query.page + 1 })}>다음</button>
          </Actions>
        )}
      </Card>
    </>
  );
}
