# 인사발령 설계 (#16 → #58 발령 테이블·등록·확정)

#16(인사발령)을 셋으로 나눈 것 중 1번이다. 발령을 등록하고 확정하는 데까지만 하고, **사원 정보(employee)에 반영하는 일은 다음 이슈**에서 한다.

## 1. 근거 조문
2026-11-13 기준. law.go.kr 자동 조회가 되지 않아 원문을 다시 확인하지 못했다. 사람이 원문으로 확인해야 한다.

| 조문 | 구현 |
|---|---|
| 근로기준법 제23조 제1항 (정당한 이유 없이 해고, 휴직, 정직, 전직, 감봉, 그 밖의 징벌 금지) | ~~모든 발령에 사유 필수~~ → #142부터 발령코드별 사유 규칙(7장). DB는 "NULL 이거나 공백 아님"만 막는다(V053) |
| 근로기준법 제27조 (해고사유 등의 서면통지) | 해고 처리방식 퇴직사유의 퇴직 발령은 사유 필수(7장, 조건부) |
| 남녀고용평등과 일·가정 양립 지원에 관한 법률 제19조 (육아휴직) | 휴직(`LEAVE`) 발령으로 등록, 휴직 시작·종료 예정일 필수 |

법정 수치(휴직 기간 상한 등)는 이번 범위에서 쓰지 않는다. 필요해지면 `legal_rate`에서 읽는다.

## 2. 테이블 (V014__hr_appointment.sql)
- `hr_appointment`: 발령번호(`appt_no`, 유일), 유형, 대상 사원, 발령일, 이전/이후 값(소속·직급·직책·재직상태), 사유, 휴직 시작·종료 예정일, 확정 여부(`confirmed_yn`)·확정일시.
- 발령번호: `AP-등록연도-6자리 순번`. 순번은 시퀀스 `hr_appointment_no_seq`에서 받아 연도와 상관없이 늘어난다. 롤백하면 빈 번호가 생길 수 있다.
- 재직상태: `ACTIVE`(재직)·`ON_LEAVE`(휴직)·`RETIRED`(퇴직). 사원 테이블에는 아직 재직상태 컬럼이 없다.
- 발령 유형 공통코드 `APPOINTMENT_TYPE`: HIRE(입사)·TRANSFER(전보)·PROMOTION(승진)·TITLE_CHANGE(직책)·LEAVE(휴직)·RETURN(복직)·RETIREMENT(퇴직). ~~로직이 코드값을 참조하므로 화면에서는 이름·정렬·사용 여부만 바꾼다.~~ #142부터 로직은 코드값이 아니라 처리방식을 보고, 관리자가 코드를 추가·삭제할 수 있다(7장).

## 3. 유형별 규칙 (AppointmentService)
#142부터 이 표의 '유형'은 처리방식이다(`PROMOTION` 코드 → `GRADE_CHANGE` 처리방식). 처리방식 `RECORD_ONLY`(기록만)는 어떤 항목·재직상태도 바꾸지 않는다.

| 유형 | 바꾸는 항목 | 재직상태 | 그 밖 |
|---|---|---|---|
| HIRE | 소속·직급(필수)·직책(선택) | → 재직 | 발령일 = 입사일. 사원마다 한 건. 이전 값 없음 |
| TRANSFER | 소속(필수, 지금과 달라야 함) | 그대로 | 부서는 발령일에 존속하고 폐지(예정)가 아니어야 함 |
| PROMOTION | 직급(필수, 지금과 달라야 함) | 그대로 | |
| TITLE_CHANGE | 직책(비우면 해제, 지금과 달라야 함) | 그대로 | |
| LEAVE | — | 재직 → 휴직 | 휴직 시작일 ≥ 발령일, 종료 예정일 ≥ 시작일 |
| RETURN | — | 휴직 → 재직 | |
| RETIREMENT | — | → 퇴직 | |

