import type { ChatMessage, MessagePage, MessageThread } from './messages';
import type { SupportStatus } from './supportLogin';
import type { DisplayPref } from './display';

export type { ChatMessage, MessagePage, MessageThread, ThreadMember } from './messages';

/** 화면 메뉴용 역할(menuRole). 실제 권한 검사는 서버가 한다. */
export type Role = 'EMPLOYEE' | 'HR' | 'ADMIN';
/** 화면 부서 목록 한 줄(Spring 조직 트리를 펼친 것, api/bootstrap.ts toDepts). */
export interface Dept { id: string; name: string; color: string; desc: string; lead: string }
/** 홈 입·퇴사 추이 한 점. m = 'N월' */
export interface TrendPoint { m: string; hire: number; leave: number }
/** 급여명세서 한 줄·한 달(급여 모듈 전까지 데모 모드만 값이 있다, #81). 금액은 원 정수. */
export interface PayLine { label: string; amount: number }
export interface Payslip { month: string; payMonth: string; payDate: string; earnings: PayLine[]; deductions: PayLine[] }

/**
 * Spring GET /api/auth/me (#19·#76). enterCd = 현재 법인, homeEnterCd = 로그인한(주체) 법인(#119).
 * 그룹 관리자가 법인을 전환했을 때만 둘이 다르다(#120).
 */
export interface AuthMe {
  enterCd: string; homeEnterCd: string;
  loginId: string; empId: number | null; roles: string[]; permissions: string[]; managedDeptIds: number[];
  /** 고객사가 켠 모듈(대메뉴, #154). 없으면(이전 서버) 모두 켠 것으로 본다 */
  modules?: string[];
  /** 고객사가 켠 모듈 하위 옵션(#283). 부모 모듈이 꺼진 옵션은 빠진다. 없으면(이전 서버) 부모 모듈만 본다 */
  options?: string[];
  /** 해지 뒤 읽기 전용 기간인 모듈 → 마지막 날(YYYY-MM-DD, #428). modules(켜짐)에는 없다 */
  readOnlyModules?: Record<string, string>;
  /** 민감정보 삭제 안내 중인 모듈 → 지우는 날(YYYY-MM-DD, #432). 고객사 관리자에게만 값이 있다 */
  sensitivePurges?: Record<string, string>;
  /** 해지 예약된 모듈의 종료 예정일·읽기 전용 마지막 날·남은 할 일 건수(#429). 고객사 관리자에게만 값이 있다 */
  moduleEndings?: ModuleEnding[];
  /** 무료체험(TRIAL) 고객사의 체험 종료 시각(서울, ISO, #178). 체험이 아니면 null */
  trialEndsAt?: string | null;
  /** 지원 전환 중이면 관리자·대상자 이름과 남은 시간(#197). 이때 나머지 값은 대상자 기준. 평소엔 null */
  support?: SupportStatus | null;
  /** 현재 법인에서 화면별로 할 수 있는 동작(#247·#248·#249, 화면 id → VIEW·WRITE·DELETE). 버튼 표시용이며 실제 차단은 서버가 한다 */
  screens?: Record<string, string[]>;
  /** 관리자가 정해 준 비밀번호로 들어와 먼저 바꿔야 하는 세션(#256). true 면 서버가 내 정보·비밀번호 변경 말고는 403 */
  passwordMustChange?: boolean;
}

/**
 * 해지 예약된 모듈 하나(#429). endsAt = 종료 예정일(이날까지 그대로 씀), readOnlyUntil = 조회만 되는 마지막 날
 * (null 이면 종료일 다음 날 바로 꺼짐), pending = 종료 전에 끝낼 일의 종류별 건수(개인정보 없음).
 */
export interface ModuleEnding {
  moduleId: string;
  endsAt: string;
  readOnlyUntil: string | null;
  pending: { key: string; label: string; count: number }[];
}

