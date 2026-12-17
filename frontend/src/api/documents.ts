/**
 * 문서 양식 엔진 발급 API (#221·#222). 백엔드: DocumentController (Spring), 응답은 DocumentDtos.IssueView 와 같다.
 * 사원 셀프 발급(재직·경력증명서): 사원은 서버가 세션 계정에서 꺼낸다(요청으로 보내지 않는다).
 * PDF 는 발급할 때 서버가 만들어 보관하고, 내려받기는 개인정보 조회 로그를 남긴다(설계 6.3).
 */
import { call } from './http';
import { download, type DownloadedFile } from './employeeImport';

/** 사원이 직접 발급받을 수 있는 문서 종류(백엔드 DocKind.selfIssue). */
export type SelfIssueKind = 'EMPLOYMENT_CERT' | 'CAREER_CERT';
export const SELF_ISSUE_KINDS: SelfIssueKind[] = ['EMPLOYMENT_CERT', 'CAREER_CERT'];
export const SELF_ISSUE_LABEL: Record<SelfIssueKind, string> = { EMPLOYMENT_CERT: '재직증명서', CAREER_CERT: '경력증명서' };

/** 용도 고르기 목록. '직접 입력'을 고르면 입력란이 열린다. */
export const PURPOSES = ['금융기관 제출', '관공서 제출', '회사 제출', '학교 제출', '비자 발급'] as const;
export const PURPOSE_OTHER = '직접 입력';

export interface DocIssue {
  issueId: number; docNo: string; templateId: number; versionId: number; kind: string; kindLabel: string;
  empId: number; empNo: string; empName: string; purpose: string | null; sha256: string; issuedBy: string; issuedAt: string;
}

export interface DocumentApi {
  selfIssue(kind: SelfIssueKind, purpose: string): Promise<DocIssue>;
  myIssues(): Promise<DocIssue[]>;
  myPdf(issueId: number): Promise<DownloadedFile>;
  /** 인사 담당자 내려받기(EMP_READ_ALL). 퇴직 처리의 사용증명서 PDF 에 쓴다. */
  issuePdf(issueId: number): Promise<DownloadedFile>;
}

export const httpDocumentApi: DocumentApi = {
  selfIssue: (kind, purpose) => call('POST', '/document-issues/mine', { kind, purpose }),
  myIssues: () => call('GET', '/document-issues/mine'),
  myPdf: (id) => download(`/document-issues/mine/${id}/pdf`, `document-${id}.pdf`),
  issuePdf: (id) => download(`/document-issues/${id}/pdf`, `document-${id}.pdf`),
};

/** 용도 검사. 문제가 없으면 null. */
export function validatePurpose(purpose: string): string | null {
  const p = purpose.trim();
  if (!p) return '용도를 골라 주세요';
  if (p.length > 200) return '용도는 200자까지예요';
  return null;
}

/** 데모(VITE_API=mock)용: 서버 없이 발급 기록만 흉내 낸다. PDF 는 안내 문구 파일. */
export function createMockDocumentApi(): DocumentApi {
  const issues: DocIssue[] = [];
  const file = (i: DocIssue): DownloadedFile => ({
    blob: new Blob([`데모 모드에서는 PDF를 만들지 않아요 (${i.docNo})`], { type: 'text/plain' }),
    filename: `${i.kindLabel}-${i.docNo}.txt`,
  });
  const find = async (id: number) => {
    const i = issues.find((x) => x.issueId === id);
    if (!i) throw new Error('발급 기록이 없어요');
    return file(i);
  };
  return {
    async selfIssue(kind, purpose) {
      const n = issues.length + 1;
      const i: DocIssue = {
        issueId: n, docNo: `DOC-DEMO-${String(n).padStart(4, '0')}`, templateId: 1, versionId: 1, kind,
        kindLabel: SELF_ISSUE_LABEL[kind], empId: 1, empNo: 'DEMO-001', empName: '데모사원', purpose: purpose.trim(),
        sha256: '0'.repeat(64), issuedBy: 'demo', issuedAt: new Date().toISOString(),
      };
      issues.unshift(i);
      return i;
    },
    myIssues: async () => [...issues],
    myPdf: find,
    issuePdf: find,
  };
}

export const documentApi: DocumentApi = import.meta.env.VITE_API === 'mock' ? createMockDocumentApi() : httpDocumentApi;
