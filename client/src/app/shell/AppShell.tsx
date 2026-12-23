import { useEffect, useState } from 'react';
import { Navigate, Outlet, useMatch } from 'react-router';
import { t } from '../../shared/i18n';
import { useUiPage } from '../../platform/page/useUiPage';
import { useAuth } from '../auth/AuthProvider';
import { useShellAccent } from '../branding/useBranding';
import { PORTAL_HOME } from '../../shared/url';
import { useCurrentUser } from './queries';
import styles from './AppShell.module.css';
import { Navigator } from './Navigator';
import { ShellProvider, useShell } from './ShellContext';
import { TopBar } from './TopBar';

export const MAIN_CONTENT_ID = 'main-content';

/**
 * 상단바·내비게이터를 보일지 (P-20 §3). UI 페이지는 내용을 받아야 알 수 있으므로 그동안 이전 상태를 유지한다 (깜빡임 방지).
 * 셸 상태(즐겨찾기·히스토리)는 그대로 두고 표시만 바꾼다.
 */
function useChrome(): boolean {
  const pageId = useMatch('/p/:pageId')?.params.pageId;
  const { data, isError } = useUiPage(pageId);
  const [chrome, setChrome] = useState(!pageId);
  const next = !pageId || isError || (data ? data.show_shell : chrome);
  if (next !== chrome) setChrome(next);
  return next;
}

function ShellLayout() {
  const chrome = useChrome();
  const { mode, navOpen, closeOverlay, navToggleRef } = useShell();
  const overlayOpen = chrome && mode === 'overlay' && navOpen;

  // 오버레이 내비게이터: Esc로 닫고 토글 버튼으로 포커스를 돌려준다.
  useEffect(() => {
    if (!overlayOpen) return;
    const onKeyDown = (event: KeyboardEvent) => {
      if (event.key !== 'Escape') return;
      closeOverlay();
      navToggleRef.current?.focus();
    };
    document.addEventListener('keydown', onKeyDown);
    return () => document.removeEventListener('keydown', onKeyDown);
  }, [overlayOpen, closeOverlay, navToggleRef]);

  return (
    <div className={chrome ? styles.shell : `${styles.shell} ${styles.bare}`}>
      <a href={`#${MAIN_CONTENT_ID}`} className={styles.skipLink}>
        {t('shell.skipToContent')}
      </a>
      {chrome && <TopBar />}
      <div className={styles.body}>
        {chrome && navOpen && <Navigator />}
        {overlayOpen && <div className={styles.backdrop} data-testid="navigator-backdrop" onClick={closeOverlay} />}
        <main id={MAIN_CONTENT_ID} tabIndex={-1} className={styles.main}>
          <Outlet />
        </main>
      </div>
    </div>
  );
}

/** 앱 셸: 상단 고정바 + 좌측 내비게이터 + 메인 콘텐츠 (P-09 §2). */
export function AppShell() {
  // 가장 시작·종료로 사용자가 바뀌면 셸 상태(즐겨찾기·히스토리)를 새로 만들어 그 사용자 것으로 다시 읽는다
  const userId = useAuth().user?.sys_id ?? '';
  useShellAccent();
  const roles = useCurrentUser().data?.roles;
  const onApp = useMatch('/app/*') !== null;
  // Role이 없는 사용자는 앱 셸 대신 포털 (P-15 §B.3). 화면 이동일 뿐이고 권한은 서버가 판단한다
  if (onApp && roles?.length === 0) return <Navigate to={PORTAL_HOME} replace />;
  return (
    <ShellProvider key={userId}>
      <ShellLayout />
    </ShellProvider>
  );
}