/** Spring GET /api/enter-companies (#118). 로그인 전에도 부를 수 있는 사용 중 법인 목록. */
export interface EnterCompany { enterCd: string; enterName: string }
/** Spring GET·POST /api/auth/tenant (#153). source: HOST 서브도메인(회사 코드 입력 없음)·SESSION 로그인 세션·CODE 회사 코드. */
/** ssoEnabled: "회사 계정으로 로그인" 버튼, ssoEnforced: 비밀번호 로그인 꺼짐(비상용 관리자만, #205). */
export interface TenantInfo { tenantName: string; source: 'HOST' | 'SESSION' | 'CODE'; ssoEnabled: boolean; ssoEnforced: boolean }

/** 법인 전환 권한(서버 Permission.ENTER_SWITCH, GROUP_ADMIN 역할). */
export const canSwitchEnter = (permissions: string[]) => permissions.includes('ENTER_SWITCH');

/**
 * 로그인한 사용자(#77). Spring /api/auth/me + 사원 목록의 본인 행. 사원과 연결되지 않은 계정은 이름 대신 로그인 아이디.
 * `role` 은 화면 메뉴 표시용(ADMIN·HR 외 역할은 EMPLOYEE 로 본다). 실제 차단은 서버가 권한으로 한다.
 */
export interface SessionUser {
  loginId: string; empId: number | null; name: string;
  /** Spring 부서 ID(문자열). 없으면 '' */
  dept: string;
  role: Role; roles: string[]; permissions: string[];
  /** 현재 법인 코드·이름(#120). 이름을 모르면 코드 */
  enterCd: string; enterName: string;
  /** 로그인한(주체) 법인 코드 */
  homeEnterCd: string;
  /**
   * 화면에 보이는 모듈(대메뉴, #154) = 켜짐 + 읽기 전용(#428). 없으면 모두 켠 것으로 본다. 꺼진 대메뉴는 숨기고
   * 주소로 들어오면 안내 화면
   */
  modules?: string[];
  /** 읽기 전용 모듈 → 마지막 날(#428). 메뉴에 '읽기 전용'·남은 기간을 보이고 저장·추가 버튼(Actions primary)을 숨긴다 */
  readOnlyModules?: Record<string, string>;
  /** 민감정보 삭제 안내(#432): 모듈 → 지우는 날. 고객사 관리자에게만 있고 화면 위 띠로 안내한다 */
  sensitivePurges?: Record<string, string>;
  /** 해지 예약 안내(#429). 고객사 관리자에게만 있고 화면 위 띠로 안내한다 */
  moduleEndings?: ModuleEnding[];
  /** 고객사가 켠 모듈 하위 옵션(#283). 옵션 전용 메뉴·설정은 nav.ts optionEnabled 로 숨긴다 */
  options?: string[];
  /** 무료체험 종료 시각(#178). 체험 고객사만 값이 있고 화면 위 배너로 안내한다 */
  trialEndsAt?: string | null;
  /** 지원 전환 중이면 상태(#199). 화면 위 띠와 막힌 버튼 비활성화에 쓴다 */
  support?: SupportStatus | null;
  /** 화면별 동작 권한(#248·#249, /api/auth/me screens). 없으면(데모·이전 서버) 기존 역할·권한 규칙으로 본다(nav.ts canScreen) */
  screens?: Record<string, string[]>;
  /** 비밀번호를 먼저 바꿔야 하는 세션(#256). 화면은 비밀번호 변경 화면만 보여 준다(App.tsx) */
  passwordMustChange?: boolean;
}

/** Spring GET /api/dashboard/summary (#77). 사원 조회 범위(전체·부서장 맡은 부서) 안의 집계. */
export interface DashboardSummary {
  today: string; headcount: number; hiredThisMonth: number; presentToday: number;
  /** 이번 달 포함 최근 12개월, 오래된 달부터. month = 'YYYY-MM' */
  trend: { month: string; hire: number; leave: number }[];
}

