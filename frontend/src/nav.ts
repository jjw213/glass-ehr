import type { IconType } from 'react-icons';
import { LuIdCard, LuHouse, LuClock, LuWallet, LuFileCheck, LuMessageCircle, LuUsers, LuNetwork, LuSettings, LuListTree, LuCalendarClock, LuCalendarDays, LuShieldCheck, LuSignature, LuDoorOpen, LuArrowLeftRight, LuTimer, LuPlane, LuBellRing, LuBaby, LuCalendarCheck, LuCalendarRange, LuBriefcase, LuWrench, LuSlidersHorizontal, LuBuilding2, LuKeyRound, LuLogIn, LuFilter, LuFilePen, LuLayoutList, LuClipboardCheck, LuNotebookPen, LuLock, LuMapPin, LuChartColumn, LuFileText, LuPanelsTopLeft, LuFolder, LuGift, LuReceipt, LuFileSpreadsheet, LuCalculator } from 'react-icons/lu';
import type { MyMenu } from './api/menus';
import type { Role } from './api/types';
import type { PageId } from './state/store';

/** 대메뉴(모듈). 사이드바·독은 이 순서로 대메뉴를 보여 주고, 그 아래에 중메뉴(NavItem)를 묶는다. */
export type ModuleId = 'home' | 'hr' | 'attendance' | 'payroll' | 'approval' | 'messages' | 'system' | 'settings';

export interface NavModule {
  id: ModuleId;
  label: string;
  icon: IconType;
}

export const MODULES: NavModule[] = [
  { id: 'home', label: '홈', icon: LuHouse },
  { id: 'hr', label: '인사관리', icon: LuBriefcase },
  { id: 'attendance', label: '근태관리', icon: LuClock },
  { id: 'payroll', label: '급여관리', icon: LuWallet },
  { id: 'approval', label: '전자결재', icon: LuFileCheck },
  { id: 'messages', label: '메시지', icon: LuMessageCircle },
  { id: 'system', label: '시스템관리', icon: LuWrench },
  { id: 'settings', label: '설정', icon: LuSettings },
];

/**
 * 모듈(대메뉴) 아래 하위 옵션 키(#283). '부모모듈.옵션' 형식이고 서버 TenantModuleOptions·V160 CHECK 와 같다
 * (TenantModuleOptionsTest). attendance.demo_option 은 구조 시험용이라 화면에 노출하지 않는다.
 */
export type ModuleOptionKey = 'attendance.demo_option' | 'payroll.bank_transfer' | 'payroll.withholding_tax' | 'payroll.simple_pay_stmt' | 'payroll.year_end_settlement' | 'payroll.filing_file';

export interface NavModuleOption {
  key: ModuleOptionKey;
  module: ModuleId;
  label: string;
}

export const MODULE_OPTIONS: NavModuleOption[] = [
  { key: 'attendance.demo_option', module: 'attendance', label: '시험용 옵션(화면 노출 없음)' },
  { key: 'payroll.bank_transfer', module: 'payroll', label: '은행 대량이체' },
  { key: 'payroll.withholding_tax', module: 'payroll', label: '원천세 신고' },
  { key: 'payroll.simple_pay_stmt', module: 'payroll', label: '간이지급명세서' },
  { key: 'payroll.year_end_settlement', module: 'payroll', label: '연말정산' },
  { key: 'payroll.filing_file', module: 'payroll', label: '신고 파일(홈택스 전자신고)' },
];

