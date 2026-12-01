import type { ReactNode } from 'react';
import { Link } from 'react-router';
import { t } from '../../shared/i18n';
import { ExternalIcon } from '../../shared/icons';
import { toSafeLink } from '../../shared/url';
import { splitMatches } from './navigatorModel';

interface ShellLinkProps {
  url: string | null;
  className?: string;
  title?: string;
  current?: boolean;
  onNavigate?: () => void;
  children: ReactNode;
}

/** 메뉴·즐겨찾기·히스토리 링크. 안전하지 않은 URL은 렌더링하지 않는다 (P-09 §3 URL 규칙). */
export function ShellLink({ url, className, title, current, onNavigate, children }: ShellLinkProps) {
  const link = toSafeLink(url);
  if (!link) return null;
  if (link.kind === 'internal') {
    return (
      <Link
        to={link.to}
        className={className}
        title={title}
        aria-current={current ? 'page' : undefined}
        onClick={onNavigate}
      >
        {children}
      </Link>
    );
  }
  return (
    <a href={link.href} className={className} title={title} target="_blank" rel="noopener noreferrer" onClick={onNavigate}>
      {children}
      <ExternalIcon size={12} />
      <span className="visually-hidden">{t('nav.external')}</span>
    </a>
  );
}

/** 일치 문자열을 `<mark>`로 강조한다. HTML 삽입 없이 텍스트 조각으로만 렌더링. */
export function Highlight({ text, query }: { text: string; query: string }) {
  return (
    <>
      {splitMatches(text, query).map((part, i) => (part.match ? <mark key={i}>{part.text}</mark> : part.text))}
    </>
  );
}
