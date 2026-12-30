/**
 * 금액 입력칸 공통 부품(2026-12-30). 칠 때부터 쉼표로 보여 주고(5,000,000), 부모에는 숫자만 든 문자열('5000000')을 넘긴다.
 * 비우면 ''. allowNegative 면 맨 앞 '-' 를 받는다. 금액은 원 단위 정수만(소수점 없음).
 */
import type { InputHTMLAttributes } from 'react';

/** 숫자 문자열 → 쉼표 표시. 숫자가 아니면 그대로. */
export const withCommas = (digits: string) => {
  const neg = digits.startsWith('-');
  const body = (neg ? digits.slice(1) : digits).replace(/^0+(?=\d)/, '');
  return (neg ? '-' : '') + body.replace(/\B(?=(\d{3})+(?!\d))/g, ',');
};

/** 표시용 쉼표만 제거한다. 잘못된 입력(null)은 지우기('')와 구분한다. */
export const moneyDigits = (raw: string, allowNegative = false) => {
  const digits = raw.trim().replace(/,/g, '');
  const pattern = allowNegative ? /^-?\d*$/ : /^\d*$/;
  return pattern.test(digits) ? digits : null;
};

type Props = Omit<InputHTMLAttributes<HTMLInputElement>, 'value' | 'onChange' | 'type' | 'inputMode'> & {
  value: string | number | null | undefined;
  onChange: (digits: string) => void;
  allowNegative?: boolean;
};

export function MoneyInput({ value, onChange, allowNegative, className, placeholder, ...rest }: Props) {
  const raw = value == null ? '' : String(value);
  const digits = moneyDigits(raw, allowNegative);
  return (
    <input {...rest} type="text" inputMode="numeric" autoComplete="off" className={className ?? 'input num'}
      placeholder={placeholder != null && /^-?\d+$/.test(placeholder) ? withCommas(placeholder) : placeholder}
      value={digits === null ? raw : withCommas(digits)}
      onChange={(e) => {
        const input = e.currentTarget;
        const next = moneyDigits(input.value, allowNegative);
        if (next === null) return;

        const formatted = withCommas(next);
        if (formatted !== input.value) {
          // 앞자리 0이 생략되는 경우까지 반영해 같은 숫자 뒤에 커서를 둔다.
          const before = input.value.slice(0, input.selectionStart ?? input.value.length);
          const removedZeros = next.length - formatted.replace(/,/g, '').length;
          let remaining = before.replace(/\D/g, '').length - removedZeros;
          let caret = before.includes('-') ? 1 : 0;
          while (remaining > 0 && caret < formatted.length) {
            if (formatted[caret] !== ',') remaining--;
            caret++;
          }
          input.value = formatted;
          input.setSelectionRange(caret, caret);
        }
        onChange(next);
      }} />
  );
}
