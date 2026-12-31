import { downloadPost } from './employeeImport';
import { call } from './http';

export interface TransferView {
  confirmNo: number; payDate: string; revision: string;
  sentTotal: number; excludedTotal: number; netTotal: number; byReason: Record<string, number>;
  rows: {
    empId: number; empNo: string; empName: string; bank: string; masked: string; holder: string;
    net: number; reason: string | null; warnings: string[];
  }[];
  history: {
    generation: number; confirmNo: number; createdBy: string; createdAt: string; fileHash: string;
    sentCount: number; excludedCount: number; sentTotal: number; excludedTotal: number; netTotal: number;
  }[];
}

export const payTransfers = {
  preview: (id: number, excluded: number[]) => call<TransferView>('POST', `/pay-runs/${id}/transfers/preview`, excluded),
  export: (id: number, excluded: number[], revision: string, reason: string) =>
    downloadPost(`/pay-runs/${id}/transfers/export`, { excluded, revision, reason }, `pay-transfer-${id}.xlsx`),
};
