# 사용자 지원 전환 설계 (#196)

관리자가 사용자 지원을 위해 **다른 사용자로 전환해 그 사람 화면을 보고 처리**하는 기능의 설계다. 이 문서는 코드를 바꾸지 않는다.
장 번호는 구현 이슈(2~5번)가 "이 장만 읽는다"로 가리키므로 고정한다.

용어: **관리자(actor)** = 전환을 시작한 사람, **대상자(subject)** = 화면에 보이는 사용자. 모든 기록에 둘 다 남긴다.
운영자 콘솔(`/ops`, `@OpsApi`) 계정과는 무관하다.

## 0. 저장소 주인이 정한 것 (2026-12-02)

- 전용 권한이 있는 관리자만, **같은 고객사** 안에서, **자기보다 낮은 권한**의 계정으로만 전환한다.
- 시작할 때 사유 필수, 30분 지나면 자동 종료, 상단에 "○○님으로 보는 중 · 전환 종료" 띠.
- 전환 중 막는 동작: 결재 승인·반려, 비밀번호·로그인 정보 변경, 급여 확정, 메신저 전체.
- 기록: 시작·종료·사유 + 전환 중 데이터 변경 요청 전부(대상·변경 전후 요약) + 민감정보 열람. 화면 이동은 기록하지 않는다.
  추가만, 수정·삭제 불가, 보관 2년(조문·기간은 legal 데이터로 확인).
- 전환이 끝나면 관리자와의 1:1 대화방에 시스템 알림. 대상자가 접속 중이면 시작 즉시 알림, 대상자 세션은 끊지 않는다.
  다음 로그인 때 읽지 않은 알림을 팝업으로 한 번 더. 대상자는 "내 정보 > 계정 접속 기록"에서 직접 확인.

## 1. 권한과 "더 낮은 권한" 비교

