-- #445 입사 시 로그인 계정 자동 만들기·퇴직 시 자동 막기(법인 설정 HR_ACCOUNT_*, 키는 코드라 테이블 변경 없음).
-- auto_created_yn  : 입사 발령 확정·인사정보 신규 등록 때 자동으로 만든 계정이면 Y(계정 관리 화면 '자동으로 만듦').
-- auto_block_code  : 자동으로 막아 둔 이유. BEFORE_HIRE = 입사일 전이라 사용 전(입사일에 자동 사용),
--                    RETIRED = 퇴직으로 막힘(복직·재입사로 재직 상태가 되면 자동 사용). 관리자가 직접 바꾸면 지운다.
-- first_pw_notice_yn: 메일로 첫 비밀번호 안내를 못 해 담당자가 안내해야 하면 Y. 비밀번호가 정해지면(해시 있음) 화면에서 사라진다.
ALTER TABLE app_user ADD (
    auto_created_yn VARCHAR2(1 CHAR) DEFAULT 'N' NOT NULL
        CONSTRAINT ck_app_user_auto_created CHECK (auto_created_yn IN ('Y', 'N')),
    auto_block_code VARCHAR2(20 CHAR)
        CONSTRAINT ck_app_user_auto_block CHECK (auto_block_code IN ('BEFORE_HIRE', 'RETIRED')),
    first_pw_notice_yn VARCHAR2(1 CHAR) DEFAULT 'N' NOT NULL
        CONSTRAINT ck_app_user_first_pw_notice CHECK (first_pw_notice_yn IN ('Y', 'N')),
    retire_keep_yn VARCHAR2(1 CHAR) DEFAULT 'N' NOT NULL
        CONSTRAINT ck_app_user_retire_keep CHECK (retire_keep_yn IN ('Y', 'N'))
);

COMMENT ON COLUMN app_user.auto_created_yn IS '입사 때 자동으로 만든 계정이면 Y(#445)';
COMMENT ON COLUMN app_user.auto_block_code IS '자동으로 막은 이유: BEFORE_HIRE 입사일 전, RETIRED 퇴직(#445)';
COMMENT ON COLUMN app_user.first_pw_notice_yn IS '담당자의 첫 비밀번호 안내가 필요하면 Y(#445)';
COMMENT ON COLUMN app_user.retire_keep_yn IS '퇴직으로 막힌 계정을 관리자가 다시 사용으로 바꿔 퇴직 자동 막기에서 뺐으면 Y(#445)';

-- 담당자에게 보내는 '첫 비밀번호 안내 필요'·'자동 만들기 못 함' 시스템 메시지 종류.
ALTER TABLE msg_message DROP CONSTRAINT ck_msg_message_kind;
ALTER TABLE msg_message ADD CONSTRAINT ck_msg_message_kind
    CHECK (msg_kind IN ('USER', 'SUPPORT_LOGIN_START', 'SUPPORT_LOGIN_END', 'LEAVE_PROMO_REFUSAL',
        'LEAVE_PROMO_REMIND', 'CONTRACT_DELIVERY', 'CONTRACT_DELIVERY_REMIND', 'LEAVE_PROMO_ALERT', 'ACCOUNT_NOTICE'));
