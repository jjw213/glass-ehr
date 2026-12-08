# 메뉴 관리와 역할별 화면 권한 설계 (#244)

관리자가 **메뉴를 직접 관리**(대메뉴 추가·화면 이동·이름·숨김)하고, **역할마다 화면별로 조회·저장·삭제**를 정하는 기능의 설계다.
이 문서는 코드를 바꾸지 않는다. 장 번호는 구현 이슈(2~9번 `[메뉴권한]`)가 "이 장만 읽는다"로 가리키므로 고정한다.

용어
- **화면**: 프론트 `frontend/src/nav.ts` 의 `NAV` 항목 하나(`PageId`). 코드에 없는 화면은 메뉴로 만들 수 없다.
- **대메뉴(그룹)**: 화면을 묶는 위쪽 메뉴. 지금은 `nav.ts` 의 `MODULES`(home·hr·attendance·payroll·approval·messages·system·settings).
- **모듈**: 구독 단위(`TenantModules`, `@RequiresModule`). 대메뉴와 처음에는 같지만, 화면을 다른 대메뉴로 옮겨도 **화면의 모듈은 코드가 정한 그대로**다.
- **화면 권한**: 역할 × 화면의 조회(VIEW)·저장(WRITE)·삭제(DELETE).
- **기능 권한**: 지금의 `Permission` 중 화면과 무관하게 "할 수 있는 일"을 정하는 것(4장).

## 0. 저장소 주인이 정한 것 (2026-12-07)

