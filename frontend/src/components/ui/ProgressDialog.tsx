import { useEffect, useRef, useState } from 'react';
import { Actions, Modal } from './index';

export interface Progress {
  step: string;
  processed: number;
  total: number;
  status: 'RUNNING' | 'DONE' | 'FAILED';
  error: string | null;
}

export function ProgressDialog({ title, progress, onDismiss }: {
  title: string; progress: Progress; onDismiss: () => void;
}) {
  const [minimized, setMinimized] = useState(false);
  const { status, step, total, processed, error } = progress;
  const done = status === 'DONE';
  const running = status === 'RUNNING';
  const percent = done ? 100 : total ? Math.floor(processed * 100 / total) : 0;
  const label = done ? '완료했어요' : running
    ? total ? `${total}명 중 ${processed}명 ${step} 중` : `${step} 준비 중`
    : error || '작업에 실패했어요';
  const dismiss = useRef(onDismiss);
  useEffect(() => { dismiss.current = onDismiss; }, [onDismiss]);
  useEffect(() => {
    if (!done) return;
    const timer = window.setTimeout(() => dismiss.current(), 3000);
    return () => window.clearTimeout(timer);
  }, [done]);

  if (minimized && running) {
    return <Actions><button type="button" autoFocus className="glass pill" onClick={() => setMinimized(false)}>
      <span aria-live="polite">{title} 중 {percent}%</span>
    </button></Actions>;
  }
  const close = () => running ? setMinimized(true) : onDismiss();
  return (
    <Modal open title={title} onClose={close}>
      <div className="form-stack job-progress">
        <div aria-live="polite" aria-atomic="true">{label} · {percent}%</div>
        <progress aria-label={title} max={100} value={percent} />
        <Actions>
          <button autoFocus type="button" className="btn btn--primary" onClick={close}
            onKeyDown={(event) => { if (event.key === 'Tab') event.preventDefault(); }}>
            {running ? '접기' : done ? '바로 닫기' : '닫기'}
          </button>
        </Actions>
      </div>
    </Modal>
  );
}