export interface NavItem {
  id: PageId;
  label: string;
  short: string;
  icon: IconType;
  /** 이 중메뉴가 속한 대메뉴 */
  module: ModuleId;
  /** 다른 대메뉴에 있지만 이 모듈의 API 를 부르는 화면(#287). 예: 시스템관리의 근태 실적 기준. 이 모듈이 꺼지면 숨긴다 */
  needs?: ModuleId;
  /** shown as a pill in the desktop top bar */
  top?: boolean;
  /** only these roles see the menu (unset = everyone) */
  roles?: Role[];
  /** 이 서버 권한이 있는 사용자만 메뉴를 본다(roles 와 함께 적용). 예: 그룹 관리자 ENTER_COMPANY_MANAGE. 배열이면 그중 하나 */
  permission?: string | readonly string[];
  /** 이 하위 옵션을 켠 고객사만 메뉴·화면을 본다(#554). 실제 차단은 서버 @RequiresModuleOption 이 한다 */
  option?: ModuleOptionKey;
}

const hasPermission = (need: string | readonly string[], permissions: readonly string[]) =>
  typeof need === 'string' ? permissions.includes(need) : need.some((p) => permissions.includes(p));

const ATTENDANCE_CLOSE_VIEW = ['ATTENDANCE_CLOSE', 'ATTENDANCE_CLOSE_REVERT'] as const;
/** 근태 마감 메뉴: 근무 집계 탭(EMP_READ_ALL, #314)이나 월 마감 탭(#301) 중 하나라도 볼 수 있으면 보인다. */
const ATTENDANCE_CLOSING_MENU = [...ATTENDANCE_CLOSE_VIEW, 'EMP_READ_ALL'] as const;

