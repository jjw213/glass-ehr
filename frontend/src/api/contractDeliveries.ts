/**
 * 근로계약서 전자 교부·직원 확인 API (#296). 백엔드: ContractEDeliveryController, 응답은 ContractEDeliveryService.DeliveryView.
 * 직원이 '내용을 확인했습니다'를 누른 날이 서면 교부일(근로기준법 제17조 제2항)로 기록된다. 사원은 서버가 세션에서 꺼낸다.
 */
import { call } from './http';
import { download, type DownloadedFile } from './employeeImport';

export type DeliveryStatus = 'PENDING' | 'CONFIRMED' | 'VOID';

export interface ContractDelivery {
  deliveryId: number; contractId: number; empId: number; empNo: string | null; empName: string | null;
  contractDate: string | null; startDate: string | null; endDate: string | null; issueId: number; docSha256: string;
  status: DeliveryStatus; deliveredAt: string; deliveredBy: string; remindCount: number; lastNotifiedAt: string;
  firstViewedAt: string | null; confirmMethod: string | null; confirmedAt: string | null; confirmIp: string | null;
  confirmDevice: string | null; writtenDeliveredDate: string | null;
}

export interface DeliveryIntegrity {
  deliveryId: number; docSha256: string; currentSha256: string; confirmSha256: string | null; matches: boolean;
}

export const DELIVERY_STATUS_LABEL: Record<DeliveryStatus, string> = {
  PENDING: '확인 대기', CONFIRMED: '확인 완료', VOID: '무효(계약 수정)',
};

/** 근로계약 한 건 중 교부 화면에 필요한 값(백엔드 ContractDtos.ContractView 일부). */
export interface ContractBrief {
  contractId: number; contractDate: string; startDate: string; endDate: string | null; writtenDeliveredDate: string | null;
}

export interface ContractDeliveryApi {
  /** 관리자(EMP_READ_ALL): 사원의 근로계약 이력 */
  contracts(empId: number): Promise<ContractBrief[]>;
  mine(): Promise<ContractDelivery[]>;
  myPdf(deliveryId: number): Promise<DownloadedFile>;
  confirm(deliveryId: number): Promise<ContractDelivery>;
  /** 관리자(EMP_WRITE): 전자 교부 */
  deliver(contractId: number): Promise<ContractDelivery>;
  /** 관리자(EMP_READ_ALL) */
  ofEmployee(empId: number): Promise<ContractDelivery[]>;
  pending(): Promise<ContractDelivery[]>;
  integrity(deliveryId: number): Promise<DeliveryIntegrity>;
}

export const httpContractDeliveryApi: ContractDeliveryApi = {
  contracts: (empId) => call('GET', `/employees/${empId}/contracts`),
  mine: () => call('GET', '/me/contract-deliveries'),
  myPdf: (id) => download(`/me/contract-deliveries/${id}/pdf`, `근로계약서-${id}.pdf`),
  confirm: (id) => call('POST', `/me/contract-deliveries/${id}/confirm`),
  deliver: (contractId) => call('POST', `/contracts/${contractId}/e-delivery`),
  ofEmployee: (empId) => call('GET', `/employees/${empId}/contract-deliveries`),
  pending: () => call('GET', '/contract-deliveries/pending'),
  integrity: (id) => call('GET', `/contract-deliveries/${id}/integrity`),
};

/** 데모(VITE_API=mock): 교부 기록이 없는 상태. */
export function createMockContractDeliveryApi(): ContractDeliveryApi {
  const none = async () => { throw new Error('데모 모드에서는 근로계약서 전자 교부를 지원하지 않아요'); };
  return {
    contracts: async () => [], mine: async () => [], myPdf: none, confirm: none, deliver: none,
    ofEmployee: async () => [], pending: async () => [], integrity: none,
  };
}

export const contractDeliveryApi: ContractDeliveryApi =
  import.meta.env.VITE_API === 'mock' ? createMockContractDeliveryApi() : httpContractDeliveryApi;