### 1.1 권한 이름
- 새 권한 `USER_SUPPORT_LOGIN`(사용자 지원 전환). `Permission` enum·`app_permission` 시드에 추가(`AuthSchemaScriptTest`가 같음을 검사).
- 기본 부여: 공통 역할 `ADMIN`·`GROUP_ADMIN`(`app_role_permission`), 기존 고객사의 같은 역할(`tenant_role_permission`).
  고객사는 역할 화면(`/api/admin/roles`, #180)에서 다른 역할에 주거나 뺄 수 있다. `GROUP_ADMIN`은 권한 수정 불가 역할이라 항상 가진다.

### 1.2 비교 방식: 권한 집합 포함 관계 (역할 우선순위 아님)
역할 `sort_order`는 화면 순서일 뿐이고, #180부터 고객사가 역할 권한을 바꾸고 새 역할을 만들 수 있어 역할 서열로는 판단할 수 없다.
그래서 **실제 적용 권한 집합**으로 비교한다.

- 두 사람의 권한 집합은 `DbAuthUserResolver`가 만드는 값(고객사 역할 권한 + 자동 역할 DEPT_HEAD·EMPLOYEE)을 그대로 쓴다.
- 비교 전에 **범위 권한 포함 규칙**을 적용한다: 관리자가 `EMP_READ_ALL`을 가지면 `EMP_READ_DEPT`·`EMP_READ_SELF`도 가진 것으로 본다.
  (안 그러면 관리자가 부서장·일반 사원보다 "낮지 않음"으로 나와 지원이 불가능해진다.) 이 표는 `SupportLoginPolicy` 한 곳에 둔다.
- 허용 조건: `대상자 권한 ⊊ 관리자 권한(포함 규칙 적용 후)` — **진부분집합**. 같으면 거부(같은 등급끼리 서로 보지 않음).
- 시작할 때 비교한 권한 목록은 기록용 스냅샷일 뿐이다. 전환 중에는 매 요청마다 `DbAuthUserResolver`로 관리자와 대상자의 현재 역할·권한을
  다시 읽어 진부분집합 조건을 재검사한다. 관리자 권한 감소나 대상자 권한 상승으로 조건이 깨지면 요청 실행 전에 전환을 끝낸다
  (2.4의 `ROLE_CHANGED`).

### 1.3 항상 금지하는 대상
포함 관계와 상관없이 아래 대상은 거부한다(403 "지원 전환을 할 수 없는 계정이에요").
- `GROUP_ADMIN` 역할 보유자, 고객사 관리자(`ADMIN` 역할 보유자) — 이 저장소에 "고객사 관리자" 전용 코드는 없고 `ADMIN`이 그 역할이다.
- `USER_SUPPORT_LOGIN`·`ROLE_MANAGE`·`ENTER_COMPANY_MANAGE`·`PRIVACY_LOG_READ` 중 하나라도 가진 계정(전환 연쇄·기록 열람자 보호).
- 자기 자신, 사용 중지 계정, 사원 연결이 없는 계정(`app_user.emp_id` NULL), 퇴사자.

### 1.4 범위
- 대상자는 관리자 **현재 법인**(`SESSION_CURRENT_ENTER_CD`) 소속이어야 한다. 다른 고객사 사용자는 존재 여부를 숨기려고 404.
  같은 고객사 다른 법인 사용자는 관리자가 먼저 그 법인으로 전환(`switch-enter`, GROUP_ADMIN만)한 뒤 찾는다.
- **관리자는 사원 연결 계정이어야 한다**(`emp_id` 필수). 끝난 뒤 알림이 관리자–대상자 1:1 대화방(사원 기준 `msg_thread_member`)에 가기 때문이다.
  사원 연결이 없는 관리자 계정은 403 "사원과 연결된 계정만 지원 전환을 할 수 있어요".
- 1차는 관리자 사원과 대상자 사원이 **같은 법인**일 때만 허용한다(메신저가 법인 단위 `enter_cd`라 다른 법인 사원끼리 방을 만들 수 없음).
  다른 법인 지원은 메신저가 법인을 넘는 방을 지원할 때 후속으로 연다(후속 제안).

## 2. 세션 구조

### 2.1 테이블 `support_login_session` (2번 이슈 마이그레이션)
| 열 | 내용 |
|---|---|
| `support_id` NUMBER(15) IDENTITY PK | 전환 한 번 |
| `tenant_id`, `enter_cd` | 대상자 고객사·법인(세션에서 꺼냄) |
| `actor_login_id`, `actor_enter_cd`, `actor_emp_id`, `actor_name` | 관리자(이름은 시작 시점 스냅샷) |
| `subject_login_id`, `subject_emp_id`, `subject_name` | 대상자 |
| `actor_perms`, `subject_perms` VARCHAR2(1000) | 시작 시 비교한 권한 코드 목록(검토용) |
| `reason` VARCHAR2(500 CHAR) NOT NULL | 사유, 앞뒤 공백 제외 5자 이상(CHECK) |
| `started_at`, `expires_at` TIMESTAMP | `expires_at = started_at + 30분` |
| `ended_at`, `end_reason` | NULL이면 진행 중. `MANUAL`·`EXPIRED`·`LOGOUT`·`ROLE_CHANGED`·`SESSION_LOST` |
| `notice_message_id` | 종료 알림 메시지 id(보낸 뒤 채움, 중복 발송 방지) |
| `subject_ack_at` | 대상자가 로그인 팝업에서 확인한 시각 |
| `client_ip` | 관리자 IP |

- 진행 중 전환은 관리자당 하나: 함수 기반 복합 유일 인덱스
  `(CASE WHEN ended_at IS NULL THEN actor_enter_cd END, CASE WHEN ended_at IS NULL THEN actor_login_id END)`.
- 행은 지우지 않는다. 바꿀 수 있는 열은 `ended_at`·`end_reason`·`notice_message_id`·`subject_ack_at`뿐이고 각각 `WHERE ... IS NULL` 조건부 UPDATE 한 번만
  한다(저장소 메서드 4개만 두고 엔티티는 나머지 열 `updatable = false`).
- 30분은 저장소 주인이 정한 운영값(법정 수치 아님): `glassehr.support-login.max-minutes`(기본 30). 연장 없음.

### 2.2 세션 속성
기존 키(`glassehr.auth.loginId`·`enterCd`·`currentEnterCd`·`tenantId`)는 **관리자 값 그대로 둔다.** 새 키 하나만 더한다.
- `glassehr.support.id` = `support_login_session.support_id`

`AuthInterceptor.preHandle`이 이 키를 보면:
1. 행을 읽어 `ended_at IS NULL`이고 `expires_at > now`이며 관리자 로그인 아이디·고객사가 세션과 같은지 확인한다. 아니면 2.4로.
2. 관리자 계정이 여전히 사용 가능하고 `USER_SUPPORT_LOGIN`을 가지는지 확인한다(아니면 `ROLE_CHANGED`로 종료).
3. 관리자와 대상자의 현재 역할·권한을 모두 다시 읽어 1.2의 진부분집합 조건과 1.3의 항상 금지하는 대상 조건(금지 역할·권한,
   자기 자신, 사용 중지·사원 미연결·퇴사)을 재검사한다. 하나라도 위반하면 `ROLE_CHANGED`로 종료하고 **현재 요청을 실행하지 않는다**.
4. 재검사를 통과한 `AuthUser`를 **대상자**(`subject_login_id`, 대상자 법인)로 만든다. 권한 검사·데이터 범위는 대상자 기준이다.
5. `AuthUser`에 새 구성요소 `SupportContext support`(supportId, actorLoginId, actorEmpId, actorName, expiresAt)를 붙인다. 평소엔 null.
   기존 생성자는 null을 넘기는 보조 생성자로 남겨 호출처를 바꾸지 않는다.

관리자의 법인 전환(`switch-enter`)은 전환 중 막는다(3장 목록).

### 2.3 API (`support/SupportLoginController`, 2번 이슈)
| API | 권한 | 내용 |
|---|---|---|
| `GET /api/support-login/candidates?q=` | `USER_SUPPORT_LOGIN` | 1장 조건을 통과하는 대상자 검색(이름·사번, 최대 20명) |
| `POST /api/support-login {subjectLoginId, reason}` | `USER_SUPPORT_LOGIN` | 시작. 전환 중이면 409 "이미 다른 사용자로 보는 중이에요"(다시 전환 금지) |
| `GET /api/support-login/current` | 로그인만 | 띠 표시용 `{actorName, subjectName, expiresAt}` 또는 204 |
| `POST /api/support-login/end` | 로그인만 | 종료(`MANUAL`). 전환 중이 아니면 204 |

- 시작 시 세션 ID를 재발급한다(세션 고정 방지, 로그인과 같은 방식).
- 다시 전환 금지는 두 겹: 세션에 `glassehr.support.id`가 있으면 409, 그리고 대상자는 `USER_SUPPORT_LOGIN`을 가질 수 없다(1.3).

### 2.4 끝나는 경우
| 경우 | 처리 |
|---|---|
| 띠의 "전환 종료" | `POST /end` → 행 종료(`MANUAL`), 세션 키 삭제, 종료 알림 발송(5장), 관리자 화면으로 |
| 30분 지남 — 관리자 세션 요청 | 인터셉터가 행 종료(`EXPIRED`), 세션 키 삭제, **요청을 실행하지 않고** 409 `{code:"SUPPORT_ENDED"}`. 화면은 새로 고쳐 관리자 화면으로 |
| 30분 지남 — 요청 없음 | 예약 작업이 종료(6장) |
| 로그아웃 | `LoginService.logout()`이 먼저 행 종료(`LOGOUT`)·알림 발송 후 기존대로 세션 무효화 |
| 세션 유휴 만료·서버 재시작 | 세션은 사라지고 행은 남는다 → 예약 작업이 `expires_at` 지난 행을 `EXPIRED`로 종료 |
| 관리자 권한 상실·계정 중지, 대상자 권한 상승·금지 역할/권한 취득·계정 상태 변경 | 인터셉터가 현재 권한·역할과 금지 조건을 재검사해 `ROLE_CHANGED`로 종료하고 요청 실행 전 409 `SUPPORT_ENDED` |

만료된 요청을 관리자 권한으로 대신 실행하지 않는다(대상자 화면에서 누른 동작이 관리자 이름으로 실행되는 일 방지).

## 3. 전환 중 막는 동작

### 3.1 목록
| 동작 | 지금 API | 비고 |
|---|---|---|
| 결재 승인·반려 | `ApprovalController` `POST /api/approvals/{id}/approve`·`/reject`, `FamilyLeaveController` `POST /api/family-leaves/{reqId}/approve`·`/reject` | 회수(`withdraw`)도 막는다(대상자 결재 의사) |
| 비밀번호·로그인 정보 변경 | 아직 없음(후속 "[인증] 임시 비밀번호와 첫 로그인 비밀번호 변경 강제") | 생길 때 표시 필수 |
| 급여 확정 | 아직 없음(급여 모듈 Spring 이전 전) | 생길 때 표시 필수 |
| 메신저 전체 | `MessageController`(`/api/threads/**` 4개 전부) | 클래스에 표시 |
| 법인 전환 | `LoginController` `POST /api/auth/switch-enter` | 2.2 |
| 지원 전환 시작 | `SupportLoginController` 시작·후보 | 2.3 (409로 먼저 막지만 표시도 단다) |
| 대상자 본인 계정 접속 기록 | `GET /api/me/support-logins/**` | 관리자가 대상자 기록을 보지 않게 |

### 3.2 서버에서 막는 방법 — 검사 한 곳
- 새 어노테이션 `@BlockedDuringSupport`(메서드·클래스). `AuthInterceptor`가 `@RequiresPermission` 검사 **바로 앞에서** 한 번만 본다:
  `user.support() != null && 표시 있음` → 403 `{code:"SUPPORT_BLOCKED", message:"지원 전환 중에는 할 수 없는 작업이에요"}`.
  거부 직전에 공통 `SupportActionRecorder`를 호출해 막힌 시도를 `result=BLOCKED`, `http_status=403`으로 기록한 뒤 응답한다.
  권한 검사에서 거부하는 변경 요청도 같은 기록기로 `result=FAILED`, `http_status=403`을 남긴 뒤 응답한다. 이 경로는
  `preHandle()`이 `false`를 반환하면 해당 인터셉터의 `afterCompletion()`이 호출되지 않는 것에 의존하지 않는다.
- 화면 버튼 비활성화·메뉴 숨김은 보조다(`/api/support-login/current` 결과로).

### 3.3 누락 검사 테스트
`ControllerAuthCoverageTest`와 같은 방식으로 `SupportBlockCoverageTest`(2번 이슈)를 둔다.
- 테스트 안에 **막아야 할 API 목록**(HTTP 메서드 + 경로)을 둔다. 목록의 매핑이 `@BlockedDuringSupport` 없이 존재하면 실패.
- 경로 규칙 검사: 매핑 경로가 `/approve`·`/reject`·`/withdraw`로 끝나거나 `password`·`credential`·`payroll`과 `confirm|close|finalize`를 함께 포함하거나
  `/api/threads`로 시작하면 표시가 있어야 한다(목록 갱신을 잊어도 걸리게). 예외(예: 운영자 `/api/ops/**`)는 테스트 안 예외 목록에 이유와 함께.
- `AuthInterceptor` 단위 테스트: 전환 중 표시 API → 403, 평소 → 통과. 실제로 `preHandle()`에서 거부된 표시 API와 권한 없는 변경 API가
  각각 `BLOCKED`와 `FAILED` 기록을 남기는지도 저장소 호출까지 검증한다.

## 4. 작업 기록

### 4.1 데이터 변경 기록 테이블 `support_login_action` (3번 이슈 마이그레이션)
| 열 | 내용 |
|---|---|
| `action_id` IDENTITY PK, `support_id` FK | |
| `tenant_id`, `enter_cd`, `actor_login_id`, `subject_login_id` | 행만 봐도 둘 다 보이게 중복 저장 |
| `http_method`, `api_pattern` | 예: `PUT`, `/api/employees/{empId}`(매핑 패턴, 실제 URI 아님) |
| `target_type`, `target_id` | 예: `EMPLOYEE`, `1023`. 모르면 NULL |
| `result` | `SUCCESS`(2xx)·`FAILED`(4xx·5xx)·`BLOCKED`(3.2) |
| `http_status` | |
| `change_summary` VARCHAR2(2000 CHAR) | 4.2 형식, 마스킹된 값만 |
| `acted_at` | |

- **GET·HEAD·OPTIONS를 뺀 모든 `/api` 요청**을 전환 중이면 기록한다. 인터셉터를 통과한 요청은 `AuthInterceptor.afterCompletion`(실패·예외 포함)에서
  남기고, `preHandle()`에서 거부한 요청은 3.2의 거부 직전 공통 기록 경로에서 남겨 서비스가 빠뜨릴 수 없게 한다.
  화면 이동·일반 조회(GET)는 남기지 않는다. 기록은 `REQUIRES_NEW`(`PrivacyAccessLogger`와 같은 방식)라 본 작업이 롤백돼도 남는다.
- 추가만: 엔티티 `@Immutable`·모든 열 `updatable = false`·삭제 API 없음(`privacy_access_log`와 같은 규칙).

### 4.2 "변경 전후 요약" 형식
요청 범위 빈 `SupportActionContext`에 서비스가 `change(targetType, targetId, before, after)`를 부를 수 있다(값은 `Map<String,Object>`).
afterCompletion이 이것을 아래 형식으로 직렬화한다.
```
EMPLOYEE#1023 부서: 인사팀 → 총무팀, 휴대전화: 010-****-**** → 010-****-****, 주민등록번호: (변경됨)
```
- 바뀐 항목만 `항목: 전 → 후`. 항목 이름은 화면 표시명.
- **마스킹** (`SupportSummaryMasker`, 기존 마스킹 유틸이 있으면 그걸 쓴다):
  - 고유식별정보(주민등록번호·외국인등록번호·여권·운전면허)·비밀번호·계좌번호는 값을 남기지 않고 `(변경됨)`만.
  - 연락처·이메일·주소·급여·금액 항목은 형식만 남기는 가림(`010-****-****`, `a***@***`, `서울시 ***`, `***원`).
  - 그 밖의 문자열은 50자에서 자른다. 전체 2000자 초과 시 잘라 `…(생략)`.
  - 항목 이름 목록이 아니라 **값 패턴**도 검사한다: 주민번호 형태(`\d{6}-?\d{7}`)나 10자리 이상 숫자열은 어느 항목이든 가린다.
- 서비스가 `change()`를 부르지 않은 요청은 `요청만 기록(변경 전후 요약 없음)`과 요청 본문 **키 이름 목록**만 남긴다(값 없음).
  3번 이슈는 사원 인적사항·조직·근태 기록·발령 저장 API에 `change()`를 붙이고, 나머지는 각 모듈 이슈에서 붙인다(후속).

### 4.3 민감정보 열람 기록 — 기존 `privacy_access_log` 를 넓힌다
새 테이블을 만들지 않는다. 이미 모든 개인정보 열람 경로가 `PrivacyAccessLogger`를 지나고, 관리자 조회 화면(`PrivacyLogsPage`)도 이 테이블을 본다.
- `privacy_access_log`·`rrn_access_log`에 `support_id` NUMBER(15) NULL, `subject_login_id` VARCHAR2(50) NULL 열을 더한다(3번 이슈 마이그레이션).
- 전환 중이면 `accessor_id` = **관리자** 로그인 아이디(실제로 본 사람), `subject_login_id` = 대상자, `support_id` 채움.
  `PrivacyAccessLogger`가 `AuthUser.support()`를 보고 채우므로 호출처는 그대로다.
- `item_code`에 급여(`SALARY`)는 급여 API가 Spring에 생길 때 더한다. 지금 항목: `EMP_PERSONAL`·`EMP_LIST`·`RRN`.
- `PrivacyLogService`(관리자 조회)는 `support_id`가 있으면 "지원 전환 중(대상자 ○○)"으로 표시한다.

### 4.4 보관
- 보관 2년(저장소 주인 결정)은 개인정보의 안전성 확보조치 기준의 접속기록 보관 조항(고유식별정보 처리 시)을 근거로 한다.
  **조문 번호·기간은 아직 law.go.kr 원문으로 확인되지 않았다**(`docs/auth-design.md` 6장 미결과 같음).
- 이 기능은 기록을 지우지 않으므로 보관 기간 값에 의존하지 않는다. 파기 작업을 만들 때 legal_rate 항목
  `PRIVACY_ACCESS_LOG_RETENTION_MONTHS`(단위 월)를 Codex 법령 데이터 작업으로 받아 `support_login_session`·`support_login_action`·
  `privacy_access_log`·`rrn_access_log`·`login_access_log`에 같이 적용한다(별도 이슈, 후속 제안).

## 5. 대상자 알림

### 5.1 메신저 모델에 시스템 메시지 넣기 (4번 이슈 마이그레이션)
- `msg_message`에 열 추가:
  - `msg_kind` VARCHAR2(20) DEFAULT `'USER'` NOT NULL, CHECK `IN ('USER','SUPPORT_LOGIN_START','SUPPORT_LOGIN_END')`
  - `ref_id` NUMBER(15) NULL — 시스템 메시지면 `support_id`
- **보낸 사람** `sender_emp_id` = 관리자 사원. 대화방이 관리자–대상자 1:1 방이라 대상자가 답장하면 그대로 관리자에게 간다.
  화면은 `msg_kind <> 'USER'`이면 말풍선 대신 "시스템 알림" 카드로 그리고 보낸 사람 줄에 "시스템 · ○○ 관리자 지원 전환"이라 쓴다.
- **수정·삭제 불가**: 메신저에는 원래 수정·삭제 API가 없다(V030 "추가만"). `POST /api/threads/{id}/messages`는 `msg_kind`를 받지 않고 항상
  `USER`로 넣는다. 시스템 메시지는 `SupportLoginNotifier`만 `MessageRepository`의 새 메서드로 넣는다. 나중에 수정·삭제 API를 만들면
  `msg_kind <> 'USER'`는 거부해야 한다(그 이슈의 테스트로).
- **1:1 방 찾기·만들기**: 지금 Spring에 방 생성 로직이 없다. `MessageRepository.findOrCreateDirectThread(enterCd, empA, empB)`를 새로 둔다
  (멤버가 정확히 두 명인 방을 찾고, 없으면 `msg_thread`+`msg_thread_member` 2행). 같은 쌍 동시 생성은 방 생성 시
  `(enter_cd, 작은 emp_id, 큰 emp_id)` 유일 인덱스를 가진 `msg_direct_thread` 행으로 막는다(4번 이슈 마이그레이션에 포함).
- 고객사가 메신저 모듈(`MESSAGES`)을 구독하지 않아도 이 알림은 넣는다(기록 성격). 그 고객사 화면에서는 6장 팝업과 계정 접속 기록으로 본다.

### 5.2 메시지 형식
시작(대상자 접속 여부와 상관없이 **시작 즉시** 넣는다. 대상자 세션은 끊지 않는다):
```
[지원 전환 시작] 김관리 관리자가 지원을 위해 내 계정 화면을 보기 시작했어요.
시간: 2026-12-02 14:03 · 사유: 휴가 신청 오류 확인 요청
```
종료:
```
[지원 전환 종료] 김관리 관리자가 내 계정 화면 보기를 마쳤어요.
시간: 2026-12-02 14:03 ~ 14:21 (18분, 직접 종료) · 사유: 휴가 신청 오류 확인 요청
한 작업: 데이터 변경 2건(휴가 신청 1, 근태 정정 1), 민감정보 열람 1건(인적사항), 막힌 시도 0건
자세히 보기: /me/account-access/4821
```
- 종료 사유 표시: 직접 종료·30분 경과 자동 종료·로그아웃·권한 변경.
- 작업 요약은 `support_login_action`(target_type별 건수)과 `privacy_access_log`(item_code별 건수)로 센다. 값은 넣지 않는다.
- 상세 링크는 대상자 전용 화면(5.4). 본문은 1000자 제한(`msg_message.body`) 안에서 만든다.

### 5.3 다음 로그인 팝업
- `GET /api/me/support-logins/unacknowledged` → 종료됐고 `subject_ack_at IS NULL`인 전환 목록. 로그인 직후 화면이 한 번 부르고 있으면 팝업.
- `POST /api/me/support-logins/{id}/ack` → `subject_ack_at` 채움(본인 것만, 아니면 404). 팝업은 한 번 확인하면 다시 뜨지 않는다.
- 메시지 읽음(`msg_read`)과는 별개로 센다(메신저를 안 쓰는 고객사도 보이게).

접속 중인 대상자가 메시지 화면 밖에 있어도 시작 알림을 받도록 공통 셸에서도 별도 경로를 둔다.
- `GET /api/me/support-logins/active`는 현재 로그인 사용자가 대상자인 진행 중 전환의 `supportId`, 관리자 이름, 시작 시각, 사유를 반환한다.
  메신저 구독 여부와 무관하게 로그인한 사용자에게 허용하며 다른 대상자의 행은 반환하지 않는다.
- `App.tsx`의 인증된 공통 셸이 모든 화면에서 4초마다 이 API를 폴링하고, 처음 본 `supportId`를 브라우저 세션 동안 기억해 시작 알림
  토스트(또는 대화상자)를 한 번 표시한다. 따라서 인사·근태 등 어느 화면에 있든 시작 후 한 폴링 주기 안에 알림을 본다.
- `MessagesPage`의 폴링은 메시지 목록 갱신용으로 그대로 두며 시작 알림 전달을 그 화면의 마운트 여부에 의존하지 않는다. 종료된 전환의
  다음 로그인 재알림은 위 전역 폴링과 별개로 기존 `unacknowledged`/`ack` 흐름을 사용한다.

### 5.4 내 정보 > 계정 접속 기록
- `GET /api/me/support-logins`(본인이 대상자인 전환 목록), `GET /api/me/support-logins/{id}`(작업 기록 상세: 4.1 행 + 4.3 열람 행, 마스킹된 요약만).
  권한 표시는 `@RequiresPermission`(로그인만) + 서버에서 `subject_login_id = 세션 사용자` 조건. 남의 것은 404. 전환 중에는 막는다(3.1).
- 화면: '내 정보' 화면이 아직 없어 `SettingsPage.tsx`의 "내 계정" 카드 아래에 "계정 접속 기록" 영역을 둔다(라우트 `settings`), 상세는 `/me/account-access/:id`.
- 관리자 쪽 전체 조회는 기존 `GET /api/admin/privacy-logs`(PRIVACY_LOG_READ) 화면에 "지원 전환" 탭으로 붙인다(5번 이슈).

## 6. 30분 자동 종료 시 요약 알림 시점

**다음 요청 또는 예약 작업 중 먼저 오는 쪽**에서 보낸다.
- 관리자 세션의 다음 요청: 인터셉터가 만료를 보면 그 자리에서 종료하고 알림(2.4).
- 예약 작업 `SupportLoginExpiryJob`(`@Scheduled(cron = "0 * * * * *", zone = "Asia/Seoul")`, 1분마다, 기존 `TrialLifecycleJob`과 같은 방식):
  `ended_at IS NULL AND expires_at <= SYSTIMESTAMP`인 행을 종료(`EXPIRED`)하고 알림. 그래서 알림은 늦어도 만료 후 약 1분 안에 간다.
- 중복 방지: 종료는 `UPDATE ... SET ended_at = ? WHERE support_id = ? AND ended_at IS NULL` 결과가 1행일 때만 알림을 보낸다.
  서버가 여러 대여도 한 번만 간다. 알림 넣기와 `notice_message_id` 채우기는 같은 트랜잭션.
- 알림 발송이 실패하면(예: 방 생성 오류) `notice_message_id IS NULL AND ended_at IS NOT NULL`인 행을 같은 작업이 다시 시도한다.
- 만료된 관리자 세션의 `glassehr.support.id`는 다음 요청에서 지운다(행이 이미 끝났으면 409 `SUPPORT_ENDED`만 준다).

## 7. 구현 이슈별 바꿀 것

마이그레이션 번호는 루프가 알려 준다(이슈 하나에 하나). 새 API는 `TenantIsolationTest`(고객사 격리)에 한 줄씩 더한다.

| 이슈 | 바꿀 파일 | 테이블·마이그레이션 |
|---|---|---|
| 2. 권한·전환 시작/종료·막는 동작 | `auth/Permission.java`(`USER_SUPPORT_LOGIN`), `auth/AuthUser.java`(`SupportContext`), `auth/AuthInterceptor.java`(세션 키·관리자와 대상자의 현재 권한·역할 재검사·대상자 해석·만료·`@BlockedDuringSupport`·거부 직전 기록), 새 `auth/BlockedDuringSupport.java`, 새 패키지 `support/`(`SupportLoginController`·`SupportLoginService`·`SupportLoginPolicy`·`SupportLoginSession`·저장소), `auth/LoginService.java`(로그아웃 시 종료), `approval/ApprovalController.java`·`familyleave/FamilyLeaveController.java`·`message/MessageController.java`·`auth/LoginController.java`(표시), 테스트 `SupportBlockCoverageTest`·`SupportLoginPolicyTest`·`AuthSchemaScriptTest`·`TenantIsolationTest` | `support_login_session`, `app_permission`·`app_role_permission`·`tenant_role_permission` 시드 |
| 3. 작업 기록 | `auth/AuthInterceptor.java`(afterCompletion), 새 `support/SupportActionContext`·`SupportActionRecorder`·`SupportSummaryMasker`, `auth/PrivacyAccessLog.java`·`PrivacyAccessLogger.java`·`PrivacyLogService.java`, RRN 열람 로그 기록부, 사원·조직·근태·발령 저장 서비스(`change()` 호출) | `support_login_action`, `privacy_access_log`·`rrn_access_log`에 `support_id`·`subject_login_id` |
| 4. 대상자 알림·자동 종료 | `message/MessageRepository.java`(`findOrCreateDirectThread`·시스템 메시지 넣기·`msg_kind` 조회), `message/MessageDtos.java`·`MessageService.java`(종류 내려주기, 보내기는 USER 고정), 새 `support/SupportLoginNotifier`·`SupportLoginExpiryJob`, 프론트 `api/messages.ts`·`pages/MessagesPage.tsx`(시스템 알림 카드) | `msg_message.msg_kind`·`ref_id`, `msg_direct_thread` |
| 5. 화면 | 프론트 새 `components/SupportBanner.tsx`(상단 띠·종료 버튼·`SUPPORT_ENDED` 처리), 전환 시작 대화상자(사원 화면 `PeoplePage.tsx`에서), `pages/SettingsPage.tsx`(계정 접속 기록), 새 `pages/AccountAccessPage.tsx`(상세), 로그인 후 종료 팝업과 모든 화면의 진행 중 시작 알림 폴링(`App`), `pages/PrivacyLogsPage.tsx`(지원 전환 탭), `api/http.ts`(409 `SUPPORT_ENDED`·403 `SUPPORT_BLOCKED`), 백엔드 `GET/POST /api/me/support-logins/**`(진행 중인 본인 전환 조회 포함) | `support_login_session.subject_ack_at`은 2번에서 만들어 둔다(5번은 마이그레이션 없음) |

## 8. 후속 제안 (이번 범위 밖)
- 다른 법인 사원 지원(법인을 넘는 메신저 방 필요).
- 접속기록 보관 기간 legal_rate 항목과 파기 작업(4.4).
- 급여 확정·비밀번호 변경 API가 생길 때 `@BlockedDuringSupport` 표시(3.3 경로 규칙이 잡는다).
