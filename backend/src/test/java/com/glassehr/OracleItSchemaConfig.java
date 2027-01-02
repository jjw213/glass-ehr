package com.glassehr;

import com.glassehr.legalrate.OracleLegalRateSchema;
import javax.sql.DataSource;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.orm.jpa.EntityManagerFactoryDependsOnPostProcessor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

/**
 * Oracle 통합 테스트(ORACLE_IT=true)용: 빈 DB에 마이그레이션을 적용한 뒤 JPA를 띄운다.
 * JPA는 {@code ddl-auto: validate} 라서 엔티티 테이블이 없으면 컨텍스트가 뜨지 않는다.
 * 그래서 EntityManagerFactory 가 이 빈에 의존하게 해, 스키마 검증 전에 테이블을 만든다.
 * 이미 있으면 건너뛴다(같은 DB로 여러 번 돌려도 된다).
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "ORACLE_IT", havingValue = "true")
public class OracleItSchemaConfig {

    static final String BEAN = "oracleItSchema";

    /** 스키마 적용 완료 표시용 빈. */
    public static final class Applied {
    }

    @Bean(name = BEAN)
    Applied oracleItSchema(DataSource dataSource) {
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        OracleLegalRateSchema.ensure(jdbc);
        Integer n = jdbc.queryForObject(
                "SELECT COUNT(*) FROM user_tables WHERE table_name = 'COMMON_CODE_GROUP'", Integer.class);
        if (n == null || n == 0) {
            // V006(DDL)·V007(시드)을 차례로. ResourceDatabasePopulator 는 자동 커밋으로 실행한다.
            new ResourceDatabasePopulator(
                    new ClassPathResource("db/oracle/V006__common_code.sql"),
                    new ClassPathResource("db/oracle/V007__common_code_seed.sql"))
                    .execute(dataSource);
        }
        Integer org = jdbc.queryForObject(
                "SELECT COUNT(*) FROM user_tables WHERE table_name = 'ORG_DEPT'", Integer.class);
        if (org == null || org == 0) {
            new ResourceDatabasePopulator(new ClassPathResource("db/oracle/V008__org_dept.sql")).execute(dataSource);
        }
        Integer emp = jdbc.queryForObject(
                "SELECT COUNT(*) FROM user_tables WHERE table_name = 'EMPLOYEE'", Integer.class);
        if (emp == null || emp == 0) {
            new ResourceDatabasePopulator(new ClassPathResource("db/oracle/V009__employee.sql")).execute(dataSource);
        }
        Integer retention = jdbc.queryForObject(
                "SELECT COUNT(*) FROM legal_rate_item WHERE item_code = 'EMPLOYEE_RECORD_RETENTION_YEARS'", Integer.class);
        if (retention == null || retention == 0) {
            new ResourceDatabasePopulator(new ClassPathResource("db/oracle/V010__legal_rate_item_record_retention.sql"))
                    .execute(dataSource);
        }
        Integer fixedTerm = jdbc.queryForObject(
                "SELECT COUNT(*) FROM legal_rate_item WHERE item_code = 'FIXED_TERM_MAX_USE_YEARS'", Integer.class);
        if (fixedTerm == null || fixedTerm == 0) {
            new ResourceDatabasePopulator(new ClassPathResource("db/oracle/V011__legal_rate_item_fixed_term_limit.sql"))
                    .execute(dataSource);
        }
        Integer contract = jdbc.queryForObject(
                "SELECT COUNT(*) FROM user_tables WHERE table_name = 'EMPLOYMENT_CONTRACT'", Integer.class);
        if (contract == null || contract == 0) {
            new ResourceDatabasePopulator(new ClassPathResource("db/oracle/V012__employment_contract.sql"))
                    .execute(dataSource);
        }
        Integer auth = jdbc.queryForObject(
                "SELECT COUNT(*) FROM user_tables WHERE table_name = 'APP_USER'", Integer.class);
        if (auth == null || auth == 0) {
            new ResourceDatabasePopulator(new ClassPathResource("db/oracle/V013__auth_role_privacy_log.sql"))
                    .execute(dataSource);
        }
        Integer appointment = jdbc.queryForObject(
                "SELECT COUNT(*) FROM user_tables WHERE table_name = 'HR_APPOINTMENT'", Integer.class);
        if (appointment == null || appointment == 0) {
            new ResourceDatabasePopulator(new ClassPathResource("db/oracle/V014__hr_appointment.sql"))
                    .execute(dataSource);
        }
        Integer apptCancel = jdbc.queryForObject(
                "SELECT COUNT(*) FROM user_tables WHERE table_name = 'HR_APPOINTMENT_CANCEL'", Integer.class);
        if (apptCancel == null || apptCancel == 0) {
            // #59: employee.emp_status 추가와 취소 발령 연결 테이블
            new ResourceDatabasePopulator(new ClassPathResource("db/oracle/V019__hr_appointment_apply_cancel.sql"))
                    .execute(dataSource);
        }
        Integer workItems = jdbc.queryForObject(
                "SELECT COUNT(*) FROM legal_rate_item WHERE item_code = 'DAILY_STANDARD_WORK_HOURS'", Integer.class);
        if (workItems == null || workItems == 0) {
            new ResourceDatabasePopulator(new ClassPathResource("db/oracle/V015__legal_rate_items_work_pattern.sql"))
                    .execute(dataSource);
        }
        Integer holidayItem = jdbc.queryForObject(
                "SELECT COUNT(*) FROM legal_rate_item WHERE item_code = 'PUBLIC_HOLIDAY_PAID_MIN_HEADCOUNT'",
                Integer.class);
        if (holidayItem == null || holidayItem == 0) {
            new ResourceDatabasePopulator(
                    new ClassPathResource("db/oracle/V018__legal_rate_item_public_holiday_paid.sql")).execute(dataSource);
        }
        Integer pattern = jdbc.queryForObject(
                "SELECT COUNT(*) FROM user_tables WHERE table_name = 'WORK_PATTERN'", Integer.class);
        if (pattern == null || pattern == 0) {
            new ResourceDatabasePopulator(new ClassPathResource("db/oracle/V016__work_pattern.sql")).execute(dataSource);
        }
        Integer holiday = jdbc.queryForObject(
                "SELECT COUNT(*) FROM user_tables WHERE table_name = 'HOLIDAY'", Integer.class);
        if (holiday == null || holiday == 0) {
            new ResourceDatabasePopulator(new ClassPathResource("db/oracle/V017__holiday_calendar.sql"))
                    .execute(dataSource);
        }
        Integer agreementFile = jdbc.queryForObject(
                "SELECT COUNT(*) FROM user_tables WHERE table_name = 'WORKER_REP_AGREEMENT_FILE'", Integer.class);
        if (agreementFile == null || agreementFile == 0) {
            new ResourceDatabasePopulator(new ClassPathResource("db/oracle/V020__worker_rep_agreement_ext.sql"))
                    .execute(dataSource);
        }
        Integer punch = jdbc.queryForObject(
                "SELECT COUNT(*) FROM user_tables WHERE table_name = 'ATTENDANCE_PUNCH'", Integer.class);
        if (punch == null || punch == 0) {
            new ResourceDatabasePopulator(new ClassPathResource("db/oracle/V021__attendance_punch.sql"))
                    .execute(dataSource);
        }
        Integer retirement = jdbc.queryForObject(
                "SELECT COUNT(*) FROM user_tables WHERE table_name = 'RETIREMENT_CASE'", Integer.class);
        if (retirement == null || retirement == 0) {
            // #18: 해고 예고 legal_rate 항목 2개 + 퇴직 처리·체크리스트·사용증명서 테이블
            new ResourceDatabasePopulator(new ClassPathResource("db/oracle/V022__retirement_process.sql"))
                    .execute(dataSource);
        }
        Integer dailySummary = jdbc.queryForObject(
                "SELECT COUNT(*) FROM user_tables WHERE table_name = 'ATTENDANCE_DAILY_SUMMARY'", Integer.class);
        if (dailySummary == null || dailySummary == 0) {
            new ResourceDatabasePopulator(new ClassPathResource("db/oracle/V023__attendance_daily_summary.sql"),
                    new ClassPathResource("db/oracle/V048__daily_summary_recognized_minutes.sql"))
                    .execute(dataSource);
        }
        Integer approval = jdbc.queryForObject(
                "SELECT COUNT(*) FROM user_tables WHERE table_name = 'APPROVAL_DOC'", Integer.class);
        if (approval == null || approval == 0) {
            // #30: 공통 결재(템플릿·문서·스냅샷·처리 이력)
            new ResourceDatabasePopulator(new ClassPathResource("db/oracle/V024__approval.sql"))
                    .execute(dataSource);
        }
        Integer overtime = jdbc.queryForObject(
                "SELECT COUNT(*) FROM user_tables WHERE table_name = 'OVERTIME_REQUEST'", Integer.class);
        if (overtime == null || overtime == 0) {
            // #30: 연장·휴일근로 신청, 특별연장근로 인가 정보
            new ResourceDatabasePopulator(new ClassPathResource("db/oracle/V025__overtime_request.sql"))
                    .execute(dataSource);
        }
        Integer familyLeave = jdbc.queryForObject(
                "SELECT COUNT(*) FROM user_tables WHERE table_name = 'FAMILY_LEAVE_REQUEST'", Integer.class);
        if (familyLeave == null || familyLeave == 0) {
            // #37: 육아휴직·단축·가족돌봄 legal_rate 항목 8개 + 신청 테이블
            new ResourceDatabasePopulator(new ClassPathResource("db/oracle/V026__family_leave_request.sql"))
                    .execute(dataSource);
        }
        Integer loginLog = jdbc.queryForObject(
                "SELECT COUNT(*) FROM user_tables WHERE table_name = 'LOGIN_ACCESS_LOG'", Integer.class);
        if (loginLog == null || loginLog == 0) {
            // #76: app_user 비밀번호·잠금 열, 로그인 접속기록, Spring Session 테이블
            new ResourceDatabasePopulator(new ClassPathResource("db/oracle/V027__app_user_login_session.sql"))
                    .execute(dataSource);
        }
        Integer flexItems = jdbc.queryForObject(
                "SELECT COUNT(*) FROM legal_rate_item WHERE item_code = 'FLEX_SHORT_UNIT_PERIOD_MAX_WEEKS'",
                Integer.class);
        if (flexItems == null || flexItems == 0) {
            // #38: 탄력적·선택적 근로시간제 legal_rate 항목 12개
            new ResourceDatabasePopulator(
                    new ClassPathResource("db/oracle/V028__legal_rate_items_flexible_work.sql")).execute(dataSource);
        }
        Integer flexPlan = jdbc.queryForObject(
                "SELECT COUNT(*) FROM user_tables WHERE table_name = 'FLEX_WORK_PLAN'", Integer.class);
        if (flexPlan == null || flexPlan == 0) {
            new ResourceDatabasePopulator(new ClassPathResource("db/oracle/V029__flex_work_assign.sql"))
                    .execute(dataSource);
        }
        Integer message = jdbc.queryForObject(
                "SELECT COUNT(*) FROM user_tables WHERE table_name = 'MSG_THREAD'", Integer.class);
        if (message == null || message == 0) {
            // #80: 사내 메시지 대화방·참여자·메시지·읽음
            new ResourceDatabasePopulator(new ClassPathResource("db/oracle/V030__message_thread.sql"))
                    .execute(dataSource);
        }
        Integer enterCompany = jdbc.queryForObject(
                "SELECT COUNT(*) FROM user_tables WHERE table_name = 'ENTER_COMPANY'", Integer.class);
        if (enterCompany == null || enterCompany == 0) {
            // #118: 법인 마스터 + 법인별 테이블 enter_cd
            new ResourceDatabasePopulator(new ClassPathResource("db/oracle/V031__enter_company_enter_cd.sql"))
                    .execute(dataSource);
        }
        Integer accessorEnter = jdbc.queryForObject("SELECT COUNT(*) FROM user_tab_columns "
                + "WHERE table_name = 'PRIVACY_ACCESS_LOG' AND column_name = 'ACCESSOR_ENTER_CD'", Integer.class);
        if (accessorEnter == null || accessorEnter == 0) {
            // #119: app_user·app_user_role 키에 법인, 개인정보 조회 로그 주체 법인
            new ResourceDatabasePopulator(new ClassPathResource("db/oracle/V032__app_user_enter_cd.sql"))
                    .execute(dataSource);
        }
        Integer targetEnter = jdbc.queryForObject("SELECT COUNT(*) FROM user_tab_columns "
                + "WHERE table_name = 'LOGIN_ACCESS_LOG' AND column_name = 'TARGET_ENTER_CD'", Integer.class);
        if (targetEnter == null || targetEnter == 0) {
            // #120: GROUP_ADMIN 역할·ENTER_SWITCH 권한, 법인 전환 접속기록
            new ResourceDatabasePopulator(new ClassPathResource("db/oracle/V033__group_admin_enter_switch.sql"))
                    .execute(dataSource);
        }
        Integer siteKeyCols = jdbc.queryForObject(
                "SELECT COUNT(*) FROM user_cons_columns WHERE constraint_name = 'PK_BIZ_SITE'", Integer.class);
        if (siteKeyCols == null || siteKeyCols < 2) {
            // #121: 공통코드·사업장·사번 채번 키에 법인
            new ResourceDatabasePopulator(new ClassPathResource("db/oracle/V034__code_site_enter_cd.sql"))
                    .execute(dataSource);
        }
        Integer deptKeyCols = jdbc.queryForObject(
                "SELECT COUNT(*) FROM user_cons_columns WHERE constraint_name = 'PK_ORG_DEPT'", Integer.class);
        if (deptKeyCols == null || deptKeyCols < 2) {
            // #122: 부서·조직 이력 키와 부서 참조 FK 에 법인
            new ResourceDatabasePopulator(new ClassPathResource("db/oracle/V035__org_dept_enter_cd.sql"))
                    .execute(dataSource);
        }
        Integer rrnLogAccessorEnter = jdbc.queryForObject("SELECT COUNT(*) FROM user_tab_columns "
                + "WHERE table_name = 'RRN_ACCESS_LOG' AND column_name = 'ACCESSOR_ENTER_CD'", Integer.class);
        if (rrnLogAccessorEnter == null || rrnLogAccessorEnter == 0) {
            // #123: 사원·주민등록번호 키와 사원 참조 FK 에 법인
            new ResourceDatabasePopulator(new ClassPathResource("db/oracle/V036__employee_enter_cd.sql"))
                    .execute(dataSource);
        }
        Integer codeSystemCols = jdbc.queryForObject("SELECT COUNT(*) FROM user_tab_columns"
                + " WHERE table_name = 'COMMON_CODE_GROUP' AND column_name = 'SYSTEM_YN'", Integer.class);
        if (codeSystemCols == null || codeSystemCols == 0) {
            // #140: 시스템 그룹·기본 코드 표시, 다른 화면 편집 그룹
            new ResourceDatabasePopulator(new ClassPathResource("db/oracle/V037__common_code_system_edit_page.sql"))
                    .execute(dataSource);
        }
        Integer contractKeyCols = jdbc.queryForObject(
                "SELECT COUNT(*) FROM user_cons_columns WHERE constraint_name = 'PK_EMPLOYMENT_CONTRACT'", Integer.class);
        if (contractKeyCols == null || contractKeyCols < 2) {
            // V107의 fk_ced_contract가 참조하는 법인별 계약 키.
            new ResourceDatabasePopulator(new ClassPathResource(
                    "db/oracle/V038__appointment_contract_retirement_enter_cd.sql")).execute(dataSource);
        }
        Integer patternKeyCols = jdbc.queryForObject(
                "SELECT COUNT(*) FROM user_cons_columns WHERE constraint_name = 'PK_WORK_PATTERN'", Integer.class);
        if (patternKeyCols == null || patternKeyCols < 2) {
            // #125: 근무유형·배정·휴일·서면합의·첨부 키와 참조 FK 에 법인
            new ResourceDatabasePopulator(
                    new ClassPathResource("db/oracle/V039__work_pattern_holiday_agreement_enter_cd.sql"))
                    .execute(dataSource);
        }
        Integer msgKeyCols = jdbc.queryForObject(
                "SELECT COUNT(*) FROM user_cons_columns WHERE constraint_name = 'PK_MSG_THREAD'", Integer.class);
        if (msgKeyCols == null || msgKeyCols < 2) {
            // #128: 사내 메시지 키와 메시지 FK 에 법인
            new ResourceDatabasePopulator(new ClassPathResource("db/oracle/V040__message_enter_cd.sql"))
                    .execute(dataSource);
        }
        Integer leaveTypeTables = jdbc.queryForObject(
                "SELECT COUNT(*) FROM user_tables WHERE table_name = 'ATTENDANCE_LEAVE_TYPE'", Integer.class);
        if (leaveTypeTables == null || leaveTypeTables == 0) {
            // #143: 근태코드 그룹·처리방식(common_code.process_type)·기본 코드, 휴가 종류 상세 설정
            new ResourceDatabasePopulator(new ClassPathResource("db/oracle/V041__attendance_code.sql"))
                    .execute(dataSource);
        }
        Integer statutoryLeaveItems = jdbc.queryForObject("SELECT COUNT(*) FROM legal_rate_item"
                + " WHERE item_code = 'MATERNITY_LEAVE_PAID_DAYS'", Integer.class);
        if (statutoryLeaveItems == null || statutoryLeaveItems == 0) {
            // #143: 법정휴가 유급 일수·난임치료휴가 legal_rate_item 항목
            new ResourceDatabasePopulator(
                    new ClassPathResource("db/oracle/V042__legal_rate_items_statutory_leave.sql")).execute(dataSource);
        }
        Integer punchKeyCols = jdbc.queryForObject(
                "SELECT COUNT(*) FROM user_cons_columns WHERE constraint_name = 'PK_ATTENDANCE_PUNCH'", Integer.class);
        if (punchKeyCols == null || punchKeyCols < 2) {
            // #126: 출퇴근·일별 집계·유연근무 배정·계획 키와 계획 FK 에 법인
            new ResourceDatabasePopulator(
                    new ClassPathResource("db/oracle/V043__attendance_record_flex_enter_cd.sql"))
                    .execute(dataSource);
        }
        Integer workerTypeCol = jdbc.queryForObject("SELECT COUNT(*) FROM user_tab_columns "
                + "WHERE table_name = 'WORK_PATTERN' AND column_name = 'WORKER_TYPE_CODE'", Integer.class);
        if (workerTypeCol == null || workerTypeCol == 0) {
            // #158: 초단시간근로자 기준 legal_rate 항목, 근무유형 적용 근로자 유형
            new ResourceDatabasePopulator(
                    new ClassPathResource("db/oracle/V044__work_pattern_worker_type.sql")).execute(dataSource);
        }
        Integer fullTimeBaselineCol = jdbc.queryForObject("SELECT COUNT(*) FROM user_tab_columns "
                + "WHERE table_name = 'WORK_PATTERN' AND column_name = 'FULL_TIME_BASELINE_YN'", Integer.class);
        if (fullTimeBaselineCol == null || fullTimeBaselineCol == 0) {
            // #158: 통상근로자 비교 기준을 계산된 근로자 유형과 분리
            new ResourceDatabasePopulator(
                    new ClassPathResource("db/oracle/V045__work_pattern_full_time_baseline.sql")).execute(dataSource);
        }
        Integer workPolicy = jdbc.queryForObject(
                "SELECT COUNT(*) FROM user_tables WHERE table_name = 'WORK_POLICY'", Integer.class);
        if (workPolicy == null || workPolicy == 0) {
            // #159: 근무 정책(기록·인정 규칙)
            new ResourceDatabasePopulator(new ClassPathResource("db/oracle/V047__work_policy.sql"))
                    .execute(dataSource);
        }
        Integer approvalDocKeyCols = jdbc.queryForObject(
                "SELECT COUNT(*) FROM user_cons_columns WHERE constraint_name = 'PK_APPROVAL_DOC'", Integer.class);
        if (approvalDocKeyCols == null || approvalDocKeyCols < 2) {
            // #127: 결재·연장근로·특별연장근로 인가·가족돌봄휴직 키와 내부 FK 에 법인
            new ResourceDatabasePopulator(
                    new ClassPathResource("db/oracle/V046__approval_overtime_family_leave_enter_cd.sql"))
                    .execute(dataSource);
        }
        Integer tenantTable = jdbc.queryForObject(
                "SELECT COUNT(*) FROM user_tables WHERE table_name = 'TENANT'", Integer.class);
        if (tenantTable == null || tenantTable == 0) {
            // #151: 고객사 마스터와 법인 소속
            new ResourceDatabasePopulator(new ClassPathResource("db/oracle/V051__tenant.sql")).execute(dataSource);
        }
        Integer enterSettingTables = jdbc.queryForObject(
                "SELECT COUNT(*) FROM user_tables WHERE table_name = 'ENTER_SETTING'", Integer.class);
        if (enterSettingTables == null || enterSettingTables == 0) {
            // #131: 법인별 회사 설정과 변경 이력
            new ResourceDatabasePopulator(new ClassPathResource("db/oracle/V049__enter_setting.sql"))
                    .execute(dataSource);
        }
        Integer employmentSysTypes = jdbc.queryForObject("SELECT COUNT(*) FROM common_code"
                + " WHERE group_code = 'EMPLOYMENT_TYPE' AND process_type IS NOT NULL", Integer.class);
        if (employmentSysTypes == null || employmentSysTypes == 0) {
            // #141: 고용형태·퇴직사유 처리방식(common_code.process_type)과 CHECK
            new ResourceDatabasePopulator(new ClassPathResource("db/oracle/V050__common_code_sys_type.sql"))
                    .execute(dataSource);
        }
        Integer manageEnter = jdbc.queryForObject(
                "SELECT COUNT(*) FROM app_permission WHERE perm_code = 'ENTER_COMPANY_MANAGE'", Integer.class);
        if (manageEnter == null || manageEnter == 0) {
            // #130: 법인 관리 권한(그룹 관리자)
            new ResourceDatabasePopulator(new ClassPathResource("db/oracle/V052__enter_company_manage.sql"))
                    .execute(dataSource);
        }
        Integer apptTypeRule = jdbc.queryForObject(
                "SELECT COUNT(*) FROM user_tables WHERE table_name = 'HR_APPT_TYPE_RULE'", Integer.class);
        if (apptTypeRule == null || apptTypeRule == 0) {
            // #142: 발령유형 처리방식과 발령코드별 사유 규칙
            new ResourceDatabasePopulator(new ClassPathResource("db/oracle/V053__appointment_type_sys_type.sql"))
                    .execute(dataSource);
        }
        Integer tenantModule = jdbc.queryForObject(
                "SELECT COUNT(*) FROM user_tables WHERE table_name = 'TENANT_MODULE'", Integer.class);
        if (tenantModule == null || tenantModule == 0) {
            // #154: 고객사별 모듈 구독
            new ResourceDatabasePopulator(new ClassPathResource("db/oracle/V054__tenant_module.sql")).execute(dataSource);
        }
        Integer legalScope = jdbc.queryForObject(
                "SELECT COUNT(*) FROM user_tables WHERE table_name = 'LEGAL_SCOPE'", Integer.class);
        if (legalScope == null || legalScope == 0) {
            // #170: 규모별 법령 적용 기준표
            new ResourceDatabasePopulator(new ClassPathResource("db/oracle/V055__legal_scope.sql"))
                    .execute(dataSource);
        }
        Integer tenantAuth = jdbc.queryForObject("SELECT COUNT(*) FROM user_tab_columns WHERE table_name = 'TENANT'"
                + " AND column_name = 'AUTH_MAX_FAILED_ATTEMPTS'", Integer.class);
        if (tenantAuth == null || tenantAuth == 0) {
            // #172: 고객사 설정(로그인 실패 잠금)
            new ResourceDatabasePopulator(new ClassPathResource("db/oracle/V056__tenant_auth_setting.sql"))
                    .execute(dataSource);
        }
        Integer headcountRows = jdbc.queryForObject("SELECT COUNT(*) FROM enter_setting WHERE updated_by = 'V057'",
                Integer.class);
        if (headcountRows == null || headcountRows == 0) {
            // #171: 기존 법인 상시근로자 수 30명(전역 기본값 제거)
            new ResourceDatabasePopulator(new ClassPathResource("db/oracle/V057__enter_regular_headcount.sql"))
                    .execute(dataSource);
        }
        Integer compLeave = jdbc.queryForObject(
                "SELECT COUNT(*) FROM user_tables WHERE table_name = 'COMP_LEAVE_GRANT'", Integer.class);
        if (compLeave == null || compLeave == 0) {
            // #161: 연장근로 보상 방식(가산수당·보상휴가·휴일대체)과 보상휴가 발생 내역
            new ResourceDatabasePopulator(new ClassPathResource("db/oracle/V058__overtime_compensation.sql"))
                    .execute(dataSource);
        }
        Integer opsAccount = jdbc.queryForObject(
                "SELECT COUNT(*) FROM user_tables WHERE table_name = 'OPS_ACCOUNT'", Integer.class);
        if (opsAccount == null || opsAccount == 0) {
            // #176: 운영자 계정과 운영자 작업 감사 기록
            new ResourceDatabasePopulator(new ClassPathResource("db/oracle/V059__ops_account.sql"))
                    .execute(dataSource);
        }
        Integer headcountCalcItem = jdbc.queryForObject("SELECT COUNT(*) FROM legal_rate_item"
                + " WHERE item_code = 'REGULAR_HEADCOUNT_CALC_PERIOD_MONTHS'", Integer.class);
        if (headcountCalcItem == null || headcountCalcItem == 0) {
            // #173: 상시근로자 수 산정 legal_rate 항목과 단위 RATIO
            new ResourceDatabasePopulator(new ClassPathResource("db/oracle/V060__regular_headcount_calc.sql"))
                    .execute(dataSource);
        }
        Integer opsTenantManage = jdbc.queryForObject("SELECT COUNT(*) FROM user_constraints"
                + " WHERE constraint_name = 'CK_OPS_AUDIT_ACTION'"
                + " AND search_condition_vc LIKE '%TENANT_STATUS_CHANGE%'", Integer.class);
        if (opsTenantManage == null || opsTenantManage == 0) {
            // #177: 운영자 고객사 상세·상태 변경·모듈 변경 감사 기록 종류
            new ResourceDatabasePopulator(new ClassPathResource("db/oracle/V061__ops_tenant_manage.sql"))
                    .execute(dataSource);
        }
        Integer tenantKey = jdbc.queryForObject(
                "SELECT COUNT(*) FROM user_tables WHERE table_name = 'TENANT_KEY'", Integer.class);
        if (tenantKey == null || tenantKey == 0) {
            // #179: 고객사별 주민등록번호 키(봉투 암호화)와 emp_rrn.key_scope
            new ResourceDatabasePopulator(new ClassPathResource("db/oracle/V062__tenant_rrn_key.sql"))
                    .execute(dataSource);
        }
        Integer tenantRole = jdbc.queryForObject(
                "SELECT COUNT(*) FROM user_tables WHERE table_name = 'TENANT_ROLE'", Integer.class);
        if (tenantRole == null || tenantRole == 0) {
            // #180: 고객사별 역할·권한
            new ResourceDatabasePopulator(new ClassPathResource("db/oracle/V063__tenant_role.sql"))
                    .execute(dataSource);
        }
        Integer trial = jdbc.queryForObject(
                "SELECT COUNT(*) FROM user_tables WHERE table_name = 'TRIAL_APPLICATION'", Integer.class);
        if (trial == null || trial == 0) {
            // #178: 무료체험 신청·데모 데이터 표시·운영자 감사 종류
            new ResourceDatabasePopulator(new ClassPathResource("db/oracle/V064__trial_signup.sql"))
                    .execute(dataSource);
        }
        Integer apiKey = jdbc.queryForObject(
                "SELECT COUNT(*) FROM user_tables WHERE table_name = 'TENANT_API_KEY'", Integer.class);
        if (apiKey == null || apiKey == 0) {
            // #203: 고객사 API 키·Open API 호출 기록·API 키 관리 권한
            new ResourceDatabasePopulator(new ClassPathResource("db/oracle/V065__tenant_api_key.sql"))
                    .execute(dataSource);
        }
        Integer tenantExport = jdbc.queryForObject(
                "SELECT COUNT(*) FROM user_tables WHERE table_name = 'TENANT_EXPORT'", Integer.class);
        if (tenantExport == null || tenantExport == 0) {
            // #181: 계약 해지 고객사 내보내기·파기 확인서·운영자 감사 종류
            new ResourceDatabasePopulator(new ClassPathResource("db/oracle/V066__tenant_termination.sql"))
                    .execute(dataSource);
        }
        Integer supportLogin = jdbc.queryForObject(
                "SELECT COUNT(*) FROM user_tables WHERE table_name = 'SUPPORT_LOGIN_SESSION'", Integer.class);
        if (supportLogin == null || supportLogin == 0) {
            // #197: 사용자 지원 전환 권한과 전환 세션
            new ResourceDatabasePopulator(new ClassPathResource("db/oracle/V067__support_login_session.sql"))
                    .execute(dataSource);
        }
        Integer supportAction = jdbc.queryForObject(
                "SELECT COUNT(*) FROM user_tables WHERE table_name = 'SUPPORT_LOGIN_ACTION'", Integer.class);
        if (supportAction == null || supportAction == 0) {
            // #198: 지원 전환 중 작업 기록과 개인정보 열람 관리자·대상자 정보
            new ResourceDatabasePopulator(new ClassPathResource("db/oracle/V068__support_login_action.sql"))
                    .execute(dataSource);
        }
        Integer webhook = jdbc.queryForObject(
                "SELECT COUNT(*) FROM user_tables WHERE table_name = 'TENANT_WEBHOOK'", Integer.class);
        if (webhook == null || webhook == 0) {
            // #204: 고객사 웹훅과 전송 기록
            new ResourceDatabasePopulator(new ClassPathResource("db/oracle/V069__tenant_webhook.sql"))
                    .execute(dataSource);
        }
        Integer direct = jdbc.queryForObject(
                "SELECT COUNT(*) FROM user_tables WHERE table_name = 'MSG_DIRECT_THREAD'", Integer.class);
        if (direct == null || direct == 0) {
            // #200: 메신저 시스템 메시지 종류와 1:1 대화방
            new ResourceDatabasePopulator(new ClassPathResource("db/oracle/V070__support_login_notice.sql"))
                    .execute(dataSource);
        }
        Integer sso = jdbc.queryForObject(
                "SELECT COUNT(*) FROM user_tables WHERE table_name = 'TENANT_SSO_CONFIG'", Integer.class);
        if (sso == null || sso == 0) {
            // #205: 고객사 SSO(OIDC) 설정·사원 회사 이메일·로그인 방식 기록
            new ResourceDatabasePopulator(new ClassPathResource("db/oracle/V071__tenant_sso.sql"))
                    .execute(dataSource);
        }
        Integer importBatch = jdbc.queryForObject(
                "SELECT COUNT(*) FROM user_tables WHERE table_name = 'IMPORT_BATCH'", Integer.class);
        if (importBatch == null || importBatch == 0) {
            // #206: 데이터 가져오기 묶음·되돌리기
            new ResourceDatabasePopulator(new ClassPathResource("db/oracle/V072__data_import_batch.sql"))
                    .execute(dataSource);
        }
        Integer importEmp = jdbc.queryForObject("SELECT COUNT(*) FROM user_tab_columns"
                + " WHERE table_name = 'IMPORT_BATCH_ITEM' AND column_name = 'EMP_ID'", Integer.class);
        if (importEmp == null || importEmp == 0) {
            // #207: 가져온 건의 사원(사원 화면 "가져온 기록")
            new ResourceDatabasePopulator(new ClassPathResource("db/oracle/V073__import_batch_item_emp.sql"))
                    .execute(dataSource);
        }
        Integer slack = jdbc.queryForObject(
                "SELECT COUNT(*) FROM user_tables WHERE table_name = 'TENANT_SLACK_CONFIG'", Integer.class);
        if (slack == null || slack == 0) {
            // #208: 고객사 슬랙 알림 설정과 전송 기록
            new ResourceDatabasePopulator(new ClassPathResource("db/oracle/V074__tenant_slack.sql"))
                    .execute(dataSource);
        }
        Integer forms = jdbc.queryForObject(
                "SELECT COUNT(*) FROM user_tables WHERE table_name = 'FORM_DEF'", Integer.class);
        if (forms == null || forms == 0) {
            // #217: 신청서 양식·버전·신청서, 결재선 유형 CUSTOM:<양식 키>
            new ResourceDatabasePopulator(new ClassPathResource("db/oracle/V075__form_builder.sql"))
                    .execute(dataSource);
        }
        Integer correction = jdbc.queryForObject(
                "SELECT COUNT(*) FROM user_tables WHERE table_name = 'ATTENDANCE_CORRECTION'", Integer.class);
        if (correction == null || correction == 0) {
            // #32: 근태 정정 요청과 변경 이력
            new ResourceDatabasePopulator(new ClassPathResource("db/oracle/V076__attendance_correction.sql"))
                    .execute(dataSource);
        }
        Integer workPeriod = jdbc.queryForObject(
                "SELECT COUNT(*) FROM user_tables WHERE table_name = 'WORK_PERIOD'", Integer.class);
        if (workPeriod == null || workPeriod == 0) {
            // #219: 작업 흐름·마감(단계·이력·마감 후 수정 요청)과 권한 4개
            new ResourceDatabasePopulator(new ClassPathResource("db/oracle/V077__work_period.sql"))
                    .execute(dataSource);
        }
        Integer leaveTypeCode = jdbc.queryForObject("SELECT COUNT(*) FROM user_tab_columns"
                + " WHERE table_name = 'HR_APPOINTMENT' AND column_name = 'LEAVE_TYPE_CODE'", Integer.class);
        if (leaveTypeCode == null || leaveTypeCode == 0) {
            // #115: 휴직 유형과 연차 출근율 처리 규칙
            new ResourceDatabasePopulator(new ClassPathResource("db/oracle/V078__leave_of_absence_type.sql"))
                    .execute(dataSource);
        }
        Integer annualLeaveLedger = jdbc.queryForObject(
                "SELECT COUNT(*) FROM user_tables WHERE table_name = 'ANNUAL_LEAVE_LEDGER'", Integer.class);
        if (annualLeaveLedger == null || annualLeaveLedger == 0) {
            // #33: 연차 산정 기준 설정과 추가 전용 연차 원장
            new ResourceDatabasePopulator(new ClassPathResource("db/oracle/V079__annual_leave_ledger.sql"))
                    .execute(dataSource);
        }
        Integer annualLeaveSyncResult = jdbc.queryForObject(
                "SELECT COUNT(*) FROM user_tables WHERE table_name = 'ANNUAL_LEAVE_SYNC_RESULT'", Integer.class);
        if (annualLeaveSyncResult == null || annualLeaveSyncResult == 0) {
            // #346: 연차 원장 반영 결과(사원별 마지막 결과)
            new ResourceDatabasePopulator(new ClassPathResource("db/oracle/V112__annual_leave_sync_result.sql"))
                    .execute(dataSource);
        }
        Integer leaveRequest = jdbc.queryForObject(
                "SELECT COUNT(*) FROM user_tables WHERE table_name = 'LEAVE_REQUEST'", Integer.class);
        if (leaveRequest == null || leaveRequest == 0) {
            // #34: 휴가 신청과 휴가일
            new ResourceDatabasePopulator(new ClassPathResource("db/oracle/V080__leave_request.sql"))
                    .execute(dataSource);
        }
        Integer annualLeavePromotion = jdbc.queryForObject(
                "SELECT COUNT(*) FROM user_tables WHERE table_name = 'ANNUAL_LEAVE_PROMO_NOTICE'", Integer.class);
        if (annualLeavePromotion == null || annualLeavePromotion == 0) {
            // #35: 연차 사용 촉진 통지와 사용 시기
            new ResourceDatabasePopulator(new ClassPathResource("db/oracle/V081__annual_leave_promotion.sql"))
                    .execute(dataSource);
        }
        Integer leaveDueDate = jdbc.queryForObject("SELECT COUNT(*) FROM user_tab_columns"
                + " WHERE table_name = 'LEAVE_REQUEST' AND column_name = 'DUE_DATE'", Integer.class);
        if (leaveDueDate == null || leaveDueDate == 0) {
            // #36: 법정휴가 신청(출산 정보·휴가일별 유급)과 배우자 출산휴가 산전 시작 항목
            new ResourceDatabasePopulator(new ClassPathResource("db/oracle/V082__statutory_leave_request.sql"))
                    .execute(dataSource);
        }
        Integer attendanceMonthClose = jdbc.queryForObject(
                "SELECT COUNT(*) FROM user_tables WHERE table_name = 'ATTENDANCE_MONTH_CLOSE'", Integer.class);
        if (attendanceMonthClose == null || attendanceMonthClose == 0) {
            // #39: 월 근태 마감별 머리와 사원별 확정 합계
            new ResourceDatabasePopulator(new ClassPathResource("db/oracle/V083__attendance_month_close.sql"))
                    .execute(dataSource);
        }
        Integer leaveGrantRule = jdbc.queryForObject(
                "SELECT COUNT(*) FROM user_tables WHERE table_name = 'LEAVE_GRANT_RULE'", Integer.class);
        if (leaveGrantRule == null || leaveGrantRule == 0) {
            // #160: 회사 휴가 발생 규칙과 추가 전용 휴가 원장
            new ResourceDatabasePopulator(new ClassPathResource("db/oracle/V084__leave_grant_rule.sql"))
                    .execute(dataSource);
        }
        Integer payrollInput = jdbc.queryForObject(
                "SELECT COUNT(*) FROM user_tables WHERE table_name = 'PAYROLL_INPUT'", Integer.class);
        if (payrollInput == null || payrollInput == 0) {
            // #216: 급여 입력 원장
            new ResourceDatabasePopulator(new ClassPathResource("db/oracle/V085__payroll_input.sql"))
                    .execute(dataSource);
        }
        Integer workPeriodSchedule = jdbc.queryForObject(
                "SELECT COUNT(*) FROM user_tables WHERE table_name = 'WORK_PERIOD_SCHEDULE'", Integer.class);
        if (workPeriodSchedule == null || workPeriodSchedule == 0) {
            // #220: 법인별 근태 마감 일정(검토 시작일·마감일)
            new ResourceDatabasePopulator(new ClassPathResource("db/oracle/V086__work_period_schedule.sql"))
                    .execute(dataSource);
        }
        Integer documentTemplate = jdbc.queryForObject(
                "SELECT COUNT(*) FROM user_tables WHERE table_name = 'DOC_TEMPLATE'", Integer.class);
        if (documentTemplate == null || documentTemplate == 0) {
            // #221: 문서 양식·버전과 발급 PDF 기록
            new ResourceDatabasePopulator(new ClassPathResource("db/oracle/V087__document_template.sql"))
                    .execute(dataSource);
        }
        Integer tenantModuleOption = jdbc.queryForObject(
                "SELECT COUNT(*) FROM user_tables WHERE table_name = 'TENANT_MODULE_OPTION'", Integer.class);
        if (tenantModuleOption == null || tenantModuleOption == 0) {
            // #283: 고객사별 모듈 하위 옵션
            new ResourceDatabasePopulator(new ClassPathResource("db/oracle/V088__tenant_module_option.sql"))
                    .execute(dataSource);
        }
        Integer attendanceRecordPolicy = jdbc.queryForObject(
                "SELECT COUNT(*) FROM user_tables WHERE table_name = 'ATTENDANCE_RECORD_POLICY'", Integer.class);
        if (attendanceRecordPolicy == null || attendanceRecordPolicy == 0) {
            // #284: 법인별 근태 실적 기준 정책
            new ResourceDatabasePopulator(new ClassPathResource("db/oracle/V089__attendance_record_policy.sql"))
                    .execute(dataSource);
        }
        Integer attendanceRecordPolicyLog = jdbc.queryForObject(
                "SELECT COUNT(*) FROM user_tables WHERE table_name = 'ATTENDANCE_RECORD_POLICY_LOG'", Integer.class);
        if (attendanceRecordPolicyLog == null || attendanceRecordPolicyLog == 0) {
            // #310: 근태 실적 기준 정책 종료·삭제
            new ResourceDatabasePopulator(new ClassPathResource("db/oracle/V090__attendance_record_policy_end.sql"))
                    .execute(dataSource);
        }
        Integer leaveTypeDisplayName = jdbc.queryForObject("SELECT COUNT(*) FROM user_tab_columns "
                + "WHERE table_name = 'ATTENDANCE_LEAVE_TYPE' AND column_name = 'DISPLAY_NAME'", Integer.class);
        if (leaveTypeDisplayName == null || leaveTypeDisplayName == 0) {
            // #162: 휴가 종류별 표시 이름·사유 공개 범위·반반차·연속 사용 일수
            new ResourceDatabasePopulator(new ClassPathResource("db/oracle/V091__leave_type_privacy_consecutive.sql"))
                    .execute(dataSource);
        }
        Integer dailySummaryRecordMode = jdbc.queryForObject(
                "SELECT COUNT(*) FROM user_tab_columns WHERE table_name = 'ATTENDANCE_DAILY_SUMMARY'"
                        + " AND column_name = 'RECORD_MODE'", Integer.class);
        if (dailySummaryRecordMode == null || dailySummaryRecordMode == 0) {
            // #285: 일별 실적 방식(간주/타각)
            new ResourceDatabasePopulator(new ClassPathResource("db/oracle/V092__daily_summary_record_mode.sql"))
                    .execute(dataSource);
        }
        Integer attendanceExceptionRequest = jdbc.queryForObject(
                "SELECT COUNT(*) FROM user_tables WHERE table_name = 'ATTENDANCE_EXCEPTION_REQUEST'", Integer.class);
        if (attendanceExceptionRequest == null || attendanceExceptionRequest == 0) {
            // #285: 근태 예외 신청(결근·지각·조퇴)
            new ResourceDatabasePopulator(new ClassPathResource("db/oracle/V093__attendance_exception_request.sql"))
                    .execute(dataSource);
        }
        Integer hrFamily = jdbc.queryForObject("SELECT COUNT(*) FROM user_tables WHERE table_name = 'HR_FAMILY'",
                Integer.class);
        if (hrFamily == null || hrFamily == 0) {
            // #292: 인사기록카드 가족·학력·자격
            new ResourceDatabasePopulator(new ClassPathResource("db/oracle/V094__hr_family_education_license.sql"))
                    .execute(dataSource);
        }
        Integer mobileGpsPunch = jdbc.queryForObject(
                "SELECT COUNT(*) FROM user_tables WHERE table_name = 'WORK_SITE_GEOFENCE'", Integer.class);
        if (mobileGpsPunch == null || mobileGpsPunch == 0) {
            // #73: 휴대폰 GPS 출퇴근·위치정보 동의·사업장 좌표
            new ResourceDatabasePopulator(new ClassPathResource("db/oracle/V095__mobile_gps_punch.sql"))
                    .execute(dataSource);
        }
        Integer certDocIssue = jdbc.queryForObject("SELECT COUNT(*) FROM user_tab_columns "
                + "WHERE table_name = 'EMPLOYMENT_CERTIFICATE' AND column_name = 'DOC_ISSUE_ID'", Integer.class);
        if (certDocIssue == null || certDocIssue == 0) {
            // #222: 사용증명서 발급 기록에 문서 양식 엔진 발급 ID·문서 번호
            new ResourceDatabasePopulator(new ClassPathResource("db/oracle/V096__employment_certificate_doc_issue.sql"))
                    .execute(dataSource);
        }
        Integer menuGroup = jdbc.queryForObject("SELECT COUNT(*) FROM user_tables WHERE table_name = 'MENU_GROUP'",
                Integer.class);
        if (menuGroup == null || menuGroup == 0) {
            // #245: 법인별 메뉴 구성
            new ResourceDatabasePopulator(new ClassPathResource("db/oracle/V097__menu_config.sql"))
                    .execute(dataSource);
        }
        Integer screenPerm = jdbc.queryForObject("SELECT COUNT(*) FROM user_tables WHERE table_name = 'ROLE_SCREEN_PERM'",
                Integer.class);
        if (screenPerm == null || screenPerm == 0) {
            new ResourceDatabasePopulator(new ClassPathResource("db/oracle/V098__role_screen_perm.sql"))
                    .execute(dataSource);
        }
        Integer changeLog = jdbc.queryForObject(
                "SELECT COUNT(*) FROM user_tables WHERE table_name = 'MENU_PERM_CHANGE_LOG'", Integer.class);
        if (changeLog == null || changeLog == 0) {
            // #252: 메뉴·화면 권한 변경 기록
            new ResourceDatabasePopulator(new ClassPathResource("db/oracle/V099__menu_perm_change_log.sql"))
                    .execute(dataSource);
        }
        Integer passwordChangeLog = jdbc.queryForObject("SELECT COUNT(*) FROM user_constraints"
                + " WHERE constraint_name = 'CK_LOGIN_LOG_EVENT'"
                + " AND INSTR(search_condition_vc, 'PASSWORD_CHANGE_FAIL') > 0", Integer.class);
        if (passwordChangeLog == null || passwordChangeLog == 0) {
            // #255: 비밀번호 변경 성공·실패와 실패 사유, 잠금 여부를 접속기록에 허용한다.
            new ResourceDatabasePopulator(new ClassPathResource("db/oracle/V100__password_change_log.sql"))
                    .execute(dataSource);
        }
        Integer mustChange = jdbc.queryForObject("SELECT COUNT(*) FROM user_tab_columns WHERE table_name = 'APP_USER'"
                + " AND column_name = 'PASSWORD_MUST_CHANGE_YN'", Integer.class);
        if (mustChange == null || mustChange == 0) {
            // #256: 첫 로그인 비밀번호 변경 강제 표시와 비밀번호 초기화 감사 기록 종류
            new ResourceDatabasePopulator(new ClassPathResource("db/oracle/V101__password_must_change.sql"))
                    .execute(dataSource);
        }
        Integer resetToken = jdbc.queryForObject(
                "SELECT COUNT(*) FROM user_tables WHERE table_name = 'PASSWORD_RESET_TOKEN'", Integer.class);
        if (resetToken == null || resetToken == 0) {
            new ResourceDatabasePopulator(new ClassPathResource("db/oracle/V102__password_reset.sql"))
                    .execute(dataSource);
        }
        Integer exceptionCancel = jdbc.queryForObject(
                "SELECT COUNT(*) FROM user_tables WHERE table_name = 'ATTENDANCE_EXCEPTION_CANCEL'", Integer.class);
        if (exceptionCancel == null || exceptionCancel == 0) {
            // #286: 근태 예외 신청 근태코드 처리방식·외출·대리 등록·승인 후 취소
            new ResourceDatabasePopulator(new ClassPathResource(
                    "db/oracle/V103__attendance_exception_code_outing_cancel.sql")).execute(dataSource);
        }
        Integer refusal = jdbc.queryForObject(
                "SELECT COUNT(*) FROM user_tables WHERE table_name = 'LEAVE_PROMO_REFUSAL'", Integer.class);
        if (refusal == null || refusal == 0) {
            new ResourceDatabasePopulator(new ClassPathResource(
                    "db/oracle/V104__leave_promo_refusal.sql")).execute(dataSource);
        }
        Integer formLimit = jdbc.queryForObject("SELECT COUNT(*) FROM user_tab_columns WHERE table_name = 'FORM_DEF'"
                + " AND column_name = 'LIMIT_RULE'", Integer.class);
        if (formLimit == null || formLimit == 0) {
            new ResourceDatabasePopulator(new ClassPathResource(
                    "db/oracle/V105__form_limit_approver_check.sql")).execute(dataSource);
        }
        Integer hrCardPrint = jdbc.queryForObject(
                "SELECT COUNT(*) FROM user_tables WHERE table_name = 'HR_CARD_PRINT_LOG'", Integer.class);
        if (hrCardPrint == null || hrCardPrint == 0) {
            // #295: 인사기록카드 출력 기록, 주민등록번호 원문 조회 목적 HR_CARD_PRINT
            new ResourceDatabasePopulator(new ClassPathResource(
                    "db/oracle/V106__hr_card_print_log.sql")).execute(dataSource);
        }
        Integer eDelivery = jdbc.queryForObject(
                "SELECT COUNT(*) FROM user_tables WHERE table_name = 'CONTRACT_E_DELIVERY'", Integer.class);
        if (eDelivery == null || eDelivery == 0) {
            // #296: 근로계약서 전자 교부·확인 기록
            new ResourceDatabasePopulator(new ClassPathResource(
                    "db/oracle/V107__contract_e_delivery.sql")).execute(dataSource);
        }
        Integer batch = jdbc.queryForObject(
                "SELECT COUNT(*) FROM user_tab_columns WHERE table_name = 'ATTENDANCE_RECORD_POLICY_VER'"
                        + " AND column_name = 'AGGREGATE_ON_PUNCH_YN'", Integer.class);
        if (batch == null || batch == 0) {
            new ResourceDatabasePopulator(new ClassPathResource(
                    "db/oracle/V108__work_summary_batch.sql")).execute(dataSource);
        }
        Integer promoSetting = jdbc.queryForObject(
                "SELECT COUNT(*) FROM user_tables WHERE table_name = 'LEAVE_PROMO_SETTING'", Integer.class);
        if (promoSetting == null || promoSetting == 0) {
            new ResourceDatabasePopulator(new ClassPathResource(
                    "db/oracle/V109__leave_promo_setting.sql")).execute(dataSource);
        }
        Integer override = jdbc.queryForObject(
                "SELECT COUNT(*) FROM user_tables WHERE table_name = 'WORK_SUMMARY_OVERRIDE'", Integer.class);
        if (override == null || override == 0) {
            // #315: 근무 집계 담당자 수정
            new ResourceDatabasePopulator(new ClassPathResource(
                    "db/oracle/V110__work_summary_override.sql")).execute(dataSource);
        }
        Integer enterImage = jdbc.queryForObject(
                "SELECT COUNT(*) FROM user_tables WHERE table_name = 'ENTER_IMAGE'", Integer.class);
        if (enterImage == null || enterImage == 0) {
            // #370: 법인 이미지(로고·직인)와 올리기·바꾸기·지우기 기록
            new ResourceDatabasePopulator(new ClassPathResource(
                    "db/oracle/V114__enter_image.sql")).execute(dataSource);
        }
        Integer typeDetail = jdbc.queryForObject(
                "SELECT COUNT(*) FROM user_tables WHERE table_name = 'ATTENDANCE_TYPE_DETAIL'", Integer.class);
        if (typeDetail == null || typeDetail == 0) {
            // #373: 근태 구분 코드별 속성과 처리방식 WORK
            new ResourceDatabasePopulator(new ClassPathResource(
                    "db/oracle/V116__attendance_type_detail.sql")).execute(dataSource);
        }
        Integer typeRequest = jdbc.queryForObject(
                "SELECT COUNT(*) FROM user_tables WHERE table_name = 'ATTENDANCE_TYPE_REQUEST'", Integer.class);
        if (typeRequest == null || typeRequest == 0) {
            // #374: 근태 구분 신청·취소 요청
            new ResourceDatabasePopulator(new ClassPathResource(
                    "db/oracle/V117__attendance_type_request.sql")).execute(dataSource);
        }
        Integer displayPref = jdbc.queryForObject(
                "SELECT COUNT(*) FROM user_tables WHERE table_name = 'USER_DISPLAY_PREF'", Integer.class);
        if (displayPref == null || displayPref == 0) {
            // #390: 사용자별 화면 설정(배경 장면·야간 모드)
            new ResourceDatabasePopulator(new ClassPathResource(
                    "db/oracle/V118__user_display_pref.sql")).execute(dataSource);
        }
        Integer bgPhoto = jdbc.queryForObject(
                "SELECT COUNT(*) FROM user_tables WHERE table_name = 'USER_BACKGROUND'", Integer.class);
        if (bgPhoto == null || bgPhoto == 0) {
            // #391: 배경 사진(회사 앱·로그인, 개인)과 화면 설정의 내 사진 사용 여부
            new ResourceDatabasePopulator(new ClassPathResource(
                    "db/oracle/V120__background_photo.sql")).execute(dataSource);
        }
        Integer displayTheme = jdbc.queryForObject(
                "SELECT COUNT(*) FROM user_tab_columns WHERE table_name = 'USER_DISPLAY_PREF' AND column_name = 'ACCENT'",
                Integer.class);
        if (displayTheme == null || displayTheme == 0) {
            // #392: 화면 테마(강조색·유리 진하기·글자 크기) 열, 배경 값 NULL 허용
            new ResourceDatabasePopulator(new ClassPathResource(
                    "db/oracle/V121__user_display_theme.sql")).execute(dataSource);
        }
        // #343: 휴가 부여 관리 화면 메뉴·화면 권한 행. 스크립트가 이미 있는 행을 건너뛰므로 매번 돌려도 된다.
        new ResourceDatabasePopulator(new ClassPathResource("db/oracle/V111__leave_grants_screen.sql"))
                .execute(dataSource);
        Integer overtimePost = jdbc.queryForObject("SELECT COUNT(*) FROM user_tab_columns"
                + " WHERE table_name = 'OVERTIME_REQUEST' AND column_name = 'POST_YN'", Integer.class);
        if (overtimePost == null || overtimePost == 0) {
            // #372: 연장·휴일근로 사후 신청 구분
            new ResourceDatabasePopulator(new ClassPathResource("db/oracle/V115__overtime_post_request.sql"))
                    .execute(dataSource);
        }
        Integer extImport = jdbc.queryForObject(
                "SELECT COUNT(*) FROM user_tables WHERE table_name = 'ATT_IMPORT_CODE_MAP'", Integer.class);
        if (extImport == null || extImport == 0) {
            // #356: 외부 근태 가져오기(출퇴근 IMPORT·매핑·대조 행)
            new ResourceDatabasePopulator(new ClassPathResource(
                    "db/oracle/V113__external_attendance_import.sql")).execute(dataSource);
        }
        Integer extImport2 = jdbc.queryForObject(
                "SELECT COUNT(*) FROM user_tables WHERE table_name = 'ATT_IMPORT_DAY'", Integer.class);
        if (extImport2 == null || extImport2 == 0) {
            // #357: 외부 근태 가져오기 2(시간 단위 휴가·원장 사용 취소·근태 구분 사용 기록·가져온 날 속성)
            new ResourceDatabasePopulator(new ClassPathResource(
                    "db/oracle/V119__external_attendance_import2.sql")).execute(dataSource);
        }
        Integer weekStart = jdbc.queryForObject("SELECT COUNT(*) FROM user_tab_columns"
                + " WHERE table_name = 'WORK_PATTERN' AND column_name = 'WEEK_START_DOW'", Integer.class);
        if (weekStart == null || weekStart == 0) {
            // #355: 근무유형별 1주 시작 요일
            new ResourceDatabasePopulator(new ClassPathResource(
                    "db/oracle/V122__work_pattern_week_start.sql")).execute(dataSource);
        }
        Integer punchLocView = jdbc.queryForObject("SELECT COUNT(*) FROM user_tab_columns"
                + " WHERE table_name = 'PRIVACY_ACCESS_LOG' AND column_name = 'TARGET_PUNCH_ID'", Integer.class);
        if (punchLocView == null || punchLocView == 0) {
            // #395: 타각 좌표 열람 권한·조회 기록(사유·타각)
            new ResourceDatabasePopulator(new ClassPathResource(
                    "db/oracle/V123__punch_location_view.sql")).execute(dataSource);
        }
        Integer payItem = jdbc.queryForObject(
                "SELECT COUNT(*) FROM user_tables WHERE table_name = 'PAY_ITEM'", Integer.class);
        if (payItem == null || payItem == 0) {
            // #297: 급여항목 마스터·비과세 종류 사전·legal_rate 단위 WON
            new ResourceDatabasePopulator(new ClassPathResource(
                    "db/oracle/V124__pay_item.sql")).execute(dataSource);
        }
        Integer formLink = jdbc.queryForObject("SELECT COUNT(*) FROM user_tab_columns"
                + " WHERE table_name = 'FORM_DEF_VERSION' AND column_name = 'LINK_RULE'", Integer.class);
        if (formLink == null || formLink == 0) {
            // #298: 신청서 양식 급여 연계 설정·승인 후 취소 상태
            new ResourceDatabasePopulator(new ClassPathResource(
                    "db/oracle/V125__form_payroll_link.sql")).execute(dataSource);
        }
        Integer serviceBg = jdbc.queryForObject(
                "SELECT COUNT(*) FROM user_tables WHERE table_name = 'SERVICE_BACKGROUND'", Integer.class);
        if (serviceBg == null || serviceBg == 0) {
            // #412: 서비스 기본 로그인 배경·운영자 감사 작업 종류
            new ResourceDatabasePopulator(new ClassPathResource(
                    "db/oracle/V126__service_background.sql")).execute(dataSource);
        }
        Integer modulePolicy = jdbc.queryForObject(
                "SELECT COUNT(*) FROM user_tables WHERE table_name = 'TENANT_MODULE_POLICY'", Integer.class);
        if (modulePolicy == null || modulePolicy == 0) {
            // #414: 모듈 구독 정책(기본값·고객사 덮어쓰기)·운영자 감사 작업 종류
            new ResourceDatabasePopulator(new ClassPathResource(
                    "db/oracle/V127__module_policy.sql")).execute(dataSource);
        }
        Integer closeDayCounts = jdbc.queryForObject(
                "SELECT COUNT(*) FROM user_tab_columns WHERE table_name = 'ATTENDANCE_MONTH_CLOSE_EMP'"
                        + " AND column_name = 'PARTIAL_LEAVE_DAYS'", Integer.class);
        if (closeDayCounts == null || closeDayCounts == 0) {
            // #427: 근태 월 마감 확정본 사원별 일수(급여 연계 자료 내보내기)
            new ResourceDatabasePopulator(new ClassPathResource(
                    "db/oracle/V128__attendance_close_day_counts.sql")).execute(dataSource);
        }
        Integer disabledOn = jdbc.queryForObject(
                "SELECT COUNT(*) FROM user_tab_columns WHERE table_name = 'TENANT_MODULE'"
                        + " AND column_name = 'DISABLED_ON'", Integer.class);
        if (disabledOn == null || disabledOn == 0) {
            // #428: 모듈을 바로 끈 날(읽기 전용 기간 시작)
            new ResourceDatabasePopulator(new ClassPathResource(
                    "db/oracle/V129__tenant_module_disabled_on.sql")).execute(dataSource);
        }
        Integer payEmpInfo = jdbc.queryForObject(
                "SELECT COUNT(*) FROM user_tables WHERE table_name = 'PAY_EMP_WAGE'", Integer.class);
        if (payEmpInfo == null || payEmpInfo == 0) {
            // #415: 사원 급여 정보(임금·고정 수당·가족 수·보험·지급 계좌), 조회 로그 항목, 화면
            new ResourceDatabasePopulator(new ClassPathResource(
                    "db/oracle/V130__pay_emp_info.sql")).execute(dataSource);
        }
        Integer payRun = jdbc.queryForObject("SELECT COUNT(*) FROM user_tables WHERE table_name = 'PAY_RUN'",
                Integer.class);
        if (payRun == null || payRun == 0) {
            // #416: 급여 차수와 단계
            new ResourceDatabasePopulator(new ClassPathResource("db/oracle/V131__pay_run.sql")).execute(dataSource);
        }
        Integer sensitivePurge = jdbc.queryForObject(
                "SELECT COUNT(*) FROM user_tables WHERE table_name = 'SENSITIVE_PURGE'", Integer.class);
        if (sensitivePurge == null || sensitivePurge == 0) {
            // #432: 읽기 전용 기간 뒤 민감정보 삭제 안내·실행 기록, 운영자 감사 동작
            new ResourceDatabasePopulator(new ClassPathResource(
                    "db/oracle/V132__sensitive_purge.sql")).execute(dataSource);
        }
        // #444: 로그인 계정 감사 종류(제약을 지우고 다시 만든다)와 화면 메뉴·권한 행(있으면 건너뛴다). 매번 돌려도 된다.
        new ResourceDatabasePopulator(new ClassPathResource("db/oracle/V133__app_user_admin.sql")).execute(dataSource);
        Integer newHire = jdbc.queryForObject("SELECT COUNT(*) FROM user_tab_columns "
                + "WHERE table_name = 'HR_APPOINTMENT' AND column_name = 'NEW_HIRE_YN'", Integer.class);
        if (newHire == null || newHire == 0) {
            // #446: 신규 입사자와 함께 만든 입사 발령 표시
            new ResourceDatabasePopulator(new ClassPathResource("db/oracle/V134__hr_appointment_new_hire.sql"))
                    .execute(dataSource);
        }
        Integer payResult = jdbc.queryForObject("SELECT COUNT(*) FROM user_tables WHERE table_name = 'PAY_RESULT'",
                Integer.class);
        if (payResult == null || payResult == 0) {
            // #417: 급여항목 계산 방식 칸과 계산 결과·경고
            new ResourceDatabasePopulator(new ClassPathResource("db/oracle/V135__pay_calc.sql")).execute(dataSource);
        }
        Integer autoAccount = jdbc.queryForObject("SELECT COUNT(*) FROM user_tab_columns "
                + "WHERE table_name = 'APP_USER' AND column_name = 'AUTO_BLOCK_CODE'", Integer.class);
        if (autoAccount == null || autoAccount == 0) {
            // #445: 자동 계정 표시·자동으로 막은 이유·첫 비밀번호 안내 필요, 계정 안내 메시지 종류
            new ResourceDatabasePopulator(new ClassPathResource("db/oracle/V136__app_user_auto.sql"))
                    .execute(dataSource);
        }
        Integer moduleGap = jdbc.queryForObject(
                "SELECT COUNT(*) FROM user_tables WHERE table_name = 'TENANT_MODULE_GAP'", Integer.class);
        if (moduleGap == null || moduleGap == 0) {
            // #430: 모듈 재구독 전 비어 있던 기간
            new ResourceDatabasePopulator(new ClassPathResource("db/oracle/V137__tenant_module_gap.sql"))
                    .execute(dataSource);
        }
        Integer incomeTax = jdbc.queryForObject(
                "SELECT COUNT(*) FROM user_tables WHERE table_name = 'PAY_INCOME_TAX_TABLE'", Integer.class);
        if (incomeTax == null || incomeTax == 0) {
            // #419: 간이세액표와 계산 결과 세액 칸
            new ResourceDatabasePopulator(new ClassPathResource("db/oracle/V138__pay_income_tax.sql"))
                    .execute(dataSource);
        }
        Integer opening = jdbc.queryForObject(
                "SELECT COUNT(*) FROM user_tables WHERE table_name = 'PAY_OPENING_MONTH'", Integer.class);
        if (opening == null || opening == 0) {
            // #422: 중간 구독 기초 데이터(올해 누계·최근 임금)
            new ResourceDatabasePopulator(new ClassPathResource("db/oracle/V139__pay_opening.sql"))
                    .execute(dataSource);
        }
        Integer retireAppt = jdbc.queryForObject("SELECT COUNT(*) FROM user_tab_columns "
                + "WHERE table_name = 'EMPLOYEE' AND column_name = 'RETIRE_APPT_ID'", Integer.class);
        if (retireAppt == null || retireAppt == 0) {
            // #462: 근로자 명부 퇴직 기록을 채운 퇴직 발령
            new ResourceDatabasePopulator(new ClassPathResource("db/oracle/V140__employee_retire_appt.sql"))
                    .execute(dataSource);
        }
        Integer quantityDen = jdbc.queryForObject("SELECT COUNT(*) FROM user_tab_columns "
                + "WHERE table_name = 'PAYROLL_INPUT' AND column_name = 'QUANTITY_DEN'", Integer.class);
        if (quantityDen == null || quantityDen == 0) {
            // #426: 급여 입력 원장 분수 일수·연차 미사용 일수 계산 방식
            new ResourceDatabasePopulator(new ClassPathResource("db/oracle/V141__payroll_input_days.sql"))
                    .execute(dataSource);
        }
        Integer cutover = jdbc.queryForObject("SELECT COUNT(*) FROM user_tables WHERE table_name = 'ANNUAL_LEAVE_CUTOVER'",
                Integer.class);
        if (cutover == null || cutover == 0) {
            // 연차 자동 계산 시작일·도입 시점 잔여 연차(OPENING)
            new ResourceDatabasePopulator(new ClassPathResource("db/oracle/V142__annual_leave_cutover.sql"))
                    .execute(dataSource);
        }
        Integer empNoRule = jdbc.queryForObject("SELECT COUNT(*) FROM user_tables WHERE table_name = 'EMP_NO_RULE'",
                Integer.class);
        if (empNoRule == null || empNoRule == 0) {
            // 법인별 사번 규칙(사번 형식 자유화)
            new ResourceDatabasePopulator(new ClassPathResource("db/oracle/V143__emp_no_rule.sql")).execute(dataSource);
        }
        Integer demoAudit = jdbc.queryForObject("SELECT COUNT(*) FROM user_constraints WHERE constraint_name = 'CK_OPS_AUDIT_ACTION'"
                + " AND INSTR(search_condition_vc, 'DEMO_DATA_REBUILD') > 0", Integer.class);
        if (demoAudit == null || demoAudit == 0) {
            // 운영자 감사 동작 DEMO_DATA_REBUILD
            new ResourceDatabasePopulator(new ClassPathResource("db/oracle/V144__ops_demo_data.sql")).execute(dataSource);
        }
        Integer resultInsurance = jdbc.queryForObject(
                "SELECT COUNT(*) FROM user_tables WHERE table_name = 'PAY_RESULT_INSURANCE'", Integer.class);
        if (resultInsurance == null || resultInsurance == 0) {
            new ResourceDatabasePopulator(new ClassPathResource("db/oracle/V145__pay_result_insurance.sql"))
                    .execute(dataSource);
        }
        Integer accidentRate = jdbc.queryForObject(
                "SELECT COUNT(*) FROM user_tables WHERE table_name = 'PAY_ACCIDENT_RATE'", Integer.class);
        if (accidentRate == null || accidentRate == 0) {
            // 사업장 산재보험료율·4대보험 관리 화면(2026-12-27)
            new ResourceDatabasePopulator(new ClassPathResource("db/oracle/V146__social_insurance_admin.sql"))
                    .execute(dataSource);
        }
        Integer insuranceNotice = jdbc.queryForObject(
                "SELECT COUNT(*) FROM user_tables WHERE table_name = 'PAY_INSURANCE_NOTICE'", Integer.class);
        if (insuranceNotice == null || insuranceNotice == 0) {
            // 공단 고지 금액 공제(2026-12-27)
            new ResourceDatabasePopulator(new ClassPathResource("db/oracle/V147__pay_insurance_notice.sql"))
                    .execute(dataSource);
        }
        Integer costCenter = jdbc.queryForObject(
                "SELECT COUNT(*) FROM user_tables WHERE table_name = 'COST_CENTER'", Integer.class);
        if (costCenter == null || costCenter == 0) {
            // 코스트센터·부서 사업장/코스트센터(2026-12-27)
            new ResourceDatabasePopulator(new ClassPathResource("db/oracle/V148__cost_center.sql")).execute(dataSource);
        }
        Integer remit = jdbc.queryForObject(
                "SELECT COUNT(*) FROM user_tables WHERE table_name = 'PAY_INSURANCE_REMIT'", Integer.class);
        if (remit == null || remit == 0) {
            // 4대보험 예수금 관리(2026-12-27)
            new ResourceDatabasePopulator(new ClassPathResource("db/oracle/V149__pay_insurance_remit.sql")).execute(dataSource);
        }
        Integer bonusRule = jdbc.queryForObject(
                "SELECT COUNT(*) FROM user_tables WHERE table_name = 'PAY_BONUS_RULE'", Integer.class);
        if (bonusRule == null || bonusRule == 0) {
            // 상여 지급 규칙(2026-12-27)
            new ResourceDatabasePopulator(new ClassPathResource("db/oracle/V150__pay_bonus_rule.sql")).execute(dataSource);
        }
        Integer resultDeduct = jdbc.queryForObject(
                "SELECT COUNT(*) FROM user_tables WHERE table_name = 'PAY_RESULT_DEDUCT'", Integer.class);
        if (resultDeduct == null || resultDeduct == 0) {
            // 급여 계산 공제 항목 결과(2026-12-28)
            new ResourceDatabasePopulator(new ClassPathResource("db/oracle/V151__pay_result_deduct.sql")).execute(dataSource);
        }
        Integer ledgerConfirm = jdbc.queryForObject(
                "SELECT COUNT(*) FROM user_tables WHERE table_name = 'PAY_LEDGER_CONFIRM'", Integer.class);
        if (ledgerConfirm == null || ledgerConfirm == 0) {
            // 급여대장 확정본(#420)
            new ResourceDatabasePopulator(new ClassPathResource("db/oracle/V152__pay_ledger_confirm.sql"))
                    .execute(dataSource);
        }
        Integer rateOverride = jdbc.queryForObject(
                "SELECT COUNT(*) FROM user_tables WHERE table_name = 'PAY_RATE_OVERRIDE'", Integer.class);
        if (rateOverride == null || rateOverride == 0) {
            // 회사 임시 기준값(2026-12-28)
            new ResourceDatabasePopulator(new ClassPathResource("db/oracle/V153__pay_rate_override.sql")).execute(dataSource);
        }
        Integer insuranceLeave = jdbc.queryForObject(
                "SELECT COUNT(*) FROM user_tables WHERE table_name = 'PAY_INSURANCE_LEAVE'", Integer.class);
        if (insuranceLeave == null || insuranceLeave == 0) {
            // 4대보험 휴직 처리(#493)
            new ResourceDatabasePopulator(new ClassPathResource("db/oracle/V154__pay_insurance_leave.sql"))
                    .execute(dataSource);
        }
        Integer extResult = jdbc.queryForObject(
                "SELECT COUNT(*) FROM user_tables WHERE table_name = 'PAY_EXT_BATCH'", Integer.class);
        if (extResult == null || extResult == 0) {
            // 외부 급여 결과 가져오기·대조표(#423)
            new ResourceDatabasePopulator(new ClassPathResource("db/oracle/V155__pay_ext_result.sql"))
                    .execute(dataSource);
        }
        Integer slipPublish = jdbc.queryForObject(
                "SELECT COUNT(*) FROM user_tables WHERE table_name = 'PAY_SLIP_PUBLISH'", Integer.class);
        if (slipPublish == null || slipPublish == 0) {
            // 임금명세서 공개·열람(#421)
            new ResourceDatabasePopulator(new ClassPathResource("db/oracle/V156__pay_slip.sql")).execute(dataSource);
        }
        if (jdbc.queryForObject("SELECT COUNT(*) FROM user_tab_columns WHERE table_name = 'PAY_RUN'"
                + " AND column_name = 'EXT_BATCH_ID'", Integer.class) == 0) {
            new ResourceDatabasePopulator(new ClassPathResource("db/oracle/V157__pay_ext_confirm.sql")).execute(dataSource);
        }
        if (jdbc.queryForObject("SELECT COUNT(*) FROM user_tables WHERE table_name = 'PAY_EMP_SEVERANCE'",
                Integer.class) == 0) {
            new ResourceDatabasePopulator(new ClassPathResource("db/oracle/V158__pay_emp_severance.sql"))
                    .execute(dataSource);
        }
        if (jdbc.queryForObject("SELECT COUNT(*) FROM user_tables WHERE table_name = 'PAY_INSURANCE_REPORT'",
                Integer.class) == 0) {
            new ResourceDatabasePopulator(new ClassPathResource("db/oracle/V159__pay_insurance_report.sql")).execute(dataSource);
        }
        if (jdbc.queryForObject("SELECT COUNT(*) FROM user_tables WHERE table_name = 'PAY_TRANSFER'",
                Integer.class) == 0) {
            new ResourceDatabasePopulator(new ClassPathResource("db/oracle/V160__pay_transfer.sql")).execute(dataSource);
        }
        if (jdbc.queryForObject("SELECT COUNT(*) FROM user_tables WHERE table_name = 'PAY_ITEM_RULE'",
                Integer.class) == 0) {
            new ResourceDatabasePopulator(new ClassPathResource("db/oracle/V161__pay_item_rule.sql")).execute(dataSource);
        }
        if (jdbc.queryForObject("SELECT COUNT(*) FROM user_tab_columns WHERE table_name = 'PAY_ITEM'"
                + " AND column_name = 'PAY_DURING_LEAVE_YN'", Integer.class) == 0) {
            new ResourceDatabasePopulator(new ClassPathResource("db/oracle/V162__pay_item_pay_during_leave.sql")).execute(dataSource);
        }
        if (jdbc.queryForObject("SELECT COUNT(*) FROM user_tables WHERE table_name = 'PAY_INS_SETTLEMENT'", Integer.class) == 0) {
            new ResourceDatabasePopulator(new ClassPathResource("db/oracle/V163__pay_insurance_settlement.sql")).execute(dataSource);
        }
        if (jdbc.queryForObject("SELECT COUNT(*) FROM user_tables WHERE table_name = 'PAY_INSURANCE_REVIEW'", Integer.class) == 0) {
            new ResourceDatabasePopulator(new ClassPathResource("db/oracle/V164__pay_insurance_review.sql")).execute(dataSource);
        }
        if (jdbc.queryForObject("SELECT COUNT(*) FROM user_tab_columns WHERE table_name='PAY_ITEM'"
                + " AND column_name='CARRY_PRIORITY'", Integer.class) == 0) {
            new ResourceDatabasePopulator(new ClassPathResource("db/oracle/V165__pay_deduction_carry.sql")).execute(dataSource);
        }
        if (jdbc.queryForObject("SELECT COUNT(*) FROM user_tables WHERE table_name = 'PAY_INS_ADJUSTMENT'", Integer.class) == 0) {
            new ResourceDatabasePopulator(new ClassPathResource("db/oracle/V166__insurance_adjustment.sql")).execute(dataSource);
        }
        if (jdbc.queryForObject("SELECT COUNT(*) FROM user_tables WHERE table_name = 'PAY_RETRO_BATCH'", Integer.class) == 0) {
            new ResourceDatabasePopulator(new ClassPathResource("db/oracle/V167__pay_retro.sql")).execute(dataSource);
        }
        if (jdbc.queryForObject("SELECT COUNT(*) FROM user_tab_columns WHERE table_name='FORM_REQUEST'"
                + " AND column_name='ACCOUNT_NO_ENC'", Integer.class) == 0) {
            new ResourceDatabasePopulator(new ClassPathResource("db/oracle/V168__form_pay_account.sql")).execute(dataSource);
        }
        if (jdbc.queryForObject("SELECT COUNT(*) FROM user_tables WHERE table_name = 'PAY_RUN_ADJUST'", Integer.class) == 0) {
            new ResourceDatabasePopulator(new ClassPathResource("db/oracle/V169__pay_run_adjust.sql")).execute(dataSource);
        }
        if (jdbc.queryForObject("SELECT COUNT(*) FROM user_tables WHERE table_name = 'PAY_SALARY_TABLE'", Integer.class) == 0) {
            new ResourceDatabasePopulator(new ClassPathResource("db/oracle/V170__pay_salary_table.sql")).execute(dataSource);
        }
        if (jdbc.queryForObject("SELECT COUNT(*) FROM user_tables WHERE table_name = 'PAY_PAYER_MAP'", Integer.class) == 0) {
            new ResourceDatabasePopulator(new ClassPathResource("db/oracle/V171__pay_payment_data.sql")).execute(dataSource);
        }
        if (jdbc.queryForObject("SELECT COUNT(*) FROM user_tables WHERE table_name = 'PAY_LEAVE_RATE'", Integer.class) == 0) {
            new ResourceDatabasePopulator(new ClassPathResource("db/oracle/V172__pay_leave_rate.sql")).execute(dataSource);
        }
        if (jdbc.queryForObject("SELECT COUNT(*) FROM user_tables WHERE table_name = 'PAY_WHT_REPORT'", Integer.class) == 0) {
            new ResourceDatabasePopulator(new ClassPathResource("db/oracle/V173__pay_wht_report.sql")).execute(dataSource);
        }
        if (jdbc.queryForObject("SELECT COUNT(*) FROM user_tables WHERE table_name = 'PAY_EMP_FOREIGN_FLAT'", Integer.class) == 0) {
            new ResourceDatabasePopulator(new ClassPathResource("db/oracle/V174__pay_emp_foreign_flat.sql")).execute(dataSource);
        }
        if (jdbc.queryForObject("SELECT COUNT(*) FROM user_tables WHERE table_name = 'PAY_SPS_STMT'", Integer.class) == 0) {
            new ResourceDatabasePopulator(new ClassPathResource("db/oracle/V175__pay_sps_stmt.sql")).execute(dataSource);
        }
        if (jdbc.queryForObject("SELECT COUNT(*) FROM user_tab_columns WHERE table_name = 'PAY_RESULT'"
                + " AND column_name = 'REPORT_TAXABLE'", Integer.class) == 0) {
            new ResourceDatabasePopulator(new ClassPathResource("db/oracle/V176__pay_report_amounts.sql")).execute(dataSource);
        }
        if (jdbc.queryForObject("SELECT COUNT(*) FROM user_tab_columns WHERE table_name = 'PAY_RETRO_LINE'"
                + " AND column_name = 'FLAT_NONTAX_DIFF'", Integer.class) == 0) {
            new ResourceDatabasePopulator(new ClassPathResource("db/oracle/V177__pay_retro_flat.sql")).execute(dataSource);
        }
        if (jdbc.queryForObject("SELECT COUNT(*) FROM user_tables WHERE table_name = 'YE_TARGET'", Integer.class) == 0) {
            new ResourceDatabasePopulator(new ClassPathResource("db/oracle/V178__ye_settlement_base.sql")).execute(dataSource);
        }
        if (jdbc.queryForObject("SELECT COUNT(*) FROM user_tables WHERE table_name = 'PAY_FORM_PRINT'", Integer.class) == 0) {
            new ResourceDatabasePopulator(new ClassPathResource("db/oracle/V179__pay_form_print.sql")).execute(dataSource);
        }
        if (jdbc.queryForObject("SELECT COUNT(*) FROM user_tables WHERE table_name = 'PAY_JOURNAL'", Integer.class) == 0) {
            new ResourceDatabasePopulator(new ClassPathResource("db/oracle/V180__pay_journal.sql")).execute(dataSource);
        }
        if (jdbc.queryForObject("SELECT COUNT(*) FROM user_tab_columns WHERE table_name = 'PAY_LEDGER_EMP'"
                + " AND column_name = 'JOB_GRADE_CODE'", Integer.class) == 0) {
            new ResourceDatabasePopulator(new ClassPathResource("db/oracle/V181__pay_labor_cost_stats.sql"))
                    .execute(dataSource);
        }
        if (jdbc.queryForObject("SELECT COUNT(*) FROM user_tables WHERE table_name = 'YE_DEDUCTION'", Integer.class) == 0) {
            new ResourceDatabasePopulator(new ClassPathResource("db/oracle/V182__ye_deduction_data.sql")).execute(dataSource);
        }
        if (jdbc.queryForObject("SELECT COUNT(*) FROM user_tab_columns WHERE table_name = 'PAY_JOURNAL_SETTING'"
                + " AND column_name = 'EMPLOYER_MODE'", Integer.class) == 0) {
            new ResourceDatabasePopulator(new ClassPathResource("db/oracle/V183__pay_journal_employer_mode.sql"))
                    .execute(dataSource);
        }
        return new Applied();
    }

    @Bean
    static EntityManagerFactoryDependsOnPostProcessor entityManagerFactoryDependsOnOracleItSchema() {
        return new EntityManagerFactoryDependsOnPostProcessor(BEAN);
    }
}
