import { createContext, useCallback, useContext, useEffect, useMemo, useRef, useState, type ReactNode } from 'react';
import { api, ApiError, type AppData as Bootstrap, type ChatMessage, type Dept, type MessagePage } from '../api';
import { setExpectedEnter, setSupportEndedHandler, setUnauthorizedHandler, SUPPORT_ENDED } from '../api/http';
import { approvalApi, type DocSummary } from '../api/overtime';
import { menuApi, type MyMenu } from '../api/menus';
import { DEFAULT_DISPLAY, DEFAULT_THEME, displayApi, themeToSave, type DisplayPref, type PhotoRef, type Theme, type ThemeSave } from '../api/display';
import { moduleEnabled } from '../nav';

const SESSION_CHANGE_CHANNEL = 'glass-ehr-session-change';
export const shouldRestoreServerSession = (mode: 'http' | 'mock') => mode === 'http';

export type PageId = 'home' | 'attendance' | 'flexWork' | 'payroll' | 'approvals' | 'messages' | 'people' | 'org' | 'settings' | 'codes' | 'workPatterns' | 'holidays' | 'agreements' | 'familyLeaves' | 'retirements' | 'appointments' | 'privacyLogs' | 'overtime' | 'leaves' | 'leavePromotion' | 'leaveGrants' | 'attendanceCodes' | 'enterSettings' | 'enterCompanies' | 'tenantRoles' | 'appUsers' | 'apiKeys' | 'sso' | 'targetRules' | 'forms' | 'formRequests' | 'attendanceStatus' | 'attendanceRecordPolicies' | 'attendanceExceptions' | 'payrollInputs' | 'payItems' | 'payEmpInfo' | 'withholdingTax' | 'simplePayStmt' | 'yearEndSettlement' | 'payLaborCost' | 'payRuns' | 'socialInsurance' | 'attendanceClosing' | 'workSiteGeofences' | 'hrStats' | 'certificates' | 'menus';
export const PAGE_IDS: PageId[] = ['home', 'attendance', 'attendanceStatus','flexWork', 'payroll', 'approvals', 'messages', 'people', 'org', 'settings', 'codes', 'workPatterns', 'holidays', 'agreements', 'familyLeaves', 'retirements', 'appointments', 'privacyLogs', 'overtime', 'leaves', 'leavePromotion', 'leaveGrants', 'attendanceCodes', 'enterSettings', 'enterCompanies', 'tenantRoles', 'appUsers', 'apiKeys', 'sso', 'targetRules', 'forms', 'formRequests', 'attendanceRecordPolicies', 'attendanceExceptions', 'payrollInputs', 'payItems', 'payEmpInfo', 'withholdingTax', 'simplePayStmt', 'yearEndSettlement', 'payLaborCost', 'payRuns', 'socialInsurance', 'attendanceClosing', 'workSiteGeofences', 'hrStats', 'certificates', 'menus'];
export type SceneId = 'sunset' | 'dawn' | 'night';

interface Toast { id: number; text: string }

interface Store {
  /* session & data (null until signed in) */
  data: Bootstrap | null;
  login: (enterCd: string, loginId: string, password: string) => Promise<void>;
  /** 기존 서버 세션(예: SSO 콜백)을 앱 데이터로 복원한다. */
  restoreSession: () => Promise<boolean>;
  /** 그룹 관리자 법인 전환(#120). 바꾸면 화면 데이터를 모두 다시 받는다. 실패하면 false(오류는 토스트). */
  switchEnter: (enterCd: string) => Promise<boolean>;
  /** 지원 전환 시작·종료 후 현재 세션의 사용자로 화면 데이터를 다시 받는다. */
  refreshSession: () => Promise<boolean>;
  /** 법인 전환 중에는 기존 법인의 업무 화면을 숨긴다. */
  enterSwitching: boolean;
  signOut: () => Promise<void>;
  /** called when the server says the session is gone */
  onSessionLost: (fn: () => void) => void;
  dept: (id: string) => Dept | undefined;

