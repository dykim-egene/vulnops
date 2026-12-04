import { act, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { beforeAll, describe, expect, it, vi } from 'vitest';
import RichTextEditor from './RichTextEditor';

// jsdom에는 레이아웃 API가 없다 — ProseMirror 선택 영역 스크롤용 최소 대체
beforeAll(() => {
  const rect = { x: 0, y: 0, top: 0, left: 0, right: 0, bottom: 0, width: 0, height: 0, toJSON: () => ({}) };
  const rects = Object.assign([], { item: () => null }) as unknown as DOMRectList;
  Range.prototype.getClientRects = () => rects;
  Range.prototype.getBoundingClientRect = () => rect as DOMRect;
  Element.prototype.getClientRects = () => rects;
  document.elementFromPoint = () => null;
});

const content = (container: HTMLElement) => container.querySelector('.ProseMirror') as HTMLElement;

describe('RichTextEditor (P-08 §6.5)', () => {
  it('허용 밖 요소·속성(script, img·base64, on*, javascript: 링크)은 스키마로 제거되고 글자는 남는다', () => {
    const dirty =
      '<p onclick="alert(1)">조치<script>alert(2)</script><img src="data:image/png;base64,AAAA">' +
      '<a href="javascript:alert(3)">링크</a> <a href="https://example.com">안전</a></p>';
    const { container } = render(<RichTextEditor id="body" value={dirty} onChange={vi.fn()} />);
    const dom = content(container);
    expect(dom.textContent).toContain('조치');
    expect(dom.textContent).toContain('링크');
    expect(dom.querySelector('script, img, [onclick]')).toBeNull();
    expect(dom.innerHTML).not.toContain('javascript:');
    const safe = dom.querySelector('a[href="https://example.com"]');
    expect(safe?.getAttribute('rel')).toBe('noopener noreferrer nofollow');
  });

  it('툴바 서식 변경은 디바운스 후 HTML 문자열로 폼에 반영된다', async () => {
    const onChange = vi.fn();
    render(<RichTextEditor id="body" value="<p>조치 방법</p>" onChange={onChange} />);
    fireEvent.click(screen.getByRole('button', { name: '제목 2' }));
    expect(onChange).not.toHaveBeenCalled();
    await waitFor(() => expect(onChange).toHaveBeenCalledWith('<h2>조치 방법</h2>'));
    expect(screen.getByRole('button', { name: '제목 2' })).toHaveAttribute('aria-pressed', 'true');
  });

  it('외부에서 바뀐 값(Client Script setValue)은 편집기에 반영되고 onChange를 다시 부르지 않는다', async () => {
    const onChange = vi.fn();
    const { container, rerender } = render(<RichTextEditor id="body" value="<p>처음</p>" onChange={onChange} />);
    rerender(<RichTextEditor id="body" value="<p>스크립트가 바꾼 값</p>" onChange={onChange} />);
    await waitFor(() => expect(content(container).textContent).toBe('스크립트가 바꾼 값'));
    await new Promise((r) => setTimeout(r, 350));
    expect(onChange).not.toHaveBeenCalled();
  });

  it('반영 전에 언마운트(읽기 전용 전환·화면 이동)되면 남은 입력을 즉시 반영한다', () => {
    const onChange = vi.fn();
    const { unmount } = render(<RichTextEditor id="body" value="<p>본문</p>" onChange={onChange} />);
    fireEvent.click(screen.getByRole('button', { name: '인용' }));
    unmount();
    expect(onChange).toHaveBeenCalledWith('<blockquote><p>본문</p></blockquote>');
  });

  it('링크는 http·https·mailto만 받는다', () => {
    const alert = vi.spyOn(window, 'alert').mockImplementation(() => undefined);
    const prompt = vi.spyOn(window, 'prompt').mockReturnValue('javascript:alert(1)');
    const { container } = render(<RichTextEditor id="body" value="<p>링크</p>" onChange={vi.fn()} />);
    act(() => {
      fireEvent.click(screen.getByRole('button', { name: '링크' }));
    });
    expect(alert).toHaveBeenCalled();
    expect(content(container).querySelector('a')).toBeNull();
    prompt.mockRestore();
    alert.mockRestore();
  });

  it('편집 영역은 라벨 id·필수·오류 상태를 가진다', () => {
    const { container } = render(
      <RichTextEditor id="field-body" value="" mandatory invalid describedBy="err" onChange={vi.fn()} />,
    );
    const dom = content(container);
    expect(dom.id).toBe('field-body');
    expect(dom).toHaveAttribute('aria-required', 'true');
    expect(dom).toHaveAttribute('aria-invalid', 'true');
    expect(dom).toHaveAttribute('aria-describedby', 'err');
  });
});
