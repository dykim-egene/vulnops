import DOMPurify from 'dompurify';

/** 스크립트·이벤트 속성·위험 스킴을 제거한 HTML (client/CLAUDE.md: html 렌더링은 DOMPurify만) */
export function sanitizeHtml(html: string): string {
  return DOMPurify.sanitize(html, {
    USE_PROFILES: { html: true },
    FORBID_TAGS: ['style', 'form', 'input', 'button', 'textarea', 'select', 'iframe', 'object', 'embed'],
    FORBID_ATTR: ['style'],
  });
}

/** `dangerouslySetInnerHTML`은 이 컴포넌트 안에서만 쓴다 */
export function SafeHtml({ html, className }: { html: string; className?: string }) {
  return <div className={className} dangerouslySetInnerHTML={{ __html: sanitizeHtml(html) }} />;
}