- 유형이 바꾸지 않는 항목은 이전 값을 그대로 옮긴다. 그 항목에 다른 값을 보내면 400.
- 신규 입사자 입사 발령(#446, `POST /api/appointments/new-hire`): 인사발령 화면에서 입사 처리방식을 고르면 기본으로 신규 입사자
  정보(근로자 명부 항목, 주민등록번호 제외)를 받아 사원(사번은 `EmpNoGenerator`, 소속·직급·직책 없음)과 미확정 입사 발령을 한
  트랜잭션으로 만든다(`hr_appointment.new_hire_yn = 'Y'`, V134). 확정은 기존 입사 발령 확정과 같다. 확정 전에 그 발령을 지우면 사원도
  지우고, 계정·근태·계약·주민등록번호·다른 발령 등 다른 데이터가 붙었으면 FK 로 막아 409(발령도 남김). 사번 순번은 되돌리지 않는다.
  '이미 등록한 사원'을 골라 입사 발령을 내는 방식(일괄 등록 API)도 남는다. 입사예정은 따로 상태값을 두지 않고 지금처럼
  입사일 > 오늘로 판단한다(재직상태 DB 값은 ACTIVE·ON_LEAVE·RETIRED 그대로).
- 채용 모듈 연결점: 프론트 `hireDraftFromApplicant`(api/appointments.ts)가 합격자 정보로 신규 입사자 입력을 미리 채운다(지금은 화면에서 쓰지 않음).
- 이전 값: 소속·직급·직책은 사원 행의 현재 값, 재직상태는 발령일까지 **확정된** 다른 발령 중 마지막 것(발령일 → 확정일시 → ID 순)의 이후 재직상태. 그런 발령이 없으면 사원 퇴직일 기준(퇴직일 당일까지는 재직).
- 이전 값은 등록·수정·**확정** 때마다 다시 채우고 규칙을 다시 검사한다.
- 확정된 발령은 수정·삭제·재확정 불가(409). 미확정 발령은 수정·삭제 가능.
- 쓰기는 사원 행을 먼저 잠그고(`SELECT ... FOR UPDATE`) 발령 행을 잠가 다시 읽는다(근로계약과 같은 방식).

## 4. API
| 메서드 | 경로 | 내용 |
|---|---|---|
| GET | `/api/employees/{empId}/appointments` | 사원의 발령 이력(발령일 순) |
| POST | `/api/employees/{empId}/appointments` | 등록(미확정), 201 |
| GET | `/api/appointments?confirmed=&type=&from=&to=` | 목록(조건 선택) |
| GET | `/api/appointments/{apptId}` | 1건 |
| PUT | `/api/appointments/{apptId}` | 수정(미확정만) |
| POST | `/api/appointments/{apptId}/confirm` | 확정 |
| DELETE | `/api/appointments/{apptId}` | 삭제(미확정만), 204 |

## 5. 다음 이슈로 넘기는 일
- ~~확정된 발령을 사원 정보에 반영~~ → #59(6장)에서 했다.
- 휴직 사유 세분(육아휴직·질병휴직 등)과 법정 휴직 기간 검사(legal_rate).
- 목록 조회의 DB 단 필터·페이지.

## 6. 사원 정보 반영·미래 발령·취소 발령 (#59, V019)
근거 조문은 1장과 같다(2026-11-14에도 law.go.kr 자동 조회가 되지 않아 원문 미확인). 취소 발령에도 사유가 필수다(근로기준법 제23조 제1항). 법정 수치는 쓰지 않는다.

### 6.1 이력 계산 (`AppointmentHistory`)
- 이력 = 확정된 발령 중 취소 발령이 아니고, **확정된** 취소 발령으로 되돌려지지 않은 것. 순서는 발령일 → 확정일시 → ID(같은 날 여러 발령은 먼저 확정한 것부터 쌓임).
- 기준일 값 = 기준일(당일 포함)까지의 이력 중 마지막 발령의 이후 값. 미래 날짜 발령은 그날부터 반영된다.
- 기준일까지 이력이 없으면 가장 앞선 확정 발령(취소된 것 포함)의 이전 값, 확정 발령이 없으면 사원 행 값(재직상태는 퇴직일 다음 날부터 퇴직). 입사일 전은 값 없음(API 404).
- 발령 등록·수정·확정 때의 이전 값(3장)도 이제 사원 행이 아니라 발령일 기준 이력 값이다.
- 확정 순서 규칙: 이미 확정된(취소 안 된) 발령보다 **앞선 날짜**의 발령은 확정할 수 없다(409, 뒤 발령의 이전 값이 어긋나므로). 같은 날짜는 된다.

### 6.2 사원 정보 반영
- `employee.emp_status`(V019, ACTIVE·ON_LEAVE·RETIRED)를 추가했다.
- 사원 현재 소속·직급·직책·재직상태는 `EmployeeRepository.applyAppointment`(UPDATE 쿼리) 하나로만 바뀐다. 엔티티 컬럼은 `updatable = false`, 사원 수정 API에는 이 값이 없다.
- 반영 시점: 발령(취소 포함) 확정 직후 같은 트랜잭션에서 오늘(서울) 기준 값으로, 그리고 매일 00:05(서울) `AppointmentDailySync`가 모든 사원을 사원별 트랜잭션으로 다시 맞춘다(미래 발령이 그날 반영됨). 설정: `glassehr.appointment.sync-cron`, `glassehr.appointment.sync-enabled`.
- ~~퇴직 발령은 재직상태만 바꾼다. 근로자 명부의 퇴직일·사유·보존기한은 기존 퇴직 처리 API(`/api/employees/{id}/retire`)가 그대로 맡는다.~~
  2026-12-26부터: 퇴직 발령을 확정하면 법인 설정 `HR_RETIRE_APPT_DATE_MODE`(0 = 발령일이 퇴직일·마지막 근무일(기본), 1 = 발령일부터 퇴직·퇴직일은 전날)로 근로자 명부 퇴직일을 정해 퇴직일·사유·보존기한을 같은 트랜잭션에서 채운다(퇴직사유 필수, 이미 다른 퇴직일이면 409). 확정 때의 설정값으로 정하고 바꿔도 다시 계산하지 않는다. 퇴직 발령의 취소 발령을 확정하면 그 발령이 채운 퇴직일을 되돌린다(퇴직 처리 체크리스트가 있으면 409). 이력의 재직상태는 퇴직일 다음 날부터 퇴직(`AppointmentHistory.applyDate`)이라 근로자 명부·조직도·인사정보·사원 검색이 하루도 어긋나지 않는다. 그 전에 확정돼 퇴직일이 빈 발령은 매일 반영(`syncEmployee`)이 채운다.
  - 계기: 퇴직 발령 뒤 날짜의 조직도에 퇴직자가 계속 보였다(퇴직일로 재직을 판단하는 화면들).

### 6.3 취소 발령
- `POST /api/appointments/{apptId}/cancel {reason}` → 미확정 취소 발령(새 `hr_appointment` 행). 유형·발령일·휴직일은 원 발령과 같고 이전·이후 값은 원 발령의 반대. 연결은 `hr_appointment_cancel`(원 발령당 하나, 유일 제약).
- 확정은 기존 `POST /api/appointments/{id}/confirm`. 확정하면 원 발령과 취소 발령이 모두 이력에서 빠지고 사원 정보가 다시 맞춰진다.
- 제약: 확정된 발령만, 이력의 **마지막** 발령만(뒤 발령부터 차례로), 입사 발령 제외, 취소 발령은 다시 취소 불가. 미확정 취소 발령은 고칠 수 없고(지우고 다시 등록) 지우면 연결도 지운다.
- 응답에 `cancelOfApptId`(취소 발령이면 원 발령)와 `cancelledByApptId`(취소 발령이 붙은 원 발령)를 넣었다.

### 6.4 휴직 기간 조회 (근태 연차·육아휴직용)
- 확정·미취소 휴직 발령마다 `[휴직 시작일, 종료일]`(양끝 포함). 휴직 뒤 처음 나오는 복직·퇴직 발령의 발령일이 종료 예정일 이하이면 그 전날에 끝난다. 휴직 시작 전에 복직하면 기간 없음.
- 재직상태는 복직 발령이 있어야 재직으로 돌아온다(종료 예정일이 지나도 자동 복직하지 않음).
- Java: `AppointmentService.leavePeriods(empId, from, to)`, `leavePeriods(from, to)`(전체 사원). API: `GET /api/employees/{empId}/leave-periods?from=&to=`, `GET /api/leave-periods?from=&to=`. 기간과 겹치는 휴직만 돌려준다.
- 기준일 소속: `AppointmentService.assignmentOn(empId, date)`, API `GET /api/employees/{empId}/assignment?date=`.

## 7. 발령코드 처리방식·사유 규칙 (#142, V053)
근거: 근로기준법 제23조 제1항(해고·휴직·정직·전직·감봉·그 밖의 징벌에 정당한 이유 요구 — 사유를 적으라는 조항은 아님), 제27조(해고사유 서면통지). 입사·승진·직책 임명·복직은 제23조 대상이 아니다. 조문은 이슈 본문 기준이며 이 실행에서 law.go.kr 원문을 다시 확인하지 못했다.

### 7.1 처리방식
- 자바 enum `AppointmentType`(appointment 패키지)을 없애고, 발령코드(`APPOINTMENT_TYPE` 공통코드)의 처리방식 `common_code.process_type`을 본다. 처리방식 목록은 서버 고정 `CodeSysTypes.AppointmentType`: `HIRE`·`TRANSFER`·`GRADE_CHANGE`·`TITLE_CHANGE`·`LEAVE`·`RETURN`·`RETIREMENT`·`RECORD_ONLY`. DB CHECK `ck_common_code_process`도 같은 목록.
- V053이 기존 코드를 채운다: 같은 이름의 처리방식, `PROMOTION` → `GRADE_CHANGE`, 그 밖(이전에 화면에서 추가했지만 발령에 못 쓰던 코드) → `RECORD_ONLY`.
- 바꿀 수 있는 항목·재직상태 변화·휴직 기간 필수는 처리방식으로 정한다(3장 표). 휴직 기간 CHECK(`appt_type_code = 'LEAVE'` 고정)는 "둘 다 없거나 둘 다 있고 종료 ≥ 시작"으로 바꾸고, 휴직 처리방식인지는 서비스가 검사한다. 휴직 기간 조회(6.4)·취소·사원 반영도 처리방식으로 판단한다.
- 시스템이 자동으로 만드는 발령(가족돌봄 휴직 승인의 휴직·복직 등)은 그 처리방식의 기본 코드(`system_yn='Y'`)를 쓴다. 기존 7개 코드가 기본 코드다. `RECORD_ONLY`는 자동 발령이 없어 기본 코드가 없다.
- 관리자가 공통코드 화면에서 발령코드를 추가하면(처리방식 선택 필수) 바로 발령 등록에 쓸 수 있다. 발령에 쓰인 코드는 삭제 409(`CodeReferences`에 `hr_appointment.appt_type_code`·`retire_reason_code`), 기본 코드는 삭제 불가.

### 7.2 사유 규칙
- 테이블 `hr_appt_type_rule(enter_cd, code, reason_rule, law_ref)`. 행이 없으면 처리방식 기본값을 쓴다. 코드를 지우면 규칙 행도 지운다.

| 처리방식 | 기본 규칙 | 기본 근거 문구 |
|---|---|---|
| HIRE·RETURN·RECORD_ONLY | OPTIONAL | 없음 |
| TRANSFER·LEAVE | REQUIRED | 근로기준법 제23조 제1항 |
| GRADE_CHANGE·TITLE_CHANGE | CONDITIONAL | 근로기준법 제23조 제1항 |
| RETIREMENT | CONDITIONAL | 근로기준법 제23조 제1항, 제27조 |

- `CONDITIONAL`: 직급 하향(직급 공통코드 `sort_order`가 이전보다 낮아짐), 직책 해제(이후 직책 비움), 퇴직 발령의 퇴직사유(`hr_appointment.retire_reason_code`, V053) 처리방식이 `DISMISSAL`일 때만 필수. 조건이 정해진 처리방식(GRADE_CHANGE·TITLE_CHANGE·RETIREMENT)에만 둘 수 있다.
- 요청의 `@NotBlank`를 없애고 서비스가 단건·일괄 등록·수정·확정 때 같은 규칙으로 검사한다. 필수인데 비었을 때만 400 `발령 사유를 입력해 주세요` + (근거 문구가 있으면) `(근거)`.
- 취소 발령 사유: 법인 설정 `APPOINTMENT_CANCEL_REASON_REQUIRED`(기본 1=필수, 감사 기록용. `glassehr.appointment.cancel-reason-required`).

### 7.3 API·화면
- 발령코드 목록(`GET /api/codes`, `/api/code-groups/APPOINTMENT_TYPE/codes`) 응답에 `sysType`·`reasonRule`·`lawRef`.
- 규칙 수정: `PUT /api/appointment-type-rules/{code} {reasonRule, lawRef}`(`CODE_WRITE`, 세션 법인 코드만, 없으면 404).
- 발령 화면: 고정 배열 `REGISTER_TYPES` 대신 사용 중인 발령코드 목록. 입력 칸은 처리방식으로 정하고, 사유 라벨은 필수면 "발령 사유 (근거)", 선택이면 "발령 사유 (선택)".
- 공통코드 화면 발령유형 그룹: 사유 규칙·근거 문구 편집 칸.
