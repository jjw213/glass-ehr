import { act, useState } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { FormulaApi, FormulaTestRequest, FormulaUnit, FormulaVariableInfo } from '../api/formulas';
import { ApiError } from '../api/types';
import { FormulaEditor } from './FormulaEditor';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const flush = () => act(async () => { for (let i = 0; i < 3; i++) await new Promise((r) => setTimeout(r, 0)); });

const WORKED: FormulaVariableInfo = { name: 'WORKED_MIN', unit: 'MINUTE', unitLabel: '분' };
const WORK_DAYS: FormulaVariableInfo = { name: 'WORK_DAYS', unit: 'DAY', unitLabel: '일' };
const HOURLY: FormulaVariableInfo = { name: 'ORDINARY_HOURLY_WAGE', unit: 'WON', unitLabel: '원' };

function fakeApi(test: FormulaApi['test']): FormulaApi {
  return {
    variables: vi.fn(async () => ({ variables: [WORKED, WORK_DAYS, HOURLY], dynamicPrefixes: ['INPUT_', 'ITEM_'] })),
    test: vi.fn(test),
  };
}

/** 서버 대신: 'BAD' 가 들어가면 문법 오류, 아니면 식에 나온 변수를 돌려준다. */
const okTest: FormulaApi['test'] = async (req: FormulaTestRequest) => {
  if (req.formula.includes('BAD')) throw new ApiError(400, '식이 끝나지 않았어요 (1줄 5칸)', 'SYNTAX');
  const variables = [WORKED, WORK_DAYS, HOURLY].filter((v) => req.formula.includes(v.name));
  return {
    variables,
    result: req.sample ? { value: '15000', variables: req.sample, steps: [{ expression: 'WORKED_MIN / 60', value: '1.5' }] } : null,
  };
};

function Harness({ api, initial = '', unit }: { api: FormulaApi; initial?: string; unit?: FormulaUnit }) {
  const [v, setV] = useState(initial);
  return (
    <>
      <FormulaEditor api={api} value={v} onChange={setV} unit={unit} debounceMs={0}
        extraVariables={[{ name: 'INPUT_RATE', unit: 'ITEM', unitLabel: '항목 단위' }]} />
      <output data-testid="value">{v}</output>
    </>
  );
}

function typeInto(el: HTMLTextAreaElement | HTMLInputElement, text: string) {
  const proto = el instanceof HTMLTextAreaElement ? HTMLTextAreaElement.prototype : HTMLInputElement.prototype;
  Object.getOwnPropertyDescriptor(proto, 'value')!.set!.call(el, text);
  el.dispatchEvent(new Event('input', { bubbles: true }));
}
const key = (el: HTMLElement, k: string) =>
  el.dispatchEvent(new KeyboardEvent('keydown', { key: k, bubbles: true, cancelable: true }));