/** Single source of truth for desktop top bar, desktop dock and mobile sidebar. 같은 대메뉴 안에서는 이 순서대로 보인다. */
export const NAV: NavItem[] = [
  { id: 'home', label: '홈', short: '홈', icon: LuHouse, module: 'home', top: true },
  // 인사관리
  { id: 'people', label: '인사정보', short: '인사', icon: LuUsers, module: 'hr' },
  { id: 'org', label: '조직도', short: '조직', icon: LuNetwork, module: 'hr' },
  { id: 'appointments', label: '인사발령', short: '발령', icon: LuArrowLeftRight, module: 'hr', roles: ['HR', 'ADMIN'], permission: 'EMP_WRITE' },
  { id: 'retirements', label: '퇴직 처리', short: '퇴직', icon: LuDoorOpen, module: 'hr', roles: ['HR', 'ADMIN'], permission: 'EMP_WRITE' },
  // 기본 인원현황(#293): 인사담당(EMP_READ_ALL, 법인 전체)·부서장(EMP_READ_DEPT, 맡은 부서·하위). 범위 검사는 서버가 한다.
  { id: 'hrStats', label: '인원현황', short: '인원', icon: LuChartColumn, module: 'hr', permission: ['EMP_READ_ALL', 'EMP_READ_DEPT'] },
  // 증명서 셀프 발급(#222): 모든 사원. 사원은 서버가 세션 계정에서 꺼낸다.
  { id: 'certificates', label: '증명서 발급', short: '증명서', icon: LuFileText, module: 'hr' },
  // 근태관리
  { id: 'attendance', label: '오늘 근무', short: '근태', icon: LuClock, module: 'attendance', top: true },
  { id: 'attendanceStatus', label: '근태 현황', short: '근태현황', icon: LuCalendarRange, module: 'attendance' },
  { id: 'leaves', label: '휴가 신청', short: '휴가', icon: LuPlane, module: 'attendance' },
  { id: 'leavePromotion', label: '연차 사용 촉진', short: '연차촉진', icon: LuBellRing, module: 'attendance' },
  { id: 'overtime', label: '연장·휴일근로 신청', short: '연장근로', icon: LuTimer, module: 'attendance' },
  { id: 'attendanceExceptions', label: '근태 예외 신청', short: '근태예외', icon: LuFilePen, module: 'attendance' },
  { id: 'flexWork', label: '근무계획', short: '근무계획', icon: LuCalendarCheck, module: 'attendance' },
  { id: 'holidays', label: '휴일 달력', short: '휴일', icon: LuCalendarDays, module: 'attendance' },
  { id: 'familyLeaves', label: '육아·가족돌봄 휴직', short: '육아휴직', icon: LuBaby, module: 'attendance', roles: ['HR', 'ADMIN'], permission: 'EMP_WRITE' },
  { id: 'workPatterns', label: '근무유형 관리', short: '근무유형', icon: LuCalendarClock, module: 'attendance', roles: ['HR', 'ADMIN'], permission: 'EMP_WRITE' },
  { id: 'agreements', label: '서면합의서 관리', short: '합의서', icon: LuSignature, module: 'attendance', roles: ['HR', 'ADMIN'], permission: 'EMP_WRITE' },
  // 근태 마감(#301·#314): 탭(근무 집계·월 마감) 중 하나라도 볼 수 있으면 보인다.
  { id: 'attendanceClosing', label: '근태 마감', short: '근태마감', icon: LuLock, module: 'attendance', permission: ATTENDANCE_CLOSING_MENU },
  // 휴가 발생 규칙·회사 휴가 원장(#343). 서버 LeaveGrantController 와 같은 LEAVE_GRANT_MANAGE.
  { id: 'leaveGrants', label: '휴가 부여 관리', short: '휴가부여', icon: LuGift, module: 'attendance', permission: 'LEAVE_GRANT_MANAGE' },
  { id: 'attendanceCodes', label: '근태코드 관리', short: '근태코드', icon: LuListTree, module: 'attendance', roles: ['HR', 'ADMIN'], permission: 'CODE_WRITE' },
  // 급여관리
  { id: 'payroll', label: '급여명세서', short: '급여', icon: LuWallet, module: 'payroll', top: true },
  { id: 'payrollInputs', label: '급여 입력 원장', short: '입력원장', icon: LuNotebookPen, module: 'payroll', permission: 'PAYROLL_CLOSE' },
  // 급여항목(지급·공제) 마스터(#297). 서버 `/api/pay-items` 와 같은 PAYROLL_CLOSE.
  { id: 'payItems', label: '급여항목 관리', short: '급여항목', icon: LuListTree, module: 'payroll', permission: 'PAYROLL_CLOSE' },
  // 사원 급여 정보(#415). 서버 `/api/pay-emp-info` 와 같은 PAYROLL_CLOSE.
  { id: 'payEmpInfo', label: '사원 급여 정보', short: '급여정보', icon: LuIdCard, module: 'payroll', permission: 'PAYROLL_CLOSE' },
  // 급여 차수와 단계(#416). 서버 `/api/pay-runs` 와 같은 PAYROLL_CLOSE(되돌리기는 PAYROLL_CLOSE_REVERT).
  { id: 'payRuns', label: '급여 차수', short: '급여차수', icon: LuCalendarCheck, module: 'payroll', permission: 'PAYROLL_CLOSE' },
  // 4대보험 관리(요율 조회·사업장 산재 요율, 2026-12-27). 서버 `/api/social-insurance` 와 같은 PAYROLL_CLOSE.
  { id: 'socialInsurance', label: '4대보험 관리', short: '4대보험', icon: LuShieldCheck, module: 'payroll', permission: 'PAYROLL_CLOSE' },
  // 원천세 신고·간이지급명세서(#554). 각 하위 옵션을 켠 고객사만. 서버 `/api/withholding-tax`·`/api/simple-pay-stmt` 와 같은 PAYROLL_CLOSE.
  { id: 'withholdingTax', label: '원천세 신고', short: '원천세', icon: LuReceipt, module: 'payroll', permission: 'PAYROLL_CLOSE', option: 'payroll.withholding_tax' },
  { id: 'simplePayStmt', label: '간이지급명세서', short: '간이지급', icon: LuFileSpreadsheet, module: 'payroll', permission: 'PAYROLL_CLOSE', option: 'payroll.simple_pay_stmt' },
  // 연말정산 기준 관리·소득 대사(#563). 연말정산 하위 옵션을 켠 고객사만. 서버 `/api/year-end-settlement` 와 같은 PAYROLL_CLOSE.
  { id: 'yearEndSettlement', label: '연말정산', short: '연말정산', icon: LuCalculator, module: 'payroll', permission: 'PAYROLL_CLOSE', option: 'payroll.year_end_settlement' },
  // 인건비 통계(#516). 서버 `/api/pay-labor-cost` 와 같은 PAYROLL_CLOSE.
  { id: 'payLaborCost', label: '인건비 통계', short: '인건비', icon: LuChartColumn, module: 'payroll', permission: 'PAYROLL_CLOSE' },
  // 전자결재
  // 전자결재 = Spring 공통 결재함(#79). 옛 Node 결재 화면과 따로 있던 '결재함' 메뉴를 하나로 합쳤다.
  { id: 'approvals', label: '전자결재', short: '결재', icon: LuFileCheck, module: 'approval', top: true },
  { id: 'formRequests', label: '신청서', short: '신청서', icon: LuFilePen, module: 'approval' },
  { id: 'forms', label: '신청서 양식 관리', short: '양식', icon: LuLayoutList, module: 'approval', roles: ['HR', 'ADMIN'], permission: 'CODE_WRITE' },
  // 단독 메뉴
  { id: 'messages', label: '메시지', short: '메시지', icon: LuMessageCircle, module: 'messages' },
  // 시스템관리
  { id: 'codes', label: '공통코드 관리', short: '코드', icon: LuListTree, module: 'system', roles: ['HR', 'ADMIN'], permission: 'CODE_WRITE' },
  { id: 'enterSettings', label: '회사 설정', short: '회사설정', icon: LuSlidersHorizontal, module: 'system', roles: ['HR', 'ADMIN'], permission: 'EMP_WRITE' },
  { id: 'enterCompanies', label: '법인 관리', short: '법인', icon: LuBuilding2, module: 'system', permission: 'ENTER_COMPANY_MANAGE' },
  { id: 'tenantRoles', label: '역할·권한', short: '역할', icon: LuShieldCheck, module: 'system', permission: 'ROLE_MANAGE' },
  { id: 'appUsers', label: '로그인 계정', short: '계정', icon: LuLogIn, module: 'system', permission: 'ROLE_MANAGE' },
  { id: 'attendanceRecordPolicies', label: '근태 실적 기준', short: '실적기준', icon: LuClipboardCheck, module: 'system', needs: 'attendance', permission: 'ATTENDANCE_RECORD_POLICY_ADMIN' },
  // 휴대폰 GPS 출퇴근(#73)의 사업장 기준점·반경. 근태 실적 기준 담당자와 같은 권한
  { id: 'workSiteGeofences', label: '사업장 좌표·반경', short: '사업장좌표', icon: LuMapPin, module: 'system', needs: 'attendance', permission: 'ATTENDANCE_RECORD_POLICY_ADMIN' },
  { id: 'targetRules', label: '대상자 조건 미리보기', short: '대상자', icon: LuFilter, module: 'system', permission: 'EMP_WRITE' },
  { id: 'apiKeys', label: 'API 키', short: 'API키', icon: LuKeyRound, module: 'system', permission: 'API_KEY_MANAGE' },
  { id: 'sso', label: '회사 계정 로그인(SSO)', short: 'SSO', icon: LuLogIn, module: 'system', permission: 'ENTER_COMPANY_MANAGE' },
  { id: 'privacyLogs', label: '개인정보 조회 로그', short: '로그', icon: LuShieldCheck, module: 'system', roles: ['ADMIN'], permission: 'PRIVACY_LOG_READ' },
  // 메뉴 관리(#246): 역할·권한과 같은 관리자(ROLE_MANAGE). 서버 ScreenCatalog 의 필수 화면(숨김 불가)
  { id: 'menus', label: '메뉴 관리', short: '메뉴', icon: LuPanelsTopLeft, module: 'system', permission: 'ROLE_MANAGE' },
  { id: 'settings', label: '설정', short: '설정', icon: LuSettings, module: 'settings' },
];

