import { SeveranceLink } from '../Severance';
import { useData } from '../../state/store';
import { moduleEnabled, canManagePayrollInputs, canScreen } from '../../nav';
import { useIsMobile } from '../../hooks/useMediaQuery';
import { useStore, type PageId } from '../../state/store';
import { Toasts } from '../ui';
import { DesktopNav } from './DesktopNav';
import { MobileSidebar } from './MobileSidebar';
import { HomePage } from '../../pages/HomePage';
import { AttendancePage } from '../../pages/AttendancePage';
import { AttendanceStatusPage } from '../../pages/AttendanceStatusPage';
import { FlexWorkPage } from '../../pages/FlexWorkPage';
import { PayrollPage } from '../../pages/PayrollPage';
import { MessagesPage } from '../../pages/MessagesPage';
import { PeoplePage } from '../../pages/PeoplePage';
import { OrgPage } from '../../pages/OrgPage';
import { SettingsPage } from '../../pages/SettingsPage';
import { CodesPage } from '../../pages/CodesPage';
import { WorkPatternsPage } from '../../pages/WorkPatternsPage';
import { PrivacyLogsPage } from '../../pages/PrivacyLogsPage';
import { HolidaysPage } from '../../pages/HolidaysPage';
import { AgreementsPage } from '../../pages/AgreementsPage';
import { RetirementsPage } from '../../pages/RetirementsPage';
import { FamilyLeavesPage } from '../../pages/FamilyLeavesPage';
import { AppointmentsPage } from '../../pages/AppointmentsPage';
import { OvertimePage } from '../../pages/OvertimePage';
import { LeavePage } from '../../pages/LeavePage';
import { LeavePromotionPage } from '../../pages/LeavePromotionPage';
import { LeaveGrantsPage } from '../../pages/LeaveGrantsPage';
import { ApprovalInboxPage } from '../../pages/ApprovalInboxPage';
import { AttendanceCodesPage } from '../../pages/AttendanceCodesPage';
import { EnterSettingsPage } from '../../pages/EnterSettingsPage';
import { EnterCompaniesPage } from '../../pages/EnterCompaniesPage';
import { TenantRolesPage } from '../../pages/TenantRolesPage';
import { AppUsersPage } from '../../pages/AppUsersPage';
import { ApiKeysPage } from '../../pages/ApiKeysPage';
import { SsoSettingsPage } from '../../pages/SsoSettingsPage';
import { TargetRulePreviewPage } from '../../pages/TargetRulePreviewPage';
import { FormBuilderPage } from '../../pages/FormBuilderPage';
import { FormRequestsPage } from '../../pages/FormRequestsPage';
import { AttendanceRecordPoliciesPage } from '../../pages/AttendanceRecordPoliciesPage';
import { WorkSiteGeofencesPage } from '../../pages/WorkSiteGeofencesPage';
import { PayrollInputsPage } from '../../pages/PayrollInputsPage';
import { PayItemsPage } from '../../pages/PayItemsPage';
import { PayEmpInfoPage } from '../../pages/PayEmpInfoPage';
import { PayRunsPage } from '../../pages/PayRunsPage';
import { SocialInsurancePage } from '../../pages/SocialInsurancePage';
import { AttendanceExceptionsPage } from '../../pages/AttendanceExceptionsPage';
import { AttendanceClosingPage } from '../../pages/AttendanceClosingPage';
import { HrStatsPage } from '../../pages/HrStatsPage';
import { CertificatesPage } from '../../pages/CertificatesPage';
import { ModuleOffPage } from '../../pages/ModuleOffPage';
import { MenusPage } from '../../pages/MenusPage';
import { PayPaymentDataPage } from '../../pages/PayPaymentDataPage';
import { YearEndSettlementPage } from '../../pages/YearEndSettlementPage';
import { PayLaborCostPage } from '../../pages/PayLaborCostPage';
import { offModuleOf, optionOff, payrollArchiveBlocked } from '../../nav';
import { useEffect, useState, type JSX } from 'react';
import { trialDaysLeft } from '../../api/trial';
import { seoulToday } from '../../lib/orgTree';
import { SupportBanner } from '../SupportBanner';
import { SupportCtx } from '../../state/support';
import { ModuleEndingBanner, ReadOnlyBanner, ReadOnlyCtx, readOnlyOf, SensitivePurgeBanner } from '../../state/readOnly';

const PAGES: Record<PageId, () => JSX.Element> = {
  home: HomePage,
  attendance: AttendancePage,
  attendanceStatus: () => <AttendanceStatusPage />,
  flexWork: FlexWorkPage,
  payroll: () => <PayrollPage />,
  approvals: ApprovalInboxPage,
  messages: MessagesPage,
  people: PeoplePage,
  org: OrgPage,
  settings: SettingsPage,
  codes: CodesPage,
  workPatterns: WorkPatternsPage,
  holidays: HolidaysPage,
  agreements: AgreementsPage,
  familyLeaves: FamilyLeavesPage,
  retirements: RetirementWithPay,
  appointments: AppointmentsPage,
  privacyLogs: PrivacyLogsPage,
  overtime: OvertimePage,
  attendanceExceptions: AttendanceExceptionsPage,
  leaves: LeavePage,
  leavePromotion: LeavePromotionPage,
  leaveGrants: LeaveGrantsPage,
  attendanceCodes: AttendanceCodesPage,
  enterSettings: EnterSettingsPage,
  enterCompanies: EnterCompaniesPage,
  tenantRoles: TenantRolesPage,
  appUsers: AppUsersPage,
  apiKeys: ApiKeysPage,
  sso: SsoSettingsPage,
  targetRules: TargetRulePreviewPage,
  forms: FormBuilderPage,
  formRequests: FormRequestsPage,
  attendanceRecordPolicies: AttendanceRecordPoliciesPage,
  workSiteGeofences: WorkSiteGeofencesPage,
  payrollInputs: PayrollInputsPage,
  payItems: PayItemsPage,
  payEmpInfo: PayEmpInfoPage,
  withholdingTax: () => <PayPaymentDataPage screen="withholdingTax" />,
  simplePayStmt: () => <PayPaymentDataPage screen="simplePayStmt" />,
  yearEndSettlement: YearEndSettlementPage,
  payLaborCost: PayLaborCostPage,
  payRuns: PayRunsPage,
  socialInsurance: SocialInsurancePage,
  attendanceClosing: AttendanceClosingPage,
  hrStats: () => <HrStatsPage />,
  certificates: CertificatesPage,
  menus: MenusPage,
};

