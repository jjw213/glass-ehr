# Glass HR — 글래스 스타일 인사(EHR) 시스템

React + TypeScript 화면과 **Spring Boot(Java 21) + Oracle** 백엔드로 된 인사 시스템입니다.
대상은 상시근로자 30인 이상 사업장이고, 법령 기준값은 코드가 아니라 DB(`legal_rate`)에서 읽습니다.

처음 만든 Node API 서버(`server/`)는 기능을 모두 Spring으로 옮긴 뒤 삭제했습니다(#82). 개발할 때 띄우는 서버는 Spring 하나입니다.

```
glass-ehr/
├─ backend/    API 서버 (Spring Boot 3.5, Java 21, Maven, JPA + MyBatis, Oracle)
├─ frontend/   화면 (React 19 + Vite, 테스트는 Vitest)
├─ docs/       명세(SPEC)·결정 기록(DECISIONS)·진행 기록(PROGRESS)·기능별 설계 문서
├─ tests/legal-fixtures/  법령 정답 데이터 (보호 경로, 사람 승인으로만 변경)
└─ scripts/    보조 스크립트 (법령 시드 검사 등)
```

```
브라우저 ──▶ Vite(5173) ── /api ──▶ Spring 백엔드(8080) ──(JPA·MyBatis, ojdbc11)──▶ Oracle
```

개발 서버의 전달 규칙은 `frontend/vite.config.ts`의 `proxy` 하나(`/api` → 8080)입니다. Spring에 새 API를 만들어도 따로 등록할 필요가 없습니다.

---

## 1. 준비물

| 도구 | 버전 | 용도 |
|---|---|---|
| Java (JDK) | **21** | 백엔드 (`backend/pom.xml`의 `java.version`) |
| Maven | 3.9 이상 | 백엔드 빌드 (`mvnw`는 없음) |
| Node.js | 20.19 이상 | 화면(Vite) |
| Oracle | 23ai Free 권장 (CI도 `gvenzl/oracle-free:23-slim` 사용) | DB |

IntelliJ에서는 `backend/pom.xml`을 Maven 프로젝트로 열면 됩니다.

## 2. Oracle 준비 (처음 한 번)

**① 접속 정보.** 일반 계정은 반드시 PDB(`FREEPDB1`) 안에 만듭니다. 루트 컨테이너에서 만들면 ORA-65096이 납니다.

| 설치한 버전 | 서비스 이름 | JDBC URL (`DB_URL`) |
|---|---|---|
| Oracle 23ai Free | `FREEPDB1` | `jdbc:oracle:thin:@//localhost:1521/FREEPDB1` |
| Oracle 21c XE | `XEPDB1` | `jdbc:oracle:thin:@//localhost:1521/XEPDB1` |

**② 백엔드 계정 만들기.** SYSTEM으로 PDB에 접속해서 실행합니다. 비밀번호는 꼭 바꾸세요.

```sql
CREATE USER glass_ehr IDENTIFIED BY "change-me";
GRANT CREATE SESSION, CREATE TABLE, CREATE SEQUENCE, CREATE PROCEDURE TO glass_ehr;
ALTER USER glass_ehr QUOTA UNLIMITED ON USERS;
```

`CREATE PROCEDURE`는 V004(`legal_rate_api` 패키지)에 필요합니다.

**③ 마이그레이션 적용.** 테이블은 `backend/src/main/resources/db/oracle/V###__*.sql`을 **번호 순서대로** 직접 실행해서 만듭니다.
마이그레이션 도구(Flyway 등)는 아직 쓰지 않습니다. JPA도 테이블을 만들지 않습니다(`ddl-auto: validate`). 그래서 테이블이 하나라도 빠지면 백엔드가 시작되지 않습니다.

V057을 적용할 때 기존 배포의 `WORKPLACE_REGULAR_HEADCOUNT`가 기본값 `30`이 아니었다면, V057보다 먼저 그 값을
법인별 과거 기준 행으로 보존해야 합니다. 스키마 소유자 SQL*Plus/SQLcl 세션에서 아래처럼 기존 값을 인수로 넘긴 뒤
평소 마이그레이션을 실행합니다. 이 사전 절차는 V057을 이미 적용한 DB에는 실행하지 않습니다.

```bash
sqlplus "$DB_USER/$DB_PASSWORD@$DB_URL" \
  @backend/src/main/resources/db/oracle/pre_migration/preserve_regular_headcount_before_v057.sql 300
```

위 예시의 `300`을 실제 기존 `WORKPLACE_REGULAR_HEADCOUNT` 값으로 바꿉니다. 기본값 `30`을 사용한 배포는 이 단계를
건너뛰면 V057이 같은 기준 행과 변경 이력을 만듭니다.

```bash
# SQLcl 예시 (저장소 루트에서)
for f in $(ls backend/src/main/resources/db/oracle/V*.sql | sort); do
  echo "== $f"; echo exit | sql -S "glass_ehr/change-me@localhost:1521/FREEPDB1" @"$f"
done
```

SQL Developer에서는 파일을 하나씩 열어 **스크립트 실행(F5)** 으로 돌려도 됩니다. V004는 PL/SQL 패키지라 F5로 실행해야 합니다.

**④ 시드 넣기 (선택).** `db/oracle/seed/`의 파일은 마이그레이션이 아닙니다. 각 파일 맨 위 주석에 실행 순서와 조건이 적혀 있습니다.

| 파일 | 내용 |
|---|---|
| `legal_rate_hr_current.sql`, `legal_rate_fixed_term.sql`, `legal_rate_work_pattern.sql` | 법령 기준값. 출처는 `docs/legal-rate-seed-sources.md` |
| `employee_demo_seed.sql` | 개발·시연용 가짜 부서·사원 (운영 DB에는 넣지 않음) |
| `attendance_demo_seed.sql` | 개발 Oracle DB의 예시사원에 올해 가짜 출퇴근 추가. 마이그레이션과 사원 시드 적용 후 실행하고, 근태 마감의 근무 집계에서 기간을 골라 다시 계산 |
| `legal_rate_seed.TODO.sql` | 아직 실행 대상이 아님 (원문 확인 전 TODO) |

앱 접속 계정을 스키마 소유 계정과 따로 둘 때는 `db/oracle/grants/legal_rate_grants.sql`을 DBA가 실행합니다(`docs/legal-rate-design.md` 3절).

## 3. 실행

**백엔드 (Spring, http://localhost:8080)**

```bash
cd backend
cp .env.example .env     # DB_URL, DB_USER, DB_PASSWORD 채우기 (Windows: copy)
mvn spring-boot:run
```

- `application.yml`이 `backend/.env`를 자동으로 읽습니다. 같은 이름의 OS 환경변수가 있으면 그쪽이 우선합니다.
- 주민등록번호를 저장·조회하려면 `.env`에 `RRN_ENC_KEYS`, `RRN_CURRENT_KEY_VERSION`, `RRN_HMAC_KEY`를 넣습니다. 비어 있으면 그 기능만 거부됩니다. 키 만드는 법은 `.env.example`과 `docs/rrn-design.md`에 있습니다.
- 확인: `curl http://localhost:8080/api/health`

**화면 (http://localhost:5173)**

```bash
cd frontend && npm install && npm run dev      # /api는 모두 Spring(8080)으로 전달
cd frontend && npm run dev:demo                # 서버 없이 브라우저 안의 샘플 데이터로 보기 (회사 코드 t001, C001 선택, 로그인 hr / 1234)
```

로그인은 Spring `/api/auth/login`(세션 쿠키 `GHR_SESSION`, `docs/auth-design.md` 8장)입니다. 계정은 `app_user`에 있습니다. 역할과 권한은 DB(`app_user_role`, `app_role_permission`)에서 읽습니다.

## 4. 테스트

| 어디서 | 명령 | 내용 |
|---|---|---|
| `backend/` | `mvn test` | 단위 테스트, 스키마 스크립트 정적 검사, 법령 fixture 테스트 (DB 없이) |
| `backend/` | `ORACLE_IT=true DB_URL=... DB_USER=... DB_PASSWORD=... mvn verify` | Oracle 통합 테스트(`*OracleTest`) 포함. 빈 DB에도 필요한 마이그레이션을 테스트가 직접 적용합니다 |
| `frontend/` | `npm run lint` · `npm run typecheck` · `npm test` · `npm run build` | ESLint, `tsc --noEmit`, Vitest(`src/**/*.test.ts(x)`), 빌드 |

CI(`.github/workflows/ci.yml`)는 PR마다 프론트엔드 잡과 백엔드 잡(Oracle 23 Free 컨테이너 + `ORACLE_IT=true mvn -B verify`)을 돌립니다. 둘 다 통과해야 main에 머지할 수 있습니다.

## 5. 백엔드 구조

```
backend/src/main/
├─ java/com/glassehr/
│  ├─ auth/         역할·권한(AuthInterceptor: 모든 /api 검사, 표시 없는 API는 거부), 개인정보 조회 로그
│  ├─ code/         공통코드
│  ├─ org/          조직(부서, 유효기간 방식 이력, 조직도 트리)
│  ├─ employee/     사원(근로자 명부), 주민등록번호 암호화, CSV 일괄 등록·내려받기
│  ├─ contract/     근로계약(명시사항 검사, 서면 교부 기록, 만료·기간제 사용기간 알림)
│  ├─ appointment/  인사발령(등록·수정·확정·취소)
│  ├─ attendance/   근무유형·배정(표준·탄력·선택·재량), 휴일 달력, 근로자대표 서면합의
│  ├─ legalrate/    법령 기준값 조회 (MyBatis, 기준일로 적용시작일 조회)
│  └─ common/       헬스 체크
└─ resources/
   ├─ application.yml
   ├─ mapper/       MyBatis XML
   └─ db/oracle/    V###__*.sql 마이그레이션, seed/, grants/, pre_migration/, cleanup/(사람이 직접 실행)
```

- **JPA**는 인사·조직 CRUD에, **MyBatis**는 근태·급여 집계와 기준값(적용시작일) 조회에 씁니다(`docs/DECISIONS.md` 2026-11-10).
- **법령 기준값**(요율, 상한, 시행일)은 `legal_rate` 테이블에서 읽고, 쓰기는 `legal_rate_api` 패키지로만 합니다. 기간 겹침 검사와 잠금이 이 패키지에 있습니다.
- 시간대는 `Asia/Seoul`, 금액은 원 단위 정수입니다. JSON에 소수가 오면 400으로 거부합니다.

### Spring API

| 경로 | 내용 |
|---|---|
| `GET /api/health` | DB 연결 확인 |
| `GET /api/auth/me` | 내 역할·권한 |
| `GET /api/admin/privacy-logs` | 개인정보 조회 로그 (관리자) |
| `/api/code-groups`, `/api/codes` | 공통코드 조회·추가·수정 |
| `/api/org/tree`, `/api/org/depts` … | 기준일 조직도, 부서 추가·수정·폐지 |
| `/api/employees`, `/api/employees/{empId}` … | 사원 조회·등록·수정·퇴직, 주민등록번호(`/rrn`, 권한자만·조회마다 로그) |
| `/api/employees/import/template` · `/preview` · `/confirm`, `/api/employees/export` | 사원 CSV 양식, 일괄 등록 미리보기·확정, 목록 내려받기 |
| `/api/employees/{empId}/contracts`, `/api/contracts/...` | 근로계약, 서면 교부 기록, 만료·미교부 알림 |
| `/api/employees/{empId}/appointments`, `/api/appointments/...` | 인사발령 등록·수정·확정·삭제 |
| `/api/attendance/work-patterns` … | 근무유형 정의·검사, 사원별 배정·기준일 조회 |
| `/api/attendance/holidays` · `/import` · `/company` · `/substitutions` | 휴일 달력, 공휴일 CSV 불러오기, 회사휴일, 휴일 대체 |
| `/api/attendance/agreements` | 근로자대표 서면합의 |

## 6. 예전 Node 서버 테이블 정리 (`HR_`)

Node 서버(`server/`)는 #82에서 삭제했습니다. 로그인·출퇴근·휴가·결재·메시지는 Spring이 맡고, 급여명세서는 급여 모듈 전까지 '준비 중'입니다.
Node 서버가 만든 `HR_` 테이블 13개(`HR_DEPTS`, `HR_EMPLOYEES`, `HR_SESSIONS` …)는 Spring이 쓰지 않습니다. 예전에 `db:init`을 실행한 DB에는 남아 있을 수 있으니,
**백업한 뒤** 스키마 소유자로 아래 스크립트를 직접 실행해 지웁니다. 마이그레이션이 아니어서 자동으로 실행되지 않습니다.

```bash
sqlplus "$DB_USER/$DB_PASSWORD@$DB_URL" @backend/src/main/resources/db/oracle/cleanup/drop_hr_legacy.sql
```

- 스크립트 맨 위 주석에 백업(`expdp`) 예시가 있습니다.
- Spring에도 소문자 `hr_`로 시작하는 테이블(`hr_appointment` 등)이 있습니다. `HR_%` 패턴으로 지우지 말고 이 스크립트의 13개만 지웁니다.

## 7. 화면 구조

```
frontend/src/
├─ api/          서버 호출 (http.ts, 세션 쿠키) + 서버 없는 데모용 (mock.ts)
├─ state/        로그인 상태와 데이터
├─ lib/          커서 인트로 엔진 등
├─ components/   배경, 로그인·인트로, 레이아웃(PC 메뉴·모바일 사이드바), 공통 UI, 사원 CSV 등록
├─ pages/        홈 · 근태휴가 · 근무유형 · 휴일 · 급여 · 전자결재 · 메시지 · 인사정보 · 조직도
│                · 공통코드 · 개인정보 조회 로그 · 설정
└─ styles/global.css   글래스 디자인 전체
```

## 8. 개발 규칙과 문서

- **`AGENTS.md`**: 모든 AI 에이전트의 공통 규칙입니다. 법령 근거 조문 주석, 기준값 하드코딩 금지, 개인정보, 보호 경로, 리뷰 기준이 들어 있습니다. **`CLAUDE.md`**: 작성자(Claude Code) 전용 규칙입니다.
- **`docs/DECISIONS.md`**: 사람이 내린 결정입니다. 작업 전에 먼저 읽습니다.
- **`docs/SPEC.md`**: 기능 명세입니다. **`docs/PROGRESS.md`**: 진행 기록입니다. **`docs/*-design.md`**: 기능별 설계와 미결 사항입니다.
- 이 저장소는 **공개 저장소**입니다. 실존 인물의 데이터, 실제 주민등록번호·연락처, 비밀값을 넣지 않습니다. `.env`는 커밋하지 않습니다.
- 개발은 맥미니 루프가 이슈 단위로 돌립니다.
  - 구현: Claude Code가 맡고, 화면·API만 다루는 `codex-impl` 이슈는 Codex가 맡습니다.
  - 리뷰: Claude가 쓴 PR은 Codex가, Codex가 쓴 PR은 Claude가 리뷰합니다.
  - 리뷰 반영·CI 수정·충돌 해결은 Codex가 합니다.
  - Codex가 손댄 PR은 사람이 승인해야 머지됩니다.

## 9. 실서비스 전에 할 일

- [x] Node 서버 기능(로그인·출퇴근·휴가·결재·메시지)을 Spring으로 옮기고 `server/`를 삭제합니다(#78~#82). 급여명세서는 급여 모듈 전까지 '준비 중'(#81).
- [ ] 예전 Node `HR_` 테이블이 남은 DB는 백업 후 `db/oracle/cleanup/drop_hr_legacy.sql`로 지웁니다(6장).
- [x] Spring에 로그인·세션을 붙입니다(#76, 세션 쿠키 `GHR_SESSION`, `docs/auth-design.md` 8장).
- [ ] 마이그레이션 적용 방식을 정합니다(Flyway 도입 또는 배포 스크립트). 앱 계정과 스키마 소유 계정을 나누고 `grants/`를 적용합니다.
- [ ] 배포 방식을 정합니다. Spring jar(`mvn package`)와 화면 빌드(`frontend/dist`)를 어디서 서비스할지 결정합니다.
- [ ] HTTPS를 적용합니다(Nginx·Caddy 등).
- [ ] 주민등록번호 암호화 키를 비밀 저장소로 관리하고 키 교체 절차를 정합니다(`docs/rrn-design.md`).
- [ ] Oracle 백업 정책을 정하고, 접속기록·개인정보 조회 로그 보관 기간을 확정합니다(`docs/auth-design.md`).
