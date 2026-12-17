import { useEffect, useRef, useState } from 'react';
import { t } from '../../shared/i18n';
import styles from './page.module.css';
import { PageBridge, type PageContent, type PageScriptError } from './pageBridge';

interface PageFrameProps {
  title: string;
  /** 마운트할 때의 값만 쓴다. 다시 실행하려면 `key`를 바꾼다 */
  content: PageContent;
  className?: string;
  onNavigate: (path: string) => void;
  /** 스크립트 오류를 화면에 보일지 (admin·script_admin). 콘솔에는 브라우저가 남긴다 */
  showErrors: boolean;
}

const MAX_ERRORS = 10;

/**
 * UI 페이지를 실행하는 격리 프레임 (P-20 §5, ADR-009). `allow-same-origin`을 추가하면 안 된다 — 토큰과 플랫폼 화면이 노출된다.
 * 프레임이 다른 문서로 바뀌면 닫는다: 그 문서는 이 페이지의 내용이 아니다.
 */
export function PageFrame({ title, content, className = '', onNavigate, showErrors }: PageFrameProps) {
  const bridge = useRef<PageBridge | null>(null);
  const navigate = useRef(onNavigate);
  const [height, setHeight] = useState(0);
  const [left, setLeft] = useState(false);
  const [external, setExternal] = useState<string | null>(null);
  const [errors, setErrors] = useState<PageScriptError[]>([]);

  useEffect(() => {
    navigate.current = onNavigate;
  });
  useEffect(
    () => () => {
      bridge.current?.dispose();
      bridge.current = null;
    },
    [],
  );

  const onLoad = (frame: HTMLIFrameElement) => {
    if (bridge.current) {
      bridge.current.dispose();
      setLeft(true);
      return;
    }
    if (!frame.contentWindow) return;
    bridge.current = new PageBridge(frame.contentWindow, content, {
      onHeight: setHeight,
      onNavigate: (path) => navigate.current(path),
      onExternalLink: setExternal,
      onError: (e) => setErrors((list) => [...list, e].slice(-MAX_ERRORS)),
    });
  };

  return (
    <>
      {showErrors && errors.length > 0 && (
        <div role="alert" className={styles.warning}>
          <ul>
            {errors.map((e, i) => (
              <li key={i}>{e.line ? t('uiPage.scriptErrorLine', { message: e.message, line: e.line }) : t('uiPage.scriptError', { message: e.message })}</li>
            ))}
          </ul>
        </div>
      )}
      {left ? (
        <p role="alert" className={styles.notice}>
          {t('uiPage.left')}
        </p>
      ) : (
        <iframe
          className={`${styles.frame} ${className}`}
          title={title}
          src="/pageFrame.html"
          sandbox="allow-scripts"
          referrerPolicy="no-referrer"
          style={{ height }}
          onLoad={(e) => onLoad(e.currentTarget)}
        />
      )}
      {external && (
        <div role="alert" className={styles.external}>
          <p>{t('uiPage.externalLink')}</p>
          <p className={styles.address}>{external}</p>
          <a href={external} target="_blank" rel="noopener noreferrer" onClick={() => setExternal(null)}>
            {t('uiPage.externalOpen')}
          </a>
          <button type="button" onClick={() => setExternal(null)}>
            {t('uiPage.externalCancel')}
          </button>
        </div>
      )}
    </>
  );
}