  /* ui */
  page: PageId; go: (p: PageId) => void;
  night: boolean; setNight: (v: boolean) => void;
  scene: SceneId; setScene: (s: SceneId) => void;
  /** 배경 장면·야간 모드를 함께 바꾸고 서버에 저장한다(#390). 고정·사용자 지원 중이면 바꾸지 않고 안내만 한다. */
  setDisplay: (d: { scene: SceneId; night: boolean }) => void;
  /** 회사가 디자인을 고정했나(#390, 설정 화면 안내). */
  displayLocked: boolean;
  /** 지금 화면 설정을 바꿀 수 있나(고정·사용자 지원 중이면 false). */
  displayEditable: boolean;
  /** 저장된(서버가 정한) 테마와 회사 기본 테마(#392). */
  theme: Theme; companyTheme: Theme;
  /** 서버에 저장된 내 테마 원본(null 값 = 회사 기본값 따름). null = 저장 안 함, undefined = 이전 서버라 모름. */
  savedTheme: ThemeSave | null | undefined;
  /** 설정 화면에서 고르는 중인 테마(저장 전 미리 보기). null = 저장된 테마를 보여 준다. */
  themePreview: Theme | null; setThemePreview: (t: Theme | null) => void;
  /** 테마를 저장한다(회사 값과 같은 항목은 회사 기본값 따름). 저장했으면 true. */
  saveTheme: (t: Theme) => Promise<boolean>;
  /** 깔 배경 사진(#391, 서버가 회사 고정·허용·내 선택으로 정한 것). 없으면 장면. */
  photo: PhotoRef | null;
  /** 배경 사진을 올리거나 바꾼 뒤 서버의 화면 설정을 다시 받는다(#391). */
  refreshDisplay: () => Promise<void>;
  toasts: Toast[]; toast: (text: string) => void;

  /* actions → server */
  /** 메시지(#80). 보내면 대화방 목록도 다시 받는다. 실패하면 undefined(오류는 토스트). */
  send: (threadId: number, text: string) => Promise<ChatMessage | undefined>;
  loadMessages: (threadId: number, beforeId?: number) => Promise<MessagePage | undefined>;
  markRead: (threadId: number) => void;
  refreshThreads: () => Promise<void>;

  /** 내 차례 결재 문서(#79, Spring 결재함 inbox). pendingCount = 그 개수 */
  pendingApprovals: DocSummary[];
  /** 결재를 처리한 뒤 대기 목록을 다시 받는다. */
  refreshApprovals: () => void;
  pendingCount: number; unreadCount: number;

  /** 서버 메뉴(#246). null = 받기 전·실패 → nav.ts 기본 배치. */
  menu: MyMenu | null;
  /** 메뉴 관리에서 저장한 뒤 내 메뉴를 다시 받는다. */
  refreshMenu: () => void;
}

const Ctx = createContext<Store | null>(null);

/** 해시 `#화면?값=…` 에서 화면만 본다. `?` 뒤는 화면이 직접 읽는다(예: 근태 마감 탭·월, #301). */
const readHash = (): PageId => {
  const h = window.location.hash.slice(1).split('?')[0] as PageId;
  return PAGE_IDS.includes(h) ? h : 'home';
};