/** 역할로 조회가 허용된 화면은 쓰기 권한을 회수해도 메뉴에 남긴다. */
const canViewNavItem = (n: NavItem, role: Role, permissions: readonly string[]) =>
  n.roles?.includes(role) || (n.permission ? hasPermission(n.permission, permissions) : !n.roles);

export const navFor = (role: Role, permissions: readonly string[] = []) =>
  NAV.filter((n) => canViewNavItem(n, role, permissions));

/** 법인 관리(목록·추가·사용 중지)를 하는 그룹 관리자(#130). 메뉴 표시용이며 실제 차단은 서버 ENTER_COMPANY_MANAGE 검사가 한다. */
export const canManageEnterCompanies = (permissions: readonly string[]) => permissions.includes('ENTER_COMPANY_MANAGE');

/** 고객사 역할·권한을 관리하는 그룹 관리자(#180). 메뉴 표시용이며 실제 차단은 서버 ROLE_MANAGE 검사가 한다. */
export const canManageRoles = (permissions: readonly string[]) => permissions.includes('ROLE_MANAGE');

/** Open API 키를 발급·폐기하는 그룹 관리자(#203). 메뉴 표시용이며 실제 차단은 서버 API_KEY_MANAGE 검사가 한다. */
export const canManageApiKeys = (permissions: readonly string[]) => permissions.includes('API_KEY_MANAGE');
/** 근태 실적 기준(간주·타각 정책) 담당자(#284). 메뉴 표시용이며 실제 차단은 서버 ATTENDANCE_RECORD_POLICY_ADMIN 검사가 한다. */
export const canManageRecordPolicies = (permissions: readonly string[]) => permissions.includes('ATTENDANCE_RECORD_POLICY_ADMIN');

