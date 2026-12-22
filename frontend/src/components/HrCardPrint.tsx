import { useState } from 'react';
import { LuPrinter } from 'react-icons/lu';
import { Actions, Modal } from './ui';
import { saveFile, type DownloadedFile } from '../api/employeeImport';
import { HR_CARD_MAX_BATCH, type HrCardApi, type HrCardOutput } from '../api/hrCards';

const errText = (e: unknown, fallback: string) => (e instanceof Error ? e.message : fallback);

/**
 * 인사기록카드 PDF 출력 창 (#295). empIds 가 한 명이면 그 사람 PDF, 여러 명이면 한 PDF 또는 ZIP.
 * 주민등록번호 전체 표시는 canRevealRrn(인사·급여 담당)일 때만 고를 수 있고, 서버가 다시 검사하며 조회 로그를 남긴다.
 */
export function HrCardPrintDialog({ api, empIds, canRevealRrn, open, onClose, toast, save = saveFile }: {
  api: HrCardApi; empIds: number[]; canRevealRrn: boolean; open: boolean; onClose: () => void;
  toast: (text: string) => void; save?: (f: DownloadedFile) => void;
}) {
  const [rrnFull, setRrnFull] = useState(false);
  const [output, setOutput] = useState<HrCardOutput>('MERGED');
  const [busy, setBusy] = useState(false);
  const many = empIds.length > 1;
  const tooMany = empIds.length > HR_CARD_MAX_BATCH;

  const run = async () => {
    setBusy(true);
    try {
      const full = canRevealRrn && rrnFull;
      save(many ? await api.printMany(empIds, output, full) : await api.printOne(empIds[0], full));
      toast(many ? `${empIds.length}명의 인사기록카드를 출력했어요` : '인사기록카드를 출력했어요');
      onClose();
    } catch (e) {
      toast(errText(e, '인사기록카드를 출력하지 못했어요'));
    } finally {
      setBusy(false);
    }
  };

  return (
    <Modal open={open} onClose={onClose} title={many ? `인사기록카드 일괄 출력 (${empIds.length}명)` : '인사기록카드 출력'}>
      <div className="form-stack">
        {many && (
          <fieldset className="field">
            <legend>출력 형식</legend>
            <label><input type="radio" name="hr-card-output" checked={output === 'MERGED'} onChange={() => setOutput('MERGED')} /> 한 PDF 로 합치기</label>
            <label><input type="radio" name="hr-card-output" checked={output === 'ZIP'} onChange={() => setOutput('ZIP')} /> 사원별 PDF (ZIP)</label>
          </fieldset>
        )}
        {canRevealRrn ? (
          <label><input type="checkbox" checked={rrnFull} onChange={(e) => setRrnFull(e.target.checked)} /> 주민등록번호 전체 표시 (조회 기록이 남아요)</label>
        ) : (
          <p className="muted sm">주민등록번호는 가려서 출력해요.</p>
        )}
        {tooMany && <p className="badge badge--red" role="alert">한 번에 {HR_CARD_MAX_BATCH}명까지 출력할 수 있어요. 검색 조건을 좁혀 주세요.</p>}
        <p className="muted sm">출력할 때마다 누가·누구를·언제 출력했는지 기록돼요. 양식은 문서 양식 화면의 '인사기록카드'에서 고칠 수 있어요.</p>
        <Actions primary={
          <button type="button" className="btn btn--primary" onClick={() => void run()} disabled={busy || tooMany || empIds.length === 0}>
            <LuPrinter /> {busy ? '만드는 중…' : 'PDF 출력'}
          </button>
        }>
          <button type="button" className="glass pill" onClick={onClose}>취소</button>
        </Actions>
      </div>
    </Modal>
  );
}
