import { act, useState } from 'react';
import { createRoot } from 'react-dom/client';
import { describe, expect, it, vi } from 'vitest';
import { MoneyInput, moneyDigits } from './MoneyInput';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

describe('MoneyInput', () => {
  it('쉼표 위치가 바뀌어도 금액 중간에 이어서 입력한다', () => {
    function Field() {
      const [value, setValue] = useState('123456');
      return <MoneyInput value={value} onChange={setValue} />;
    }
    const host = document.createElement('div');
    const root = createRoot(host);
    try {
      act(() => root.render(<Field />));
      const input = host.querySelector('input')!;
      const insert = (digit: string) => act(() => {
        input.setRangeText(digit, input.selectionStart!, input.selectionEnd!, 'end');
        input.dispatchEvent(new Event('input', { bubbles: true }));
      });
      input.setSelectionRange(2, 2);
      insert('9');
      expect(input.value).toBe('1,293,456');
      expect(input.selectionStart).toBe(4);
      expect(input.selectionEnd).toBe(4);
      insert('0');
      expect(input.value).toBe('12,903,456');
      expect(input.selectionStart).toBe(5);
    } finally {
      act(() => root.unmount());
    }
  });

  it.each([
    ['1000.50', false], ['1,000.50', true], ['-5000', false],
    ['+5000', false], ['5-000', true], ['--5000', true], ['1e3', false],
  ] as const)('%s 입력을 거부하고 이전 금액을 유지한다', (raw, allowNegative) => {
    const host = document.createElement('div');
    const root = createRoot(host);
    const onChange = vi.fn();
    try {
      act(() => root.render(<MoneyInput value={2000} allowNegative={allowNegative} onChange={onChange} />));
      const input = host.querySelector('input')!;
      act(() => {
        Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value')!.set!.call(input, raw);
        input.dispatchEvent(new Event('input', { bubbles: true }));
      });
      expect(onChange).not.toHaveBeenCalled();
      expect(input.value).toBe('2,000');
    } finally {
      act(() => root.unmount());
    }
  });

  it('쉼표를 제거하고 비우기와 허용된 음수 입력을 지원한다', () => {
    expect(moneyDigits('5,000,000')).toBe('5000000');
    expect(moneyDigits('')).toBe('');
    expect(moneyDigits('-', true)).toBe('-');
    expect(moneyDigits('-5,000', true)).toBe('-5000');
  });
});