/** 급여 입력 원장(#302). 서버 `/api/payroll-inputs` 와 같은 PAYROLL_CLOSE. 메뉴 표시용이며 실제 차단은 서버가 한다. */
export const canManagePayrollInputs = (permissions: readonly string[]) => permissions.includes('PAYROLL_CLOSE');

/**
 * 근태 월 마감 탭(#301). 서버 `GET /api/attendance/month-close/{월}` 와 같이 ATTENDANCE_CLOSE·ATTENDANCE_CLOSE_REVERT 중 하나면 본다.
 * 다음 단계로·일정 저장·수정 요청 처리는 ATTENDANCE_CLOSE, 되돌리기는 ATTENDANCE_CLOSE_REVERT. 실제 차단은 서버가 한다.
 */
export const canViewAttendanceClose = (permissions: readonly string[]) => hasPermission(ATTENDANCE_CLOSE_VIEW, permissions);
export const canAdvanceAttendanceClose = (permissions: readonly string[]) => permissions.includes('ATTENDANCE_CLOSE');
export const canRevertAttendanceClose = (permissions: readonly string[]) => permissions.includes('ATTENDANCE_CLOSE_REVERT');
/** 근무 집계 탭(#314). 서버 `/api/attendance/daily-summaries` 조회와 같은 EMP_READ_ALL, 다시 계산은 EMP_WRITE. 실제 차단은 서버가 한다. */
export const canViewWorkSummary = (permissions: readonly string[]) => permissions.includes('EMP_READ_ALL');
export const canRecalculateWorkSummary = (permissions: readonly string[]) => permissions.includes('EMP_WRITE');

/** 대상자 조건 미리보기(#213). 서버 `POST /api/target-rules/preview` 와 같은 권한(EMP_READ_ALL·EMP_WRITE·CODE_WRITE 중 하나). */
export const canPreviewTargets = (permissions: readonly string[]) => ['EMP_READ_ALL', 'EMP_WRITE', 'CODE_WRITE'].some((p) => permissions.includes(p));

/** 신청서 양식 관리(#218). 서버 `/api/forms`·결재선 템플릿 API 와 같은 CODE_WRITE. 메뉴 표시용이며 실제 차단은 서버가 한다. */
export const canManageForms = (permissions: readonly string[]) => permissions.includes('CODE_WRITE');