describe('FormulaEditor (#215)', () => {
  let host: HTMLDivElement;
  let root: Root;
  beforeEach(() => { host = document.createElement('div'); document.body.appendChild(host); root = createRoot(host); });
  afterEach(() => { act(() => root.unmount()); host.remove(); });

  const area = () => host.querySelector('textarea')!;
  const options = () => [...host.querySelectorAll('[role="option"]')].map((o) => o.querySelector('code')!.textContent);
  const value = () => host.querySelector('[data-testid="value"]')!.textContent;

  it('이름 조각을 치면 변수·함수를 자동완성하고 Enter 로 넣는다', async () => {
    const api = fakeApi(okTest);
    await act(async () => root.render(<Harness api={api} />));
    await flush();
    await act(async () => typeInto(area(), 'WO'));
    expect(options()).toEqual(['WORKED_MIN', 'WORK_DAYS']);
    await act(async () => { key(area(), 'ArrowDown'); });
    expect(host.querySelector('[aria-selected="true"] code')!.textContent).toBe('WORK_DAYS');
    await act(async () => { key(area(), 'Enter'); });
    expect(value()).toBe('WORK_DAYS');
    expect(host.querySelector('[role="listbox"]')).toBeNull();
  });

  it('함수는 여는 괄호까지, 쓰는 쪽이 준 INPUT_ 변수도 후보에 나온다', async () => {
    const api = fakeApi(okTest);
    await act(async () => root.render(<Harness api={api} />));
    await flush();
    await act(async () => typeInto(area(), 'ro'));
    expect(options()).toEqual(['round']);
    await act(async () => { key(area(), 'Tab'); });
    expect(value()).toBe('round(');
    await act(async () => typeInto(area(), 'round(IN'));
    expect(options()).toEqual(['INPUT_RATE']);
    await act(async () => { key(area(), 'Escape'); });
    expect(host.querySelector('[role="listbox"]')).toBeNull();
  });

  it('입력을 멈추면 서버 검증 오류(줄·칸)를 바로 보여 준다', async () => {
    const api = fakeApi(okTest);
    await act(async () => root.render(<Harness api={api} />));
    await flush();
    await act(async () => typeInto(area(), 'BAD +'));
    await flush();
    expect(host.querySelector('[role="alert"]')!.textContent).toBe('식이 끝나지 않았어요 (1줄 5칸)');
    expect(api.test).toHaveBeenLastCalledWith({ formula: 'BAD +', unit: 'WON' });
    expect(host.textContent).not.toContain('미리 계산');
    await act(async () => typeInto(area(), 'WORKED_MIN * 2'));
    await flush();
    expect(host.textContent).toContain('식이 올바라요');
    expect(host.querySelector('[role="alert"]')).toBeNull();
  });

  it('예시 사원 값을 넣어 미리 계산하면 결과와 단계별 값을 보여 준다', async () => {
    const api = fakeApi(okTest);
    await act(async () => root.render(<Harness api={api} initial="round(WORKED_MIN / 60 * 10000, 0)" />));
    await flush();
    const run = () => [...host.querySelectorAll('button')].find((b) => b.textContent === '미리 계산')!;
    const input = host.querySelector<HTMLInputElement>('input[aria-label="WORKED_MIN"]')!;
    expect(host.textContent).toContain('WORKED_MIN (분)');
    expect(run().disabled).toBe(true);
    await act(async () => typeInto(input, '9o'));
    expect(host.textContent).toContain('숫자로 적어 주세요');
    expect(run().disabled).toBe(true);
    await act(async () => typeInto(input, '90'));
    expect(run().disabled).toBe(false);
    await act(async () => { run().click(); });
    await flush();
    expect(api.test).toHaveBeenLastCalledWith({ formula: 'round(WORKED_MIN / 60 * 10000, 0)', unit: 'WON', sample: { WORKED_MIN: '90' } });
    expect(host.querySelector('.formula-editor__result strong')!.textContent).toBe('15,000원');
    expect(host.querySelector('.formula-editor__steps')!.textContent).toContain('WORKED_MIN / 60 = 1.5');
  });

  it('미리 계산이 실패하면(실행 중 0 나누기 등) 오류를 보여 준다', async () => {
    const api = fakeApi(async (req) => {
      if (req.sample) throw new ApiError(400, '0으로 나누었습니다', 'DIVISION_BY_ZERO');
      return { variables: [WORK_DAYS], result: null };
    });
    await act(async () => root.render(<Harness api={api} unit="DAY" initial="10 / WORK_DAYS" />));
    await flush();
    await act(async () => typeInto(host.querySelector<HTMLInputElement>('input[aria-label="WORK_DAYS"]')!, '0'));
    await act(async () => { [...host.querySelectorAll('button')].find((b) => b.textContent === '미리 계산')!.click(); });
    await flush();
    expect(host.querySelector('[role="alert"]')!.textContent).toBe('0으로 나누었습니다');
    expect(api.test).toHaveBeenLastCalledWith(expect.objectContaining({ unit: 'DAY' }));
  });

  it('미리 계산 중 식이 바뀌면 이전 식의 응답을 표시하지 않는다', async () => {
    let finishRun!: (result: Awaited<ReturnType<FormulaApi['test']>>) => void;
    const api = fakeApi(async (req) => {
      if (!req.sample) return okTest(req);
      return new Promise((resolve) => { finishRun = resolve; });
    });
    await act(async () => root.render(<Harness api={api} initial="WORKED_MIN" />));
    await flush();
    await act(async () => typeInto(host.querySelector<HTMLInputElement>('input[aria-label="WORKED_MIN"]')!, '90'));
    await act(async () => { [...host.querySelectorAll('button')].find((b) => b.textContent === '미리 계산')!.click(); });

    await act(async () => typeInto(area(), 'WORK_DAYS'));
    await act(async () => finishRun({
      variables: [WORKED],
      result: { value: '15000', variables: { WORKED_MIN: '90' }, steps: [] },
    }));
    await flush();

    expect(host.querySelector('.formula-editor__result')).toBeNull();
    expect(host.textContent).not.toContain('15,000원');
  });
});
