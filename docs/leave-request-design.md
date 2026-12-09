# 휴가 신청·승인·잔여 조회 (#34)

근거: 근로기준법 제60조 제5항(근로자가 청구한 시기에 부여, 사업 운영에 막대한 지장이 있으면 사용자가 시기 변경). 원문 확인처 law.go.kr.

## 테이블 (V080)
- `leave_request`: 신청 한 건. 휴가 종류(`leave_type_code` = 근태코드 `LEAVE_TYPE`), 신청 당시 처리방식(`ANNUAL`·`COMPANY`·`UNPAID`)·유급 여부, 단위(`DAY`·`HALF_AM`·`HALF_PM`), 기간, 일수(분수), 사유, 상태(`IN_PROGRESS`→`APPROVED`/`REJECTED`/`WITHDRAWN`), 반려 사유(REJECTED면 필수), 증빙(PDF·PNG·JPG, SHA-256).
- `leave_request_day`: 휴가일(기간 중 소정근로일만), 종일·반차, 휴가 분(소정근로시간, 반차는 절반 — 분 단위 내림), 일수.
- 공통코드 참조 목록: `CodeReferences`에 `LEAVE_TYPE → leave_request.leave_type_code` 등록(사용 중 코드 삭제 409, 사용처 보기).

## 규칙
- 휴가 종류는 근태코드 설정을 따른다: 사용 단위(`unit_day_yn`·`unit_half_day_yn`, 시간 단위는 아직 받지 않음), 유급(연차는 제60조 유급휴가라 유급, 약정휴가는 `paid_yn`, 무급휴가는 무급), 증빙 필요(`proof_required_yn`), 연간 한도(`annual_limit_days`, 달력 연도마다 결재 중+승인 일수). 법정휴가(`STATUTORY`)는 각 휴가 이슈에서 받는다.
- 휴일 포함 기간: 근무유형(#28)·휴일 달력으로 날마다 판정해 소정근로일만 휴가일로 잡고 차감한다. 휴일·휴무일만 있는 기간은 400. 근무유형이 배정되지 않은 날이 있으면 409(휴가일을 정할 수 없음).
- 같은 사원 같은 날 결재 중·승인 휴가는 하나만(사원 행 잠금 후 검사, 409).
- 연차 잔여 초과: 연차 원장(#33)의 발생분마다 남은 일수(발생 − 사용, 소멸분 제외)에서 결재 중 연차 신청이 잡아 둔 일수를 빼고, 휴가일마다 그날 쓸 수 있는 발생분(발생일 ≤ 그날 ≤ 마지막 사용일)에 마지막 사용일이 빠른 것부터 나눠 담는다. 모자라면 409. 발생 전 연차를 당겨 쓰지 않는다.
- 근태 월이 검토(REVIEW) 단계부터는 사원 신청을 받지 않는다(근태 정정과 같은 규칙). 한 번에 31일까지(운영 보호용).

## 결재 (공통 결재 `LEAVE`, `LeaveApprovalHandler`)
- 승인: 연차면 원장에 `USE` 행(발생분별·휴가일별, `created_by = LEAVE-신청번호`, 근거 `근로기준법 제60조 제5항`). 그 사이 잔여가 모자라면 409로 승인을 되돌린다. 이미 지난 휴가일이 있으면 그 기간 일별 집계를 다시 계산한다(마감된 월이면 409).
- 승인된 휴가는 `LeaveRequestLeaveProvider`(`ApprovedLeaveProvider`)로 근로시간 집계(#29)·일별 판정(#114)에 들어간다. 이 구현이 생겨 연차 원장 배치의 `USAGE_INPUT_UNLINKED` 표시가 빠진다.
- 반려: 공통 결재가 반려 의견을 필수로 받고, 핸들러가 그 의견을 `reject_reason`에 복사한다. 연차 반려는 시기변경권 행사 기록이다.
- 회수: 상태만 바꾼다. 승인 뒤 취소는 후속.

## API (`LeaveController`, 모듈 근태)
| 메서드 | 경로 | 용도 |
|---|---|---|
| POST | `/api/attendance/leaves` | 본인 신청(증빙은 Base64, 10MB 이하) |
| GET | `/api/attendance/leaves?empId&from&to` | 개인 휴가 캘린더(본인·`EMP_READ_ALL`, 93일 이내) |
| GET | `/api/attendance/leaves/balance?empId` | 연차 발생분별 잔여(결재 중 차감)·약정/무급 휴가 올해 사용·한도 |
| GET | `/api/attendance/leaves/team?deptId&from&to` | 팀 휴가 현황(본인 부서·관리 부서·`EMP_READ_ALL`). 결재 중·승인만, 사유·증빙 없음 |
| GET | `/api/attendance/leaves/{id}/proof` | 증빙(신청자·결재 문서 관련자·`EMP_READ_ALL`) |

## 화면
- 근태관리 > **휴가**(`leave`): 잔여 카드, 신청 폼, 내 휴가 캘린더(월), 팀 휴가 현황(월).

## 법정휴가(#36)
같은 `leave_request`로 처리방식 `STATUTORY` 4종(`MATERNITY` 출산전후휴가, `SPOUSE_MATERNITY` 배우자 출산휴가, `MENSTRUAL` 생리휴가, `FAMILY_CARE` 가족돌봄휴가)을 받는다. 순수 규칙은 `StatutoryLeaveRules`, 수치는 모두 `StatutoryLeaveLegalRates`가 적용일 기준 `legal_rate`에서 읽는다. 정답은 `tests/legal-fixtures/maternity-leave.csv`·`spouse-maternity-leave.csv`·`menstrual-leave.csv`·`family-care-leave-day.csv`(`StatutoryLeaveFixtureTest`).
- 출산전후휴가(근로기준법 제74조 제1항·제2항, 시행령 제43조): 출산예정일 필수(미숙아는 실제 출산일도). 총일수·산후 최소 일수(다태아·미숙아 구분)·산전 분할 사유를 검사하고, 유급 일수(제74조 제4항)를 넘는 날은 `leave_request_day.paid_yn = 'N'`.
- 배우자 출산휴가(남녀고용평등법 제18조의2): 소정근로일 일수 한도, 출산일부터 청구 기한, 나누어 쓰는 횟수, 2026-09-18부터 출산예정일 전 사용 시작일(`SPOUSE_MATERNITY_LEAVE_PRENATAL_START_DAYS`, V082·시드 `legal_rate_spouse_leave_prenatal.sql`). 같은 출산의 결재 중·승인 신청을 합산한다.
- 생리휴가(근로기준법 제73조): 여성만, 월 한도, 일 단위. 가족돌봄휴가(제22조의2): 달력 연도 한도, 일 단위, 가족돌봄휴직(`FamilyLeaveService`)과 합친 연간 한도.
- 출산 정보(`due_date`·`birth_date`·다태아·미숙아·분할 사유)는 신청자·결재 문서 관련자·`EMP_READ_ALL`만 본다. 팀 현황은 법정휴가 종류명을 '휴가'로 가린다.
- 연차 출근율: 승인된 법정휴가 기간은 `AnnualLeaveAttendanceSource`에서 출근 간주 기간이다(근로기준법 제60조 제6항 제2호, `annual-leave.csv`). 무급 법정휴가일도 소정근로일·출근으로 센다.

## 후속 제안
- 승인된 휴가 취소, 시간 단위 연차, 연차 선사용 정책, 옛 Node 휴가 결재 화면 정리.