/** 공통코드를 관리하는 역할(인사담당자·관리자). */
export const canManageCodes = (role: Role, permissions: readonly string[] = []) => navFor(role, permissions).some((n) => n.id === 'codes');

/** 근태코드를 관리하는 역할(인사담당자·관리자, #143). 쓰기 API 는 서버가 CODE_WRITE 로 다시 막는다. */
export const canManageAttendanceCodes = (role: Role, permissions: readonly string[] = []) => navFor(role, permissions).some((n) => n.id === 'attendanceCodes');

/** 그 법인의 회사 설정(상시근로자 수 등)을 관리하는 역할(인사담당자·관리자, #131). 실제 차단은 서버 EMP_WRITE 검사가 한다. */
export const canManageEnterSettings = (role: Role, permissions: readonly string[] = []) => navFor(role, permissions).some((n) => n.id === 'enterSettings');

/** 근무유형을 관리하는 역할(인사담당자·관리자, #25). 화면에서만 막는다. 백엔드 권한 검사는 인증·권한 이슈에서 붙인다. */
export const canManageWorkPatterns = (role: Role, permissions: readonly string[] = []) => navFor(role, permissions).some((n) => n.id === 'workPatterns');

/** 근로자대표 서면합의서를 관리하는 역할(인사담당자·관리자, #27). 메뉴 표시용이며 실제 차단은 서버 EMP_WRITE·EMP_READ_ALL 검사가 한다. */
export const canManageAgreements = (role: Role, permissions: readonly string[] = []) => navFor(role, permissions).some((n) => n.id === 'agreements');

/**
 * 휴일 달력을 관리(공휴일 자료 불러오기·회사휴일·휴일 대체)하는 역할(#26). 달력 보기는 모두 가능.
 * 화면 표시용이며 실제 차단은 서버 EMP_WRITE 권한 검사가 한다. 근무유형 관리와 같은 역할(인사담당자·관리자).
 */
export const canManageHolidays = (role: Role, permissions: readonly string[] = []) => canManageWorkPatterns(role, permissions);

/** 퇴직 처리·사용증명서·보존기한 목록을 다루는 역할(인사담당자·관리자, #18). 메뉴 표시용이며 실제 차단은 서버 EMP_WRITE·EMP_READ_ALL 검사가 한다. */
export const canManageRetirements = (role: Role, permissions: readonly string[] = []) => navFor(role, permissions).some((n) => n.id === 'retirements');

/** 육아휴직·근로시간 단축·가족돌봄휴직 신청을 입력·승인하는 역할(인사담당자·관리자, #37). 메뉴 표시용이며 실제 차단은 서버 EMP_WRITE·EMP_READ_ALL 검사가 한다. */
export const canManageFamilyLeaves = (role: Role, permissions: readonly string[] = []) => navFor(role, permissions).some((n) => n.id === 'familyLeaves');

/** 인사발령 등록·확정·취소·일괄 발령을 하는 역할(인사담당자·관리자, #60). 메뉴 표시용이며 실제 차단은 서버 EMP_WRITE·EMP_READ_ALL 검사가 한다. */
export const canManageAppointments = (role: Role, permissions: readonly string[] = []) => navFor(role, permissions).some((n) => n.id === 'appointments');

/** 개인정보 조회 로그를 보는 역할(관리자, #19). 메뉴 표시용이며 실제 차단은 서버 PRIVACY_LOG_READ 권한 검사가 한다. */
export const canReadPrivacyLogs = (role: Role, permissions: readonly string[] = []) => navFor(role, permissions).some((n) => n.id === 'privacyLogs');

/**
 * 조직도에서 부서를 추가·이동할 수 있는 역할(인사담당자·관리자, #13). 일반 사원은 조회만.
 * 화면에서만 막는 것이다. 백엔드 쓰기 권한 검사는 인증·권한 이슈에서 붙인다(docs/org-history-design.md 6장).
 */
