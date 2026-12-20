import { useCallback, useEffect, useMemo, useState, type DragEvent } from 'react';
import { LuArrowDown, LuArrowUp, LuGripVertical, LuShieldAlert, LuTrash2 } from 'react-icons/lu';
import {
  ITEM_LABEL_MAX, ITEM_SHORT_MAX, GROUP_NAME_MAX, menuApi, validateGroupName,
  type AdminMenu, type AdminMenuItem, type MenuApi,
} from '../api/menus';
import { canManageRoles, DEFAULT_GROUP_ICON, MODULES } from '../nav';
import { useData, useStore } from '../state/store';
import { Actions, Badge, Card, CardHead, Modal, PageHead, Segmented, Toggle, cx } from '../components/ui';
import { MenuChangeLogPanel } from './MenuChangeLogPanel';

/**
 * 시스템관리 > 메뉴 관리(#246, docs/menu-permission-design.md 2장). 코드에 있는 화면(nav.ts)의 배치·이름·숨김만 바꾼다.
 * 고친 내용은 화면 안 초안에만 두고, 미리보기로 확인한 뒤 저장할 때 확인 창을 거쳐 서버에 보낸다.
 * 권한 검사는 서버(ROLE_MANAGE)가 기준이고 여기서 막는 것은 보조다.
 */
export function MenusPage() {
  const { toast, refreshMenu } = useStore();
  const { me } = useData();
  if (!canManageRoles(me.permissions)) {
    return (
      <>
        <PageHead title="메뉴 관리" />
        <Card i={1}>
          <CardHead title="그룹 관리자만 볼 수 있어요" sub="메뉴는 역할·권한을 관리하는 계정으로 바꿔요" right={<LuShieldAlert className="muted" />} />
        </Card>
      </>
    );
  }
  return <MenuManager api={menuApi} toast={toast} onSaved={refreshMenu} />;
}

interface DraftGroup { key: string; groupId: number | null; name: string; iconKey: string | null; items: AdminMenuItem[] }

const toDraft = (m: AdminMenu): DraftGroup[] =>
  m.groups.map((g) => ({ key: `g${g.groupId}`, groupId: g.groupId, name: g.name, iconKey: g.iconKey, items: g.items }));
const blank = (v: string | null) => (v == null || !v.trim() ? null : v.trim());
const itemChanged = (a: AdminMenuItem, b: AdminMenuItem) =>
  blank(a.customLabel) !== blank(b.customLabel) || blank(a.customShortLabel) !== blank(b.customShortLabel) || a.hidden !== b.hidden;
const orderSig = (gs: { groupId: number | null; items: AdminMenuItem[] }[]) =>
  gs.map((g) => `${g.groupId}:${g.items.map((i) => i.screenId).join(',')}`).join('|');
const groupIcon = (iconKey: string | null) => MODULES.find((m) => m.id === iconKey)?.icon ?? DEFAULT_GROUP_ICON;
const errText = (e: unknown) => (e instanceof Error ? e.message : '알 수 없는 오류가 발생했어요');

/** 저장할 변경 요약(확인 창·저장 버튼 표시용). */
interface Changes { added: DraftGroup[]; renamed: DraftGroup[]; removed: AdminMenu['groups']; items: AdminMenuItem[]; order: boolean; count: number }

function diff(base: AdminMenu, draft: DraftGroup[]): Changes {
  const baseItems = new Map(base.groups.flatMap((g) => g.items).map((i) => [i.screenId, i]));
  const added = draft.filter((g) => g.groupId == null);
  const renamed = draft.filter((g) => g.groupId != null && base.groups.find((b) => b.groupId === g.groupId)?.name !== g.name.trim());
  const removed = base.groups.filter((b) => !draft.some((g) => g.groupId === b.groupId));
  const items = draft.flatMap((g) => g.items).filter((i) => itemChanged(i, baseItems.get(i.screenId)!));
  const order = orderSig(draft) !== orderSig(base.groups);
  return { added, renamed, removed, items, order, count: added.length + renamed.length + removed.length + items.length + (order ? 1 : 0) };
}

const label = (i: AdminMenuItem) => blank(i.customLabel) ?? i.defaultLabel;

