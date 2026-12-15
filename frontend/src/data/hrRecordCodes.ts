/**
 * 데모(VITE_API=mock)용 인사기록카드 공통코드 시드(#292). 백엔드 V094__hr_family_education_license.sql 의
 * common_code_group·common_code 와 같게 유지한다. V007 비교 테스트 대상 밖이라 CODES 와 따로 두고 데모 코드 API 가 합친다.
 * 네 그룹은 관리자가 코드를 추가·삭제할 수 있는 그룹이라 코드는 기본 코드(system)가 아니다.
 */
import type { Code, CodeGroup } from '../api/codes';

const g = (groupCode: string, name: string, description: string, sortOrder: number): CodeGroup =>
  ({ groupCode, name, description, sortOrder, active: true, system: true, editPage: null });
const c = (groupCode: string, code: string, name: string, sortOrder: number, description: string | null = null): Code =>
  ({ groupCode, code, name, description, sortOrder, active: true, system: false, sysType: null });

export const HR_RECORD_GROUPS: CodeGroup[] = [
  g('FAMILY_RELATION', '가족 관계', '인사기록카드 가족 정보의 관계. 관리자가 코드를 추가·삭제할 수 있다', 80),
  g('SCHOOL_TYPE', '학교 구분', '학력 정보의 학교 종류. 관리자가 코드를 추가·삭제할 수 있다', 81),
  g('GRADUATION_TYPE', '졸업 구분', '학력 정보의 졸업(수료) 여부 구분. 관리자가 코드를 추가·삭제할 수 있다', 82),
  g('LICENSE_TYPE', '자격 종류', '자격·면허 정보의 대분류. 관리자가 코드를 추가·삭제할 수 있다', 83),
];

export const HR_RECORD_CODES: Code[] = [
  c('FAMILY_RELATION', 'SPOUSE', '배우자', 10, '법률혼 배우자'),
  c('FAMILY_RELATION', 'FATHER', '부', 20, '직계 존속(부)'),
  c('FAMILY_RELATION', 'MOTHER', '모', 30, '직계 존속(모)'),
  c('FAMILY_RELATION', 'CHILD', '자녀', 40, '직계 비속(자녀)'),
  c('FAMILY_RELATION', 'SIBLING', '형제자매', 50, '형제자매'),
  c('FAMILY_RELATION', 'PARENT', '부모', 60, '그 밖의 직계 존속'),
  c('FAMILY_RELATION', 'OTHER', '기타', 70, '위 구분에 없는 관계. 비고에 적는다'),

  c('SCHOOL_TYPE', 'ELEMENTARY', '초등학교', 10),
  c('SCHOOL_TYPE', 'MIDDLE', '중학교', 20),
  c('SCHOOL_TYPE', 'HIGH', '고등학교', 30),
  c('SCHOOL_TYPE', 'UNIVERSITY', '대학교', 40, '4년제 대학'),
  c('SCHOOL_TYPE', 'JUNIOR_COLLEGE', '전문대학교', 50, '2~3년제 대학'),
  c('SCHOOL_TYPE', 'GRADUATE_SCHOOL', '대학원', 60, '일반대학원·전문대학원'),
  c('SCHOOL_TYPE', 'ABROAD', '해외 학교', 70, '국내에 없는 학교'),
  c('SCHOOL_TYPE', 'OTHER', '기타', 80, '위 구분에 없는 학교'),

  c('GRADUATION_TYPE', 'GRADUATED', '졸업', 10),
  c('GRADUATION_TYPE', 'EXPECTED', '졸업 예정', 20, '재학 중. 졸업 연월은 비운다'),
  c('GRADUATION_TYPE', 'COMPLETED', '수료', 30, '과정 수료(졸업 아님)'),
  c('GRADUATION_TYPE', 'WITHDRAWN', '중퇴', 40, '중퇴. 졸업 연월 대신 마지막 연월을 넣는다'),
  c('GRADUATION_TYPE', 'OTHER', '기타', 50, '위 구분에 없는 경우'),

  c('LICENSE_TYPE', 'NATIONAL_TECHNICAL', '국가기술자격', 10, '기사·산업기사·기능장 등'),
  c('LICENSE_TYPE', 'NATIONAL_OFFICIAL', '국가공인자격', 20, '국가공인 민간자격'),
  c('LICENSE_TYPE', 'LICENSE', '면허', 30, '운전면허 등 행정에 허가는 받는 것'),
  c('LICENSE_TYPE', 'LANGUAGE', '어학', 40, '어학 자격'),
  c('LICENSE_TYPE', 'ETC', '기타', 50, '위 구분에 없는 자격'),
];