/**
 * 로그인 직후 화면 데이터(#77). 사용자·부서·홈 요약·메시지 대화방(#80)은 모두 Spring 이고 Node /api/bootstrap 은 부르지 않는다.
 * 출퇴근은 화면이 Spring 출퇴근 API(api/punches.ts)를 직접 부른다(#78).
 * 휴가·결재(#79)는 화면이 Spring 휴가 API(api/leave.ts)와 공통 결재함(api/overtime.ts approvalApi)을 직접 부른다.
 * dashboard 는 요약을 볼 권한(EMP_READ_ALL·EMP_READ_DEPT)이 없으면 null — 화면이 인원 카드를 숨긴다.
 * payslips 는 급여 모듈 전까지 null(#81) — 급여 화면이 '준비 중'을 보여 준다. 데모 모드만 샘플 명세를 넣는다.
 */
export interface AppData {
  me: SessionUser;
  depts: Dept[];
  dashboard: DashboardSummary | null;
  /** Spring GET /api/threads. 메시지 본문은 화면이 대화방을 열 때 페이지로 받는다. */
  threads: MessageThread[];
  payslips: Payslip[] | null;
  /** 사용 중 법인 목록(#120). 상단 법인 이름과 그룹 관리자 법인 전환 메뉴에 쓴다. */
  companies: EnterCompany[];
  /** 내 화면 설정(#390, GET /api/me/display). 없으면(받지 못함·비밀번호 변경 세션) 제품 기본값. */
  display?: DisplayPref;
}

/** 요약 API 를 볼 수 있는 권한(서버 DashboardController 와 같게). */
export const canSeeDashboard = (permissions: string[]) => permissions.includes('EMP_READ_ALL') || permissions.includes('EMP_READ_DEPT');

/** Spring 역할 목록 → 화면 메뉴용 역할. */
export function menuRole(roles: string[]): Role {
  if (roles.includes('ADMIN')) return 'ADMIN';
  if (roles.includes('HR')) return 'HR';
  return 'EMPLOYEE';
}

/** Spring 조직도의 부서에 붙일 아바타 색(조직에 색 정보가 없어 순서대로). */
export const DEPT_COLORS = ['#f59e0b', '#60a5fa', '#4ade80', '#f472b6', '#a78bfa', '#22d3ee', '#fb7185', '#facc15'];

/** Everything the UI can ask of the backend. Two implementations: http.ts (real server) and mock.ts (in-browser demo). */
export interface Api {
  readonly mode: 'http' | 'mock';
  /** 로그인 화면 회사 선택(#120, 로그인 전 공개 API). 고객사가 정해지지 않으면 400(#153). */
  enterCompanies(): Promise<EnterCompany[]>;
  /** 이 요청의 고객사(#153, GET /api/auth/tenant). 서브도메인·로그인 세션·회사 코드로 정해지지 않았으면 null. */
  currentTenant(): Promise<TenantInfo | null>;
  /** 회사 코드 확인(#153). 없는 코드 404, 여러 번 틀리면 429, 서브도메인 주소면 400. */
  enterTenantCode(code: string): Promise<TenantInfo>;
  /** 회사 코드로 정한 고객사를 지운다(#153). */
  clearTenant(): Promise<void>;
  login(enterCd: string, loginId: string, password: string): Promise<void>;
  /** 그룹 관리자 법인 전환(#120). 권한이 없으면 403, 없는·사용 안 함 법인이면 404. */
  switchEnter(enterCd: string): Promise<void>;
  logout(): Promise<void>;
  bootstrap(): Promise<AppData>;
  /** 메시지(#80, Spring /api/threads). 참여자가 아닌 대화방은 403. */
  threads(): Promise<MessageThread[]>;
  messages(threadId: number, beforeId?: number): Promise<MessagePage>;
  send(threadId: number, text: string): Promise<ChatMessage>;
  markRead(threadId: number): Promise<void>;
}

export class ApiError extends Error {
  /** code: 서버가 화면 구분용으로 준 코드(예: SUPPORT_BLOCKED·SUPPORT_ENDED, #199). 없으면 undefined */
  constructor(public status: number, message: string, public code?: string) { super(message); }
}