/** 화면 본문. 스토어 없이 api·toast 만 받아서 테스트할 수 있다. onSaved: 저장 뒤 내 메뉴 다시 받기. */
export function MenuManager({ api, toast, onSaved }: { api: MenuApi; toast: (text: string) => void; onSaved?: () => void }) {
  const [base, setBase] = useState<AdminMenu | null>(null);
  const [draft, setDraft] = useState<DraftGroup[]>([]);
  const [tab, setTab] = useState<'편집' | '미리보기' | '변경 기록'>('편집');
  const [newName, setNewName] = useState('');
  const [confirm, setConfirm] = useState(false);
  const [saving, setSaving] = useState(false);
  const [dragging, setDragging] = useState<string | null>(null);
  const [seq, setSeq] = useState(0);

  const reset = useCallback((m: AdminMenu) => { setBase(m); setDraft(toDraft(m)); }, []);
  const load = useCallback(() => api.admin().then(reset, (e) => toast(errText(e))), [api, reset, toast]);
  useEffect(() => { void load(); }, [load]);

  const changes = useMemo(() => (base ? diff(base, draft) : null), [base, draft]);
  const nameError = useMemo(() => {
    for (const g of draft) {
      const err = validateGroupName(g.name);
      if (err) return `${g.name || '이름 없는 대메뉴'}: ${err}`;
    }
    const names = draft.map((g) => g.name.trim());
    return names.some((n, i) => names.indexOf(n) !== i) ? '같은 이름의 대메뉴가 있어요' : null;
  }, [draft]);

  const closeConfirm = useCallback(() => setConfirm(false), []);

  if (!base || !changes) return <PageHead title="메뉴 관리" sub="불러오는 중…" />;

  const patchGroup = (key: string, p: Partial<DraftGroup>) => setDraft((d) => d.map((g) => (g.key === key ? { ...g, ...p } : g)));
  const patchItem = (screenId: string, p: Partial<AdminMenuItem>) =>
    setDraft((d) => d.map((g) => ({ ...g, items: g.items.map((i) => (i.screenId === screenId ? { ...i, ...p } : i)) })));

  /** 화면을 toKey 대메뉴의 index 자리로 옮긴다(index 생략 = 끝). */
  const moveItem = (screenId: string, toKey: string, index?: number) => setDraft((d) => {
    const from = d.find((g) => g.items.some((i) => i.screenId === screenId));
    if (!from) return d;
    const fromIndex = from.items.findIndex((i) => i.screenId === screenId);
    const item = from.items[fromIndex];
    const removed = d.map((g) => (g.key === from.key ? { ...g, items: g.items.filter((i) => i.screenId !== screenId) } : g));
    return removed.map((g) => {
      if (g.key !== toKey) return g;
      let at = index ?? g.items.length;
      if (g.key === from.key && index != null && fromIndex < index) at -= 1;
      const items = [...g.items];
      items.splice(Math.max(0, Math.min(at, items.length)), 0, item);
      return { ...g, items };
    });
  });
  const moveGroup = (key: string, delta: number) => setDraft((d) => {
    const i = d.findIndex((g) => g.key === key);
    const j = i + delta;
    if (i < 0 || j < 0 || j >= d.length) return d;
    const next = [...d];
    [next[i], next[j]] = [next[j], next[i]];
    return next;
  });

  const addGroup = () => {
    const err = validateGroupName(newName);
    if (err) { toast(err); return; }
    if (draft.some((g) => g.name.trim() === newName.trim())) { toast('같은 이름의 대메뉴가 이미 있어요'); return; }
    setDraft((d) => [...d, { key: `new${seq}`, groupId: null, name: newName.trim(), iconKey: null, items: [] }]);
    setSeq((n) => n + 1);
    setNewName('');
  };

  const save = async () => {
    setSaving(true);
    try {
      let tree = base;
      const ids = new Map<string, number>(draft.filter((g) => g.groupId != null).map((g) => [g.key, g.groupId!]));
      // 기존 이름을 먼저 비운다. 교환 상대나 삭제 예정 그룹이 이름을 쓰고 있으면 잠시 옮긴다.
      const reserved = new Set([...base.groups.map((g) => g.name), ...draft.map((g) => g.name.trim())]);
      let serial = 0;
      for (const g of [...changes.renamed, ...changes.added]) {
        const name = g.name.trim();
        const owner = tree.groups.find((x) => x.name === name);
        if (owner) {
          let temporary = `임시 대메뉴 ${++serial}`;
          while (reserved.has(temporary)) temporary = `임시 대메뉴 ${++serial}`;
          tree = await api.renameGroup(owner.groupId, temporary);
        }
        if (g.groupId != null) {
          tree = await api.renameGroup(g.groupId, name);
        } else {
          tree = await api.addGroup(name);
          const made = tree.groups.find((x) => x.name === name);
          if (made) ids.set(g.key, made.groupId);
        }
      }
      // 전체 순서에는 삭제할 빈 대메뉴도 포함해야 한다.
      if (changes.order || changes.added.length > 0) {
        tree = await api.reorder([
          ...draft.map((g) => ({ groupId: ids.get(g.key)!, screenIds: g.items.map((i) => i.screenId) })),
          ...changes.removed.map((g) => ({ groupId: g.groupId, screenIds: [] })),
        ]);
      }
      for (const g of changes.removed) tree = await api.removeGroup(g.groupId);
      for (const i of changes.items) {
        tree = await api.updateItem(i.screenId, { label: blank(i.customLabel), shortLabel: blank(i.customShortLabel), hidden: i.hidden });
      }
      reset(tree);
      setConfirm(false);
      toast('메뉴를 저장했어요. 다른 사용자는 새로 고치거나 다시 로그인하면 바뀐 메뉴를 봐요');
    } catch (e) {
      toast(errText(e));
      setConfirm(false);
      await load();
    } finally {
      setSaving(false);
      onSaved?.();
    }
  };

  const onDragStart = (screenId: string) => (e: DragEvent) => {
    setDragging(screenId);
    e.dataTransfer?.setData('text/plain', screenId);
  };
  const dropOn = (toKey: string, index?: number) => (e: DragEvent) => {
    e.preventDefault();
    e.stopPropagation();
    if (dragging) moveItem(dragging, toKey, index);
    setDragging(null);
  };
  const allowDrop = (e: DragEvent) => e.preventDefault();

  return (
    <>
      <PageHead
        title="메뉴 관리"
        sub="코드에 있는 화면의 대메뉴·순서·이름·숨김을 바꿔요. 저장하기 전까지는 이 화면에서만 바뀌어요"
        right={(
          <Actions
            primary={<button className="btn btn--primary" disabled={changes.count === 0 || !!nameError || saving} onClick={() => setConfirm(true)}>저장{changes.count > 0 ? ` (${changes.count})` : ''}</button>}
          >
            <button className="btn btn--ghost" disabled={changes.count === 0 || saving} onClick={() => reset(base)}>되돌리기</button>
          </Actions>
        )}
      />
      <div className="section-stack">
        <Segmented label="메뉴 관리 보기" options={['편집', '미리보기', '변경 기록'] as const} value={tab} onChange={setTab} />
        {nameError && <p className="badge badge--red" role="alert">{nameError}</p>}

        {tab === '변경 기록' ? (
          <MenuChangeLogPanel api={api} />
        ) : tab === '미리보기' ? (
          <Card i={1}>
            <CardHead title="저장하면 보일 메뉴" sub="숨긴 화면·구독하지 않은 기능은 빠져요. 사용자마다 역할에 맞는 화면만 보여요" />
            <div className="menu-preview" aria-label="메뉴 미리보기">
              {draft.map((g) => ({ g, items: g.items.filter((i) => !i.hidden && i.moduleEnabled) })).filter((x) => x.items.length > 0).map(({ g, items }) => {
                const Icon = groupIcon(g.iconKey);
                return (
                  <section key={g.key} className="menu-preview__group" aria-label={`${g.name.trim()} 미리보기`}>
                    <h4><Icon /> {g.name.trim()}</h4>
                    <ul>{items.map((i) => <li key={i.screenId}>{label(i)}</li>)}</ul>
                  </section>
                );
              })}
            </div>
          </Card>
        ) : (
          <>
            <Card i={1}>
              <div className="menu-add">
                <input
                  className="input" aria-label="새 대메뉴 이름" placeholder="새 대메뉴 이름" maxLength={GROUP_NAME_MAX}
                  value={newName} onChange={(e) => setNewName(e.target.value)}
                  onKeyDown={(e) => { if (e.key === 'Enter') addGroup(); }}
                />
                <Actions><button className="btn btn--ghost" onClick={addGroup}>대메뉴 추가</button></Actions>
              </div>
              <p className="muted sm">화면은 끌어서 다른 대메뉴나 순서로 옮겨요. 휴대폰에서는 화살표와 대메뉴 고르기로 옮겨요.</p>
            </Card>
            {draft.map((g, gi) => {
              const Icon = groupIcon(g.iconKey);
              return (
                <Card key={g.key} i={2} className="menu-group">
                  <div className="menu-group__head">
                    <Icon aria-hidden className="menu-group__icon" />
                    <input
                      className="input" aria-label={`${g.name} 대메뉴 이름`} maxLength={GROUP_NAME_MAX}
                      value={g.name} onChange={(e) => patchGroup(g.key, { name: e.target.value })}
                    />
                    <Actions>
                      <button className="btn btn--ghost icon-only" aria-label={`${g.name} 위로`} disabled={gi === 0} onClick={() => moveGroup(g.key, -1)}><LuArrowUp /></button>
                      <button className="btn btn--ghost icon-only" aria-label={`${g.name} 아래로`} disabled={gi === draft.length - 1} onClick={() => moveGroup(g.key, 1)}><LuArrowDown /></button>
                      <button
                        className="btn btn--ghost icon-only" aria-label={`${g.name} 대메뉴 삭제`} disabled={g.items.length > 0}
                        title={g.items.length > 0 ? '화면이 들어 있는 대메뉴는 지울 수 없어요. 화면을 먼저 옮겨 주세요' : undefined}
                        onClick={() => setDraft((d) => d.filter((x) => x.key !== g.key))}
                      ><LuTrash2 /></button>
                    </Actions>
                  </div>
                  <ul className="menu-items" aria-label={`${g.name} 화면`} onDragOver={allowDrop} onDrop={dropOn(g.key)}>
                    {g.items.length === 0 && <li className="muted sm menu-items__empty">화면을 여기로 끌어 놓으세요</li>}
                    {g.items.map((i, ii) => (
                      <li
                        key={i.screenId}
                        className={cx('menu-item', !i.moduleEnabled && 'menu-item--off', i.hidden && 'menu-item--hidden', dragging === i.screenId && 'dragging')}
                        draggable onDragStart={onDragStart(i.screenId)} onDragEnd={() => setDragging(null)}
                        onDragOver={allowDrop} onDrop={dropOn(g.key, ii)}
                        data-screen={i.screenId}
                      >
                        <LuGripVertical aria-hidden className="menu-item__grip" />
                        <div className="menu-item__names">
                          <input
                            className="input" aria-label={`${i.defaultLabel} 이름`} placeholder={i.defaultLabel} maxLength={ITEM_LABEL_MAX}
                            value={i.customLabel ?? ''} onChange={(e) => patchItem(i.screenId, { customLabel: e.target.value })}
                          />
                          <input
                            className="input" aria-label={`${i.defaultLabel} 짧은 이름`} placeholder={i.defaultShortLabel} maxLength={ITEM_SHORT_MAX}
                            value={i.customShortLabel ?? ''} onChange={(e) => patchItem(i.screenId, { customShortLabel: e.target.value })}
                          />
                        </div>
                        <div className="menu-item__tags">
                          {!i.moduleEnabled && <Badge>구독하지 않은 기능</Badge>}
                          {i.required && <Badge tone="blue">필수</Badge>}
                          {i.hidden && <Badge tone="amber">숨김</Badge>}
                        </div>
                        <Actions className="menu-item__actions">
                          <select
                            className="input" aria-label={`${i.defaultLabel} 대메뉴 옮기기`} value={g.key}
                            onChange={(e) => moveItem(i.screenId, e.target.value)}
                          >
                            {draft.map((x) => <option key={x.key} value={x.key}>{x.name || '(이름 없음)'}</option>)}
                          </select>
                          <button className="btn btn--ghost icon-only" aria-label={`${i.defaultLabel} 위로`} disabled={ii === 0} onClick={() => moveItem(i.screenId, g.key, ii - 1)}><LuArrowUp /></button>
                          <button className="btn btn--ghost icon-only" aria-label={`${i.defaultLabel} 아래로`} disabled={ii === g.items.length - 1} onClick={() => moveItem(i.screenId, g.key, ii + 2)}><LuArrowDown /></button>
                          {/* 필수 화면(홈·설정·역할·권한·메뉴 관리)은 숨김 버튼이 없다(설계 2장, 서버도 400) */}
                          {!i.required && <Toggle checked={!i.hidden} onChange={(v) => patchItem(i.screenId, { hidden: !v })} label={`${i.defaultLabel} 보이기`} />}
                        </Actions>
                      </li>
                    ))}
                  </ul>
                </Card>
              );
            })}
          </>
        )}
      </div>

      <Modal open={confirm} onClose={closeConfirm} title="메뉴를 저장할까요?">
        <div className="section-stack">
          <ul className="muted" aria-label="저장할 변경">
            {changes.added.length > 0 && <li>대메뉴 추가 {changes.added.length}개: {changes.added.map((g) => g.name.trim()).join(', ')}</li>}
            {changes.renamed.length > 0 && <li>대메뉴 이름 변경 {changes.renamed.length}개</li>}
            {changes.removed.length > 0 && <li>대메뉴 삭제 {changes.removed.length}개: {changes.removed.map((g) => g.name).join(', ')}</li>}
            {changes.order && <li>대메뉴·화면 순서 변경</li>}
            {changes.items.length > 0 && <li>화면 이름·숨김 변경 {changes.items.length}개: {changes.items.map(label).join(', ')}</li>}
          </ul>
          <p className="sm">이 법인의 모든 사용자 메뉴가 바뀌어요. 숨긴 화면은 메뉴에서 빠져요.</p>
          <Actions primary={<button className="btn btn--primary" disabled={saving} onClick={() => void save()}>{saving ? '저장 중…' : '저장'}</button>}>
            <button className="btn btn--ghost" disabled={saving} onClick={closeConfirm}>취소</button>
          </Actions>
        </div>
      </Modal>
    </>
  );
}