- 관리자가 화면을 메뉴에 추가·이동·삭제·숨김한다. 역할 추가·부여는 새로 만들지 않고 **시스템관리 > 역할·권한**(#180, `tenant_role`)을 넓힌다.
- 역할별로 볼 수 있는 화면, 저장·삭제가 가능한 화면을 정한다.
- 메뉴 구성과 역할별 화면 권한은 **법인(enter_cd) 단위**다. 역할 정의(`tenant_role`)는 고객사 단위 그대로.
  새 법인 생성 시 원본 법인에서 복사, GROUP_ADMIN 이 법인을 전환하면 그 법인의 메뉴·권한. 잠금 방지도 법인별.
- 첫 배포 초기값은 모든 기존 법인에 지금 `nav.ts`·`@RequiresPermission` 기준 같은 값 → **지금과 똑같이 동작**.
- 격리 테스트는 법인 격리(다른 법인 메뉴·권한 조회·수정 → 404).

## 1. 범위 — 법인 단위 (제안 1 확정)

| 데이터 | 단위 | 이유 |
|---|---|---|
| 역할 정의(`tenant_role`: 코드·이름·기능 권한) | 고객사 | 사용자 역할 부여(`app_user_role`)와 권한 해석(`DbAuthUserResolver`)이 고객사 역할을 쓴다(V063). 같은 "근태 담당" 역할을 법인마다 따로 만들 필요가 없다 |
| 메뉴 구성(대메뉴·화면 배치·이름·숨김) | 법인 | 기준 데이터는 법인별(DECISIONS 2026-11-23). 법인마다 쓰는 화면·이름이 다를 수 있다 |
| 역할별 화면 권한 | 법인 | 같은 역할이라도 법인마다 업무 범위가 다르다. 메뉴와 같은 키로 둬야 법인 복사·격리가 한 흐름이 된다 |

- 테이블 키 맨 앞에 `enter_cd`. 조회는 세션의 **현재 법인**(`AuthUser.enterCd()`) 기준이라 GROUP_ADMIN 이 법인을 전환하면 그 법인의 메뉴·권한이 된다.
- 화면 권한의 `role_code` 는 `tenant_role` 로 FK 를 걸지 않는다. 법인의 고객사가 바뀔 수 있어 V063 이 `app_user_role` FK 를 뺀 것과 같은 이유다.
  애플리케이션이 "현재 법인의 고객사 `tenant_role` 에 있는 역할인지" 검사하고, 역할을 지우면 그 고객사 모든 법인의 화면 권한 행도 지운다(`TenantRoleService.delete`).
- **새 법인 생성**: `EnterCompanyAdminService.createInTenant` 의 기준 데이터 복사에 메뉴 그룹·메뉴 항목·화면 권한 복사를 더한다.
  체험 신청(`TrialService`)처럼 원본 법인이 다른 고객사이면 대상 고객사 `tenant_role` 에 없는 역할 코드의 행은 건너뛰고 `skipped` 에 적는다(기본 역할 코드는 같으므로 기본 역할 권한은 그대로 복사됨).

## 2. 메뉴 (제안 2 확정)

- 2단: 대메뉴(그룹) → 화면.
- 대메뉴: 추가·이름 변경·순서 변경·삭제. **삭제는 빈 그룹만**(숨긴 화면도 들어 있는 것으로 센다, 아니면 409). 아이콘은 처음 8개는 지금 모듈 아이콘, 새 그룹은 기본 아이콘 하나(고르기는 후속).
- 화면: 다른 대메뉴로 이동·순서 변경·이름(`label`, 짧은 이름 `short`) 바꾸기·숨김. **화면 자체는 삭제하지 않는다** — "메뉴에서 빼기" = 숨김. 이름을 비우면 코드 기본 이름으로 돌아간다.
- **숨긴 화면은 모든 역할에 대해 조회 권한이 없는 것으로 본다**(메뉴에도 없고 그 화면만 쓰는 API 는 403). 화면 권한 행은 지우지 않아서 다시 보이게 하면 이전 권한이 살아난다.
- 꺼진 모듈의 화면: 사용자 메뉴에서는 지금처럼 빠지고(서버는 `@RequiresModule` 그대로), **메뉴 관리 화면에서는 회색**("구독하지 않은 기능")으로 보이며 이동·이름 변경은 할 수 있다.
- **필수 화면**(숨김 불가): `home`, `settings`, `menus`(메뉴 관리, 8번 이슈에서 추가), `tenantRoles`(역할·권한). 이동·이름 변경은 된다.
- 데스크톱 상단 대메뉴 pill 의 "대표 화면"(`top: true`)은 코드 값 대신 **그룹의 첫 번째 보이는 화면**으로 바꾼다.
- 코드에 새 화면이 생겼는데 그 법인 `menu_item` 행이 없으면, 서버가 화면 목록(3.1)의 **기본 대메뉴 끝**에 둔 것으로 보여 준다(메뉴 배치 때문에 마이그레이션이 필요 없게). 기본 대메뉴 그룹이 지워졌으면 첫 그룹 끝.

## 3. 화면 목록·테이블·API

### 3.1 화면 목록 — 서버 한 곳 `com.glassehr.menu.ScreenCatalog`

서버가 아는 화면 id 는 `ScreenCatalog`(상수 + 기본 이름·짧은 이름·모듈·기본 대메뉴·필수 여부) 하나에만 둔다.
`ScreenCatalogNavSyncTest` 가 `frontend/src/nav.ts` 의 `NAV` id 목록과 같은지 검사한다(문자열로 읽어 비교. 프론트는 아이콘·화면 컴포넌트만 가진다).

지금 화면 28개 + 메뉴 관리 1개. 초기 조회(VIEW)는 `nav.ts` 의 `navFor` 규칙을 **역할마다** 적용한 값이다(3.5).

| 기본 대메뉴 | 화면 id (nav.ts 이름) | 모듈 | 필수 | nav.ts roles / permission |
|---|---|---|---|---|
| home | home (홈) | home | ✔ | — |
| hr | people (인사정보) | hr | | — |
| hr | org (조직도) | hr | | — |
| hr | appointments (인사발령) | hr | | HR·ADMIN / EMP_WRITE |
| hr | retirements (퇴직 처리) | hr | | HR·ADMIN / EMP_WRITE |
| attendance | attendance (근태 · 휴가) | attendance | | — |
| attendance | overtime (연장·휴일근로 신청) | attendance | | — |
| attendance | flexWork (근무계획) | attendance | | — |
| attendance | holidays (휴일 달력) | attendance | | — |
| attendance | familyLeaves (육아·가족돌봄 휴직) | attendance | | HR·ADMIN / EMP_WRITE |
| attendance | workPatterns (근무유형 관리) | attendance | | HR·ADMIN / EMP_WRITE |
| attendance | agreements (서면합의서 관리) | attendance | | HR·ADMIN / EMP_WRITE |
| attendance | attendanceCodes (근태코드 관리) | attendance | | HR·ADMIN / CODE_WRITE |
| payroll | payroll (급여명세서) | payroll | | — |
| approval | approvals (전자결재) | approval | | — |
| approval | approvalInbox (결재함) | approval | | — |
| approval | formRequests (신청서) | approval | | — |
| approval | forms (신청서 양식 관리) | approval | | HR·ADMIN / CODE_WRITE |
| messages | messages (메시지) | messages | | — |
| system | codes (공통코드 관리) | system | | HR·ADMIN / CODE_WRITE |
| system | enterSettings (회사 설정) | system | | HR·ADMIN / EMP_WRITE |
| system | enterCompanies (법인 관리) | system | | — / ENTER_COMPANY_MANAGE |
| system | tenantRoles (역할·권한) | system | ✔ | — / ROLE_MANAGE |
| system | menus (메뉴 관리, 8번 이슈) | system | ✔ | — / ROLE_MANAGE |
| system | targetRules (대상자 조건 미리보기) | system | | — / EMP_WRITE |
| system | apiKeys (API 키) | system | | — / API_KEY_MANAGE |
| system | sso (회사 계정 로그인(SSO)) | system | | — / ENTER_COMPANY_MANAGE |
| system | privacyLogs (개인정보 조회 로그) | system | | ADMIN / PRIVACY_LOG_READ |
| settings | settings (설정) | settings | ✔ | — |

`menus` 는 8번 이슈에서 `nav.ts`·`ScreenCatalog` 에 함께 넣는다(그 전에는 동기화 테스트 대상이 아님).
앞으로 화면을 더하는 이슈는 `nav.ts`·`ScreenCatalog` 와 함께, 기존 법인 역할에 줄 초기 화면 권한을 그 이슈 마이그레이션으로 넣는다(V063 이 권한 추가 때 정한 방식과 같다).

### 3.2 테이블 (2번 이슈 마이그레이션 하나)

```
menu_group                       -- 대메뉴(법인별)
  enter_cd      VARCHAR2(10 CHAR) NOT NULL
  group_id      NUMBER(10) GENERATED BY DEFAULT AS IDENTITY  -- 값은 전체에서 유일(DECISIONS 2026-11-23)
  group_name    VARCHAR2(50 CHAR) NOT NULL   -- 법인 안 유일
  icon_key      VARCHAR2(30 CHAR) NULL       -- 처음 8개는 모듈 id, 새 그룹은 NULL(기본 아이콘)
  sort_order    NUMBER(5) NOT NULL
  created_at, updated_at
  PK (enter_cd, group_id), UNIQUE (enter_cd, group_name), FK enter_cd → enter_company

menu_item                        -- 화면 배치(법인별). 행이 없으면 2장의 기본 위치
  enter_cd      VARCHAR2(10 CHAR) NOT NULL
  screen_id     VARCHAR2(40 CHAR) NOT NULL   -- ScreenCatalog id (앱이 검사)
  group_id      NUMBER(10) NOT NULL
  label         VARCHAR2(50 CHAR) NULL       -- NULL = 코드 기본 이름
  short_label   VARCHAR2(20 CHAR) NULL
  sort_order    NUMBER(5) NOT NULL
  hidden_yn     CHAR(1 CHAR) DEFAULT 'N' NOT NULL
  updated_at
  PK (enter_cd, screen_id), FK (enter_cd, group_id) → menu_group

role_screen_perm                 -- 역할별 화면 권한(법인별). 행이 없으면 권한 없음
  enter_cd      VARCHAR2(10 CHAR) NOT NULL
  role_code     VARCHAR2(20 CHAR) NOT NULL   -- 현재 법인 고객사의 tenant_role (FK 없음, 1장)
  screen_id     VARCHAR2(40 CHAR) NOT NULL
  view_yn, write_yn, delete_yn  CHAR(1 CHAR)
  CHECK (write_yn = 'N' OR view_yn = 'Y'), CHECK (delete_yn = 'N' OR view_yn = 'Y')
  CHECK (view_yn = 'Y')                      -- 전부 N 이면 행을 지운다
  PK (enter_cd, role_code, screen_id), FK enter_cd → enter_company

menu_perm_change_log             -- 변경 기록(추가만, 수정·삭제 API 없음)
  log_id        NUMBER(19) IDENTITY PK
  enter_cd      VARCHAR2(10 CHAR) NOT NULL   -- 바뀐 법인
  changed_at    TIMESTAMP(6) DEFAULT SYSTIMESTAMP
  actor_enter_cd, actor_login_id             -- 로그인 주체(법인 전환 중이면 주체 법인)
  target_kind   VARCHAR2(20 CHAR)            -- MENU_GROUP·MENU_ITEM·MENU_ORDER·ROLE_SCREEN
  target_key    VARCHAR2(60 CHAR)            -- group_id / screen_id / role_code
  before_json, after_json  CLOB              -- 바뀐 행의 전후(개인정보 없음)
  INDEX (enter_cd, changed_at)
```

- 사용자 권한은 요청마다 `DbAuthUserResolver` 가 현재 법인·사용자 역할로 `role_screen_perm`·`menu_item.hidden_yn` 을 한 번 읽어 `AuthUser` 에 화면별 동작 집합으로 싣는다(역할 여러 개면 합집합). 캐시를 두지 않으므로 **권한 변경은 그 역할 사용자의 다음 요청부터 반영**(제안 7).

### 3.3 API

모두 현재 법인 기준. 다른 법인 것은 조회·수정 모두 404(`TenantIsolationTest` 에 한 줄씩).

| 메서드 | 경로 | 용도 | 검사 |
|---|---|---|---|
| GET | `/api/menu` | 로그인 사용자의 메뉴(보이는 그룹·화면·이름·화면별 VIEW/WRITE/DELETE) | `@ScreenExempt` (로그인만). 프론트 부트스트랩·법인 전환 때 다시 부른다 |
| GET | `/api/admin/menus` | 메뉴 관리용 전체 트리(숨김·모듈 꺼짐·필수 표시 포함) | ROLE_MANAGE + `menus` VIEW |
| POST | `/api/admin/menus/groups` | 대메뉴 추가 | ROLE_MANAGE + `menus` WRITE |
| PUT | `/api/admin/menus/groups/{groupId}` | 대메뉴 이름 | 〃 WRITE |
| DELETE | `/api/admin/menus/groups/{groupId}` | 빈 대메뉴 삭제(비어 있지 않으면 409) | 〃 DELETE |
| PUT | `/api/admin/menus/items/{screenId}` | 화면 이름·짧은 이름·숨김(필수 화면 숨김 400) | 〃 WRITE |
| PUT | `/api/admin/menus/order` | 끌어 놓기 결과 전체 순서 `[{groupId, screenIds[]}]`(빠진 화면·모르는 화면 400) | 〃 WRITE |
| GET | `/api/admin/roles/screen-perms` | 역할 × 화면 표(현재 법인) | ROLE_MANAGE + `tenantRoles` VIEW |
| PUT | `/api/admin/roles/{roleCode}/screen-perms` | 그 역할의 화면 권한 전체 교체 `[{screenId, view, write, delete}]` | 〃 WRITE |
| GET | `/api/admin/menus/changes?from=&to=&kind=` | 변경 기록 조회(최근순, 페이지) | ROLE_MANAGE + `menus` 또는 `tenantRoles` VIEW |

### 3.4 동작별 HTTP 메서드 대응

기본: **GET = 조회, POST·PUT·PATCH = 저장, DELETE = 삭제.** 저장·삭제는 조회를 포함한다.
`@Screen` 의 `action` 을 비우면 HTTP 메서드로 정하고, 아래 예외는 `action` 을 꼭 적는다(`ControllerScreenCoverageTest` 가 이 표의 메서드에 `action` 이 있는지 검사).

| API | 동작 | 이유 |
|---|---|---|
| `POST /api/target-rules/preview` | 조회 | 저장 없는 미리보기. 명단은 지금처럼 기능 권한 `EMP_READ_ALL` 일 때만 |
| `POST /api/work-patterns/check` | 조회 | 저장 없는 검사 |
| `POST /api/formulas/test` | 저장 | 저장 없는 시험 계산이지만 식을 편집하는 사람만 쓴다(지금 EMP_WRITE·CODE_WRITE 와 같게) |
| `POST /api/employees/import/preview`, `POST /api/imports/{kind}/preview` | 저장 | 가져오기 준비 단계. 가져오기 권한자만 |
| `POST …/batches/{id}/undo` (가져오기 되돌리기) | 삭제 | 저장된 기록을 없앤다 |
| 발령·신청 등 `POST …/cancel`, 부서 폐지 | 삭제 | 기록을 무효로 만든다 |
| 결재 승인·반려·회수 `POST /api/approvals/...` | 저장 | 상태 변경 |
| `GET /api/employees/export`, 첨부 다운로드 `GET …/files/{id}` | 조회 | + 기존 기능 권한(EMP_EXPORT 등) 그대로 |
| `POST /api/work-hours/recalculate` | 저장 | 결과 저장 여부와 무관하게 관리자 작업 |

4~7번 적용 이슈가 이 표에 없는 "POST 인데 조회" 또는 "취소·되돌리기" 메서드를 찾으면 같은 기준으로 정하고 이 표에 한 줄 더한다.

### 3.5 첫 배포 초기값 (제안 8 확정)

2번 이슈 마이그레이션이 **모든 기존 법인**에 같은 규칙으로 넣는다(데모 시드 법인 포함).
- `menu_group`: `nav.ts` `MODULES` 8개를 같은 순서·이름·아이콘으로.
- `menu_item`: `NAV` 28개를 같은 대메뉴·순서로, `label`·`short_label` NULL(코드 기본 이름), 숨김 N.
- `role_screen_perm` 조회: 그 법인 고객사의 `tenant_role` 각각에 대해 `navFor` 규칙을 역할 하나로 적용한다.
  - roles·permission 둘 다 없음 → 모든 역할
  - roles 와 permission 둘 다 있음 → 역할 코드가 roles 에 있거나 그 역할의 `tenant_role_permission` 에 permission 이 있으면
  - permission 만 있음 → 그 역할에 permission 이 있으면
  - 사용자는 역할의 합집합을 가지므로 지금 `navFor(menuRole, permissions)` 와 결과가 같다(menuRole 이 ADMIN·HR 이 되는 조건이 곧 그 역할 보유).
- 저장·삭제: 조회가 있는 행에서, 그 화면의 저장·삭제 API 가 지금 요구하는 **작업 권한**(4장: EMP_WRITE·ORG_WRITE·CODE_WRITE)이 있으면 Y. 작업 권한 없이 로그인만 요구하던 화면(결재·신청서·메시지·연장근로 신청·근태 출퇴근 등)과 기능 권한으로만 막던 화면(법인 관리·역할·권한·API 키·SSO)은 조회와 같게 Y.
  화면 안에 "본인 것" 저장(예: 본인 연락처)과 "남의 것" 저장이 섞인 경우, 본인 것은 지금처럼 서비스 검사(데이터 범위)로 허용하고 화면 저장 권한은 "남의 것"에 쓴다 — 적용 이슈가 해당 메서드를 표로 PR 에 적는다.
- `menus`·`tenantRoles` 는 GROUP_ADMIN 에 항상 있으므로(5장) 행이 없어도 된다.
- **완료 확인**: 4~7번 적용 이슈는 기존 컨트롤러 테스트의 기대값을 바꾸지 않고 통과해야 한다(동작이 바뀌면 초기값 규칙이 틀린 것).

## 4. 기존 권한 코드와의 관계 (제안 4 확정)

화면 권한은 "어느 화면에서 무엇을", 기존 `Permission` 은 세 종류로 나눠 다룬다. **둘 다 서버에서 검사**하고, 화면 권한이 있어도 기능 권한이 없으면 거부한다.

| 종류 | 코드 | 처리 |
|---|---|---|
| 데이터 범위 | EMP_READ_ALL, EMP_READ_DEPT, EMP_READ_SELF | 그대로. "누구의 데이터를" 정한다(화면 조회 권한이 있어도 범위 밖은 지금처럼 거부) |
| 기능 권한 | ENTER_SWITCH, ENTER_COMPANY_MANAGE, ROLE_MANAGE, API_KEY_MANAGE, USER_SUPPORT_LOGIN, EMP_PERSONAL_VIEW, EMP_EXPORT, RRN_REVEAL, PRIVACY_LOG_READ | 그대로. 메서드의 `@RequiresPermission` 에 남기고 화면 권한과 **둘 다** 검사 |
| 작업 권한 | EMP_WRITE, ORG_WRITE, CODE_WRITE | **화면의 저장·삭제로 옮긴다.** 4~7번 이슈가 `@Screen` 을 단 메서드의 `@RequiresPermission` 값에서 빼고(값이 없으면 `@RequiresPermission()`), 서비스 안의 `has(EMP_WRITE)` 같은 검사는 `user.can(화면, 동작)` 으로 바꾼다. 초기값(3.5)이 같은 사람에게 같은 화면 저장·삭제를 주므로 동작은 같다 |

- 작업 권한 코드는 DB(`app_permission`·`tenant_role_permission`)와 enum 에 남겨 두고(기존 시드·마이그레이션 호환), 9번 이슈에서 역할·권한 화면의 권한 목록에서 숨긴다. 코드 삭제는 후속.
- 프론트도 `GET /api/menu` 가 돌려준 화면별 동작 권한을 단일 기준으로 쓴다. 화면 진입은 VIEW, 추가·수정·상태 변경 버튼과 편집 모드는 WRITE, 삭제·취소·되돌리기 버튼은 DELETE로 표시·활성화한다. `canManageForms(me.permissions)`처럼 작업 권한만 보고 화면 전체를 막거나, `canManageOrg(role, permissions)`처럼 역할·작업 권한으로 편집 가능 여부를 정하는 검사는 해당 화면 권한 검사로 바꾼다. 따라서 기존 작업 권한이 없어도 `forms` VIEW·WRITE를 받은 사용자는 양식 관리 화면을 조회·편집할 수 있다. 데이터 범위·기능 권한에 따른 프론트 표시는 화면 권한과 별도로 그대로 함께 검사한다(서버 검사가 최종 기준).
- 지원 전환(`@BlockedDuringSupport`), 모듈(`@RequiresModule`), CSRF 검사는 그대로이며 화면 검사와 별개다. 다만 지원 전환 대상 제한은 화면 권한 도입에 맞춰 넓힌다. `SupportLoginPolicy.check()` 는 전환 주체와 대상자의 기존 `Permission` 집합뿐 아니라 **현재 법인에서 실제로 유효한 화면별 동작 권한**(`screen_id × VIEW/WRITE/DELETE`, 여러 역할의 합집합에서 숨긴 화면과 꺼진 모듈의 권한을 제외한 값)도 하나의 권한 집합으로 함께 비교한다. 대상자의 전체 권한은 주체 전체 권한의 진부분집합이어야 하므로, 대상자에게 주체에게 없는 화면 동작 권한이 하나라도 있거나 두 전체 집합이 같으면 전환을 거부한다. 이 검사는 전환 시작과 진행 중 재검사에 동일하게 적용해, 주체가 직접 할 수 없는 저장·삭제를 지원 전환으로 수행하지 못하게 한다.

## 5. 서버 검사·잠금 방지 (제안 5·6 확정)

### 5.1 표시와 검사
- `com.glassehr.auth.Screen` 어노테이션: `String[] value()`(ScreenCatalog id), `ScreenAction action() default AUTO`(AUTO = 3.4 HTTP 메서드 대응). 클래스에 붙이면 기본값, 메서드에 붙이면 그 메서드만(`@RequiresModule` 과 같은 방식).
- **여러 화면이 쓰는 API**(사원 검색·조직도·결재 문서 상세 등)는 `@Screen({"people","org","appointments"})` 처럼 나열하고 **그 중 하나라도 그 동작이 가능하면 허용**.
- `@ScreenExempt(reason)`: 화면과 무관한 로그인 공통 API — `/api/auth/me`, 로그아웃·비밀번호 변경·법인 전환·전환 목록, `GET /api/menu`, 부트스트랩의 법인 목록(`GET /api/enter-companies`). 이유 문자열 필수. 지원 전환 중 모든 화면에서 쓰는 `GET /api/support-login/current`(상태)와 `POST /api/support-login/end`(종료)도 대상자의 화면 권한과 무관하게 호출할 수 있도록 메서드에 `@ScreenExempt`를 단다.
  부트스트랩이 늘 부르는 `/api/org/tree`·`/api/employees` 는 `home` 을 포함한 여러 화면으로 표시해 사실상 항상 허용(데이터 범위는 EMP_READ_* 로 지금처럼 제한), `/api/dashboard/summary` 는 `home`, `/api/threads` 는 `messages`(프론트 부트스트랩은 `messages` 조회가 없으면 부르지 않는다).
- `AuthInterceptor` 가 `@RequiresPermission` 검사 다음에 화면 검사: 표시 없음 → 403(기본 거부), 화면 권한 없음 → 403 `{"error":"이 화면 권한이 없어요"}`.
  `@PublicApi`·`@OpsApi`·OpenAPI(`OpenApiV1Controller`, `@RequiresScope`)는 검사하지 않는다.
- **누락 검사 테스트** `ControllerScreenCoverageTest`(`ControllerAuthCoverageTest` 와 같은 방식): 모든 `/api` 메서드에 `@Screen`(클래스 또는 메서드) 또는 `@ScreenExempt` 중 정확히 하나, id 는 모두 `ScreenCatalog` 에 있음, 3.4 예외 표의 메서드는 `action` 명시.
- **단계 적용**: 3번 이슈는 아직 표시하지 않은 컨트롤러 목록 `ScreenCatalog.PENDING_CONTROLLERS` 를 두고 그 컨트롤러는 화면 검사를 건너뛴다(지금과 같은 동작). 4~7번이 자기 컨트롤러를 목록에서 빼고, 7번에서 목록을 없애면 그때부터 표시 없는 API 는 기본 거부.

### 5.2 잠금 방지 (법인별)
- GROUP_ADMIN 은 모든 법인에서 `menus`·`tenantRoles` 화면의 조회·저장·삭제를 **항상** 가진다(행과 무관하게 `DbAuthUserResolver` 가 더한다). 화면 권한 변경 API 는 GROUP_ADMIN 의 이 두 화면을 바꾸려 하면 400.
- 필수 화면 `home`·`settings` 조회는 모든 역할에 항상 있다(행과 무관, 바꾸려 하면 400). `menus`·`tenantRoles` 는 숨길 수 없다(2장).
- 기존 "마지막 GROUP_ADMIN 회수 불가"(#180)는 그대로. GROUP_ADMIN 이 모든 법인에서 두 화면을 항상 가지므로 화면 권한·메뉴 변경만으로는 관리 화면이 잠기지 않는다.
  그래도 방어 검사로, 변경 저장 때 그 고객사에 활성 GROUP_ADMIN 사용자가 0명이면 변경 자체를 거부한다(409).
- ADMIN 등 다른 역할이 자기 역할의 `menus`·`tenantRoles` 권한을 빼는 것은 허용한다(GROUP_ADMIN 이 늘 남는다).

## 6. 변경 기록 (제안 7 확정)

- 3.3 의 메뉴·화면 권한 변경 API 는 같은 트랜잭션에서 `menu_perm_change_log` 에 누가(주체 법인·아이디)·언제·무엇을(대상 종류·키·변경 전후 JSON) 남긴다. 순서 변경은 전체 순서 전후 한 줄.
- 법인 생성 복사·마이그레이션 초기값은 기록하지 않는다(생성 기록이 따로 있음).
- 조회는 `GET /api/admin/menus/changes`, 화면은 메뉴 관리·역할·권한 화면의 "변경 기록" 탭(9번 이슈).
- 수정·삭제 API 는 만들지 않는다. 보관 기간은 정하지 않는다(개인정보가 아닌 설정 기록, 후속 제안).

## 7. 구현 이슈별 바꿀 것

본문을 이 실행에서 볼 수 없어 아래 나눔을 기준으로 한다. 이슈 본문과 다르면 이 나눔을 따른다.
4~7번 컨트롤러 나눔은 현재 컨트롤러 47개(`@OpsApi`·공개·OpenAPI 제외)를 모듈 기준으로 묶은 것이다.

| 번호 | 내용 | 바꿀 파일 |
|---|---|---|
| 2 | 테이블·화면 목록·초기값·법인 복사 | `db/oracle/V0xx__menu_permission.sql`(3.2 테이블 + 3.5 초기값), `menu/ScreenCatalog.java`, `ScreenCatalogNavSyncTest`, `MenuSchemaScriptTest`(초기값이 navFor 와 같은지), `tenant/EnterCompanyAdminService.java`(복사), `auth/TenantRoleService.java`(역할 삭제 시 행 삭제), 데모 시드 |
| 3 | 서버 검사 기반·내 메뉴 | `auth/Screen.java`·`ScreenAction.java`·`ScreenExempt.java`, `auth/AuthInterceptor.java`, `auth/AuthUser.java`(화면 권한), `auth/DbAuthUserResolver.java`(5.2 포함), `menu/MenuController.java`(`GET /api/menu`), `ControllerScreenCoverageTest`(PENDING 목록), 프론트 `nav.ts`(`navGroupsFor` 를 서버 메뉴로, 화면별 VIEW/WRITE/DELETE 조회 함수), `api/bootstrap.ts`(내 메뉴와 동작 권한 보관), `components/layout/DesktopNav.tsx`·`MobileSidebar.tsx`·`AppShell.tsx`(조회 없는 화면 직접 주소 → 안내 화면) |
| 4 | 인사 API·프론트 검사 적용 | `employee/EmployeeController`·`EmployeeImportController`, `dataimport/DataImportController`, `org/OrgController`, `appointment/AppointmentController`, `retirement/RetirementController`, `contract/ContractController`, `dashboard/DashboardController`; 프론트 `OrgPage`·`AppointmentsPage`·`RetirementsPage` 등 인사 화면과 테스트의 역할·EMP_WRITE·ORG_WRITE 기반 진입/편집 검사를 해당 화면 VIEW/WRITE/DELETE로 전환 |
| 5 | 근태 API·프론트 검사 적용 | `attendance/` 8개(FlexibleWork·Holiday·LaborAgreement·Punch·WeeklyHours·WorkHours·WorkPattern·WorkPolicy), `code/AttendanceCodeController`, `overtime/OvertimeController`, `familyleave/FamilyLeaveController`; 프론트 `HolidaysPage`·`WorkPatternsPage`·`AgreementsPage`·`AttendanceCodesPage`·`FamilyLeavesPage` 등 근태 화면과 테스트의 역할·작업 권한 기반 진입/버튼 검사를 해당 화면 동작 권한으로 전환 |
| 6 | 결재·신청서·메시지 API·프론트 검사 적용 | `approval/ApprovalController`, `form/FormController`, `message/MessageController` (급여명세서는 아직 서버 API 없음); 프론트 `FormBuilderPage` 등과 테스트의 `CODE_WRITE` 기반 화면 차단·편집 검사를 `forms` VIEW/WRITE/DELETE로 전환 |
| 7 | 시스템관리·설정 API·프론트 검사 적용, 지원 전환 권한 비교 확장, 기본 거부 켜기 | `code/CommonCodeController`, `tenant/` EnterCompanyAdmin·EnterCompany·EnterSetting·TenantSetting·TenantCode, `auth/TenantRoleController`·`AuthController`·`LoginController`(`@ScreenExempt`), `openapi/ApiKeyController`, `webhook/WebhookController`·`SlackController`, `sso/SsoController`, `support/SupportLoginController`(후보·시작은 `settings`, 상태·종료는 `@ScreenExempt`)·`SupportLoginHistoryController`(내 기록은 `settings`, 관리자 기록은 `privacyLogs`)·`SupportLoginPolicy`·`SupportLoginService`(현재 법인의 유효 화면별 동작 권한까지 진부분집합 비교)·`SupportLoginServiceTest`(시작·진행 중 재검사), `target/TargetRuleController`, `formula/FormulaController`, `PENDING_CONTROLLERS` 삭제; 프론트 `CodesPage`·`EnterSettingsPage` 등 시스템·설정 화면과 테스트의 역할·작업 권한 기반 진입/버튼 검사를 해당 화면 동작 권한으로 전환(기능 권한 검사는 유지) |
| 8 | 메뉴 관리 화면·API | `menu/MenuAdminController`·`MenuAdminService`·`MenuChangeLogRepository`, 프론트 `nav.ts`(`menus` 추가)·`pages/MenusPage.tsx`·`api/menus.ts`(mock 포함)·`AppShell.tsx`, `ScreenCatalog`(`menus`), `TenantIsolationTest` 한 줄 |
| 9 | 역할·권한 화면 넓히기·변경 기록 | `auth/TenantRoleController`·`TenantRoleService`(3.3 screen-perms, 5.2 잠금 방지, 기록), 프론트 `pages/TenantRolesPage.tsx`(역할 × 화면 조회·저장·삭제 표, 작업 권한 코드 숨김, 변경 기록 탭)·`api/tenantRoles.ts`, `TenantIsolationTest` 한 줄 |

- 4~7번 확인 결과: 원래 나눔(인사·근태·결재·시스템)이 모듈 경계와 맞는다. 단 `TargetRuleController`(시스템관리 화면)·`FormulaController`(아직 화면 없음, 편집 부품)는 7번, `DashboardController` 는 홈 화면이지만 인사 데이터라 4번, 출퇴근 `PunchController` 는 5번에 둔다.
- 각 적용 이슈는 컨트롤러 메서드 → 화면·동작 표를 PR 본문에 적고, 기존 테스트 기대값을 바꾸지 않는다.

## 8. 후속 제안 (이번 범위 밖)

- 대메뉴 아이콘 고르기, 3단 메뉴, 사용자별(역할 아닌) 화면 권한.
- 작업 권한 코드(EMP_WRITE·ORG_WRITE·CODE_WRITE) 삭제.
- 변경 기록 보관 기간·내려받기.
- 화면 안 버튼 단위 권한(지금은 조회·저장·삭제 3칸).
