# 급여 모듈 설계 (#413)

급여 묶음의 후속 이슈가 장 번호(예: "급여 설계 4.3")로 찾아가는 문서다. 코드는 바꾸지 않았다.
각 장은 **정한 것**(이미 결정·구현됐거나 상위 설계로 정해진 것)과 **결정 필요**(선택지·추천)를 나눈다.
결정 필요 항목은 문서 끝 "결정 필요" 표에 번호(D1…)로 모았다.

- 법정 수치(요율·상하한·세액·한도·일수)는 이 문서에 쓰지 않는다. 항목 이름만 적고 값은 legal_rate·`tests/legal-fixtures/`로 받는다(AGENTS.md 법령 규칙).
- 조문 번호는 적되, 이 문서 작성 시점(2026-12-25)에 law.go.kr 본문을 열어 확인하지 못한 조문은 **(원문 미확인)**으로 표시했다. 구현 이슈에서 원문을 확인해 PR에 적는다.
- 상위 설계: `docs/common-parts-design.md` 2장(계산식)·3장(급여 입력 원장)·5장(작업 흐름·마감)·6장(문서 양식), `docs/saas-design.md` 2.4(모듈 구독), `docs/legal-rate-design.md`, `docs/rrn-design.md`, `docs/auth-design.md`.

현재 코드(2026-12-25, main `8ca9d9a`):

