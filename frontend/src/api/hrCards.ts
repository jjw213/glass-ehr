/**
 * 인사기록카드 PDF 출력 (#295). 백엔드: HrCardController.
 * 양식은 문서 양식 화면의 '인사기록카드'(HR_CARD)를 쓴다. 주민등록번호는 기본 마스킹이고, rrnFull 은 서버가
 * 인사·급여 담당자만 허용하며 사원마다 조회 로그를 남긴다. 출력할 때마다 서버가 출력 기록(누가·누구를·언제)을 남긴다.
 */
import { download, downloadPost, type DownloadedFile } from './employeeImport';

/** MERGED: 여러 명을 한 PDF 로, ZIP: 사원마다 PDF 한 개를 묶은 ZIP. */
export type HrCardOutput = 'MERGED' | 'ZIP';

export interface HrCardApi {
  printOne(empId: number, rrnFull: boolean): Promise<DownloadedFile>;
  printMany(empIds: number[], output: HrCardOutput, rrnFull: boolean): Promise<DownloadedFile>;
}

/** 서버가 한 번에 받는 최대 인원(HrCardService.MAX_BATCH 와 같게). */
export const HR_CARD_MAX_BATCH = 300;

export const httpHrCardApi: HrCardApi = {
  printOne: (empId, rrnFull) => download(`/employees/${empId}/hr-card?rrnFull=${rrnFull}`, `hr-card-${empId}.pdf`),
  printMany: (empIds, output, rrnFull) =>
    downloadPost('/hr-cards/print', { empIds, output, rrnFull }, output === 'ZIP' ? 'hr-cards.zip' : 'hr-cards.pdf'),
};
