/**
 * 메뉴 API(#245 서버, #246 화면). 백엔드: MenuController(`GET /api/menu`), MenuAdminController(`/api/admin/menus`, ROLE_MANAGE).
 * 법인은 세션의 현재 법인(요청에 넣지 않는다). 화면 = nav.ts 의 페이지 하나이고 메뉴 관리는 배치·이름·숨김만 바꾼다
 * (docs/menu-permission-design.md 2장·3.3).
 */
import { call } from './http';
import { ApiError } from './types';
import { MODULES, NAV } from '../nav';

/** 내 메뉴의 화면. label·shortLabel 은 법인이 바꾼 이름이 있으면 그것, 없으면 코드 기본 이름. */
export interface MenuItemView { screenId: string; label: string; shortLabel: string }
/** groupId 는 법인 행이 아직 없으면 null. iconKey null = 새 대메뉴(기본 아이콘). */
export interface MenuGroupView { groupId: number | null; name: string; iconKey: string | null; items: MenuItemView[] }
/** 로그인 사용자의 메뉴: 숨긴 화면·꺼진 모듈의 화면·빈 대메뉴는 서버가 뺀다. navGroupsFor에서 로그인 사용자의 화면 조회 권한도 확인한다. */
export interface MyMenu { groups: MenuGroupView[] }

/** 메뉴 관리용 화면. customLabel·customShortLabel 은 법인이 바꾼 이름(없으면 null). */
export interface AdminMenuItem {
  screenId: string; label: string; shortLabel: string; customLabel: string | null; customShortLabel: string | null;
  defaultLabel: string; defaultShortLabel: string; module: string; moduleEnabled: boolean; hidden: boolean; required: boolean;
}
export interface AdminMenuGroup { groupId: number; name: string; iconKey: string | null; items: AdminMenuItem[] }
export interface AdminMenu { groups: AdminMenuGroup[] }
/** 이름을 비우면(null·빈 문자열) 코드 기본 이름으로 돌아간다. */
export interface SaveMenuItem { label: string | null; shortLabel: string | null; hidden: boolean }
export interface MenuGroupOrder { groupId: number; screenIds: string[] }

export interface MenuApi {
  my(): Promise<MyMenu>;
  admin(): Promise<AdminMenu>;
  addGroup(name: string): Promise<AdminMenu>;
  renameGroup(groupId: number, name: string): Promise<AdminMenu>;
  removeGroup(groupId: number): Promise<AdminMenu>;
  updateItem(screenId: string, req: SaveMenuItem): Promise<AdminMenu>;
  reorder(order: MenuGroupOrder[]): Promise<AdminMenu>;
  /** 메뉴·화면 권한·역할 변경 기록(#252). 현재 법인 기록만, 최근순 50개씩. */
  changes(q: ChangeQuery): Promise<ChangePage>;
}

/** 변경 종류(서버 MenuChangeLog.KINDS). */
export const CHANGE_KINDS = {
  MENU_GROUP: '대메뉴', MENU_ITEM: '화면 이름·숨김', MENU_ORDER: '메뉴 순서',
  ROLE_SCREEN: '화면 권한', ROLE: '역할 정의', ROLE_MEMBER: '역할 부여',
} as const;
export type ChangeKind = keyof typeof CHANGE_KINDS;
/** from·to 는 YYYY-MM-DD(빈 값 = 서버 기본: 오늘까지 최근 1년). kind 빈 값 = 모든 종류. */
export interface ChangeQuery { from: string; to: string; kind: ChangeKind | ''; page: number }
/** 전후는 서버가 남긴 JSON 그대로(null = 없음: 추가·삭제). 개인정보는 없다. */
export type ChangeValue = null | string | number | boolean | ChangeValue[] | { [k: string]: ChangeValue };
export interface ChangeView {
  logId: number; changedAt: string; actorEnterCd: string; actorLoginId: string;
  targetKind: ChangeKind; targetKey: string; before: ChangeValue; after: ChangeValue;
}
export interface ChangePage { items: ChangeView[]; total: number; page: number; size: number }

export const changesPath = (q: ChangeQuery) => {
  const p = new URLSearchParams();
  if (q.from) p.set('from', q.from);
  if (q.to) p.set('to', q.to);
  if (q.kind) p.set('kind', q.kind);
  p.set('page', String(q.page));
  return `/admin/menus/changes?${p}`;
};

export const httpMenuApi: MenuApi = {
  my: () => call('GET', '/menu'),
  admin: () => call('GET', '/admin/menus'),
  addGroup: (name) => call('POST', '/admin/menus/groups', { name }),
  renameGroup: (id, name) => call('PUT', `/admin/menus/groups/${id}`, { name }),
  removeGroup: (id) => call('DELETE', `/admin/menus/groups/${id}`),
  updateItem: (screenId, req) => call('PUT', `/admin/menus/items/${encodeURIComponent(screenId)}`, req),
  reorder: (order) => call('PUT', '/admin/menus/order', order),
  changes: (q) => call('GET', changesPath(q)),
};