export const ORG_MANAGER_ROLES: readonly Role[] = ['HR', 'ADMIN'];
export const canManageOrg = (role: Role, permissions: readonly string[] = []) => ORG_MANAGER_ROLES.includes(role) || permissions.includes('ORG_WRITE');

/** 화면 동작(서버 ScreenAction). 저장·삭제는 조회를 포함한다(설계 3.4). */
export type ScreenAct = 'VIEW' | 'WRITE' | 'DELETE';

/**
 * 그 화면에서 그 동작을 할 수 있는지(#248·#249, docs/menu-permission-design.md 4장). 서버가 준 화면별 동작 권한
 * (`/api/auth/me` screens)을 단일 기준으로 쓰고, 없으면(데모·이전 서버) fallback(기존 역할·작업 권한 규칙)을 쓴다. 기존 검사를 별도로 하는 화면은 기본값 true를 쓴다.
 * 버튼 표시용이며 실제 차단은 서버 화면 권한 검사가 한다.
 */
export const canScreen = (screens: Readonly<Record<string, readonly string[]>> | undefined, id: PageId, act: ScreenAct, fallback = true) =>
  screens ? (screens[id] ?? []).includes(act) : fallback;

export const navById = (id: PageId) => NAV.find((n) => n.id === id)!;

/**
 * 메뉴에 그리는 대메뉴 머리. 첫 대메뉴 8개는 id = 모듈 id(서버 iconKey), 관리자가 더한 대메뉴는 `group-{groupId}`(#246).
 */
export interface NavGroupHead {
  id: string;
  label: string;
  icon: IconType;
}

/** 관리자가 더한 대메뉴의 기본 아이콘(아이콘 고르기는 후속, 설계 2장). */
export const DEFAULT_GROUP_ICON: IconType = LuFolder;

export interface NavGroup {
  module: NavGroupHead;
  /** 이 역할이 볼 수 있는 중메뉴만. 하나뿐이면 대메뉴를 누르면 바로 그 화면으로 간다. */
  items: NavItem[];
}

/**
 * 고객사가 켠 모듈인지(#154, docs/saas-design.md 2.4). modules 가 없으면(데모·이전 서버) 모두 켠 것으로 본다.
 * 화면 표시용이며 실제 차단은 서버 @RequiresModule 검사(403 "구독하지 않은 기능이에요")가 한다.
 */
export const moduleEnabled = (id: ModuleId, modules?: readonly string[]) => modules == null || modules.includes(id);

/**
 * 고객사가 켠 모듈 하위 옵션인지(#283). 옵션 전용 메뉴·설정은 이것으로 숨긴다. options 가 없으면(데모·이전 서버)
 * 부모 모듈만 본다. 서버 options 는 부모 모듈이 꺼지면 이미 빠져 있고, 실제 차단은 서버 @RequiresModuleOption(403)이 한다.
 */
export const optionEnabled = (key: ModuleOptionKey, options?: readonly string[], modules?: readonly string[]) => {
  const parent = MODULE_OPTIONS.find((o) => o.key === key)?.module;
  return parent != null && moduleEnabled(parent, modules) && (options == null || options.includes(key));
};

/** 서버 대메뉴 → 머리(이름·아이콘). iconKey 가 모듈 id 면 그 모듈 아이콘, 없으면 기본 아이콘. */
const groupHead = (g: MyMenu['groups'][number]): NavGroupHead => {
  const mod = MODULES.find((m) => m.id === g.iconKey);
  return { id: mod ? mod.id : `group-${g.groupId ?? g.name}`, label: g.name, icon: mod?.icon ?? DEFAULT_GROUP_ICON };
};

/**
 * 서버 메뉴가 없으면 기본 배치에도 같은 조회 권한을 적용한다.
 * forms·appointments·retirements는 화면 권한으로 전환되어 기존 작업 권한은 이전 서버·데모에서만 쓴다.
 * 나머지 화면은 별도 API 권한과 데이터 범위 검사를 유지한다.
 */