/**
 * 무료체험 안내 배너(#178). 이메일 발송 수단이 없어서 만료 7일·1일 전 안내를 화면으로 한다(운영자에게는 텔레그램).
 * 체험 중에는 늘 종료일을 보이고, 7일 이내면 강조한다. 체험이 끝나면 고객사가 정지되어 로그인할 수 없다.
 */
export function TrialBanner({ trialEndsAt, today = seoulToday() }: { trialEndsAt: string | null; today?: string }) {
  if (!trialEndsAt) return null;
  const left = trialDaysLeft(trialEndsAt, today);
  const end = trialEndsAt.slice(0, 10);
  const soon = left <= 7;
  return (
    <p className={`badge${soon ? ' badge--red' : ''}`} role={soon ? 'alert' : 'status'} aria-label="무료체험 안내">
      무료체험 중이에요 · {end}에 끝나요{left <= 1 ? (left <= 0 ? ' (오늘 종료)' : ' (내일 종료)') : soon ? ` (${left}일 남음)` : ''}.
      {' '}계속 쓰려면 운영자에게 정식 전환을 요청해 주세요.
    </p>
  );
}

/** Desktop: top pill bar + floating dock (video 2). Mobile: glass sidebar (video 3). */
export function AppShell() {
  const { page, data, refreshSession } = useStore();
  const mobile = useIsMobile();
  const Page = PAGES[page];
  // 고객사가 끈 대메뉴의 화면에 주소로 들어오면 안내 화면(#154). 데이터를 부르지 않게 화면 자체를 그리지 않는다.
  // 다른 대메뉴에 있어도 꺼진 모듈의 API 를 부르는 화면(needs, #287)은 같은 안내 화면을 보인다.
  const offMod = offModuleOf(page, data?.me.modules);
  // right after login everything waits for the scene change before rising in
  const [entering, setEntering] = useState(true);
  useEffect(() => { const t = setTimeout(() => setEntering(false), 2200); return () => clearTimeout(t); }, []);
  const support = data?.me.support ?? null;
  // 해지 뒤 읽기 전용 기간(#428): 안내 띠를 보이고 공통 버튼 묶음의 저장·추가 버튼을 숨긴다(차단은 서버 403).
  const readOnly = offMod ? null : readOnlyOf(page, data?.me.readOnlyModules);
  return (
    <SupportCtx.Provider value={support}>
    <div className={`shell ${mobile ? 'shell--mobile' : 'shell--desktop'}${entering ? ' entering' : ''}`}>
      {mobile ? <MobileSidebar /> : <DesktopNav />}
      {/* 지원 전환 중 띠(#199). 데스크톱·모바일(사이드바) 모두 화면 위에 보인다 */}
      <SupportBanner status={support} onEnded={() => void refreshSession()} />
      <TrialBanner trialEndsAt={data?.me.trialEndsAt ?? null} />
      <ModuleEndingBanner endings={data?.me.moduleEndings} />
      <SensitivePurgeBanner purges={data?.me.sensitivePurges} />
      {/* key → remount on page change, which replays the staggered rise animation.
          법인을 바꾸면(#120) 화면이 직접 부르는 API(출퇴근·사원 목록 등)도 새 법인으로 다시 불러오게 다시 그린다. */}
      <main key={`${data?.me.enterCd ?? ''}:${page}`} className={readOnly ? 'page page--readonly' : 'page'}>
        <ReadOnlyBanner info={readOnly} />
        <ReadOnlyCtx.Provider value={readOnly}>
          {offMod ? <ModuleOffPage module={offMod} /> : payrollArchiveBlocked(page, data?.me.readOnlyModules)
            ? <p className="muted">읽기 전용 기간에는 급여명세서와 확정된 급여대장만 볼 수 있어요.</p>
            // 꺼진 하위 옵션의 화면(#554)은 주소로 들어와도 그리지 않는다(데이터를 부르지 않게). 차단은 서버 403.
            : optionOff(page, data?.me.options, data?.me.modules) ? <p className="muted">이 메뉴는 사용하지 않도록 설정되어 있어요.</p>
            : <Page />}
        </ReadOnlyCtx.Provider>
      </main>
      <Toasts />
    </div>
    </SupportCtx.Provider>
  );
}

function RetirementWithPay() {
  const { me } = useData();
  const allowed = moduleEnabled('payroll', me.modules) && canManagePayrollInputs(me.permissions)
    && canScreen(me.screens, 'payEmpInfo', 'VIEW');
  return <RetirementsPage amountLink={allowed ? id => <SeveranceLink key={id} empId={id}
    canWrite={!me.readOnlyModules?.payroll && canScreen(me.screens, 'payEmpInfo', 'WRITE')} /> : undefined} />;
}
