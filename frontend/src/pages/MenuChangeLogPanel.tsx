import { useEffect, useState, type FormEvent } from 'react';
import { LuRefreshCw } from 'react-icons/lu';
import { CHANGE_KINDS, type ChangeKind, type ChangePage, type ChangeQuery, type ChangeValue, type MenuApi } from '../api/menus';
import { Actions, Card, CardHead, DateField } from '../components/ui';
import { NAV } from '../nav';

/** 전후 JSON 을 한 줄 글로. null = 없음(추가·삭제). */
export function summarize(v: ChangeValue): string {
  if (v === null) return '-';
  if (Array.isArray(v)) return v.length === 0 ? '(없음)' : v.map((x) => (typeof x === 'object' && x !== null ? summarize(x) : String(x))).join(', ');
  if (typeof v === 'object') {
    return Object.entries(v).map(([k, x]) => `${k}: ${typeof x === 'object' && x !== null ? `[${summarize(x)}]` : x === null ? '기본' : String(x)}`).join(' · ');
  }
  return String(v);
}

interface GroupOrder { groupId: number; screenIds: string[] }
const isOrder = (v: unknown): v is GroupOrder[] =>
  Array.isArray(v) && (v as unknown[]).every((x) => {
    const o = x as Partial<GroupOrder> | null;
    return typeof o === 'object' && o !== null && typeof o.groupId === 'number' && Array.isArray(o.screenIds);
  });
const screenName = (id: string) => NAV.find((n) => n.id === id)?.label ?? id;

/** 두 목록에서 앞뒤로 같은 부분을 뺀, 실제로 달라진 구간. */
function changedSpan<T>(a: T[], b: T[]): [T[], T[]] {
  let s = 0;
  while (s < a.length && s < b.length && a[s] === b[s]) s += 1;
  let e = 0;
  while (e < a.length - s && e < b.length - s && a[a.length - 1 - e] === b[b.length - 1 - e]) e += 1;
  return [a.slice(s, a.length - e), b.slice(s, b.length - e)];
}

/** 메뉴 순서 전후에서 달라진 곳만 화면 이름으로. 서버는 전체 순서를 남기므로 그대로 보이면 길고 읽기 어렵다. */
export function summarizeOrder(before: ChangeValue, after: ChangeValue, groupName: (id: number) => string): [string, string] | null {
  if (!isOrder(before) || !isOrder(after)) return null;
  const lines: [string, string][] = [];
  const text = (names: string[]) => (names.length ? names.join(' › ') : '(없음)');
  const [gb, ga] = changedSpan(before.map((g) => g.groupId), after.map((g) => g.groupId));
  if (gb.length || ga.length) lines.push([`대메뉴: ${text(gb.map(groupName))}`, `대메뉴: ${text(ga.map(groupName))}`]);
  for (const g of after) {
    const [sb, sa] = changedSpan(before.find((x) => x.groupId === g.groupId)?.screenIds ?? [], g.screenIds);
    if (sb.length || sa.length) lines.push([`${groupName(g.groupId)}: ${text(sb.map(screenName))}`, `${groupName(g.groupId)}: ${text(sa.map(screenName))}`]);
  }
  if (!lines.length) return ['바뀐 순서 없음', '바뀐 순서 없음'];
  return [lines.map((l) => l[0]).join(' / '), lines.map((l) => l[1]).join(' / ')];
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
  const [groupNames, setGroupNames] = useState<Record<number, string>>({});

  useEffect(() => {
    let alive = true;
    setLoading(true); setError(null);
    api.changes(query).then(
      (d) => { if (alive) setData(d); },
      (e) => { if (alive) { setData(null); setError(errText(e)); } },
    ).finally(() => { if (alive) setLoading(false); });
    return () => { alive = false; };
  }, [api, query, reload]);

  // 순서 기록에는 대메뉴 번호만 있어 지금 이름을 찾아 쓴다. 지워졌거나 못 읽으면 번호로 보인다.
  const hasOrder = data?.items.some((r) => r.targetKind === 'MENU_ORDER') ?? false;
  useEffect(() => {
    if (!hasOrder) return;
    let alive = true;
    api.admin().then(
      (m) => { if (alive) setGroupNames(Object.fromEntries(m.groups.map((g) => [g.groupId, g.name]))); },
      () => { /* 이름 없이 번호로 보인다 */ },
    );
    return () => { alive = false; };
  }, [api, hasOrder]);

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
        <form className="form form--filters" onSubmit={submit} aria-label="변경 기록 조회 조건">
          <label className="field">
            <span className="field__label">시작 날짜</span>
            <DateField aria-label="시작 날짜" value={draft.from} onChange={(v) => setDraft({ ...draft, from: v })} />
          </label>
          <label className="field">
            <span className="field__label">끝 날짜</span>
            <DateField aria-label="끝 날짜" value={draft.to} onChange={(v) => setDraft({ ...draft, to: v })} />
          </label>
          <label className="field">
            <span className="field__label">종류</span>
            <select className="input" value={draft.kind} onChange={(e) => setDraft({ ...draft, kind: e.target.value as ChangeKind | '' })}>
              <option value="">전체</option>
              {(Object.keys(CHANGE_KINDS) as ChangeKind[]).map((k) => <option key={k} value={k}>{CHANGE_KINDS[k]}</option>)}
            </select>
          </label>
          <Actions queryPrimary primary={<button className="btn btn--primary" type="submit" disabled={loading}>조회</button>}>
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
              {data.items.map((r) => {
                const order = r.targetKind === 'MENU_ORDER' ? summarizeOrder(r.before, r.after, (id) => groupNames[id] ?? `대메뉴 ${id}`) : null;
                return (
                <tr key={r.logId}>
                  <td className="nowrap table__main" data-label="일시">{fmtTime(r.changedAt)}</td>
                  <td data-label="바꾼 사람">{r.actorLoginId} <span className="muted sm">({r.actorEnterCd})</span></td>
                  <td data-label="종류">{CHANGE_KINDS[r.targetKind] ?? r.targetKind}</td>
                  <td data-label="대상">{order ? '전체' : r.targetKey}</td>
                  <td data-label="전">{order ? order[0] : summarize(r.before)}</td>
                  <td data-label="후">{order ? order[1] : summarize(r.after)}</td>
                </tr>
                );
              })}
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
