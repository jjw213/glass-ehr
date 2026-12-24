import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { Modal, Working } from './index';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

/** 휴대폰 아래 시트: 위쪽 손잡이·제목 줄을 아래로 끌어 닫는다. */
describe('Modal 끌어 닫기', () => {
  let host: HTMLDivElement;
  let root: Root;
  let clock = 0;
  let onClose: ReturnType<typeof vi.fn>;

  beforeEach(() => {
    vi.useFakeTimers();
    clock = 0;
    vi.spyOn(performance, 'now').mockImplementation(() => clock);
    onClose = vi.fn();
    host = document.createElement('div');
    document.body.appendChild(host);
    root = createRoot(host);
    act(() => root.render(<Modal open onClose={onClose} title="새 정책"><p>내용</p></Modal>));
  });
  afterEach(() => {
    act(() => root.unmount());
    host.remove();
    vi.restoreAllMocks();
    vi.useRealTimers();
  });

  const grab = () => host.querySelector('[data-testid="modal-grab"]') as HTMLElement;
  const panel = () => host.querySelector('[role="dialog"]') as HTMLElement;
  const fire = (el: Element, type: string, clientY: number, at: number) => {
    clock = at;
    // jsdom 에는 PointerEvent 가 없어서 MouseEvent 에 포인터 값을 붙여 보낸다
    const ev = new MouseEvent(type, { bubbles: true, clientY });
    Object.defineProperties(ev, { pointerId: { value: 1 }, pointerType: { value: 'touch' } });
    act(() => { el.dispatchEvent(ev); });
  };
  const wait = (ms: number) => act(() => { vi.advanceTimersByTime(ms); });

  it('손잡이를 충분히 아래로 끌면 시트가 따라 내려오고 닫힌다', () => {
    fire(grab(), 'pointerdown', 100, 0);
    fire(grab(), 'pointermove', 180, 300);
    expect(panel().style.transform).toBe('translateY(80px)');
    fire(grab(), 'pointermove', 260, 600);
    fire(grab(), 'pointerup', 260, 600);
    expect(onClose).not.toHaveBeenCalled(); // 내려가는 동작이 끝난 뒤 닫는다
    wait(200);
    expect(onClose).toHaveBeenCalledTimes(1);
  });

  it('조금만 천천히 끌면 제자리로 돌아가고 닫히지 않는다', () => {
    fire(grab(), 'pointerdown', 100, 0);
    fire(grab(), 'pointermove', 140, 500);
    fire(grab(), 'pointerup', 140, 1000);
    wait(500);
    expect(onClose).not.toHaveBeenCalled();
    expect(panel().style.transform).toBe('translateY(0px)');
  });

  it('짧아도 빠르게 튕기면 닫힌다', () => {
    fire(grab(), 'pointerdown', 100, 0);
    fire(grab(), 'pointermove', 150, 40);
    fire(grab(), 'pointerup', 150, 50);
    wait(200);
    expect(onClose).toHaveBeenCalledTimes(1);
  });

  it('위로 끌면 시트가 올라가지 않는다', () => {
    fire(grab(), 'pointerdown', 300, 0);
    fire(grab(), 'pointermove', 100, 300);
    expect(panel().style.transform).toBe('translateY(0px)');
    fire(grab(), 'pointerup', 100, 600);
    wait(500);
    expect(onClose).not.toHaveBeenCalled();
  });

  it('제목 줄을 끌어도 닫힌다', () => {
    const title = host.querySelector('h3') as HTMLElement;
    fire(title, 'pointerdown', 100, 0);
    fire(title, 'pointermove', 250, 500);
    fire(title, 'pointerup', 250, 600);
    wait(200);
    expect(onClose).toHaveBeenCalledTimes(1);
  });

  it('끌기가 취소되면(브라우저가 가져감) 닫지 않고 제자리로', () => {
    fire(grab(), 'pointerdown', 100, 0);
    fire(grab(), 'pointermove', 300, 300);
    fire(grab(), 'pointercancel', 300, 300);
    wait(500);
    expect(onClose).not.toHaveBeenCalled();
    expect(panel().style.transform).toBe('translateY(0px)');
  });

  it('처리 중(locked)이면 끌어도 시트가 내려가지 않고, Esc·바깥 누르기로도 닫히지 않는다', () => {
    act(() => root.render(<Modal open locked onClose={onClose} title="새 정책"><p>내용</p></Modal>));
    fire(grab(), 'pointerdown', 100, 0);
    fire(grab(), 'pointermove', 300, 300);
    fire(grab(), 'pointerup', 300, 300);
    wait(500);
    expect(panel().style.transform).toBe('');
    act(() => { window.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape' })); });
    act(() => { (host.querySelector('.modal') as HTMLElement).click(); });
    expect(onClose).not.toHaveBeenCalled();
  });

  it('내려가는 사이 처리 중이 되면 닫지 않고 제자리로 돌아온다', () => {
    fire(grab(), 'pointerdown', 100, 0);
    fire(grab(), 'pointermove', 300, 300);
    fire(grab(), 'pointerup', 300, 300);
    expect(panel().style.transform).toBe('translateY(100%)');
    act(() => root.render(<Modal open locked onClose={onClose} title="새 정책"><p>내용</p></Modal>));
    wait(200);
    expect(onClose).not.toHaveBeenCalled();
    expect(panel().style.transform).toBe('translateY(0px)');
  });
});

describe('Modal 위치', () => {
  it('테마 루트가 있으면 유리 카드 안에서 열어도 테마 루트 바로 아래에 그린다(카드에 갇히지 않게)', () => {
    const theme = document.createElement('div');
    theme.className = 'theme';
    const card = document.createElement('div');
    card.className = 'glass card';
    theme.appendChild(card);
    document.body.appendChild(theme);
    const root = createRoot(card);
    const onClose = vi.fn();
    act(() => root.render(<Modal open onClose={onClose} title="미리보기"><button>적용</button></Modal>));
    const modal = theme.querySelector(':scope > .modal');
    expect(modal).not.toBeNull();
    expect(card.querySelector('.modal')).toBeNull();
    // 바깥(어두운 막)을 누르면 닫힌다: 포털이어도 이벤트가 그대로 온다
    act(() => { (modal as HTMLElement).click(); });
    expect(onClose).toHaveBeenCalledTimes(1);
    act(() => root.unmount());
    theme.remove();
  });
});

describe('Working', () => {
  it('글자 뒤에 점 세 자리를 두고 상태로 알린다', () => {
    const host = document.createElement('div');
    document.body.appendChild(host);
    const root = createRoot(host);
    act(() => root.render(<Working text="적용 중" />));
    const el = host.querySelector('[role="status"]')!;
    expect(el.textContent).toBe('적용 중...');
    expect(el.querySelectorAll('.working__dots i')).toHaveLength(3);
    expect(el.querySelector('.working__dots')!.getAttribute('aria-hidden')).toBe('true');
    act(() => root.unmount());
    host.remove();
  });
});