| 패키지 | 있는 것 |
|---|---|
| `com.glassehr.payroll` | 급여 입력 원장 `payroll_input`(`PayrollInputWriter`·`PayrollInputService`·`PayrollInputStore`, 원장 항목 `PayrollInputItem`, 출처 `PayrollInputSource`), 급여항목 마스터 `pay_item`·비과세 종류 `payroll_nontax_kind`(`PayItemService`, #297, V124) |
| `com.glassehr.workperiod` | `work_period`(법인·종류·귀속월 단계), `WorkPeriodKind.PAYROLL_MONTH`(INPUT → CALCULATED → CONFIRMED → PAID, CONFIRMED부터 잠금), `WorkPeriodGuard.requireOpen`, 되돌리기 권한 `PAYROLL_CLOSE_REVERT` |
| `com.glassehr.formula` | 계산식 파서·평가기(`FormulaParser`·`FormulaEvaluator`), 변수 `FormulaVariable`, 항목 계산 순서 `FormulaItemOrder` |
| `com.glassehr.tenant` | `TenantModules.PAYROLL`, `@RequiresModule`·`@RequiresModuleOption`(하위 옵션) |

---

## 1. 모듈 경계

### 1.1 정한 것
- **의존은 한 방향**: 급여(`payroll`)는 인사·근태·결재·기준값(`employee`·`attendance`·`approval`·`legalrate`·`workperiod`·`formula`)을 **읽기만** 한다. 다른 모듈은 급여 패키지를 import 하지 않는다.
- **예외는 원장 쓰기 하나**: 다른 모듈은 `PayrollInputWriter`(`put`·`putPayItem`·`cancel`)와 그 인자 타입(`PayrollInputItem`·`PayrollInputSource`)만 쓴다. 지금 이 예외를 쓰는 곳은 `attendance.AttendanceMonthCloseService`(근태 월 마감 → 연장·야간·휴일 분) 하나다.
- 연봉·계좌·명세서·계산 결과는 급여 테이블에만 둔다. `employee`에 급여 칸을 더하지 않는다.
- 급여 API는 모두 `@RequiresModule(TenantModules.PAYROLL)`. 구독하지 않으면 메뉴를 숨기고 서버가 403(`saas-design.md` 2.4). 연말정산 같은 하위 기능은 `@RequiresModuleOption`(9장).
- 구독을 끊어도 급여 데이터는 지우지 않는다(2.4). 7장 참고.

### 1.2 미구독·꺼짐일 때 다른 모듈 동작
- 인사·근태·결재는 급여 구독과 무관하게 그대로 동작해야 한다. 급여 테이블이 비어 있어도 실패하지 않는다.
- 지금 근태 월 마감은 구독 여부와 상관없이 `PayrollInputWriter.put`을 부른다. 원장은 급여 묶음의 테이블이지만 쓰기 자체는 실패하지 않으므로 동작에 문제는 없다. 다만 미구독 고객사에 급여 데이터가 쌓인다 → **결정 필요 D1**.

### 1.3 읽기 전용 상태
- 지금 모듈 구독은 켜짐/꺼짐(+하위 옵션 기간)뿐이고 "읽기 전용" 상태가 없다(`Tenant.Status`는 고객사 단위 `TRIAL`·`ACTIVE`·`SUSPENDED`·`TERMINATED`).
- 비슷한 선례는 결재 하나: 모듈이 꺼진 결재 문서를 "조회만" 허용한다(`approval.ApprovalService`).
- 해지 뒤 지난 명세서·급여대장 조회는 보존 의무(8장) 때문에 필요할 수 있다 → **결정 필요 D2**(7.3과 같이 정함).

### 1.4 구조 테스트
- ArchUnit 같은 라이브러리는 저장소에 없다. 덜 만들기 원칙에 따라 새 의존을 더하지 않고, **소스 스캔 단위 테스트** 하나로 검사한다(`PayrollBoundaryTest`, 급여 첫 구현 이슈에서 추가).
  - `src/main/java/com/glassehr/**` 중 `payroll` 밖 파일의 `import com.glassehr.payroll.` 줄을 모아, 허용 목록(`PayrollInputWriter`·`PayrollInputItem`·`PayrollInputSource`·`PayrollInputWriter.*` 결과 타입)만 있는지 본다.
  - 모든 API에 모듈이 붙었는지는 이미 `auth.ControllerModuleCoverageTest`가 본다. 급여 패키지 컨트롤러의 모듈 값이 `PAYROLL`인지만 그 테스트에 사례로 더한다.
- 미구독 동작은 기존 고객사 격리·모듈 구독 테스트 방식으로 "PAYROLL 꺼짐 고객사에서 근태 마감·사원 등록이 성공" 사례를 더한다.

---

## 2. 사원 급여 정보

모두 법인별(`enter_cd`) 급여 테이블. 이력은 `effective_from`(포함)·`effective_to`(포함, NULL=계속) 기간 버전으로 두고 같은 사원·같은 종류의 기간이 겹치지 않게 한다(`pay_item`과 같은 방식). 금액은 `NUMBER(15)` 원 정수.

### 2.1 임금 형태·금액 이력 (`pay_emp_wage`)

| 열 | 내용 |
|---|---|
| `wage_id` | PK |
| `enter_cd` · `emp_id` | 법인·사원 |
| `wage_type` | `ANNUAL`(연봉)·`MONTHLY`(월급)·`DAILY`(일급)·`HOURLY`(시급) |
| `amount` | 그 형태의 기준 금액(원) |
| `effective_from` · `effective_to` | 적용 기간 |
| `reason` | 변경 사유(인상·계약 갱신 등) |
| `source_ref` | 근로계약 ID 등(있으면) |
| `created_by` · `created_at` | |

- 고정 수당(직책수당 등)은 사원별 금액이 있으면 `pay_emp_fixed_item(enter_cd, emp_id, item_code, amount, effective_from, effective_to)`, 계산식으로 정해지면 `pay_item`의 식(공통 2장)으로 둔다.
- 연봉 → 월 금액 환산(÷12 등)과 원 미만 처리는 **결정 필요 D3**. 근로계약(`docs/employment-contract-design.md`)의 임금 정보와 중복을 피하려면 계약 체결 시 이 테이블에 한 행을 만들어 주는 방식(계약 → 급여 쓰기 금지이므로 급여 쪽 화면에서 "계약에서 가져오기")을 쓴다.

### 2.2 지급 계좌 (`pay_emp_account`)

| 열 | 내용 |
|---|---|
| `account_id` | PK |
| `enter_cd` · `emp_id` | |
| `bank_code` | 은행 코드(공통코드) |
| `account_no_enc` | 계좌번호 암호문(애플리케이션 계층 암호화) |
| `account_no_masked` | 화면용 마스킹 값(뒤 몇 자리만) |
| `holder_name` | 예금주 |
| `effective_from` · `effective_to` | |

- 암호화는 주민번호와 같은 방식·키 관리(`employee.RrnCrypto`, `docs/rrn-design.md`)를 재사용한다. 같은 클래스를 일반화할지 계좌용으로 하나 더 둘지는 구현 이슈에서 정하되 키는 `.env`로만.
- 원문 조회는 급여 담당 권한 + 사유 + `privacy_access_log`(항목 `PAY_ACCOUNT`). 목록·명세서·로그·오류 문구에는 마스킹 값만.
- 이체 파일(9장)이 생기기 전에는 원문을 쓰는 곳이 없다.

### 2.3 공제대상 가족 수 (`pay_emp_tax_family`)

| 열 | 내용 |
|---|---|
| `enter_cd` · `emp_id` | |
| `family_count` | 간이세액표 조회에 쓰는 공제대상 가족 수(본인 포함 여부는 세액표 정의를 따름) |
| `child_count` | 세액표의 자녀 관련 조정에 쓰는 인원(세액표가 요구할 때) |
| `withholding_ratio` | 원천징수 비율 선택(근로자가 고를 수 있는 경우) |
| `effective_from` · `effective_to` | |

- 가족 수 정의·자녀 조정·비율 선택지의 근거(소득세법 시행령 원천징수 관련 조문)는 **원문 미확인**. 세액표 데이터 요청(5.3) 때 같이 확인한다.
- 가족 개인정보(이름·주민번호)는 연말정산(9장) 전에는 받지 않는다. 숫자만 둔다.

### 2.4 보험별 취득·기준 금액 이력 (`pay_emp_insurance`)

| 열 | 내용 |
|---|---|
| `enter_cd` · `emp_id` | |
| `insurance` | `NATIONAL_PENSION`·`HEALTH`·`LONG_TERM_CARE`(건강보험에 딸림)·`EMPLOYMENT`·`INDUSTRIAL_ACCIDENT` |
| `status` | `ACQUIRED`(취득)·`LOST`(상실)·`EXEMPT`(적용 제외) |
| `base_amount` | 보험료 산정 기준 금액(기준소득월액·보수월액 등, 보험별 이름) |
| `event_date` | 취득·상실·기준 금액 변경일 |
| `effective_from` · `effective_to` | |
| `reason` | |

- 기준 금액의 상하한·결정 시기(정기 결정, 보수 변경 신고)는 보험별 법령 수치라 legal_rate(5.2)로 받는다.
- 산재보험은 사업주 전액 부담이라 사원 공제가 없지만, 급여대장·신고(9장)용으로 상태만 둔다.

---

## 3. 급여 차수

### 3.1 정한 것
- 기간 잠금 단위는 지금 `work_period`의 **법인·`PAYROLL_MONTH`·귀속월**이다. 원장(`payroll_input.pay_month`)도 귀속월 단위다.
- 급여 월 단계는 INPUT → CALCULATED → CONFIRMED → PAID(공통 5.1). CONFIRMED부터 그 월 원장·결과 잠금(5.2), 원장 변경 시 CALCULATED → INPUT 무효화(`PayrollInputWriter.invalidateCalculation`).

### 3.2 차수 (`pay_run`)

| 열 | 내용 |
|---|---|
| `run_id` | PK |
| `enter_cd` | |
| `pay_month` | 귀속월 `YYYYMM` |
| `run_seq` | 그 귀속월 안 순번(1, 2, …) |
| `run_kind` | `REGULAR`(정기)·`BONUS`(상여)·`RETRO`(소급)·`SEVERANCE_SETTLE`(퇴직 정산) 등 |
| `pay_date` | 지급일 |
| `calc_mode` | `INTERNAL`(우리 계산)·`EXTERNAL`(외부 결과 확정, 6장) |
| `stage` | INPUT·CALCULATED·CONFIRMED·PAID(급여 월과 같은 목록) |
| `target_rule` | 대상자 조건(공통 1장 저장 형식), 정기는 귀속월 재직자 기본 |
| `calc_version` | 마지막 성공 계산의 원장·설정 버전(공통 5.1 확정 전 재검증) |

- 한 귀속월에 차수 여러 개. 정기는 귀속월당 하나만(UNIQUE `enter_cd, pay_month, run_kind='REGULAR'`는 함수 인덱스로).
- 원장 행은 차수를 모른다(귀속월만). 어느 차수가 어떤 원장 항목을 읽는지는 `pay_item`에 "지급 차수 종류"를 두어 정한다(예: 상여 항목은 `BONUS` 차수에서만). 같은 원장 행을 두 차수가 읽지 않게, 계산 결과에 읽은 원장 `input_id`를 남기고 다른 차수가 이미 확정한 행은 건너뛴다.

### 3.3 차수와 `work_period` 잇기 → **결정 필요 D4 (추천 보류)**

**막히는 경우**: 정기 차수를 확정해 귀속월이 CONFIRMED가 된 뒤 **같은 달에 상여를 지급**하면, 상여 원장을 넣을 귀속월(=지급 월)이 이미 잠겨 있다. 지금 `PayrollInputWriter.write`는 `WorkPeriodGuard.requireOpen(PAYROLL_MONTH, payMonth)`로 잠긴 월 입력을 409로 거부하므로, "원장을 지급 월로 옮긴다"만으로는 같은 달 추가 차수를 넣을 수 없다. 아래 선택지는 모두 이 경우의 처리 방식을 함께 정해야 하며, 정하기 전까지 추천을 보류한다.

1. **월은 그대로, 차수는 급여 안에서**: `work_period(PAYROLL_MONTH)`는 귀속월 전체 상태로 두고, 차수 단계는 `pay_run.stage`가 갖는다. 귀속월 단계 = 정기 차수 단계(정기 CONFIRMED → 월 CONFIRMED). 같은 달 추가 차수는 원장 잠금을 바꿔야 한다: `PayrollInputWriter`가 월 잠금 대신 "그 항목을 읽는 차수 종류(`pay_item` 지급 차수 종류)의 열린 차수가 있는가"로 검사하도록 고치고, 정기 차수가 읽는 항목은 월 확정 뒤 계속 잠근다. `WorkPeriodKind`는 늘리지 않지만 원장 잠금 규칙(공통 5.2)이 "월"에서 "월 + 차수 종류"로 바뀐다.
2. `WorkPeriodKind`에 `PAYROLL_RUN` 종류를 더하고 기간 키를 `YYYYMM-차수`로: 차수마다 잠금이 따로라 같은 달 추가 차수가 자연히 열린다. 대신 기간 키가 월이라는 가정(근태 월 연동, 일정 `work_period_schedule`, 화면)이 여러 곳에서 깨진다.
3. 차수마다 원장을 분리(`payroll_input.run_id`)하고 잠금도 차수 단위로: 정확하지만 다른 모듈의 `PayrollInputWriter.put`이 차수를 알아야 해 한 방향 의존이 흐려진다.
4. 월 확정을 미룬다: 귀속월은 그 달 모든 차수가 확정돼야 CONFIRMED. 잠금 부품은 그대로지만, 정기 확정 뒤 상여 전까지 정기 원장이 잠기지 않아(5.2 위반 소지) 정기 결과를 지키려면 차수 단위 검사가 따로 필요하다.

### 3.4 계산 방식
- `calc_mode=INTERNAL`: 4장 순서로 우리가 계산.
- `calc_mode=EXTERNAL`: 외부에서 계산한 결과를 받아 확정(6장). 같은 귀속월에 정기는 EXTERNAL, 상여는 INTERNAL처럼 차수별로 달라도 된다. 법인 기본값은 법인 설정(`enter_setting`)에 둔다.

---

## 4. 계산 순서 (`calc_mode=INTERNAL`)

### 4.1 순서
1. **대상자 확정**: 차수 대상 조건(공통 1장)과 귀속월 재직 구간.
2. **고정 수당**: 기본급(2.1 환산), 사원별 고정 항목, 식 항목 중 근태를 읽지 않는 것.
3. **근태 연동 수당**: 원 단위 처리는 곱셈을 모두 마친 뒤 한 번만(4.2).
   - 연장·야간·휴일: 원장 수량(단위 `MINUTE`, 실제 근로 분) **÷ 60**(시간 환산, 공통 2.3) × 통상시급 × 가산. 가산율은 legal_rate, 근거 근로기준법 제56조.
   - 보상휴가 기한 경과 미사용분(`COMP_LEAVE_EXPIRED_MIN`): 원장 수량 **÷ 60** × 통상시급 — **가산을 다시 곱하지 않는다**. 이 수량은 `CompLeaveCalculator.minutes`가 이미 제56조 가산(연장·휴일·야간)을 반영해 만든 휴가 분의 잔여(`PayrollInputService.collectExpiredCompLeave`의 `remainingMinutes()`)이므로 가산을 곱하면 중복된다(근로기준법 제57조: 가산임금 지급을 갈음하는 휴가).
   - 통상임금·통상시급은 `pay_item.ordinary_wage` 항목 합계와 월 통상임금 산정 기준시간으로 코드가 계산한다(공통 2.2 `ORDINARY_*`). 기준시간 산식은 근로기준법 시행령(원문 미확인) 확인 후 구현.
4. **기타 원장 금액**: `putPayItem` 금액 행(수기·파일·신청서·복리후생), 소급 행.
5. **비과세 구분**: 항목의 과세 구분(`pay_item.tax_type`·`nontax_kind`)과 비과세 종류별 한도(`PayItemService.nontaxLimit`, legal_rate)로 과세 금액·비과세 금액을 나눈다. 같은 종류 여러 항목은 합산해 한도까지.
6. **4대보험**: 2.4 기준 금액 × 요율(legal_rate), 근로자 부담분. 장기요양은 건강보험료 기준.
7. **소득세**: 과세 금액·공제대상 가족 수로 근로소득 간이세액표(5.3) 조회 × 원천징수 비율.
8. **지방소득세**: 소득세 × 지방세법 요율(legal_rate).
9. **기타 공제**: 사원별 공제 항목(`pay_item` 공제).
10. **실지급** = 지급 합계 − 공제 합계.

- 같은 단계 안의 식 항목 순서는 `FormulaItemOrder`(의존 그래프 위상 정렬). 식은 법정 단계(3·5·6·7·8)를 덮어쓰지 못한다(공통 2장).
- **최저임금 비교**는 계산 결과 점검으로 둔다(실패가 아니라 경고 목록). 산입 범위는 최저임금법(원문 미확인) 확인 후 별도 이슈.

### 4.2 절사 위치 (원칙만, 값·단위는 근거 확인 후)
- 중간 계산은 BigDecimal, 저장은 원 정수(공통 2.3).
- 법정 공제(보험료·소득세·지방소득세)의 원 미만·10원 미만 처리는 각 법령·고시의 처리 방식을 따른다. 처리 단위와 방향(절사·반올림)도 legal_rate 또는 fixture 정답으로 받고 코드에 근거 주석을 단다. 이 문서는 값을 정하지 않는다.
- 비법정 수당의 원 단위 처리는 그 항목 식에 `floor`·`round`로 명시(공통 2.3).
- 일할·시급 환산은 **마지막 한 번만** 원 단위 처리한다(중간 반올림 누적 금지).

### 4.3 중도 입·퇴사 일할 → **결정 필요 D5**
1. **(추천) 달력 일수 기준**: 월 금액 × 재직 일수 ÷ 그 달 달력 일수. 근거: 해석이 단순하고 월말(28·29·30·31일)·윤년 2월 29일 경계가 명확하다.
2. 소정근로일 기준: 근무일정(`work_pattern`)의 소정근로일 비율. 근태와 일관되지만 일정이 없는 사원에서 실패.
3. 법인 설정으로 1·2 선택.
- 어느 쪽이든 일할 대상 항목은 `pay_item`에 "일할 여부" 칸을 둔다. 경계 사례(입사일 = 말일, 퇴사일 = 1일, 2월 29일)는 테스트에 넣는다(법정 값이 아니므로 일반 테스트).

### 4.4 재계산
- CALCULATED에서 원장·설정이 바뀌면 INPUT으로 무효화(구현됨). 재계산은 차수 단위로 전체 대상자를 다시 계산하고 이전 결과는 이력(`pay_result_history`)으로 남긴다.
- CONFIRMED 이후는 되돌리기(`PAYROLL_CLOSE_REVERT`, 한 단계, 사유) 또는 다음 차수·다음 월 소급(공통 3.2). PAID는 되돌리지 않는다.
- 과거 귀속월 재계산은 그 귀속월 날짜로 legal_rate·식·항목 버전을 읽는다(적용 시작일).

### 4.5 결과 테이블 초안
- `pay_result(run_id, emp_id, gross, taxable, nontax, deduction_total, net, calc_version, status)` 사원별 합계.
- `pay_result_item(run_id, emp_id, item_code, amount, quantity, basis_text, input_ids)` 항목별 금액과 **계산 방법 문구**(임금명세서 기재사항용, 8장).

---

## 5. 법령 데이터

### 5.1 정한 것
- 한 줄 값(요율·한도·상하한)은 기존 `legal_rate`(`item_code`·`effective_from`·`effective_to`·`rate_value NUMBER(18,6)`·`unit`·`legal_basis`·`source_url`)에 둔다. 적용 시작일 기준으로 귀속월(또는 지급일, D6) 날짜에 맞는 행을 읽는다.
- 비과세 한도는 이미 이 방식(`payroll_nontax_kind.limit_item_code` → legal_rate, 단위 WON, #297).
- 정답은 `tests/legal-fixtures/`만. 없으면 `needs_legal_data`로 요청.

### 5.2 legal_rate에 둘 항목 이름 (값 없음, 키는 구현 이슈에서 `legal_rate_item`·`LegalRateItem`에 등록)
지금 보험·최저임금 키는 없고 `seed/legal_rate_seed.TODO.sql`에 후보 이름만 있다. 가산율(`OVERTIME_PREMIUM_RATE` 등)과 비과세 한도(`NONTAX_*`)는 이미 있다. 조회는 `LegalRateService.getEffective`.
- 국민연금: 근로자 부담 요율, 기준소득월액 하한·상한
- 건강보험: 근로자 부담 요율, 보수월액 하한·상한(또는 보험료 하한·상한)
- 장기요양보험: 요율(건강보험료 대비 또는 보수 대비 — 고시 형식 확인)
- 고용보험: 근로자 부담 요율(실업급여분)
- 지방소득세: 소득세 대비 요율
- 연장·야간·휴일 가산율(근태 쪽에 이미 있으면 그 키 재사용)
- 월 통상임금 산정 기준시간 관련 값(시행령 산식 확인 후 필요하면)
- 법정 원 단위 처리 단위(보험료·세액별, 필요하면)

### 5.3 근로소득 간이세액표 (구간 × 가족 수) — 새 테이블
간이세액표는 "월 과세 급여 구간 × 공제대상 가족 수 → 세액" 표라 legal_rate 한 줄 값에 맞지 않는다. 별도 기준값 테이블(전역, `enter_cd` 없음):

| 열 | 내용 |
|---|---|
| `table_id` · `effective_from` · `effective_to` | 표 버전(적용 시작일) |
| `legal_basis` · `source_url` | 소득세법 시행령 별표(원문 미확인) |
| `income_from` · `income_to` | 월 과세 급여 구간(원, 이상·미만 — 표 정의 확인) |
| `family_count` | 공제대상 가족 수 |
| `tax_amount` | 세액(원) |

- 표 상단 구간을 넘는 금액은 표가 "산식"으로 정한다. 그 산식의 상수(기준 금액·세율)는 legal_rate 키로 두고, 산식 자체는 코드에 조문 근거 주석과 함께 둔다.
- 자녀 수 조정·원천징수 비율(2.3)도 같은 근거에서 확인해 legal_rate에 둔다.
- 시드는 `backend/src/main/resources/db/oracle/seed/legal_rate_*.sql` 규칙을 따르되 행이 많아 `legal_rate_income_tax_table.sql` 같은 별도 파일. fixture는 구간 경계(구간 시작·끝 직전), 가족 수 최소·최대, 표 바깥 산식 구간, 표 개정 시행일 전날·당일 사례 필수.

### 5.4 적용 날짜 → **결정 필요 D6**
1. **(추천) 지급일 기준**: 원천징수는 지급 시점 개념이라 세액표·보험요율 모두 차수 `pay_date`로 조회. 근거: 같은 귀속월 상여를 다음 해에 주는 경우에도 자연스럽다.
2. 귀속월 말일 기준(지금 비과세 한도·원장 항목 버전이 귀속월 말일을 쓴다).
3. 항목별로 다르게(세액표는 지급일, 보험은 귀속월) — 법령 확인 후 정확하지만 복잡.
- 어느 쪽이든 각 법령 원문(원천징수 시기, 보험료 부과 기준월)을 확인해 확정한다.

---

## 6. 외부 결과 (`calc_mode=EXTERNAL`)

다른 급여 프로그램이나 세무 대리인이 계산한 결과를 받아 우리 쪽 명세서·급여대장·누계로 확정한다. 패턴은 외부 근태 가져오기(`att_import_row` 묶음 + `ExternalAttendanceReconService` 대조표)를 따른다.

### 6.1 항목 매핑 (`pay_ext_item_map`)
- 법인별: `external_code`(파일의 열 이름·코드) → `pay_item.item_code`. 지급·공제 종류와 과세 구분은 우리 항목 것을 쓴다.
- 매핑 없는 열이 있으면 가져오기 전체를 거부하고 목록을 보여 준다(부분 반영 없음).

### 6.2 가져오기 (`pay_ext_row`, 묶음은 공통 `import_batch`)
- 범용 가져오기 부품(`dataimport.ImportTarget`, `import_batch`)의 구현체 하나로 만든다(외부 근태 `ExternalAttendanceImportTarget`과 같은 방식). 외부 사번 매핑이 필요하면 `att_import_emp_map` 같은 매핑 테이블을 급여 쪽에 둔다.
- 외부 근태(V113)는 "외부 값은 대조용, 계산은 Glass HR 하나"가 원칙이지만, 외부 급여 결과는 EXTERNAL 차수에서 **확정값**이 된다는 점이 다르다(6.4).
- 묶음 = 차수 하나. 행 = 사원·항목·금액(원 정수). 사원 식별은 사번. 다시 올리면 새 묶음으로 바꾸고 이전 묶음은 이력.
- 금액은 파일 행 그대로 저장하되 로그·오류 문구에는 금액을 쓰지 않는다(행 번호·항목명만).

### 6.3 대조표
- 같은 차수를 우리가 시험 계산(저장 안 함)한 값과 외부 값을 항목별로 비교해 다른 칸만 보여 준다(외부 근태 대조표와 같은 방식, CSV 내려받기는 조회 로그).
- 추정 원인: 원장 없음, 비과세 한도 차이, 보험 기준 금액 차이, 가족 수 차이, 일할 방식 차이, 확인 필요.
- 대조표 차이는 확정을 막지 않는다(외부가 정답). 대신 차이 건수를 확정 이력에 남긴다.

### 6.4 확정 모드
- EXTERNAL 차수는 CALCULATED 단계 = "외부 묶음 반영됨"이다. 확정(CONFIRMED) 시 외부 행을 `pay_result`·`pay_result_item`으로 옮겨 이후는 내부 계산과 같은 테이블을 쓴다(명세서·대장·누계가 계산 방식을 몰라도 됨).
- 외부 결과에는 계산 방법 문구가 없으므로 임금명세서 기재사항(8장) 중 계산 방법을 어떻게 채울지 → **결정 필요 D7**.
  1. **(추천)** 매핑에 항목별 계산 방법 문구를 고객사가 적게 하고, 없으면 확정 거부. 근거: 기재사항 누락을 막는다.
  2. 외부 파일에 계산 방법 열을 받는다.

### 6.5 누계 연결
- 연간 누계(과세 급여·비과세·소득세·보험료)는 `pay_result_item`에서 귀속 연도별로 합산한다. 외부·내부 차수 구분 없이 같은 테이블이라 연결이 끊기지 않는다.
- 누계는 연말정산(9장)·중간 구독 기초 데이터(7.1)에 쓴다.

---

## 7. 중간 구독과 중간 해지

### 7.1 중간 구독 (연도 중간에 급여 시작)
- **시작 귀속월**: 법인 설정 `payroll.start_month`(`YYYYMM`). 그 전 귀속월은 차수를 만들 수 없다(409). 근태 월 마감의 원장 쓰기는 시작 전 월도 받는다(D1과 함께).
- **기초 데이터**: 그 해 시작 전 누계를 `pay_opening_balance(enter_cd, emp_id, year, item_code, amount, source_ref)`로 받는다(파일 가져오기, 사유 필수, 시작 귀속월이 CONFIRMED 되면 잠금). 6.5 누계 = 기초 + 결과 합계.
- 사원 급여 정보(2장)는 시작 귀속월 첫날 기준 값을 한 번에 가져온다(기존 가져오기 화면 형식 재사용).
- 첫 몇 달은 EXTERNAL로 병행 확인 후 INTERNAL로 넘어가는 흐름을 권장(대조표로 차이 확인).

### 7.2 중간 해지
- 구독을 끄면 급여 API 403, 메뉴 숨김, 데이터 보존(2.4). 진행 중 차수(INPUT·CALCULATED)는 그대로 둔다(다시 켜면 이어서).
- 확정·지급된 명세서와 급여대장은 보존 의무(8.3) 대상이다. 사원 본인의 지난 명세서 조회를 해지 뒤에도 열어 둘지 → **결정 필요 D2**:
  1. **(추천)** 급여 모듈을 끄더라도 "명세서·급여대장 조회·내려받기"만은 읽기 전용으로 허용(모듈 구독 행에 읽기 전용 표시를 더하고, 해당 조회 API만 읽기 전용에서도 통과). 근거: 보존·교부 의무와 사원 열람 요구.
  2. 완전히 막고 해지 전에 PDF 일괄 내려받기를 안내.
- 고객사 해지(`TERMINATED`) 뒤 파기는 보존 기간(8.3) 확인 후 별도 이슈(`saas-design.md` 2.2).

---

## 8. 임금명세서·급여대장 기재사항과 보존

### 8.1 정한 것
- 임금명세서는 근로기준법 제48조 제2항, 임금대장(급여대장)은 같은 조 제1항, 보존은 제42조에 근거한다(조문 번호는 `docs/SPEC.md`·공통 6.2에서 이미 참조).
- 기재사항 목록은 **이 문서에서 확정하지 않는다**. 근로기준법 시행령의 임금대장 기재사항 조문과 임금명세서 기재사항 조문, 보존 대상 서류·기간 조문을 **원문 미확인**(2026-12-25 law.go.kr 본문 열람 실패, 근로기준법 현행 시행 2026-12-10, 시행령 현행 시행 2026-12-08까지만 확인). 명세서 구현 이슈에서 원문을 확인해 필수 필드 목록을 코드에 두고 PR에 조문을 적는다.
- 문서 양식은 공통 6장 부품(`document.DocumentService`·`DocKind`, `doc_template`·`doc_issue` V087)을 쓴다: `DocKind`에 명세서 종류를 더하고 필수 치환 필드가 양식에 없으면 저장 거부(6.2), 발급 PDF는 `doc_issue`(PDF·SHA-256)로 보관(6.3).

### 8.2 데이터가 있어야 하는 항목 (원문 확인 후 대조할 후보)
기재사항이 무엇이든 아래 데이터는 4.5 결과에서 뽑을 수 있게 설계한다: 사원 성명·식별(사번, 생년월일 — 주민번호는 마스킹 값만), 지급일, 임금 총액, 항목별 지급 금액, 항목별 계산 방법(`pay_result_item.basis_text`), 근로일수·근로시간·연장·야간·휴일 시간(원장 수량), 공제 항목별 금액, 실지급액. 원문 확인 시 빠진 것이 있으면 결과 테이블에 더한다.

### 8.3 보존
- 대상: 급여대장(`pay_result`·`pay_result_item` 귀속월 확정본), 발급된 명세서 PDF, 계산에 쓴 원장 행·설정 버전.
- 보존 기간·기산일은 법령 수치라 legal_rate(키 예: 임금대장 보존 기간)로 받는다. 근로자 명부의 `EMPLOYEE_RECORD_RETENTION_YEARS`·`employee.RecordRetentionCalculator`와 같은 방식으로 계산한다. 파기는 고객사 해지 파기 이슈와 함께.
- 확정 뒤 행은 고치지 않는다(소급은 새 차수). 물리 삭제 없음.

### 8.4 교부
- 명세서 교부 = 사원이 본인 명세를 열람할 수 있게 됨(PAID 단계) + 알림. 다른 사람 명세 조회는 급여 권한 + 조회 로그. 전자 교부 방식의 적법성 근거는 원문 미확인.

---

## 9. 범위 밖 (나중에 하위 옵션 `@RequiresModuleOption`)
- 연말정산
- 4대보험 신고 파일(취득·상실·보수 변경)
- 은행 대량이체 파일
- 원천세 신고·간이지급명세서
- 퇴직금 계산(근로자퇴직급여 보장법, `docs/retirement-design.md`와 연결)

이들은 2장 사원 정보·4.5 결과·6.5 누계를 읽기만 하도록 설계하고, 이 문서 범위의 테이블에 그 기능 전용 칸을 미리 더하지 않는다.

---

## 결정 필요

| 번호 | 장 | 내용 | 선택지 | 추천 |
|---|---|---|---|---|
| D1 | 1.2 | 급여 미구독 고객사에서 근태 마감이 원장에 쓰는가 | ① 항상 쓴다(나중에 구독하면 바로 씀) ② 구독 중일 때만 쓴다 | ① — 다른 모듈이 구독 여부를 몰라도 되고(한 방향), 중간 구독 시 근태 값을 다시 만들 필요가 없다 |
| D2 | 1.3·7.2 | 해지 뒤 명세서·급여대장 조회 | ① 읽기 전용 허용 ② 완전 차단 + 일괄 내려받기 안내 | ① — 보존·교부 의무 |
| D3 | 2.1 | 연봉 → 월 금액 환산과 원 미만 처리 | ① 연봉 ÷ 12, 마지막에 원 미만 절사 ② 고객사 식 | ① 기본 + 고객사가 식으로 바꿀 수 있게 |
| D4 | 3.3 | 차수와 `work_period` 잇기 | ① 월은 그대로 + 원장 잠금을 차수 종류 기준으로 ② `PAYROLL_RUN` 종류 추가 ③ 원장에 차수 ④ 모든 차수 확정 후 월 확정 | 보류 — 정기 확정 뒤 같은 달 추가 차수의 원장 입력이 월 잠금(409)에 막히는 문제를 어느 쪽으로 풀지 먼저 정해야 함 |
| D5 | 4.3 | 중도 입·퇴사 일할 | ① 달력 일수 ② 소정근로일 ③ 법인 선택 | ① |
| D6 | 5.4 | 법령 데이터 적용 날짜 | ① 지급일 ② 귀속월 말일 ③ 항목별 | ① (원문 확인 후 확정) |
| D7 | 6.4 | 외부 결과의 계산 방법 문구 | ① 매핑에 문구, 없으면 확정 거부 ② 파일 열로 받기 | ① |

## 후속 이슈가 찾아갈 곳
- 사원 급여 정보 테이블·화면 → 2장
- 차수·급여 월 단계 → 3장(D4 결정 후)
- 계산 엔진 → 4장, 법령 데이터 요청 → 5장
- 외부 결과 가져오기·대조표 → 6장
- 중간 구독·해지 → 7장
- 명세서·급여대장 → 8장(시행령 원문 확인 먼저)
- 구조 테스트 → 1.4