export function StoreProvider({ children }: { children: ReactNode }) {
  const [data, setData] = useState<Bootstrap | null>(null);
  const [page, setPage] = useState<PageId>(readHash);
  const [night, setNightState] = useState(DEFAULT_DISPLAY.night);
  const [scene, setSceneState] = useState<SceneId>(DEFAULT_DISPLAY.scene);
  const [displayLocked, setDisplayLocked] = useState(DEFAULT_DISPLAY.locked);
  const [displayEditable, setDisplayEditable] = useState(DEFAULT_DISPLAY.editable);
  const [photo, setPhoto] = useState<PhotoRef | null>(null);
  // 연달아 바꿀 때(장면 → 야간) 앞 값을 덮어쓰지 않도록 최신 값을 따로 들고 있는다.
  const displayRef = useRef<DisplayPref>(DEFAULT_DISPLAY);
  const [theme, setThemeState] = useState<Theme>(DEFAULT_THEME);
  const [companyTheme, setCompanyTheme] = useState<Theme>(DEFAULT_THEME);
  const [themePreview, setThemePreview] = useState<Theme | null>(null);
  const [savedTheme, setSavedTheme] = useState<ThemeSave | null | undefined>(null);
  /** 서버가 정한 화면 설정을 그대로 적용한다(#390). 테마가 없는 응답(이전 서버)은 제품 기본 테마(#392). */
  const applyDisplay = useCallback((raw: DisplayPref) => {
    const d: DisplayPref = { ...raw, theme: raw.theme ?? DEFAULT_THEME, companyTheme: raw.companyTheme ?? DEFAULT_THEME };
    displayRef.current = d;
    setSceneState(d.scene); setNightState(d.night); setDisplayLocked(d.locked); setDisplayEditable(d.editable);
    setThemeState(d.theme); setCompanyTheme(d.companyTheme); setSavedTheme(d.savedTheme);
    setPhoto(d.photo ?? null);
  }, []);
  // 마지막으로 서버에서 읽었거나 저장에 성공한 값. 저장 실패 시 이 값으로 되돌린다(낙관적 값으로 되돌리면 서버와 어긋날 수 있다).
  const displayConfirmedRef = useRef<DisplayPref>(DEFAULT_DISPLAY);
  // 세션 세대 번호. 로그인·로그아웃·세션 만료·초기 데이터 재조회 때 올려, 앞 세션에서 걸어 둔 저장 작업을 보내지도 적용하지도 않게 한다.
  const displayGenRef = useRef(0);
  /** 세션이 바뀌어 서버 값으로 다시 시작한다: 대기 중인 저장을 무효화하고 확인된 값으로 둔다. */
  const resetDisplay = useCallback((d: DisplayPref) => {
    displayGenRef.current += 1;
    displayConfirmedRef.current = d;
    setThemePreview(null);
    applyDisplay(d);
  }, [applyDisplay]);
  /** 초기 데이터와 화면 설정을 한 번에 넣어 기본 배경이 잠깐 보였다 바뀌지 않게 한다(#390). */
  const applyBoot = useCallback((boot: Bootstrap) => {
    resetDisplay(boot.display ?? DEFAULT_DISPLAY);
    setData(boot);
  }, [resetDisplay]);
  const [toasts, setToasts] = useState<Toast[]>([]);
  const [enterSwitching, setEnterSwitching] = useState(false);
  const lostRef = useRef<() => void>(() => {});
  const tabIdRef = useRef(`${Date.now()}-${Math.random()}`);
  const restoringSessionRef = useRef(false);

  const go = useCallback((p: PageId) => {
    setPage(p);
    try { if (window.location.hash !== '#' + p) window.location.hash = p; } catch { /* sandboxed frame */ }
    window.scrollTo({ top: 0 });
  }, []);

  useEffect(() => {
    const onHash = () => setPage(readHash());
    window.addEventListener('hashchange', onHash);
    return () => window.removeEventListener('hashchange', onHash);
  }, []);

  const toast = useCallback((text: string) => {
    const id = Date.now() + Math.random();
    setToasts((t) => [...t, { id, text }]);
    setTimeout(() => setToasts((t) => t.filter((x) => x.id !== id)), 2800);
  }, []);

  /** 세션이 끝났을 때(어느 API 든 401) 한 번만 로그인 화면으로 돌아간다(#76). */
  const signedInRef = useRef(false);
  const sessionLost = useCallback(() => {
    if (!signedInRef.current) return;
    signedInRef.current = false;
    setExpectedEnter(null);
    resetDisplay(DEFAULT_DISPLAY);
    setData(null); lostRef.current(); toast('세션이 만료됐어요. 다시 로그인해 주세요');
  }, [toast, resetDisplay]);
  useEffect(() => {
    setUnauthorizedHandler(sessionLost);
    return () => setUnauthorizedHandler(null);
  }, [sessionLost]);

  /** run a server call; on 401 drop back to login, otherwise show the error */
  const guard = useCallback(async <T,>(fn: () => Promise<T>): Promise<T | undefined> => {
    try { return await fn(); }
    catch (e) {
      if (e instanceof ApiError && e.status === 401) sessionLost();
      else toast(e instanceof Error ? e.message : '알 수 없는 오류가 발생했어요');
      return undefined;
    }
  }, [toast, sessionLost]);

  const patch = (p: Partial<Bootstrap>) => setData((d) => (d ? { ...d, ...p } : d));

  const login = useCallback(async (enterCd: string, loginId: string, password: string) => {
    await api.login(enterCd, loginId, password);   // throws ApiError on bad credentials
    const boot = await api.bootstrap();
    // 사용자는 서버가 세션 쿠키로 식별한다(#76). 역할·권한은 서버가 DB에서 읽으므로 화면 값은 메뉴 표시에만 쓴다.
    signedInRef.current = true;
    setExpectedEnter(boot.me.enterCd);
    applyBoot(boot);
    // 로그인 화면에서 들어오면 늘 홈에서 시작한다(주소에 남아 있던 이전 화면으로 가지 않게, 2026-12-25).
    // 새로 고침으로 세션을 되살릴 때(restoreSession)는 보던 화면을 그대로 둔다.
    go('home');
  }, [applyBoot, go]);

  const restoreSession = useCallback(async () => {
    // 데모 API 는 브라우저 서버 세션이 없고 bootstrap 이 항상 샘플 데이터를 돌려준다. 자동 복원하면
    // 첫 방문과 로그아웃 새로고침에서 로그인·인트로를 건너뛰므로 HTTP 모드의 SSO 세션만 복원한다.
    if (!shouldRestoreServerSession(api.mode)) return false;
    restoringSessionRef.current = true;
    try {
      let boot: Bootstrap;
      try {
        boot = await api.bootstrap();
      } catch (e) {
        // 최초 /auth/me 가 전환 만료를 확인하면 서버는 관리자 세션으로 되돌린 뒤
        // SUPPORT_ENDED 를 반환한다. 별도 새로고침 흐름에 맡기지 않고 복원 작업 안에서
        // 관리자 세션 재조회를 기다려 Root 에 정확한 복원 결과를 돌려준다.
        if (!(e instanceof ApiError && e.status === 409 && e.code === SUPPORT_ENDED)) throw e;
        boot = await api.bootstrap();
      }
      signedInRef.current = true;
      setExpectedEnter(boot.me.enterCd);
      applyBoot(boot);
      return true;
    } catch (e) {
      if (!(e instanceof ApiError && e.status === 401)) {
        toast(e instanceof Error ? e.message : '로그인 상태를 확인하지 못했어요');
      }
      return false;
    } finally {
      restoringSessionRef.current = false;
    }
  }, [toast, applyBoot]);

  const reloadChangedSession = useCallback(async () => {
    setEnterSwitching(true);
    setData(null);
    try {
      const boot = await api.bootstrap();
      setExpectedEnter(boot.me.enterCd);
      applyBoot(boot);
    } catch {
      signedInRef.current = false;
      setExpectedEnter(null);
      try { await api.logout(); } catch { /* 전환된 세션을 폐기하는 최선의 시도 */ }
      lostRef.current();
      toast('다른 탭의 세션 변경을 반영하지 못해 로그아웃했어요. 다시 로그인해 주세요');
    } finally {
      setEnterSwitching(false);
    }
  }, [toast, applyBoot]);

  useEffect(() => {
    if (typeof BroadcastChannel === 'undefined') return;
    const channel = new BroadcastChannel(SESSION_CHANGE_CHANNEL);
    channel.onmessage = (event: MessageEvent<{ source?: string }>) => {
      if (signedInRef.current && event.data?.source !== tabIdRef.current) void reloadChangedSession();
    };
    return () => channel.close();
  }, [reloadChangedSession]);

  const broadcastSessionChange = useCallback(() => {
    if (typeof BroadcastChannel === 'undefined') return;
    const channel = new BroadcastChannel(SESSION_CHANGE_CHANNEL);
    channel.postMessage({ source: tabIdRef.current });
    channel.close();
  }, []);

  const switchEnter = useCallback(async (enterCd: string) => {
    // 요청을 시작하는 순간부터 이전 법인 화면을 숨긴다. 서버 전환 뒤 bootstrap 이 실패하면
    // 화면과 세션의 법인이 달라지므로 세션을 끝내고 다시 로그인하게 한다.
    setEnterSwitching(true);
    let switched = false;
    try {
      await api.switchEnter(enterCd);
      switched = true;
      broadcastSessionChange();
      setData(null);
      const boot = await api.bootstrap();
      setExpectedEnter(boot.me.enterCd);
      applyBoot(boot);
      toast(`${boot.me.enterName}(으)로 바꿨어요`);
      return true;
    } catch (e) {
      if (!switched) {
        if (e instanceof ApiError && e.status === 401) sessionLost();
        else toast(e instanceof Error ? e.message : '알 수 없는 오류가 발생했어요');
      } else {
        signedInRef.current = false;
        setExpectedEnter(null);
        try { await api.logout(); } catch { /* 전환된 세션을 폐기하는 최선의 시도 */ }
        setData(null);
        lostRef.current();
        toast('법인 전환 데이터를 불러오지 못해 로그아웃했어요. 다시 로그인해 주세요');
      }
      return false;
    } finally {
      setEnterSwitching(false);
    }
  }, [broadcastSessionChange, sessionLost, toast, applyBoot]);

  const refreshSession = useCallback(async () => {
    setEnterSwitching(true);
    setData(null);
    // 지원 전환은 브라우저의 모든 탭이 공유하는 Spring 세션을 바꾼다. 다른 탭도 즉시
    // 기존 사용자 화면을 차단하고 바뀐 세션 데이터를 다시 받게 한다.
    broadcastSessionChange();
    try {
      const boot = await api.bootstrap();
      signedInRef.current = true;
      setExpectedEnter(boot.me.enterCd);
      applyBoot(boot);
      return true;
    } catch {
      signedInRef.current = false;
      setExpectedEnter(null);
      try { await api.logout(); } catch { /* 바뀐 세션을 폐기하는 최선의 시도 */ }
      lostRef.current();
      toast('지원 전환 화면을 불러오지 못해 로그아웃했어요. 다시 로그인해 주세요');
      return false;
    } finally {
      setEnterSwitching(false);
    }
  }, [broadcastSessionChange, toast, applyBoot]);

  useEffect(() => {
    // 서버가 만료·권한 변경으로 지원 전환을 끝낸 경우에도 버튼으로 종료했을 때와 같은
    // 재조회·탭 간 알림 흐름을 사용해, 다른 탭에 오래된 대상자 화면이 남지 않게 한다.
    setSupportEndedHandler(() => {
      // restoreSession 은 같은 응답을 자체적으로 재조회한다. 여기서도 refreshSession 을
      // 시작하면 복원 결과와 화면 phase 가 서로 경합하므로 일반 API 요청에서만 처리한다.
      if (!restoringSessionRef.current) void refreshSession();
    });
    return () => setSupportEndedHandler(null);
  }, [refreshSession]);

  const signOut = useCallback(async () => {
    signedInRef.current = false;
    displayGenRef.current += 1; // 로그아웃 요청 전에 대기 중인 저장을 막는다
    setExpectedEnter(null);
    try { await api.logout(); } catch { /* already gone */ }
    resetDisplay(DEFAULT_DISPLAY);
    setData(null);
  }, [resetDisplay]);

  // 결재 대기(#79): Spring 공통 결재함(GET /api/approvals/inbox)의 내 차례 문서. 화면을 옮길 때마다 다시 받아
  // 결재함에서 승인·반려한 결과가 배지·홈 카드에 반영된다. 결재 모듈이 꺼졌으면 부르지 않는다(403 방지).
  const [pendingApprovals, setPendingApprovals] = useState<DocSummary[]>([]);
  const [approvalReload, setApprovalReload] = useState(0);
  const refreshApprovals = useCallback(() => setApprovalReload((n) => n + 1), []);
  const sessionMe = data?.me;
  useEffect(() => {
    if (!sessionMe || sessionMe.passwordMustChange || !moduleEnabled('approval', sessionMe.modules)) { setPendingApprovals([]); return; }
    let alive = true;
    approvalApi.list('inbox').then((l) => { if (alive) setPendingApprovals(l); }, () => { if (alive) setPendingApprovals([]); });
    return () => { alive = false; };
  }, [sessionMe, page, approvalReload]);

  /*
   * 서버 메뉴(#246, GET /api/menu). 로그인·법인 전환·지원 전환으로 세션 사용자가 바뀌면 다시 받는다.
   * 받기 전·실패하면 null → 메뉴는 nav.ts 기본 배치로 그린다(오류 토스트 없음).
   */
  const [menu, setMenu] = useState<MyMenu | null>(null);
  const [menuReload, setMenuReload] = useState(0);
  const refreshMenu = useCallback(() => setMenuReload((n) => n + 1), []);
  useEffect(() => {
    // 비밀번호 변경 강제 세션(#256)은 메뉴를 그리지 않고 서버도 막는다.
    if (!sessionMe || sessionMe.passwordMustChange) { setMenu(null); return; }
    let alive = true;
    menuApi.my().then((m) => { if (alive) setMenu(m); }, () => { if (alive) setMenu(null); });
    return () => { alive = false; };
  }, [sessionMe, menuReload]);

  const refreshThreads = useCallback(async () => {
    const r = await guard(() => api.threads());
    if (r) patch({ threads: r });
  }, [guard]);

  const send = useCallback(async (threadId: number, text: string) => {
    const r = await guard(() => api.send(threadId, text));
    if (r) await refreshThreads();
    return r;
  }, [guard, refreshThreads]);

  const loadMessages = useCallback((threadId: number, beforeId?: number) => guard(() => api.messages(threadId, beforeId)), [guard]);

  const markRead = useCallback((threadId: number) => {
    setData((d) => (d ? { ...d, threads: d.threads.map((t) => (t.id === threadId ? { ...t, unread: 0 } : t)) } : d));
    void guard(() => api.markRead(threadId));
  }, [guard]);

  // 화면 설정 저장은 바꾼 순서대로 하나씩 보낸다. 병렬로 보내면 늦게 끝난 앞 요청이 마지막 선택을 서버에서 덮어쓸 수 있다.
  const displaySaveRef = useRef<Promise<void>>(Promise.resolve());
  // 바꿀 때마다 늘리는 순번. 응답을 화면에 적용할지는 값이 아니라 이 순번으로 판단한다(같은 값으로 돌아온 경우 대비).
  const displaySeqRef = useRef(0);
  const setDisplay = useCallback((next: { scene: SceneId; night: boolean }) => {
    const prev = displayRef.current;
    if (!prev.editable) {
      toast(prev.locked ? '회사에서 정한 디자인을 쓰고 있어요' : '사용자 지원 중에는 화면 설정을 바꿀 수 없어요');
      return;
    }
    if (prev.scene === next.scene && prev.night === next.night) return;
    // 바로 바꿔 보여 주고 서버에 저장한다. 실패하면 이전 값으로 되돌린다.
    applyDisplay({ ...prev, ...next });
    const gen = displayGenRef.current;
    const seq = ++displaySeqRef.current;
    const run = async () => {
      if (gen !== displayGenRef.current) return; // 세션이 바뀌었으면 앞 사용자의 선택을 새 세션으로 보내지 않는다
      const saved = await guard(() => displayApi.save(next));
      if (gen !== displayGenRef.current) return; // 응답이 오는 사이 세션이 바뀌었으면 적용하지 않는다
      if (saved) displayConfirmedRef.current = saved;
      if (seq !== displaySeqRef.current) return; // 그사이 또 바꿨으면 뒤 요청 결과에 맡긴다
      applyDisplay(saved ?? displayConfirmedRef.current);
    };
    displaySaveRef.current = displaySaveRef.current.then(run, run);
  }, [applyDisplay, guard, toast]);
  /** 테마 저장(#392). 배경 저장과 같은 줄에 세워 응답이 서로 덮어쓰지 않게 한다. */
  const saveTheme = useCallback((next: Theme) => new Promise<boolean>((resolve) => {
    const prev = displayRef.current;
    if (!prev.editable) {
      toast(prev.locked ? '회사에서 정한 디자인을 쓰고 있어요' : '사용자 지원 중에는 화면 설정을 바꿀 수 없어요');
      resolve(false);
      return;
    }
    const body = themeToSave(next, prev.companyTheme);
    applyDisplay({ ...prev, theme: next, savedTheme: body });
    setThemePreview(null);
    const gen = displayGenRef.current;
    const seq = ++displaySeqRef.current;
    const run = async () => {
      if (gen !== displayGenRef.current) { resolve(false); return; }
      const saved = await guard(() => displayApi.saveTheme(body));
      resolve(saved !== undefined);
      if (gen !== displayGenRef.current) return;
      if (saved) displayConfirmedRef.current = saved;
      if (seq !== displaySeqRef.current) return;
      applyDisplay(saved ?? displayConfirmedRef.current);
    };
    displaySaveRef.current = displaySaveRef.current.then(run, run);
  }), [applyDisplay, guard, toast]);
  const setNight = useCallback((v: boolean) => setDisplay({ scene: displayRef.current.scene, night: v }), [setDisplay]);
  const setScene = useCallback((v: SceneId) => setDisplay({ scene: v, night: displayRef.current.night }), [setDisplay]);
  const refreshDisplay = useCallback(async () => {
    const gen = displayGenRef.current;
    await displaySaveRef.current; // 대기 중인 장면 저장이 끝난 뒤 받는다
    const d = await guard(() => displayApi.my());
    if (!d || gen !== displayGenRef.current) return;
    displayConfirmedRef.current = d;
    applyDisplay(d);
  }, [applyDisplay, guard]);

  const deptMap = useMemo(() => new Map((data?.depts ?? []).map((d) => [d.id, d] as const)), [data?.depts]);
  const dept = useCallback((id: string) => deptMap.get(id), [deptMap]);

  const value = useMemo<Store>(() => ({
    data, login, restoreSession, switchEnter, refreshSession, enterSwitching, signOut, onSessionLost: (fn) => { lostRef.current = fn; }, dept,
    page, go, night, setNight, scene, setScene, setDisplay, displayLocked, displayEditable, photo, refreshDisplay,
    theme, companyTheme, savedTheme, themePreview, setThemePreview, saveTheme, toasts, toast,
    send, loadMessages, markRead, refreshThreads,
    pendingApprovals, refreshApprovals,
    pendingCount: pendingApprovals.length,
    unreadCount: data?.threads.reduce((s, t) => s + t.unread, 0) ?? 0,
    menu, refreshMenu,
  }), [data, login, restoreSession, switchEnter, refreshSession, enterSwitching, signOut, dept, page, go, night, setNight, scene, setScene, setDisplay, displayLocked, displayEditable, photo, refreshDisplay, theme, companyTheme, savedTheme, themePreview, saveTheme, toasts, toast, send, loadMessages, markRead, refreshThreads, pendingApprovals, refreshApprovals, menu, refreshMenu]);

  return <Ctx.Provider value={value}>{children}</Ctx.Provider>;
}

export function useStore() {
  const s = useContext(Ctx);
  if (!s) throw new Error('useStore must be used inside <StoreProvider>');
  return s;
}

/** Data for screens shown after login (AppShell guarantees it is loaded). */
export function useData(): Bootstrap {
  const { data } = useStore();
  if (!data) throw new Error('useData() before login');
  return data;
}