// #431 읽기 전용 급여 API는 본인 명세서와 확정 대장만 제공한다.
export const payrollArchiveBlocked = (id: PageId, readOnly?: Readonly<Record<string, string>>) =>
  !!readOnly?.payroll && moduleOf(id) === 'payroll' && id !== 'payroll' && id !== 'payRuns';

export const navGroupsFor = (
  role: Role, permissions: readonly string[] = [], modules?: readonly string[], menu?: MyMenu | null,
  screens?: Readonly<Record<string, readonly string[]>>,
  readOnly?: Readonly<Record<string, string>>,
  options?: readonly string[],
): NavGroup[] => {
  const items = (screens ? NAV.filter((n) => {
    if (!canScreen(screens, n.id, 'VIEW')) return false;
    if (n.id === 'forms' || n.id === 'appointments' || n.id === 'retirements') return true;
    if (n.id === 'targetRules') return canPreviewTargets(permissions);
    return canViewNavItem(n, role, permissions);
  }) : navFor(role, permissions)).filter((n) => !payrollArchiveBlocked(n.id, readOnly) && !optionOff(n.id, options, modules));
  if (menu) {
    const allowed = new Map(items.map((n) => [n.id as string, n]));
    return menu.groups
      .map((g) => ({
        module: groupHead(g),
        items: g.items.flatMap((i) => {
          const n = allowed.get(i.screenId);
          return n && offModuleOf(n.id, modules) === null ? [{ ...n, label: i.label, short: i.shortLabel }] : [];
        }),
      }))
      .filter((g) => g.items.length > 0);
  }
  return MODULES
    .filter((module) => moduleEnabled(module.id, modules))
    .map((module) => ({ module, items: items.filter((n) => n.module === module.id && offModuleOf(n.id, modules) === null) }))
    .filter((g) => g.items.length > 0);
};

/** 화면이 속한 대메뉴 */
export const moduleOf = (id: PageId): ModuleId => navById(id).module;

/** 화면을 막는 꺼진 모듈(#154·#287): 화면의 대메뉴, 그다음 화면이 부르는 다른 모듈(needs). 다 켜졌으면 null */
export const offModuleOf = (id: PageId, modules?: readonly string[]): ModuleId | null => {
  const n = navById(id);
  if (!moduleEnabled(n.module, modules)) return n.module;
  return n.needs && !moduleEnabled(n.needs, modules) ? n.needs : null;
};

/** 화면이 요구하는 하위 옵션이 꺼졌는지(#554). 메뉴·직접 경로 모두 숨긴다. 옵션 없는 화면은 false */
export const optionOff = (id: PageId, options?: readonly string[], modules?: readonly string[]): boolean => {
  const need = navById(id).option;
  return need != null && !optionEnabled(need, options, modules);
};

/** 지금 메뉴에서 화면이 들어 있는 대메뉴 머리 id. 메뉴에 없으면(숨김·권한 없음) 코드 모듈 id. */
export const groupIdOf = (groups: readonly NavGroup[], id: PageId): string =>
  groups.find((g) => g.items.some((n) => n.id === id))?.module.id ?? moduleOf(id);

/** 데스크톱 상단 pill 을 두는 대메뉴: 코드 기본값에서 대표 화면(top)이 있던 모듈. */
const TOP_GROUPS: readonly string[] = NAV.filter((n) => n.top).map((n) => n.module);

/**
 * 데스크톱 상단 pill(#246). 위 대메뉴마다 그 대메뉴의 **첫 번째 보이는 화면**을 대표로 보인다(설계 2장).
 * 기본 배치에서는 nav.ts 의 top 화면과 같다.
 */
export const topPillsFor = (groups: readonly NavGroup[]): NavItem[] =>
  groups.filter((g) => TOP_GROUPS.includes(g.module.id)).map((g) => g.items[0]);
