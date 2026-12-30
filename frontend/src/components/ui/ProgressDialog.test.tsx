import { act } from 'react';
import { createRoot } from 'react-dom/client';
import { expect, it, vi } from 'vitest';
import css from '../../styles/global.css?raw';
import { ProgressDialog } from './ProgressDialog';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

it.each(['day', 'night'])('390px %s 테마 안에서 진행률을 읽고 키보드로 접고 다시 연다', (mode) => {
  const theme = document.createElement('div');
  theme.className = `theme ${mode}`;
  theme.style.width = '390px';
  const host = document.createElement('div');
  theme.appendChild(host);
  document.body.appendChild(theme);
  const root = createRoot(host);
  const dismiss = vi.fn();
  try {
    act(() => root.render(<ProgressDialog title="급여 확정" onDismiss={dismiss}
      progress={{ step: '확정', processed: 1, total: 4, status: 'RUNNING', error: null }} />));
    const dialog = () => theme.querySelector('[role="dialog"]');
    expect(dialog()?.querySelector('[aria-live="polite"]')?.textContent).toContain('25%');
    expect(document.activeElement).toBe(dialog()?.querySelector('button'));
    act(() => { window.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape' })); });
    expect(dialog()).toBeNull();
    expect(dismiss).not.toHaveBeenCalled();
    act(() => host.querySelector('button')!.click());
    expect(dialog()?.querySelector('progress')?.value).toBe(25);
    const mobile = css.slice(css.indexOf('@media (max-width: 899px)'));
    expect(mobile).toContain('.modal:has(.job-progress) { place-items: center;');
    expect(mobile).toContain('.job-progress progress { width: 100%; min-width: 0;');
    expect(mobile).toContain('.job-progress { overflow-wrap: anywhere;');
  } finally {
    act(() => root.unmount());
    theme.remove();
  }
});
