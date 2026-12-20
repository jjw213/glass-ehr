-- V099 (#255): 내 비밀번호 변경을 접속기록(login_access_log)에 남긴다.
--
--   event_code PASSWORD_CHANGE       비밀번호를 바꿨다(fail_reason 없음).
--   event_code PASSWORD_CHANGE_FAIL  바꾸지 못했다. fail_reason:
--       BAD_PASSWORD      현재 비밀번호가 틀림(로그인 실패 횟수에 넣는다. 이번 실패로 잠기면 locked_yn = Y)
--       LOCKED            로그인 실패로 잠긴 동안 시도
--       POLICY_VIOLATION  새 비밀번호가 규칙(최소 길이·72바이트·아이디와 같음·현재와 같음)에 맞지 않음
-- 비밀번호 원문·해시는 남기지 않는다. 시각·계정·결과만 남긴다(개인정보의 안전성 확보조치 기준, 접속기록).
-- 법인 설정 '비밀번호 최소 길이'(PASSWORD_MIN_LENGTH)는 enter_setting 의 키라 테이블 변경이 없다(키 목록은 코드, V049).
-- 법령 수치 계산 없음. 정규식에 중괄호를 쓰지 않는다(V006).

ALTER TABLE login_access_log DROP CONSTRAINT ck_login_log_event;
ALTER TABLE login_access_log ADD CONSTRAINT ck_login_log_event CHECK (event_code IN ('LOGIN_SUCCESS', 'LOGIN_FAILURE',
    'LOGOUT', 'ENTER_SWITCH', 'PASSWORD_CHANGE', 'PASSWORD_CHANGE_FAIL'));

ALTER TABLE login_access_log DROP CONSTRAINT ck_login_log_reason;
ALTER TABLE login_access_log ADD CONSTRAINT ck_login_log_reason CHECK (
    (event_code = 'LOGIN_FAILURE'
        AND fail_reason IN ('UNKNOWN_USER', 'BAD_PASSWORD', 'LOCKED', 'INACTIVE', 'NO_PASSWORD', 'TENANT_UNAVAILABLE',
            'SSO_REQUIRED', 'SSO_NO_MATCH'))
    OR (event_code = 'PASSWORD_CHANGE_FAIL' AND fail_reason IN ('BAD_PASSWORD', 'LOCKED', 'POLICY_VIOLATION'))
    OR (event_code NOT IN ('LOGIN_FAILURE', 'PASSWORD_CHANGE_FAIL') AND fail_reason IS NULL));

ALTER TABLE login_access_log DROP CONSTRAINT ck_login_log_locked;
ALTER TABLE login_access_log ADD CONSTRAINT ck_login_log_locked CHECK (locked_yn IN ('Y', 'N')
    AND (locked_yn = 'N' OR event_code IN ('LOGIN_FAILURE', 'PASSWORD_CHANGE_FAIL')));