/** 대메뉴 이름 최대 길이(서버 MenuService NAME_MAX·menu_group.group_name 과 같다). */
export const GROUP_NAME_MAX = 50;
export const ITEM_LABEL_MAX = 50;
export const ITEM_SHORT_MAX = 20;

/** 대메뉴 이름 검사. 서버도 다시 검사한다. */
export const validateGroupName = (name: string) => {
  const n = name.trim();
  if (!n) return '대메뉴 이름을 입력해 주세요';
  if (n.length > GROUP_NAME_MAX) return `대메뉴 이름은 ${GROUP_NAME_MAX}자까지예요`;
  return null;
};

/** 서버 ScreenCatalog 의 필수 화면(숨김 불가, 설계 2장). 데모 API 에서만 쓴다 — 실제 값은 서버 응답 required. */
const DEMO_REQUIRED = new Set(['home', 'settings', 'tenantRoles', 'menus']);

/** 데모(VITE_API=mock): 브라우저 안에서 nav.ts 기본값으로 시작하고, 저장하면 내 메뉴에도 반영된다. */
export function createMockMenuApi(): MenuApi {
  interface Row { screenId: string; label: string | null; shortLabel: string | null; hidden: boolean }
  let seq = 0;
  let groups: { groupId: number; name: string; iconKey: string | null; items: Row[] }[] = MODULES.map((m) => ({
    groupId: ++seq, name: m.label, iconKey: m.id,
    items: NAV.filter((n) => n.module === m.id).map((n) => ({ screenId: n.id, label: null, shortLabel: null, hidden: false })),
  }));
  const def = (id: string) => NAV.find((n) => n.id === id)!;
  const view = (): AdminMenu => ({
    groups: groups.map((g) => ({
      groupId: g.groupId, name: g.name, iconKey: g.iconKey,
      items: g.items.map((r) => {
        const d = def(r.screenId);
        return {
          screenId: r.screenId, label: r.label ?? d.label, shortLabel: r.shortLabel ?? d.short,
          customLabel: r.label, customShortLabel: r.shortLabel, defaultLabel: d.label, defaultShortLabel: d.short,
          module: d.module, moduleEnabled: true, hidden: r.hidden, required: DEMO_REQUIRED.has(r.screenId),
        };
      }),
    })),
  });
  const group = (id: number) => {
    const g = groups.find((x) => x.groupId === id);
    if (!g) throw new ApiError(404, '대메뉴를 찾을 수 없어요');
    return g;
  };
  const checkName = (name: string, except?: number) => {
    const err = validateGroupName(name);
    if (err) throw new ApiError(400, err);
    if (groups.some((g) => g.name === name.trim() && g.groupId !== except)) throw new ApiError(409, '같은 이름의 대메뉴가 이미 있어요');
  };
  const blank = (v: string | null) => (v == null || !v.trim() ? null : v.trim());
  return {
    my: async () => ({
      groups: view().groups.map((g) => ({
        groupId: g.groupId, name: g.name, iconKey: g.iconKey,
        items: g.items.filter((i) => !i.hidden).map((i) => ({ screenId: i.screenId, label: i.label, shortLabel: i.shortLabel })),
      })).filter((g) => g.items.length > 0),
    }),
    admin: async () => view(),
    addGroup: async (name) => {
      checkName(name);
      groups = [...groups, { groupId: ++seq, name: name.trim(), iconKey: null, items: [] }];
      return view();
    },
    renameGroup: async (id, name) => {
      checkName(name, id);
      group(id).name = name.trim();
      return view();
    },
    removeGroup: async (id) => {
      if (group(id).items.length > 0) throw new ApiError(409, '화면이 들어 있는 대메뉴는 지울 수 없어요. 화면을 먼저 옮겨 주세요');
      groups = groups.filter((g) => g.groupId !== id);
      return view();
    },
    updateItem: async (screenId, req) => {
      const row = groups.flatMap((g) => g.items).find((r) => r.screenId === screenId);
      if (!row) throw new ApiError(404, '화면을 찾을 수 없어요');
      if (req.hidden && DEMO_REQUIRED.has(screenId)) throw new ApiError(400, `'${def(screenId).label}' 화면은 숨길 수 없어요`);
      Object.assign(row, { label: blank(req.label), shortLabel: blank(req.shortLabel), hidden: req.hidden });
      return view();
    },
    reorder: async (order) => {
      const rows = new Map(groups.flatMap((g) => g.items).map((r) => [r.screenId, r]));
      const ids = order.flatMap((o) => o.screenIds);
      if (order.length !== groups.length || new Set(ids).size !== rows.size || ids.some((s) => !rows.has(s))) {
        throw new ApiError(400, '모든 대메뉴와 화면을 순서에 넣어 주세요');
      }
      groups = order.map((o) => ({ ...group(o.groupId), items: o.screenIds.map((s) => rows.get(s)!) }));
      return view();
    },
    // 데모는 변경 기록을 남기지 않는다(서버 기록만 의미가 있다).
    changes: async (q) => ({ items: [], total: 0, page: q.page, size: 50 }),
  };
}

export const menuApi: MenuApi = import.meta.env.VITE_API === 'mock' ? createMockMenuApi() : httpMenuApi;
