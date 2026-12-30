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

/** 입력값에서 숫자(와 맨 앞 '-')만 남긴다. */
export const moneyDigits = (raw: string, allowNegative = false) => {
  const neg = allowNegative && raw.trim().startsWith('-');
  const d = raw.replace(/[^0-9]/g, '');
  return neg ? `-${d}` : d;
};

type Props = Omit<InputHTMLAttributes<HTMLInputElement>, 'value' | 'onChange' | 'type' | 'inputMode'> & {
  value: string | number | null | undefined;
  onChange: (digits: string) => void;
  allowNegative?: boolean;
};

export function MoneyInput({ value, onChange, allowNegative, className, placeholder, ...rest }: Props) {
  const raw = value == null ? '' : String(value);
  return (
    <input {...rest} type="text" inputMode="numeric" autoComplete="off" className={className ?? 'input num'}
      placeholder={placeholder != null && /^-?\d+$/.test(placeholder) ? withCommas(placeholder) : placeholder}
      value={raw === '' || raw === '-' ? raw : withCommas(moneyDigits(raw, allowNegative))}
      onChange={(e) => onChange(moneyDigits(e.target.value, allowNegative))} />
  );
}
